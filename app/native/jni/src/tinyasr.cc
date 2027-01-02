// tinyasr.cc — JNI binding for the TinyASR Rust recognizer.
//
// Kotlin side: bridge/tinyasr/TinyAsr.kt. create() stores an empty context;
// load() installs the .tzf pack plus silero_vad.onnx and sets the worker
// thread count; transcribe() runs one full-context file pass over 16 kHz mono
// float PCM and returns the joined text. Dictation endpoints clips in Kotlin
// (bridge/tinyasr/TinyAsrEngine.kt) and calls transcribe() once per utterance.
//
// Handle discipline per app/native/AGENTS.md: module-level shared_ptr map
// keyed by a monotonically increasing counter, 0 is invalid, every entry
// point guards on lookup. Contexts are shared_ptr so close() during a load or
// transcription drops the map's reference while the in-flight call keeps the
// models alive; each context serializes its own calls on its own mutex.
//
// TinyASR recognizes exactly one language per pass. load() takes an optional
// language override; when absent it uses the pack's first declared language
// (tinyasr_lang(m, 0)), which is the English entry for the catalogue packs.
//
// Nothing throws across JNI: failures return 0/false/null. The JSON pieces
// emitted by tinyasr_file_next are parsed with the existing hand-rolled
// tinyjson parser (only `text` is needed).

#include <jni.h>

#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "include/Log.h"
#include "include/tinyjson.h"
#include "tinyasr.h"

#define LOG_TAG "TinyAsr"

namespace {

struct Context {
    // Serializes load/transcribe on this handle.
    std::mutex mutex;
    tinyasr_models* models = nullptr;
    std::string language;

    ~Context() {
        if (models != nullptr) {
            tinyasr_free(models);
        }
    }
};

struct FileDeleter {
    void operator()(tinyasr_file* file) const {
        tinyasr_file_free(file);
    }
};

std::unordered_map<jlong, std::shared_ptr<Context>> contexts;
jlong contextCounter = 0;
std::mutex contextsMutex;

// Short-lived map lock only; the returned pointer stays valid even if a
// concurrent close() erases the entry, since close() drops a shared_ptr.
std::shared_ptr<Context> lookup(jlong handle) {
    std::lock_guard<std::mutex> lock(contextsMutex);
    auto it = contexts.find(handle);
    return it != contexts.end() ? it->second : nullptr;
}

std::string jstr(JNIEnv* env, jstring s) {
    if (s == nullptr) {
        return "";
    }
    const char* cstr = env->GetStringUTFChars(s, nullptr);
    std::string out(cstr != nullptr ? cstr : "");
    if (cstr != nullptr) {
        env->ReleaseStringUTFChars(s, cstr);
    }
    return out;
}

// tinyasr_file_next returns [{"text":"Hello,","start":..,"end":..}, ...].
// The bridge only needs the words, joined with single spaces (the file API
// carries no `join` flag; that is a live-session field).
std::string joinWords(const char* json) {
    const auto value = tinyjson::parse(json);
    std::string text;
    for (const auto& word : value.asArray()) {
        const auto& piece = word.at("text").asString();
        if (piece.empty()) {
            continue;
        }
        if (!text.empty()) {
            text.push_back(' ');
        }
        text += piece;
    }
    return text;
}

void unload(Context* ctx) {
    if (ctx->models != nullptr) {
        tinyasr_free(ctx->models);
        ctx->models = nullptr;
    }
    ctx->language.clear();
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_app_versta_translate_bridge_tinyasr_TinyAsr_create(JNIEnv*, jobject) {
    try {
        auto ctx = std::make_shared<Context>();
        std::lock_guard<std::mutex> lock(contextsMutex);
        jlong handle = ++contextCounter;
        contexts[handle] = ctx;
        return handle;
    } catch (const std::exception& e) {
        LOGE("create failed: %s", e.what());
        return 0;
    } catch (...) {
        LOGE("create failed: unknown error");
        return 0;
    }
}

JNIEXPORT void JNICALL
Java_app_versta_translate_bridge_tinyasr_TinyAsr_destroy(
        JNIEnv*,
        jobject,
        jlong handle) {
    std::shared_ptr<Context> ctx;
    {
        std::lock_guard<std::mutex> lock(contextsMutex);
        auto it = contexts.find(handle);
        if (it == contexts.end()) {
            return;
        }
        ctx = it->second;
        contexts.erase(it);
    }
    // The context is released here, outside the map lock: an in-flight call
    // keeps it alive until it returns.
}

JNIEXPORT jboolean JNICALL
Java_app_versta_translate_bridge_tinyasr_TinyAsr_loadModel(
        JNIEnv* env,
        jobject,
        jlong handle,
        jstring packPath,
        jstring vadPath,
        jint threads,
        jstring language) {
    auto ctx = lookup(handle);
    if (ctx == nullptr) {
        LOGE("load called with unknown handle %lld", static_cast<long long>(handle));
        return JNI_FALSE;
    }

    std::lock_guard<std::mutex> lock(ctx->mutex);
    // A failed load leaves the handle open but unloaded (plan contract).
    unload(ctx.get());

    tinyasr_models* models = nullptr;
    try {
        const auto pack = jstr(env, packPath);
        const auto vad = jstr(env, vadPath);
        char err[512] = {0};
        models = tinyasr_load_file(pack.c_str(), vad.c_str(), err, sizeof(err));
        if (models == nullptr) {
            LOGE("cannot load TinyASR pack %s: %s", pack.c_str(), err);
            return JNI_FALSE;
        }

        if (threads > 0) {
            tinyasr_set_threads(models, static_cast<uint32_t>(threads));
        }

        const auto requested = jstr(env, language);
        const char* selected = nullptr;
        if (!requested.empty()) {
            selected = requested.c_str();
        } else {
            const uint32_t count = tinyasr_lang_count(models);
            if (count > 0) {
                selected = tinyasr_lang(models, 0);
            }
        }
        if (selected == nullptr || selected[0] == '\0') {
            LOGE("TinyASR pack %s declares no language", pack.c_str());
            tinyasr_free(models);
            return JNI_FALSE;
        }

        // Copy the code before taking ownership so an allocation failure cannot
        // leave the context and the local pointer referring to the same model.
        ctx->language = std::string(selected);
        ctx->models = models;
        models = nullptr;  // ownership moved into the context
        return JNI_TRUE;
    } catch (const std::exception& e) {
        LOGE("load failed: %s", e.what());
        if (models != nullptr) {
            tinyasr_free(models);
        }
        unload(ctx.get());
        return JNI_FALSE;
    } catch (...) {
        LOGE("load failed: unknown error");
        if (models != nullptr) {
            tinyasr_free(models);
        }
        unload(ctx.get());
        return JNI_FALSE;
    }
}

JNIEXPORT jstring JNICALL
Java_app_versta_translate_bridge_tinyasr_TinyAsr_transcribePcm(
        JNIEnv* env,
        jobject,
        jlong handle,
        jfloatArray pcm,
        jint nSamples) {
    auto ctx = lookup(handle);
    if (ctx == nullptr) {
        LOGE("transcribe called with unknown handle %lld", static_cast<long long>(handle));
        return nullptr;
    }

    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->models == nullptr) {
        LOGE("transcribe called before load (handle %lld)", static_cast<long long>(handle));
        return nullptr;
    }
    if (pcm == nullptr || nSamples < 0) {
        return nullptr;
    }

    try {
        const jsize length = env->GetArrayLength(pcm);
        if (nSamples > length) {
            return nullptr;
        }
        std::vector<float> samples(static_cast<size_t>(nSamples));
        if (nSamples > 0) {
            env->GetFloatArrayRegion(pcm, 0, nSamples, samples.data());
        }

        char err[512] = {0};
        std::unique_ptr<tinyasr_file, FileDeleter> file(
                tinyasr_file_new(ctx->models, ctx->language.c_str(), 0, err, sizeof(err)));
        if (!file) {
            LOGE("tinyasr_file_new failed: %s", err);
            return nullptr;
        }

        tinyasr_file_push(file.get(), samples.data(), samples.size());
        tinyasr_file_finish(file.get());

        std::string text;
        while (const char* piece = tinyasr_file_next(file.get())) {
            if (piece[0] == '\0') {
                continue;
            }
            const auto words = joinWords(piece);
            if (words.empty()) {
                continue;
            }
            if (!text.empty()) {
                text.push_back(' ');
            }
            text += words;
        }

        jstring out = env->NewStringUTF(text.c_str());
        if (out == nullptr) {
            LOGE("failed to allocate transcription result");
        }
        return out;
    } catch (const std::exception& e) {
        LOGE("transcribe failed: %s", e.what());
        return nullptr;
    } catch (...) {
        LOGE("transcribe failed: unknown error");
        return nullptr;
    }
}

}  // extern "C"
