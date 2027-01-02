package app.versta.translate.core.model

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.versta.translate.adapter.outbound.ExternalLanguageModelsRepository
import app.versta.translate.adapter.outbound.ExternalSpeechRecognitionModelsRepository
import app.versta.translate.adapter.outbound.LanguageMemoryRepository
import app.versta.translate.adapter.outbound.LanguagePreferenceRepository
import app.versta.translate.adapter.outbound.SpeechRecognitionInference
import app.versta.translate.adapter.outbound.SpeechRecognitionRepository
import app.versta.translate.core.entity.AutoDetectLanguage
import app.versta.translate.core.entity.ExternalLanguageModels
import app.versta.translate.core.entity.ExternalLanguagePairDefinition
import app.versta.translate.core.entity.ExternalSpeechRecognitionModelDefinition
import app.versta.translate.core.entity.ExternalSpeechRecognitionModelWithState
import app.versta.translate.core.entity.ExternalSpeechRecognitionModels
import app.versta.translate.core.entity.Language
import app.versta.translate.core.entity.LanguageModelPair
import app.versta.translate.core.entity.LanguageOption
import app.versta.translate.core.entity.LanguageOptionPair
import app.versta.translate.core.entity.LanguagePair
import app.versta.translate.core.entity.SpeechRecognitionArchitecture
import app.versta.translate.core.entity.SpeechRecognitionInferenceFiles
import app.versta.translate.core.entity.SpeechRecognitionModel
import app.versta.translate.core.entity.SpeechRecognitionSegment
import app.versta.translate.core.entity.SpeechRecognitionWithFiles
import app.versta.translate.utils.SPECTRUM_BAND_COUNT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Selection and load behaviour of [SpeechRecognitionViewModel]: the loaded
 * pack follows the source language and only the pack's own listed languages,
 * independently of the translation catalog version, and Detect or an unset
 * source never loads or starts anything. Also covers the settings filter.
 */
@RunWith(AndroidJUnit4::class)
class SpeechRecognitionViewModelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    private lateinit var model: File
    private lateinit var vad: File

    @Before
    fun createPackFiles() {
        model = File.createTempFile("speech-vm-model", ".tzf", context.cacheDir).apply { writeText("model") }
        vad = File.createTempFile("speech-vm-vad", ".onnx", context.cacheDir).apply { writeText("vad") }
    }

    @After
    fun deletePackFiles() {
        model.delete()
        vad.delete()
    }

    @Test
    fun german_loadsFrenchGermanPackWithGerman() {
        val frenchGerman = pack("fr-de", listOf("fr", "de"))
        val harness = harness(source = Language.fromIsoCode("de"), packs = listOf(frenchGerman))

        awaitReady(harness)

        val record = checkNotNull(harness.inference.records().singleOrNull())
        assertEquals(frenchGerman.inference, record.files)
        assertEquals("de", record.language)
        assertEquals(StartResult.Started, start(harness))
        assertEquals(1, harness.inference.starts)
    }

    @Test
    fun japanese_loadsNothingAndDoesNotStart() {
        val harness = harness(source = Language.fromIsoCode("ja"), packs = listOf(pack("fr-de", listOf("fr", "de"))))

        awaitClosed(harness)

        assertEquals(null, harness.viewModel.selection.value)
        assertEquals(0, harness.inference.loads)
        assertEquals(StartResult.Unavailable, start(harness))
        assertEquals(0, harness.inference.starts)
    }

    @Test
    fun german_withEmptyTranslationCatalog_stillLoadsFrenchGerman() {
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = listOf(pack("fr-de", listOf("fr", "de"))),
                catalog = emptyList(),
            )

        awaitReady(harness)

        assertEquals(
            "de",
            harness.inference
                .records()
                .single()
                .language,
        )
    }

    @Test
    fun german_withNewerCatalogVersion_stillLoadsFrenchGerman() {
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = listOf(pack("fr-de", listOf("fr", "de"))),
                definitions = listOf(definition("fr-de", listOf("fr", "de"), version = "v2.1.0")),
            )

        awaitReady(harness)

        assertEquals(
            "de",
            harness.inference
                .records()
                .single()
                .language,
        )
    }

    @Test
    fun packUpdatedInPlaceWithSameFiles_reloadsAndClosesPrevious() {
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = listOf(pack("fr-de", listOf("fr", "de"), version = "v2.0.0")),
            )
        awaitReady(harness)
        assertEquals(1, harness.inference.loads)
        assertEquals(0, harness.inference.closes)

        // An update swaps the bundle contents under the same file paths; only
        // the version (and size) differ.
        harness.repository.update(listOf(pack("fr-de", listOf("fr", "de"), version = "v2.1.0")))

        await { harness.inference.loads == 2 }
        awaitReady(harness)

        assertEquals("the previous recognizer must be released first", 1, harness.inference.closes)
        assertEquals(
            "de",
            harness.inference
                .records()
                .last()
                .language,
        )
    }

    @Test
    fun sameLanguagePackSwitch_waitsForListeningAndFinalizing() {
        val englishFarsi = pack("en-fa", listOf("en", "fa"))
        val englishRomance = pack("en-es-it-pt", listOf("en", "es", "it", "pt"))
        val inference = RecordingInference()
        val harness =
            harness(
                source = Language.fromIsoCode("en"),
                packs = listOf(englishFarsi),
                inference = inference,
            )
        awaitReady(harness)
        assertEquals(StartResult.Started, start(harness))
        assertEquals(1, inference.loads)

        // A pack that also serves English appears while the microphone is live.
        harness.repository.update(listOf(englishFarsi, englishRomance))
        await {
            harness.viewModel.selection.value
                ?.model
                ?.id == "en-es-it-pt"
        }
        assertStableLoads(inference, loads = 1, closes = 0)

        // Stopping keeps the session finalizing; the switch must still wait.
        harness.viewModel.stop()
        assertStableLoads(inference, loads = 1, closes = 0)

        inference.finishFinalizing()
        await { inference.loads == 2 }
        assertEquals("the previous recognizer must be released exactly once", 1, inference.closes)
        assertEquals("en", inference.records().last().language)

        assertStableLoads(inference, loads = 2, closes = 1)
        assertEquals(StartResult.Started, start(harness))
        assertEquals(2, inference.starts)
    }

    @Test
    fun languageChange_whileListening_releasesImmediately() {
        val englishFarsi = pack("en-fa", listOf("en", "fa"))
        val frenchGerman = pack("fr-de", listOf("fr", "de"))
        val inference = RecordingInference()
        val harness =
            harness(
                source = Language.fromIsoCode("en"),
                packs = listOf(englishFarsi, frenchGerman),
                inference = inference,
            )
        awaitReady(harness)
        assertEquals(StartResult.Started, start(harness))

        harness.preferences.setSource(Language.fromIsoCode("de"))

        await { inference.records().any { it.language == "de" } }
        assertEquals("a language change must release the old recognizer at once", 1, inference.closes)
        assertEquals(2, inference.loads)
        assertEquals("de", inference.records().last().language)
    }

    @Test
    fun detectLanguage_neverLoadsOrStarts() {
        val harness = harness(source = AutoDetectLanguage(), packs = listOf(pack("fr-de", listOf("fr", "de"))))

        awaitClosed(harness)

        assertEquals(null, harness.viewModel.selection.value)
        assertEquals(0, harness.inference.loads)
        assertEquals(StartResult.Unavailable, start(harness))
        assertEquals(0, harness.inference.starts)
    }

    @Test
    fun unsetSource_neverLoadsOrStarts() {
        val harness = harness(source = null, packs = listOf(pack("fr-de", listOf("fr", "de"))))

        awaitClosed(harness)

        assertEquals(null, harness.viewModel.selection.value)
        assertEquals(0, harness.inference.loads)
        assertEquals(StartResult.Unavailable, start(harness))
        assertEquals(0, harness.inference.starts)
    }

    @Test
    fun choosingCoveredLanguageAfterDetect_makesDictationAvailableWithoutRestart() {
        val frenchGerman = pack("fr-de", listOf("fr", "de"))
        val harness = harness(source = AutoDetectLanguage(), packs = listOf(frenchGerman))
        awaitClosed(harness)

        assertEquals(null, harness.viewModel.selection.value)
        assertEquals(0, harness.inference.loads)
        assertEquals(StartResult.Unavailable, start(harness))

        harness.preferences.setSource(Language.fromIsoCode("de"))
        awaitReady(harness)

        val record = checkNotNull(harness.inference.records().singleOrNull())
        assertEquals(frenchGerman.inference, record.files)
        assertEquals("de", record.language)
        assertEquals(StartResult.Started, start(harness))
        assertEquals(1, harness.inference.starts)
    }

    @Test
    fun choosingCoveredLanguageAfterUnset_makesDictationAvailableWithoutRestart() {
        val frenchGerman = pack("fr-de", listOf("fr", "de"))
        val harness = harness(source = null, packs = listOf(frenchGerman))
        awaitClosed(harness)

        assertEquals(null, harness.viewModel.selection.value)
        assertEquals(0, harness.inference.loads)
        assertEquals(StartResult.Unavailable, start(harness))

        harness.preferences.setSource(Language.fromIsoCode("de"))
        awaitReady(harness)

        val record = checkNotNull(harness.inference.records().singleOrNull())
        assertEquals(frenchGerman.inference, record.files)
        assertEquals("de", record.language)
        assertEquals(StartResult.Started, start(harness))
        assertEquals(1, harness.inference.starts)
    }

    @Test
    fun guessedLanguage_isNotUsedToSelectAPack() {
        val harness = harness(source = AutoDetectLanguage(), packs = listOf(pack("fr-de", listOf("fr", "de"))))
        awaitClosed(harness)

        harness.languageViewModel.autoDetectLanguage.value = Language.fromIsoCode("de")
        runBlocking { delay(200) }

        assertEquals(null, harness.viewModel.selection.value)
        assertEquals(0, harness.inference.loads)
        assertEquals(StartResult.Unavailable, start(harness))
    }

    @Test
    fun failedLoad_neverStarts() {
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = listOf(pack("fr-de", listOf("fr", "de"))),
                inference = RecordingInference(failLoad = IllegalStateException("load failed")),
            )

        runBlocking {
            withTimeout(WAIT_TIMEOUT_MS) {
                harness.viewModel.loadingProgress.first { it is LoadingProgress.Error }
            }
        }

        assertEquals(ReadyState.NotReady, harness.viewModel.speechRecognitionReadyState.value)
        assertEquals(StartResult.NotLoaded, start(harness))
        assertEquals(0, harness.inference.starts)
    }

    @Test
    fun staleLoad_neverStarts() {
        val inference = RecordingInference(blockLanguage = "ja")
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = listOf(pack("fr-de", listOf("fr", "de")), pack("ja", listOf("ja"))),
                inference = inference,
            )
        awaitReady(harness)
        assertEquals(StartResult.Started, start(harness))
        assertEquals(1, inference.starts)

        harness.preferences.setSource(Language.fromIsoCode("ja"))
        await { inference.records().any { it.language == "ja" } }

        assertEquals(StartResult.NotLoaded, start(harness))
        assertEquals(1, inference.starts)

        inference.loadGate.countDown()
        awaitReady(harness)
        assertEquals(StartResult.Started, start(harness))
        assertEquals(2, inference.starts)
    }

    @Test
    fun queuedStartDuringLoad_doesNotScheduleASecondLoad() {
        val inference = RecordingInference(blockLanguage = "de")
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = listOf(pack("fr-de", listOf("fr", "de"))),
                inference = inference,
            )

        await { inference.loads == 1 }
        assertEquals(StartResult.NotLoaded, start(harness))

        inference.loadGate.countDown()
        awaitReady(harness)
        // A replayed trigger would run a second pass after the first Ready;
        // fail as soon as one appears instead of sampling a single instant.
        val deadline = System.currentTimeMillis() + SECOND_LOAD_WINDOW_MS
        while (System.currentTimeMillis() < deadline) {
            assertEquals("a queued start must not schedule a second load", 1, inference.loads)
            Thread.sleep(POLL_MS)
        }

        assertEquals(StartResult.Started, start(harness))
        assertEquals(1, inference.starts)
        assertEquals(1, inference.loads)
    }

    @Test
    fun settings_listOnlyPacksCoveringCatalogLanguages() {
        val frenchGerman = definition("fr-de", listOf("fr", "de"))
        val japanese = definition("ja", listOf("ja"))
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = listOf(pack("fr-de", listOf("fr", "de"))),
                definitions = listOf(frenchGerman, japanese),
                byState = ExternalSpeechRecognitionModels(installed = listOf(state(frenchGerman), state(japanese))),
                catalog = listOf(catalogPair("en", "de")),
            )

        val models = awaitSettings(harness) { it.installed.map { model -> model.definition.id } == listOf("fr-de") }

        assertEquals(listOf("fr-de"), models.installed.map { it.definition.id })
    }

    @Test
    fun settings_filterUpdatesAndAvailablePacksByCatalogLanguages() {
        val frenchGerman = definition("fr-de", listOf("fr", "de"))
        val japanese = definition("ja", listOf("ja"))
        val candidates = listOf(state(frenchGerman), state(japanese))
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = emptyList(),
                definitions = listOf(frenchGerman, japanese),
                byState = ExternalSpeechRecognitionModels(updates = candidates, available = candidates),
                catalog = listOf(catalogPair("en", "de")),
            )

        val models = awaitSettings(harness) { it.updates.isNotEmpty() && it.available.isNotEmpty() }

        assertEquals(listOf("fr-de"), models.updates.map { it.definition.id })
        assertEquals(listOf("fr-de"), models.available.map { it.definition.id })
    }

    @Test
    fun settings_withEmptyCatalog_listNoPacks() {
        val frenchGerman = definition("fr-de", listOf("fr", "de"))
        val harness =
            harness(
                source = Language.fromIsoCode("de"),
                packs = listOf(pack("fr-de", listOf("fr", "de"))),
                definitions = listOf(frenchGerman),
                byState = ExternalSpeechRecognitionModels(installed = listOf(state(frenchGerman))),
                catalog = listOf(catalogPair("en", "de")),
            )

        // Observe the filtered value before the catalog empties, so a broken
        // filter cannot pass on the StateFlow's initial empty value.
        awaitSettings(harness) { it.installed.map { model -> model.definition.id } == listOf("fr-de") }

        harness.catalog.update(emptyList())
        val models = awaitSettings(harness) { it.installed.isEmpty() }

        assertTrue(models.installed.isEmpty())
    }

    @Test
    fun settings_withLegacyCatalogCode_stillListsHebrewPack() {
        val hebrew = definition("he", listOf("he"))
        val harness =
            harness(
                source = Language.fromIsoCode("he"),
                packs = listOf(pack("he", listOf("he"))),
                definitions = listOf(hebrew),
                byState = ExternalSpeechRecognitionModels(installed = listOf(state(hebrew))),
                catalog = listOf(catalogPair("iw", "en")),
            )

        val models = awaitSettings(harness) { it.installed.map { model -> model.definition.id } == listOf("he") }

        assertEquals(listOf("he"), models.installed.map { it.definition.id })
    }

    private fun start(harness: Harness): StartResult = runBlocking { harness.viewModel.start(this) }

    private fun awaitSettings(
        harness: Harness,
        predicate: (ExternalSpeechRecognitionModels) -> Boolean,
    ): ExternalSpeechRecognitionModels =
        runBlocking {
            withTimeout(WAIT_TIMEOUT_MS) {
                harness.viewModel.speechRecognitionSettingsModels.first(predicate)
            }
        }

    private fun awaitReady(harness: Harness) {
        runBlocking {
            withTimeout(WAIT_TIMEOUT_MS) {
                harness.viewModel.speechRecognitionReadyState.first { it == ReadyState.Ready }
            }
        }
    }

    private fun awaitClosed(harness: Harness) {
        await { harness.inference.closes > 0 }
    }

    private fun assertStableLoads(
        inference: RecordingInference,
        loads: Int,
        closes: Int,
    ) {
        val deadline = System.currentTimeMillis() + SECOND_LOAD_WINDOW_MS
        while (System.currentTimeMillis() < deadline) {
            assertEquals("unexpected load while the session was active", loads, inference.loads)
            assertEquals("unexpected close while the session was active", closes, inference.closes)
            Thread.sleep(POLL_MS)
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                return
            }
            Thread.sleep(POLL_MS)
        }
        throw AssertionError("condition not met within ${WAIT_TIMEOUT_MS}ms")
    }

    private fun harness(
        source: LanguageOption?,
        packs: List<SpeechRecognitionWithFiles>,
        definitions: List<ExternalSpeechRecognitionModelDefinition> = emptyList(),
        byState: ExternalSpeechRecognitionModels = ExternalSpeechRecognitionModels(),
        catalog: List<ExternalLanguagePairDefinition> = emptyList(),
        inference: RecordingInference = RecordingInference(),
    ): Harness {
        val preferences = FakeLanguagePreferenceRepository(source)
        val repository = FakeSpeechRecognitionRepository(packs)
        val catalogRepository = FakeExternalLanguageModelsRepository(catalog)
        val languageViewModel =
            LanguageViewModel(
                context = context,
                languageRepository = LanguageMemoryRepository(),
                languagePreferenceRepository = preferences,
                externalLanguageModelsRepository = catalogRepository,
            )
        val viewModel =
            SpeechRecognitionViewModel(
                context = context,
                speechRecognitionRepository = repository,
                externalSpeechRecognitionModelsRepository = FakeExternalSpeechRecognitionModelsRepository(definitions, byState),
                speechRecognitionInference = inference,
                languageViewModel = languageViewModel,
            )
        return Harness(viewModel, languageViewModel, preferences, inference, repository, catalogRepository)
    }

    private fun pack(
        id: String,
        languages: List<String>,
        version: String = "v2.0.0",
    ): SpeechRecognitionWithFiles =
        SpeechRecognitionWithFiles(
            id = id,
            path = model.parentFile.toPath(),
            baseModel = "TelegramMessenger/TinyASR",
            architectures = listOf(SpeechRecognitionArchitecture.TinyASR),
            languages = languages,
            version = version,
            inference =
                SpeechRecognitionInferenceFiles(
                    model = model.toPath(),
                    vad = vad.toPath(),
                ),
        )

    private fun definition(
        id: String,
        languages: List<String>,
        version: String = "v2.0.0",
    ): ExternalSpeechRecognitionModelDefinition =
        ExternalSpeechRecognitionModelDefinition(
            id = id,
            name = "TinyASR $id",
            baseModel = "TelegramMessenger/TinyASR",
            architectures = listOf(SpeechRecognitionArchitecture.TinyASR),
            languages = languages,
            size = 34_194_779L,
            version = version,
            bundle = "https://mock.versta.app/tinyasr.$id-bundle.tar.gz",
            checksum = "https://mock.versta.app/tinyasr.$id-bundle.tar.sha256",
        )

    private fun state(definition: ExternalSpeechRecognitionModelDefinition): ExternalSpeechRecognitionModelWithState = ExternalSpeechRecognitionModelWithState(definition = definition, extracted = definition.size)

    private fun catalogPair(
        source: String,
        target: String,
    ): ExternalLanguagePairDefinition =
        ExternalLanguagePairDefinition(
            pair = LanguagePair.fromIsoCodes(source, target),
            bidirectional = true,
            metadata = emptyList(),
            size = 1L,
            version = "v1.0.0",
            bundleUri = URI.create("https://mock.versta.app/language-bundle.tar.gz"),
            checksumUri = URI.create("https://mock.versta.app/language-bundle.tar.sha256"),
        )

    private class Harness(
        val viewModel: SpeechRecognitionViewModel,
        val languageViewModel: LanguageViewModel,
        val preferences: FakeLanguagePreferenceRepository,
        val inference: RecordingInference,
        val repository: FakeSpeechRecognitionRepository,
        val catalog: FakeExternalLanguageModelsRepository,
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

    private class FakeExternalLanguageModelsRepository(
        definitions: List<ExternalLanguagePairDefinition>,
    ) : ExternalLanguageModelsRepository {
        private val _definitions = MutableStateFlow(definitions)

        fun update(definitions: List<ExternalLanguagePairDefinition>) {
            _definitions.value = definitions
        }

        override fun getDefinitions(): Flow<List<ExternalLanguagePairDefinition>> = _definitions

        override fun getDefinition(pair: LanguagePair): Flow<ExternalLanguagePairDefinition> = MutableStateFlow(_definitions.value.first())

        override fun getDefinitionsByState(imported: Flow<List<LanguageModelPair>>): Flow<ExternalLanguageModels> = MutableStateFlow(ExternalLanguageModels())
    }

    private class FakeSpeechRecognitionRepository(
        packs: List<SpeechRecognitionWithFiles>,
    ) : SpeechRecognitionRepository {
        private val _packs = MutableStateFlow(packs)

        fun update(packs: List<SpeechRecognitionWithFiles>) {
            _packs.value = packs
        }

        override fun getSpeechRecognitionModels(): Flow<List<SpeechRecognitionWithFiles>> = _packs

        override fun upsertSpeechRecognitionModel(metadata: SpeechRecognitionModel) = Unit

        override fun deleteSpeechRecognitionModel(id: String) = Unit

        override fun deleteUnsupportedSpeechRecognitionModels() = Unit
    }

    private class FakeExternalSpeechRecognitionModelsRepository(
        definitions: List<ExternalSpeechRecognitionModelDefinition>,
        byState: ExternalSpeechRecognitionModels,
    ) : ExternalSpeechRecognitionModelsRepository {
        private val _definitions = MutableStateFlow(definitions)
        private val _byState = MutableStateFlow(byState)

        override fun getDefinitions(): Flow<List<ExternalSpeechRecognitionModelDefinition>> = _definitions

        override fun getDefinition(id: String): Flow<ExternalSpeechRecognitionModelDefinition> = MutableStateFlow(_definitions.value.first { it.id == id })

        override fun getDefinitionsByState(imported: Flow<List<SpeechRecognitionWithFiles>>): Flow<ExternalSpeechRecognitionModels> = _byState
    }

    private class RecordingInference(
        private val failLoad: Exception? = null,
        private val blockLanguage: String? = null,
    ) : SpeechRecognitionInference {
        private val lock = Any()
        private val _records = mutableListOf<LoadRecord>()

        val loadGate = CountDownLatch(1)

        @Volatile
        var starts: Int = 0

        @Volatile
        var loads: Int = 0

        @Volatile
        var closes: Int = 0

        @Volatile
        private var language: String? = null

        private val _listening = MutableStateFlow(false)
        override val listening: Flow<Boolean> = _listening.asStateFlow()

        private val _finalizing = MutableStateFlow(false)
        override val finalizing: Flow<Boolean> = _finalizing.asStateFlow()

        private val _segments = MutableStateFlow<List<SpeechRecognitionSegment>>(emptyList())
        override val segments: Flow<List<SpeechRecognitionSegment>> = _segments.asStateFlow()

        private val _rtf = MutableStateFlow<Float?>(null)
        override val rtf: Flow<Float?> = _rtf.asStateFlow()

        private val _spectrum = MutableStateFlow(FloatArray(SPECTRUM_BAND_COUNT))
        override val spectrum: Flow<FloatArray> = _spectrum.asStateFlow()

        fun records(): List<LoadRecord> = synchronized(lock) { _records.toList() }

        override fun setSourceLanguage(isoCode: String?) {
            language = isoCode
        }

        override fun load(
            files: SpeechRecognitionInferenceFiles,
            threads: Int,
        ) {
            synchronized(lock) {
                loads += 1
                _records += LoadRecord(files, language)
            }
            if (language == blockLanguage) {
                loadGate.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            failLoad?.let { throw it }
        }

        override fun start(scope: CoroutineScope) {
            starts += 1
            _listening.value = true
        }

        override fun stop() {
            // Mirrors the real adapter: finalizing is raised before listening
            // clears, so a stop hand-off never reads as idle in between.
            _finalizing.value = true
            _listening.value = false
        }

        /** Ends the held drain so a deferred reload can proceed. */
        fun finishFinalizing() {
            _finalizing.value = false
        }

        override fun close() {
            closes += 1
        }
    }

    private data class LoadRecord(
        val files: SpeechRecognitionInferenceFiles,
        val language: String?,
    )

    private companion object {
        const val WAIT_TIMEOUT_MS = 30_000L
        const val POLL_MS = 20L
        const val SECOND_LOAD_WINDOW_MS = 1_000L
    }
}
