package app.versta.translate.ui.screen

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import app.versta.translate.adapter.outbound.ExternalLanguageModelsMemoryRepository
import app.versta.translate.adapter.outbound.ExternalSpeechRecognitionModelsMemoryRepository
import app.versta.translate.adapter.outbound.LanguageMemoryRepository
import app.versta.translate.adapter.outbound.LanguagePreferenceRepository
import app.versta.translate.adapter.outbound.SpeechRecognitionInference
import app.versta.translate.adapter.outbound.SpeechRecognitionRepository
import app.versta.translate.core.entity.AutoDetectLanguage
import app.versta.translate.core.entity.Language
import app.versta.translate.core.entity.LanguageOption
import app.versta.translate.core.entity.LanguageOptionPair
import app.versta.translate.core.entity.LanguagePair
import app.versta.translate.core.entity.SpeechRecognitionArchitecture
import app.versta.translate.core.entity.SpeechRecognitionInferenceFiles
import app.versta.translate.core.entity.SpeechRecognitionModel
import app.versta.translate.core.entity.SpeechRecognitionSegment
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Screen-level selection and overlay behaviour of the real [Conversation]:
 * the microphone follows the source language, and an unset or Detect-language
 * source asks for a source instead of offering a download. Queued starts are
 * bound to the selection that requested them.
 */
@RunWith(AndroidJUnit4::class)
class ConversationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var model: File
    private lateinit var vad: File

    @Before
    fun createPackFiles() {
        model = File.createTempFile("conversation-model", ".tzf", context.cacheDir).apply { writeText("pack") }
        vad = File.createTempFile("conversation-vad", ".onnx", context.cacheDir).apply { writeText("vad") }
    }

    @After
    fun deletePackFiles() {
        model.delete()
        vad.delete()
    }

    @Test
    fun coveredSource_enablesMicrophone() {
        val harness = launch(Language.fromIsoCode("de"), listOf(frenchGermanPack()), FakeInference())

        val startLabel = context.getString(R.string.conversation_start_listening)
        waitFor("the source was never selected") { harness.viewModel.selection.value != null }
        waitFor("the microphone button never enabled") { hasContentDescription(startLabel) }

        composeRule.onNodeWithContentDescription(startLabel).assertIsEnabled()
        composeRule.onNodeWithText(context.getString(R.string.conversation_no_model_message)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.conversation_choose_source_language_message)).assertDoesNotExist()
    }

    @Test
    fun uncoveredSource_showsNoModelPromptAndDisablesMicrophone() {
        val harness = launch(Language.fromIsoCode("ja"), listOf(frenchGermanPack()), FakeInference())

        val startLabel = context.getString(R.string.conversation_start_listening)
        val noModel = context.getString(R.string.conversation_no_model_message)
        waitFor("no-model prompt never appeared") { hasText(noModel) }

        composeRule.onNodeWithText(noModel).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.conversation_choose_source_language_message)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(startLabel).assertIsNotEnabled()
        assertEquals(null, harness.viewModel.selection.value)
    }

    @Test
    fun detectLanguage_showsChooseSourceAndDisablesMicrophone() {
        val harness = launch(Language.fromIsoCode("de"), listOf(frenchGermanPack()), FakeInference())
        val startLabel = context.getString(R.string.conversation_start_listening)
        val chooseSource = context.getString(R.string.conversation_choose_source_language_message)
        val noModel = context.getString(R.string.conversation_no_model_message)
        waitFor("German pack never became usable") {
            harness.viewModel.selection.value != null && !hasText(chooseSource) && !hasText(noModel) && hasContentDescription(startLabel)
        }
        composeRule.onNodeWithContentDescription(startLabel).assertIsEnabled()

        harness.preferences.setSource(AutoDetectLanguage())
        waitFor("Detect language did not clear the selected pack") { harness.viewModel.selection.value == null }
        waitFor("choose-a-source prompt never appeared") { hasText(chooseSource) }

        composeRule.onNodeWithText(chooseSource).assertIsDisplayed()
        composeRule.onNodeWithText(noModel).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(startLabel).assertIsNotEnabled()
        assertEquals(null, harness.viewModel.selection.value)
    }

    @Test
    fun unsetSource_showsChooseSourceAndDisablesMicrophone() {
        val harness = launch(null, listOf(frenchGermanPack()), FakeInference())

        val chooseSource = context.getString(R.string.conversation_choose_source_language_message)
        waitFor("choose-a-source prompt never appeared") { hasText(chooseSource) }

        composeRule.onNodeWithText(chooseSource).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.conversation_no_model_message)).assertDoesNotExist()
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.conversation_start_listening))
            .assertIsNotEnabled()
        assertEquals(null, harness.viewModel.selection.value)
    }

    @Test
    fun permissionPrompt_takesPrecedenceOverChooseSource() {
        launch(AutoDetectLanguage(), listOf(frenchGermanPack()), FakeInference(), denyPermission = true)

        val rationale = context.getString(R.string.conversation_microphone_permission_rationale)
        waitFor("permission prompt never appeared") { hasText(rationale) }

        composeRule.onNodeWithText(rationale).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.conversation_choose_source_language_message)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.conversation_no_model_message)).assertDoesNotExist()
    }

    @Test
    fun queuedStart_isDroppedWhenSourceChanges() {
        val gate = CountDownLatch(1)
        val inference = FakeInference(loadGate = gate)
        val harness = launch(Language.fromIsoCode("de"), listOf(frenchGermanPack()), inference)

        waitFor("load never started") { inference.loads > 0 }
        val startLabel = context.getString(R.string.conversation_start_listening)
        waitFor("microphone button never appeared") { hasContentDescription(startLabel) }

        composeRule.onNodeWithContentDescription(startLabel).performClick()
        waitFor("start was not queued") { !hasContentDescription(startLabel) }
        assertEquals(0, inference.starts)

        harness.preferences.setSource(Language.fromIsoCode("ja"))
        val noModel = context.getString(R.string.conversation_no_model_message)
        waitFor("prompt did not follow the source change") { hasText(noModel) }
        waitFor("queued start was not cleared") { hasContentDescription(startLabel) }

        harness.preferences.setSource(Language.fromIsoCode("de"))
        gate.countDown()
        waitFor("recognizer never became ready again") {
            harness.viewModel.speechRecognitionReadyState.value == ReadyState.Ready
        }

        assertEquals("a queued start must not survive a source change", 0, inference.starts)
    }

    @Test
    fun queuedStart_behindLoadFiresExactlyOnceWhenGateOpens() {
        val gate = CountDownLatch(1)
        val inference = FakeInference(loadGate = gate)
        launch(Language.fromIsoCode("de"), listOf(frenchGermanPack()), inference)

        waitFor("load never started") { inference.loads > 0 }
        val startLabel = context.getString(R.string.conversation_start_listening)
        waitFor("microphone button never appeared") { hasContentDescription(startLabel) }

        composeRule.onNodeWithContentDescription(startLabel).performClick()
        waitFor("start was not queued") { !hasContentDescription(startLabel) }
        assertEquals(0, inference.starts)

        gate.countDown()
        waitFor("queued start never fired") { inference.starts == 1 }

        val deadline = SystemClock.uptimeMillis() + STABLE_WINDOW_MS
        while (SystemClock.uptimeMillis() < deadline) {
            composeRule.mainClock.advanceTimeByFrame()
            assertEquals("a queued start must fire exactly once", 1, inference.starts)
            Thread.sleep(POLL_MS)
        }
    }

    @Test
    fun failedLoad_restoresStartButtonAndRetryReloads() {
        val gate = CountDownLatch(1)
        val inference = FakeInference(loadGate = gate, failLoad = true)
        launch(Language.fromIsoCode("de"), listOf(frenchGermanPack()), inference)

        waitFor("load never started") { inference.loads == 1 }
        val startLabel = context.getString(R.string.conversation_start_listening)
        waitFor("microphone button never appeared") { hasContentDescription(startLabel) }

        composeRule.onNodeWithContentDescription(startLabel).performClick()
        waitFor("start was not queued") { !hasContentDescription(startLabel) }

        gate.countDown()
        waitFor("start button never came back after a failed load") { hasContentDescription(startLabel) }
        composeRule.onNodeWithContentDescription(startLabel).assertIsEnabled()
        assertEquals("a failed load must not start dictation", 0, inference.starts)

        composeRule.onNodeWithContentDescription(startLabel).performClick()
        waitFor("a retry never reloaded the pack") { inference.loads == 2 }
        waitFor("the retried load never settled") { hasContentDescription(startLabel) }

        assertEquals("a retried failed load must not start dictation", 0, inference.starts)
    }

    private fun launch(
        source: LanguageOption?,
        packs: List<SpeechRecognitionWithFiles>,
        inference: SpeechRecognitionInference,
        permissionGranted: Boolean = true,
        denyPermission: Boolean = false,
    ): Harness {
        if (permissionGranted) {
            grantPermission()
        }
        composeRule.mainClock.autoAdvance = false

        val applicationContext = context.applicationContext
        val preferences = FakeLanguagePreferenceRepository(source)
        val languageViewModel =
            LanguageViewModel(
                context = applicationContext,
                languageRepository = LanguageMemoryRepository(),
                languagePreferenceRepository = preferences,
                externalLanguageModelsRepository = ExternalLanguageModelsMemoryRepository(),
            )
        val navigationViewModel = NavigationViewModel(Screens.Conversation)
        val scaffoldViewModel = ScaffoldViewModel(navigationViewModel)
        val speechRecognitionViewModel =
            SpeechRecognitionViewModel(
                context = applicationContext,
                speechRecognitionRepository = FixedSpeechRecognitionRepository(packs),
                externalSpeechRecognitionModelsRepository = ExternalSpeechRecognitionModelsMemoryRepository(),
                speechRecognitionInference = inference,
                languageViewModel = languageViewModel,
            )

        composeRule.activityRule.scenario.onActivity { activity ->
            val permissionContext = if (denyPermission) DeniedMicrophoneContext(activity) else null
            activity.setContent {
                MaterialTheme {
                    val content: @Composable () -> Unit = {
                        Conversation(
                            innerPadding = PaddingValues(),
                            scaffoldViewModel = scaffoldViewModel,
                            navigationViewModel = navigationViewModel,
                            languageViewModel = languageViewModel,
                            speechRecognitionViewModel = speechRecognitionViewModel,
                        )
                    }
                    if (permissionContext != null) {
                        CompositionLocalProvider(LocalContext provides permissionContext) {
                            content()
                        }
                    } else {
                        content()
                    }
                }
            }
        }

        return Harness(preferences, speechRecognitionViewModel)
    }

    private fun frenchGermanPack(): SpeechRecognitionWithFiles =
        SpeechRecognitionWithFiles(
            id = "fr-de",
            path = model.parentFile.toPath(),
            baseModel = "TelegramMessenger/TinyASR",
            architectures = listOf(SpeechRecognitionArchitecture.TinyASR),
            languages = listOf("fr", "de"),
            version = "v2.0.0",
            inference =
                SpeechRecognitionInferenceFiles(
                    model = model.toPath(),
                    vad = vad.toPath(),
                ),
        )

    private fun grantPermission() {
        val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        }
    }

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

    private class DeniedMicrophoneContext(
        base: Context,
    ) : ContextWrapper(base) {
        override fun checkPermission(
            permission: String,
            pid: Int,
            uid: Int,
        ): Int =
            if (permission == Manifest.permission.RECORD_AUDIO) {
                PackageManager.PERMISSION_DENIED
            } else {
                super.checkPermission(permission, pid, uid)
            }

        override fun checkSelfPermission(permission: String): Int =
            if (permission == Manifest.permission.RECORD_AUDIO) {
                PackageManager.PERMISSION_DENIED
            } else {
                super.checkSelfPermission(permission)
            }
    }

    private class Harness(
        val preferences: FakeLanguagePreferenceRepository,
        val viewModel: SpeechRecognitionViewModel,
    )

    private class FakeLanguagePreferenceRepository(
        source: LanguageOption?,
    ) : LanguagePreferenceRepository {
        private val _source = MutableStateFlow(source)
        private val _target = MutableStateFlow<Language?>(Language.fromIsoCode("ja"))
        private val _pivot = MutableStateFlow(false)

        fun setSource(language: LanguageOption?) {
            _source.value = language
        }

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
        packs: List<SpeechRecognitionWithFiles>,
    ) : SpeechRecognitionRepository {
        private val _packs = MutableStateFlow(packs)

        override fun getSpeechRecognitionModels(): Flow<List<SpeechRecognitionWithFiles>> = _packs

        override fun upsertSpeechRecognitionModel(metadata: SpeechRecognitionModel) = Unit

        override fun deleteSpeechRecognitionModel(id: String) = Unit

        override fun deleteUnsupportedSpeechRecognitionModels() = Unit
    }

    private class FakeInference(
        private val loadGate: CountDownLatch? = null,
        private val failLoad: Boolean = false,
    ) : SpeechRecognitionInference {
        @Volatile
        var loads: Int = 0

        @Volatile
        var starts: Int = 0

        private val _segments = MutableStateFlow<List<SpeechRecognitionSegment>>(emptyList())
        override val segments: Flow<List<SpeechRecognitionSegment>> = _segments.asStateFlow()

        private val _listening = MutableStateFlow(false)
        override val listening: Flow<Boolean> = _listening.asStateFlow()

        private val _finalizing = MutableStateFlow(false)
        override val finalizing: Flow<Boolean> = _finalizing.asStateFlow()

        private val _rtf = MutableStateFlow<Float?>(null)
        override val rtf: Flow<Float?> = _rtf.asStateFlow()

        private val _spectrum = MutableStateFlow(FloatArray(SPECTRUM_BAND_COUNT))
        override val spectrum: Flow<FloatArray> = _spectrum.asStateFlow()

        override fun setSourceLanguage(isoCode: String?) = Unit

        override fun load(
            files: SpeechRecognitionInferenceFiles,
            threads: Int,
        ) {
            loads += 1
            loadGate?.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (failLoad) {
                throw IllegalStateException("load failed")
            }
        }

        override fun start(scope: CoroutineScope) {
            starts += 1
            _listening.value = true
        }

        override fun stop() {
            _listening.value = false
        }

        override fun close() = Unit
    }

    private companion object {
        const val WAIT_TIMEOUT_MS = 60_000L
        const val STABLE_WINDOW_MS = 1_000L
        const val POLL_MS = 20L
    }
}
