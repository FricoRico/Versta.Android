package app.versta.translate.adapter.outbound

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import app.versta.translate.database.DatabaseContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Upgrade cleanup for [SpeechRecognitionDatabaseRepository]: a row and files
 * from a Whisper build are removed without a crash, while a current TinyASR
 * pack survives. A deletion that fails keeps the row so the next start retries.
 */
class SpeechRecognitionDatabaseRepositoryTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val containers = mutableListOf<DatabaseContainer>()

    private val databaseFile: File get() = context.getDatabasePath(DatabaseContainer.DB_FILE)
    private val root: File get() = context.cacheDir.resolve("speech-database-repository-test")

    @Before
    fun setUp() {
        cleanState()
        root.mkdirs()
    }

    @After
    fun tearDown() {
        containers.forEach { it.driver.close() }
        cleanState()
    }

    private fun cleanState() {
        SQLiteDatabase.deleteDatabase(databaseFile)
        root.deleteRecursively()
    }

    private fun container(): DatabaseContainer = DatabaseContainer(context).also { containers.add(it) }

    @Test
    fun deleteUnsupported_removesWhisperRowAndFilesButKeepsTinyAsr() {
        val container = container()
        val repository = SpeechRecognitionDatabaseRepository(container)
        val whisper = writePack("whisper-small", architecture = "Whisper")
        val tinyAsr = writePack("fr-de", architecture = "TinyASR", languages = listOf("fr", "de"))
        container.speechRecognitionModels.upsert(
            id = "whisper-small",
            baseModel = "ggerganov/whisper.cpp",
            architectures = listOf("Whisper"),
            path = whisper.absolutePath,
            version = "v1.0.0",
        )
        container.speechRecognitionModels.upsert(
            id = "fr-de",
            baseModel = "TelegramMessenger/TinyASR",
            architectures = listOf("TinyASR"),
            path = tinyAsr.absolutePath,
            version = "v2.0.0",
        )

        repository.deleteUnsupportedSpeechRecognitionModels()

        assertNull(container.speechRecognitionModels.getById("whisper-small").executeAsOneOrNull())
        assertFalse("Whisper directory still exists", whisper.exists())
        assertFalse("Whisper bundle still exists", whisper.parentFile!!.exists())
        assertNotNull(container.speechRecognitionModels.getById("fr-de").executeAsOneOrNull())
        assertTrue("TinyASR model file was removed", tinyAsr.resolve("fr-de.tzf").isFile)

        val installed =
            runBlocking {
                withTimeout(WAIT_TIMEOUT_MS) { repository.getSpeechRecognitionModels().first() }
            }
        assertEquals(listOf("fr-de"), installed.map { it.id })
    }

    @Test
    fun deleteUnsupported_deletionFailure_keepsRowAndRetries() {
        val container = container()
        val repository = SpeechRecognitionDatabaseRepository(container)
        val whisper = writePack("whisper-small", architecture = "Whisper")
        container.speechRecognitionModels.upsert(
            id = "whisper-small",
            baseModel = "ggerganov/whisper.cpp",
            architectures = listOf("Whisper"),
            path = whisper.absolutePath,
            version = "v1.0.0",
        )
        val bundle = whisper.parentFile!!
        assertTrue("could not make the bundle read-only", bundle.setWritable(false, false))

        try {
            repository.deleteUnsupportedSpeechRecognitionModels()

            assertNotNull(
                "a failed deletion must keep the row for a retry",
                container.speechRecognitionModels.getById("whisper-small").executeAsOneOrNull(),
            )
        } finally {
            bundle.setWritable(true, false)
        }

        repository.deleteUnsupportedSpeechRecognitionModels()

        assertNull(container.speechRecognitionModels.getById("whisper-small").executeAsOneOrNull())
        assertFalse("Whisper directory survived the retry", whisper.exists())
    }

    private fun writePack(
        id: String,
        architecture: String,
        languages: List<String> = listOf("en"),
    ): File {
        val bundle = root.resolve(id)
        val directory = bundle.resolve(id)
        assertTrue(directory.mkdirs())
        bundle.resolve("metadata.json").writeText(
            """
            {
                "id": "$id",
                "version": "v2.0.0",
                "languages": ${languages.asJson()},
                "modules": ["recognition"],
                "metadata": [
                    {
                        "directory": "$id",
                        "languages": ${languages.asJson()},
                        "module": "recognition"
                    }
                ]
            }
            """.trimIndent(),
        )
        directory.resolve("metadata.json").writeText(
            """
            {
                "id": "$id",
                "version": "v2.0.0",
                "base_model": "model",
                "languages": ${languages.asJson()},
                "architectures": ["$architecture"],
                "files": {
                    "inference": {
                        "model": "$id.tzf",
                        "vad": "silero_vad.onnx"
                    }
                }
            }
            """.trimIndent(),
        )
        directory.resolve("$id.tzf").writeText("model")
        directory.resolve("silero_vad.onnx").writeText("vad")
        return directory
    }

    private fun List<String>.asJson(): String = joinToString(prefix = "[", postfix = "]") { "\"$it\"" }

    private companion object {
        const val WAIT_TIMEOUT_MS = 10_000L
    }
}
