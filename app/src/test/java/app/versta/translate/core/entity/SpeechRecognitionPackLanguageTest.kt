package app.versta.translate.core.entity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.nio.file.Path

/**
 * The selection passes the pack's own declared code to the recognizer, not the
 * normalized form used to compare it with the source language.
 */
class SpeechRecognitionPackLanguageTest {
    private fun pack(
        id: String,
        languages: List<String>,
    ): SpeechRecognitionWithFiles {
        val path = Path.of("/packs", id)
        return SpeechRecognitionWithFiles(
            id = id,
            path = path,
            baseModel = "TelegramMessenger/TinyASR",
            architectures = emptyList(),
            languages = languages,
            version = "v2.0.0",
            inference =
                SpeechRecognitionInferenceFiles(
                    model = path.resolve("$id.tzf"),
                    vad = path.resolve("silero_vad.onnx"),
                ),
        )
    }

    @Test
    fun select_legacyPackCode_returnsPackOwnCode() {
        val legacy = pack("he", listOf("iw"))

        val selection = checkNotNull(selectSpeechRecognition(listOf(legacy), Language.fromIsoCode("he")))

        assertSame(legacy, selection.model)
        assertEquals("iw", selection.language)
    }
}
