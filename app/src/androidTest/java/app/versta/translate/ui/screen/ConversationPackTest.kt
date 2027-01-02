package app.versta.translate.ui.screen

import android.Manifest
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.versta.translate.MainActivity
import app.versta.translate.R
import app.versta.translate.adapter.outbound.AudioCapture
import app.versta.translate.adapter.outbound.ExternalLanguageModelsMemoryRepository
import app.versta.translate.adapter.outbound.ExternalSpeechRecognitionModelsMemoryRepository
import app.versta.translate.adapter.outbound.LanguageMemoryRepository
import app.versta.translate.adapter.outbound.LanguagePreferenceRepository
import app.versta.translate.adapter.outbound.SpeechRecognitionRepository
import app.versta.translate.adapter.outbound.TinyAsrSpeechRecognition
import app.versta.translate.bridge.tinyasr.SpeechRecognitionEngine
import app.versta.translate.bridge.tinyasr.TinyAsrTestSupport
import app.versta.translate.core.entity.Language
import app.versta.translate.core.entity.LanguageOption
import app.versta.translate.core.entity.LanguageOptionPair
import app.versta.translate.core.entity.LanguagePair
import app.versta.translate.core.entity.SpeechRecognitionArchitecture
import app.versta.translate.core.entity.SpeechRecognitionInferenceFiles
import app.versta.translate.core.entity.SpeechRecognitionModel
import app.versta.translate.core.entity.SpeechRecognitionWithFiles
import app.versta.translate.core.model.LanguageViewModel
import app.versta.translate.core.model.NavigationViewModel
import app.versta.translate.core.model.ReadyState
import app.versta.translate.core.model.ScaffoldViewModel
import app.versta.translate.core.model.SpeechRecognitionViewModel
import app.versta.translate.utils.SPECTRUM_BAND_COUNT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * End-to-end dictation through the real [Conversation] screen: the production
 * selection picks the staged `en-es-it-pt` pack for the `tinyasrLanguage`
 * source, taps the microphone, stops mid-phrase, and the drain in
 * [TinyAsrSpeechRecognition] must finish the JFK phrase.
 *
 * Audio is injected at the [AudioCapture] seam, so this proves the pipeline but
 * is not the manual microphone run the ticket also requires. The pack and VAD
 * arrive as `tinyasrPack` and `tinyasrVad` instrumentation arguments; missing
 * arguments fail instead of skipping.
 */
@RunWith(AndroidJUnit4::class)
class ConversationPackTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun conversation_withStagedPack_transcribesKnownPhraseThroughStopDrain() {
        val group =
            TinyAsrTestSupport.tinyAsrArguments()
                ?: throw AssertionError("tinyasrPack and tinyasrVad instrumentation arguments are required")
        val model = TinyAsrTestSupport.requireFile("tinyasrPack", group.pack)
        val vad = TinyAsrTestSupport.requireFile("tinyasrVad", group.vad)
        val language =
            TinyAsrTestSupport.argument("tinyasrLanguage")
                ?: throw AssertionError("tinyasrLanguage instrumentation argument is required")
        assertTrue(
            "tinyasrLanguage must be one of the en-es-it-pt pack's languages, was '$language'",
            language in setOf("en", "es", "it", "pt"),
        )

        val clip = TinyAsrTestSupport.readClip(group.clip)
        InstrumentationRegistry
            .getInstrumentation()
            .uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)

        composeRule.mainClock.autoAdvance = false

        val applicationContext = context.applicationContext
        val preferences = FakeLanguagePreferenceRepository(Language.fromIsoCode(language))
        val languageViewModel =
            LanguageViewModel(
                context = applicationContext,
                languageRepository = LanguageMemoryRepository(),
                languagePreferenceRepository = preferences,
                externalLanguageModelsRepository = ExternalLanguageModelsMemoryRepository(),
            )
        val navigationViewModel = NavigationViewModel(Screens.Conversation)
        val scaffoldViewModel = ScaffoldViewModel(navigationViewModel)
        val capture = ScriptedCapture(clip)
        val inference =
            TinyAsrSpeechRecognition(
                captureFactory = { engine -> capture.bind(engine) },
            )
        val speechRecognitionViewModel =
            SpeechRecognitionViewModel(
                context = applicationContext,
                speechRecognitionRepository = FixedSpeechRecognitionRepository(pack(model, vad)),
                externalSpeechRecognitionModelsRepository = ExternalSpeechRecognitionModelsMemoryRepository(),
                speechRecognitionInference = inference,
                languageViewModel = languageViewModel,
            )

        composeRule.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    Conversation(
                        innerPadding = PaddingValues(),
                        scaffoldViewModel = scaffoldViewModel,
                        navigationViewModel = navigationViewModel,
                        languageViewModel = languageViewModel,
                        speechRecognitionViewModel = speechRecognitionViewModel,
                    )
                }
            }
        }

        waitFor("recognizer never became ready") {
            speechRecognitionViewModel.speechRecognitionReadyState.value == ReadyState.Ready
        }

        val startLabel = context.getString(R.string.conversation_start_listening)
        waitFor("start button never appeared") { hasContentDescription(startLabel) }
        composeRule.onNodeWithContentDescription(startLabel).performClick()

        waitFor("the fake microphone never delivered its first clip") { capture.firstChunkFed.get() }
        // The first six seconds hold both pauses inside the known phrase, so at
        // least one utterance must commit while the microphone is still open.
        // The phrase can only complete through the stop drain that follows.
        waitFor("no utterance was committed before stop") { inference.segments.value.isNotEmpty() }

        val stopLabel = context.getString(R.string.conversation_stop_listening)
        waitFor("stop button never appeared") { hasContentDescription(stopLabel) }
        composeRule.onNodeWithContentDescription(stopLabel).performClick()

        var sawFinalizing = false
        waitFor("dictation never finished draining") {
            if (inference.finalizing.value) {
                sawFinalizing = true
            }
            sawFinalizing && !inference.finalizing.value
        }

        val segments =
            runBlocking {
                withTimeout(WAIT_TIMEOUT_MS) { speechRecognitionViewModel.segments.first { it.isNotEmpty() } }
            }

        TinyAsrTestSupport.assertKnownText(segments.joinToString(separator = " ") { it.text })

        val last = segments.last().text
        waitFor("last segment '$last' never rendered") { hasText(last) }
        composeRule.onNodeWithText(last).assertIsDisplayed()
    }

    private fun pack(
        model: Path,
        vad: Path,
    ): SpeechRecognitionWithFiles =
        SpeechRecognitionWithFiles(
            id = "en-es-it-pt",
            path = model.parent,
            baseModel = "TelegramMessenger/TinyASR",
            architectures = listOf(SpeechRecognitionArchitecture.TinyASR),
            languages = listOf("en", "es", "it", "pt"),
            version = "v2.0.0",
            inference =
                SpeechRecognitionInferenceFiles(
                    model = model,
                    vad = vad,
                ),
        )

    private fun hasContentDescription(label: String): Boolean =
        composeRule
            .onAllNodesWithContentDescription(label)
            .fetchSemanticsNodes()
            .isNotEmpty()

    private fun hasText(text: String): Boolean =
        composeRule
            .onAllNodesWithText(text)
            .fetchSemanticsNodes()
            .isNotEmpty()

    private fun waitFor(
        message: String,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + WAIT_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            composeRule.mainClock.advanceTimeByFrame()
            if (condition()) {
                return
            }
            Thread.sleep(POLL_MS)
        }
        throw AssertionError(message)
    }

    private class FakeLanguagePreferenceRepository(
        source: LanguageOption?,
    ) : LanguagePreferenceRepository {
        private val _source = MutableStateFlow(source)
        private val _target = MutableStateFlow<Language?>(Language.fromIsoCode("ja"))
        private val _pivot = MutableStateFlow(false)

        override fun getSourceLanguage(): Flow<LanguageOption?> = _source

        override suspend fun setSourceLanguage(language: LanguageOption) {
            _source.value = language
        }

        override fun getTargetLanguage(): Flow<Language?> = _target

        override suspend fun setTargetLanguage(language: Language) {
            _target.value = language
        }

        override fun getPivotTranslation(): Flow<Boolean> = _pivot

        override suspend fun setPivotTranslation(enabled: Boolean) {
            _pivot.value = enabled
        }

        override fun getLanguagePair(): Flow<LanguageOptionPair?> = MutableStateFlow<LanguageOptionPair?>(null)

        override suspend fun swapLanguages() = Unit

        override suspend fun clearSourceLanguage() {
            _source.value = null
        }

        override suspend fun clearTargetLanguage() {
            _target.value = null
        }

        override suspend fun clearLanguageSelectionForPair(languagePair: LanguagePair) = Unit
    }

    private class FixedSpeechRecognitionRepository(
        private val model: SpeechRecognitionWithFiles,
    ) : SpeechRecognitionRepository {
        override fun getSpeechRecognitionModels(): Flow<List<SpeechRecognitionWithFiles>> = MutableStateFlow(listOf(model))

        override fun upsertSpeechRecognitionModel(metadata: SpeechRecognitionModel) = Unit

        override fun deleteSpeechRecognitionModel(id: String) = Unit

        override fun deleteUnsupportedSpeechRecognitionModels() = Unit
    }

    /**
     * Plays the clip into the recognizer: the first six seconds on start (which
     * ends inside the known phrase), the rest in [stop], so the phrase can only
     * complete through the adapter's post-stop drain.
     */
    private class ScriptedCapture(
        private val clip: FloatArray,
    ) : AudioCapture {
        private val _spectrum = MutableStateFlow(FloatArray(SPECTRUM_BAND_COUNT))
        override val spectrum = _spectrum.asStateFlow()

        val firstChunkFed = AtomicBoolean(false)

        @Volatile
        private var engine: SpeechRecognitionEngine? = null

        fun bind(engine: SpeechRecognitionEngine): AudioCapture {
            this.engine = engine
            return this
        }

        override fun start(scope: CoroutineScope) {
            val end = min(clip.size, FIRST_CHUNK_SAMPLES)
            engine?.feed(clip.copyOfRange(0, end))
            firstChunkFed.set(true)
        }

        override fun stop() {
            val engine = engine ?: return
            val end = min(clip.size, FIRST_CHUNK_SAMPLES)
            if (end < clip.size) {
                engine.feed(clip.copyOfRange(end, clip.size))
            }
        }

        override suspend fun join() = Unit
    }

    private companion object {
        const val WAIT_TIMEOUT_MS = 120_000L
        const val POLL_MS = 20L
        const val SAMPLE_RATE = 16_000
        const val FIRST_CHUNK_SAMPLES = 6 * SAMPLE_RATE
    }
}
