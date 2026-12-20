package app.versta.translate.core.model

import app.versta.translate.adapter.outbound.DefaultTransliteratorFactory
import app.versta.translate.adapter.outbound.Transliteration
import app.versta.translate.adapter.outbound.TransliteratorFactory
import app.versta.translate.core.entity.AutoDetectLanguage
import app.versta.translate.core.entity.Language
import app.versta.translate.core.entity.LanguageModel
import app.versta.translate.core.entity.LanguageModelConfiguration
import app.versta.translate.core.entity.LanguageModelFiles
import app.versta.translate.core.entity.LanguageOption
import app.versta.translate.core.entity.LanguageOptionPair
import app.versta.translate.core.entity.LanguagePair
import app.versta.translate.core.entity.PivotPairModelFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.io.path.Path

private fun defaultModelFiles(): PivotPairModelFiles =
    PivotPairModelFiles(
        intermediary = null,
        output =
            LanguageModel(
                baseModel = "Helsinki-NLP/opus-mt-en-ja",
                path = Path(""),
                version = "v1.0.0",
                score = 52.8,
                files =
                    LanguageModelFiles(
                        model = Path(""),
                        vocabulary = Path(""),
                        shortlist = Path(""),
                    ),
                config =
                    LanguageModelConfiguration(
                        encoderLayers = 6,
                        decoderLayers = 6,
                        ffnDepth = 2,
                        numHeads = 8,
                    ),
            ),
    )

@OptIn(ExperimentalCoroutinesApi::class)
abstract class TranslationTestFixture {
    protected class FakeTranslationLanguageProvider(
        modelFiles: PivotPairModelFiles? = defaultModelFiles(),
        pair: LanguagePair? =
            LanguagePair(
                source = Language.fromIsoCode("en"),
                target = Language.fromIsoCode("ja"),
            ),
        options: LanguageOptionPair? =
            LanguageOptionPair(
                source = Language.fromIsoCode("en"),
                target = Language.fromIsoCode("ja"),
            ),
        private val modelFilesForPair: (LanguagePair) -> PivotPairModelFiles? = { modelFiles },
    ) : TranslationLanguageProvider {
        override val languageOptions = MutableStateFlow(options)
        override val languagePair = MutableStateFlow(pair)
        override val languageModelFiles = MutableStateFlow(modelFiles)
        override val autoDetection = MutableStateFlow(AutoDetection(0L, null))

        override suspend fun modelFilesFor(pair: LanguagePair): PivotPairModelFiles? = modelFilesForPair(pair)

        val autoDetectInputs = mutableListOf<String>()
        var lastAutoDetectRevision = 0L
            private set

        override fun setAutoDetectInput(
            text: String,
            revision: Long,
        ) {
            autoDetectInputs += text
            lastAutoDetectRevision = revision
        }

        fun setDirection(
            source: String,
            target: String,
        ) {
            setOptions(source, target)
            setPair(source, target)
        }

        fun setOptions(
            source: LanguageOption,
            target: String,
        ) {
            languageOptions.value =
                LanguageOptionPair(source, Language.fromIsoCode(target))
        }

        fun setOptions(
            source: String,
            target: String,
        ) {
            setOptions(Language.fromIsoCode(source), target)
        }

        fun setPair(
            source: String,
            target: String,
        ) {
            languagePair.value =
                LanguagePair(
                    source = Language.fromIsoCode(source),
                    target = Language.fromIsoCode(target),
                )
        }

        fun resolveAutoDetect(
            revision: Long,
            language: String?,
        ) {
            val target = languageOptions.value?.target ?: Language.fromIsoCode("ja")

            autoDetection.value =
                AutoDetection(
                    revision = revision,
                    language = language?.let { Language.fromIsoCode(it) },
                )
            languagePair.value =
                language?.let {
                    LanguagePair(
                        source = Language.fromIsoCode(it),
                        target = target,
                    )
                }
        }

        fun emitAutoDetection(
            revision: Long,
            language: String?,
        ) {
            autoDetection.value =
                AutoDetection(
                    revision = revision,
                    language = language?.let { Language.fromIsoCode(it) },
                )
        }
    }

    protected class GatedTranslationRunner(
        private val outputs: List<String>,
    ) : TranslationRunner {
        val translateCalls = mutableListOf<String>()
        val translatePairs = mutableListOf<LanguagePair>()
        val loadCalls = mutableListOf<PivotPairModelFiles?>()
        val errors = mutableListOf<Throwable>()

        private val gates = mutableListOf<CompletableDeferred<Unit>>()
        private var nextOutput = 0

        override suspend fun load(
            files: PivotPairModelFiles?,
            languages: LanguagePair,
        ) {
            loadCalls += files
        }

        override suspend fun translate(
            input: String,
            languages: LanguagePair,
        ): String {
            translateCalls += input
            translatePairs += languages

            val output = outputs.getOrElse(nextOutput) { outputs.lastOrNull() ?: "" }
            nextOutput += 1

            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()

            return output
        }

        override fun setTranslationError(throwable: Throwable) {
            errors += throwable
        }

        fun release(call: Int = gates.lastIndex) {
            gates[call].complete(Unit)
        }
    }

    protected class GatedTransliteratorFactory(
        private val gatedLanguages: Set<String> = emptySet(),
        private val build: (Locale) -> Transliteration?,
    ) : TransliteratorFactory {
        val requested = mutableListOf<String>()
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        override suspend fun create(locale: Locale): Transliteration? {
            requested += locale.language

            if (locale.language in gatedLanguages) {
                val gate = CompletableDeferred<Unit>()
                gates[locale.language] = gate
                gate.await()
            }

            return build(locale)
        }

        fun release(language: String) {
            gates.getValue(language).complete(Unit)
        }
    }

    protected class GatedTransliteration(
        private val transform: (String) -> String = { it },
    ) : Transliteration {
        private val gates = mutableListOf<CompletableDeferred<Unit>>()

        override suspend fun transliterate(text: String): String {
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            return transform(text)
        }

        fun release(call: Int = gates.lastIndex) {
            gates[call].complete(Unit)
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    protected fun TestScope.newViewModel(
        provider: TranslationLanguageProvider,
        runner: TranslationRunner,
        transliteratorFactory: TransliteratorFactory = DefaultTransliteratorFactory,
    ): TextTranslationViewModel {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)

        val viewModel =
            TextTranslationViewModel(
                translationViewModel = runner,
                languageViewModel = provider,
                workerDispatcher = dispatcher,
                transliteratorFactory = transliteratorFactory,
            )

        runCurrent()
        return viewModel
    }

    protected fun TestScope.translateAndRelease(
        viewModel: TextTranslationViewModel,
        runner: GatedTranslationRunner,
        text: String,
    ) {
        viewModel.setInput(text)
        runCurrent()
        viewModel.translate(text)
        runCurrent()
        runner.release()
        runCurrent()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TextTranslationViewModelTest : TranslationTestFixture() {
    @Test
    fun `editing input clears the current result and rejects the late translation`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "stale result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            viewModel.translate("Hello")
            runCurrent()
            assertEquals("", viewModel.translated.value)

            viewModel.setInput("Hello there")
            runner.release()
            runCurrent()

            assertEquals("", viewModel.translated.value)
            assertEquals("", viewModel.intermediate.value)
            assertEquals("Hello there", viewModel.input.value)
        }

    @Test
    fun `paste and delete clear derived output and forward the new input`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "Bonjour"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            viewModel.setInput("Hello world")
            assertEquals("", viewModel.translated.value)
            assertEquals("", viewModel.translatedTransliteration.value)
            assertEquals("Hello world", viewModel.input.value)

            viewModel.translate("Hello world")
            runCurrent()
            runner.release()
            runCurrent()
            assertEquals("Bonjour", viewModel.translated.value)

            viewModel.setInput("")
            assertEquals("", viewModel.input.value)
            assertEquals("", viewModel.translated.value)
            assertEquals("", provider.autoDetectInputs.last())
        }

    @Test
    fun `clear input clears output and blocks the late translation`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "stale result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")

            viewModel.translate("Hello")
            runCurrent()
            viewModel.clearInput()
            runner.release()
            runCurrent()

            assertEquals("", viewModel.input.value)
            assertEquals("", viewModel.translated.value)
            assertEquals("", provider.autoDetectInputs.last())
        }

    @Test
    fun `identical input notification preserves the current result`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            viewModel.setInput("Hello")
            runCurrent()

            assertEquals("こんにちは", viewModel.translated.value)
        }

    @Test
    fun `stale retry text is rejected after the input changed`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "stale result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            viewModel.setInput("New")

            viewModel.translate("Hello")
            runCurrent()

            assertEquals(listOf("Hello"), runner.translateCalls)
            assertEquals("", viewModel.translated.value)
            assertEquals("New", viewModel.input.value)
        }

    @Test
    fun `newer submit supersedes an older request even for identical text`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("first result", "second result"))
            val viewModel = newViewModel(provider, runner)

            viewModel.setInput("Hello")
            viewModel.translate("Hello")
            runCurrent()

            viewModel.translate("Hello")
            runCurrent()

            runner.release(call = 1)
            runCurrent()
            assertEquals("second result", viewModel.translated.value)

            runner.release(call = 0)
            runCurrent()
            assertEquals("second result", viewModel.translated.value)
            assertEquals(listOf("Hello", "Hello"), runner.translateCalls)
        }

    @Test
    fun `direction change clears output and rejects the older inference`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "stale result", "Bonjour"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            viewModel.translate("Hello")
            runCurrent()

            provider.setDirection("en", "fr")
            runCurrent()
            assertEquals("", viewModel.translated.value)

            runner.release()
            runCurrent()
            assertEquals("", viewModel.translated.value)

            viewModel.translate("Hello")
            runCurrent()
            runner.release()
            runCurrent()
            assertEquals("Bonjour", viewModel.translated.value)
        }

    @Test
    fun `losing the resolved pair clears the displayed result`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            provider.languagePair.value = null
            runCurrent()

            assertEquals("", viewModel.translated.value)
        }

    @Test
    fun `stale unavailable error is dropped but a current one is reported`() =
        runTest {
            val provider = FakeTranslationLanguageProvider(modelFiles = null)
            val runner = GatedTranslationRunner(emptyList())
            val viewModel = newViewModel(provider, runner)

            viewModel.setInput("stale")
            viewModel.translate("stale")
            viewModel.setInput("current")
            runCurrent()

            assertTrue(runner.errors.isEmpty())

            viewModel.translate("current")
            runCurrent()

            assertEquals(1, runner.errors.size)
            assertTrue(runner.errors.first() is LanguageModelUnavailableException)
            assertTrue(runner.translateCalls.isEmpty())
        }

    @Test
    fun `legacy promotion waits for observed reverse then success`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val swapId = viewModel.beginLanguageSwap()
            assertEquals("", viewModel.translated.value)

            provider.setDirection("ja", "en")
            runCurrent()
            assertEquals("Hello", viewModel.input.value)

            viewModel.completeLanguageSwap(swapId, true)
            assertEquals("こんにちは", viewModel.input.value)
        }

    @Test
    fun `legacy promotion also works when success arrives before the reverse`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val swapId = viewModel.beginLanguageSwap()
            viewModel.completeLanguageSwap(swapId, true)
            assertEquals("Hello", viewModel.input.value)

            provider.setDirection("ja", "en")
            runCurrent()

            assertEquals("こんにちは", viewModel.input.value)
        }

    @Test
    fun `failed legacy swap does not promote the previous result`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val swapId = viewModel.beginLanguageSwap()
            viewModel.completeLanguageSwap(swapId, false)

            provider.setDirection("ja", "en")
            runCurrent()

            assertEquals("Hello", viewModel.input.value)
        }

    @Test
    fun `editing during a legacy swap discards the pending promotion`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val swapId = viewModel.beginLanguageSwap()
            viewModel.setInput("Typed instead")

            provider.setDirection("ja", "en")
            runCurrent()
            viewModel.completeLanguageSwap(swapId, true)

            assertEquals("Typed instead", viewModel.input.value)
        }

    @Test
    fun `newer submit discards the pending legacy promotion`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "second"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val swapId = viewModel.beginLanguageSwap()
            viewModel.translate("Hello")
            runCurrent()

            provider.setDirection("ja", "en")
            runCurrent()
            viewModel.completeLanguageSwap(swapId, true)

            assertEquals("Hello", viewModel.input.value)
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TextTranslationSettlementTest : TranslationTestFixture() {
    @Test
    fun `delayed retry after ABA edits cannot supersede a newer submit`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("B result", "second A"))
            val viewModel = newViewModel(provider, runner)

            viewModel.setInput("A")
            val retry = viewModel.reserveTranslation("A")
            assertTrue(retry != null)

            viewModel.setInput("B")
            viewModel.translate("B")
            runCurrent()
            runner.release()
            runCurrent()
            assertEquals("B result", viewModel.translated.value)

            viewModel.setInput("A")
            viewModel.translate("A", retry!!)
            runCurrent()
            assertEquals("", viewModel.translated.value)
            assertEquals(listOf("B"), runner.translateCalls)

            viewModel.translate("A")
            runCurrent()
            runner.release()
            runCurrent()
            assertEquals("second A", viewModel.translated.value)
        }

    @Test
    fun `mixed direction updates clear immediately and wait for a coherent pair`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "Bonjour"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            provider.setOptions("en", "fr")
            runCurrent()
            assertEquals("", viewModel.translated.value)

            viewModel.translate("Hello")
            runCurrent()
            assertEquals(listOf("Hello"), runner.translateCalls)

            provider.setPair("en", "fr")
            runCurrent()
            runner.release()
            runCurrent()
            assertEquals("Bonjour", viewModel.translated.value)
        }

    @Test
    fun `stale auto detection for earlier input is never used`() =
        runTest {
            val provider =
                FakeTranslationLanguageProvider(
                    pair = null,
                    options =
                        LanguageOptionPair(
                            source = AutoDetectLanguage(),
                            target = Language.fromIsoCode("ja"),
                        ),
                )
            val runner = GatedTranslationRunner(listOf("B translation"))
            val viewModel = newViewModel(provider, runner)

            viewModel.setInput("A")
            viewModel.setInput("B")
            assertEquals(2L, provider.lastAutoDetectRevision)

            provider.resolveAutoDetect(revision = 1, language = "fr")
            runCurrent()

            viewModel.translate("B")
            runCurrent()
            assertTrue(runner.translateCalls.isEmpty())

            provider.resolveAutoDetect(revision = 2, language = "de")
            runCurrent()
            runner.release()
            runCurrent()

            assertEquals("B translation", viewModel.translated.value)
            assertEquals(listOf("B"), runner.translateCalls)
            val translatedPair = runner.translatePairs.single()
            assertEquals("de", translatedPair.source.isoCode)
        }

    @Test
    fun `submit resolves model files for the settled auto-detected pair`() =
        runTest {
            val provider =
                FakeTranslationLanguageProvider(
                    pair = null,
                    options =
                        LanguageOptionPair(
                            source = AutoDetectLanguage(),
                            target = Language.fromIsoCode("ja"),
                        ),
                    modelFilesForPair = { pair ->
                        if (pair.source.normalizedCode == "en") defaultModelFiles() else null
                    },
                )
            val runner = GatedTranslationRunner(emptyList())
            val viewModel = newViewModel(provider, runner)

            viewModel.setInput("B")
            provider.resolveAutoDetect(revision = provider.lastAutoDetectRevision, language = "de")
            runCurrent()

            val request = viewModel.reserveTranslation("B")!!
            val result = viewModel.submitTranslation("B", request, allowPrompt = true)
            runCurrent()

            assertEquals(SubmitResult.ModelUnavailable, result)
            assertTrue(runner.translateCalls.isEmpty())
        }

    @Test
    fun `duplicate retry prompts once and surfaces the final error`() {
        runTest {
            val provider = FakeTranslationLanguageProvider(modelFiles = null)
            val runner = GatedTranslationRunner(emptyList())
            val viewModel = newViewModel(provider, runner)

            viewModel.setInput("Hello")
            val request = viewModel.reserveTranslation("Hello")!!

            assertEquals(
                SubmitResult.ModelUnavailable,
                viewModel.submitTranslation("Hello", request, allowPrompt = true),
            )
            assertTrue(runner.errors.isEmpty())

            assertEquals(
                SubmitResult.ModelUnavailable,
                viewModel.submitTranslation("Hello", request, allowPrompt = false),
            )
            assertEquals(1, runner.errors.size)
            assertTrue(runner.errors.single() is LanguageModelUnavailableException)

            assertEquals(
                SubmitResult.DuplicateRetry,
                viewModel.submitTranslation("Hello", request, allowPrompt = false),
            )
            assertEquals(1, runner.errors.size)
        }
    }

    @Test
    fun `legacy swap blocks the old direction through a double swap`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "old direction"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            viewModel.beginLanguageSwap()
            assertEquals("", viewModel.translated.value)

            viewModel.translate("Hello")
            runCurrent()
            assertEquals(listOf("Hello"), runner.translateCalls)

            provider.setDirection("ja", "en")
            runCurrent()
            provider.setDirection("en", "ja")
            runCurrent()

            assertEquals(listOf("Hello"), runner.translateCalls)
            assertEquals("", viewModel.translated.value)
        }

    @Test
    fun `transliteration adapter is scoped to the latest target`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val factory =
                GatedTransliteratorFactory(gatedLanguages = setOf("ja")) { locale ->
                    Transliteration { text -> "${locale.language.uppercase(Locale.ROOT)}:$text" }
                }
            val viewModel = newViewModel(provider, GatedTranslationRunner(emptyList()), factory)

            // The ja adapter is still being constructed when the target moves
            // to fr; the newest target installs first.
            provider.setDirection("en", "fr")
            runCurrent()
            viewModel.load(LanguagePair.fromIsoCodes("en", "fr"))
            runCurrent()

            // The retired ja adapter completing late must not replace fr.
            factory.release("ja")
            runCurrent()

            assertEquals("fr", viewModel.installedTransliteratorTarget())
            assertEquals(
                "FR:Bonjour",
                viewModel.installedTransliterator()?.transliterate("Bonjour"),
            )
        }

    @Test
    fun `published translation uses the live target adapter`() =
        runTest {
            val provider =
                FakeTranslationLanguageProvider(
                    pair = LanguagePair.fromIsoCodes("en", "fr"),
                    options =
                        LanguageOptionPair(
                            Language.fromIsoCode("en"),
                            Language.fromIsoCode("fr"),
                        ),
                )
            val runner = GatedTranslationRunner(listOf("Bonjour"))
            val factory =
                GatedTransliteratorFactory { locale ->
                    Transliteration { text -> "${locale.language.uppercase(Locale.ROOT)}:$text" }
                }
            val viewModel = newViewModel(provider, runner, factory)

            translateAndRelease(viewModel, runner, "Hello")

            assertEquals("Bonjour", viewModel.translated.value)
            assertEquals("FR:Bonjour", viewModel.translatedTransliteration.value)
        }

    @Test
    fun `failed load for the new target never reuses the old adapter`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val factory =
                GatedTransliteratorFactory { locale ->
                    if (locale.language == "fr") {
                        error("no adapter")
                    }
                    Transliteration { text -> "JA:$text" }
                }
            val viewModel = newViewModel(provider, GatedTranslationRunner(emptyList()), factory)

            provider.setDirection("en", "fr")
            runCurrent()
            viewModel.load(LanguagePair.fromIsoCodes("en", "fr"))
            runCurrent()

            assertNull(viewModel.installedTransliterator())
            assertEquals("fr", viewModel.installedTransliteratorTarget())
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TextTranslationSwapSettlementTest : TranslationTestFixture() {
    private fun TestScope.runDoubleSwapBeforeObservation(interposeRunCurrent: Boolean) {
        val provider = FakeTranslationLanguageProvider()
        val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
        val viewModel = newViewModel(provider, runner)

        translateAndRelease(viewModel, runner, "Hello")
        assertEquals("こんにちは", viewModel.translated.value)

        val firstSwap = viewModel.beginLanguageSwap()
        if (interposeRunCurrent) {
            // Collect the first tap's pending=true before the second tap, so the
            // second begin writes a plain-state expectation while the pending
            // boolean is already observed true. The conflated pair change then
            // emits nothing and only an explicit settlement can unstick it.
            runCurrent()
        }
        val secondSwap = viewModel.beginLanguageSwap()
        viewModel.completeLanguageSwap(firstSwap, true)
        viewModel.completeLanguageSwap(secondSwap, true)

        // Both swaps complete, but the flow is conflated so only the final
        // en→ja direction (ja→en→en→ja) is observed: the two swaps net back
        // to the original direction.
        provider.setDirection("ja", "en")
        provider.setDirection("en", "ja")
        runCurrent()

        assertEquals("", viewModel.translated.value)
        assertEquals("Hello", viewModel.input.value)

        // A fresh submit must still finish in the original direction.
        viewModel.translate("Hello")
        runCurrent()
        runner.release()
        runCurrent()

        assertEquals("fresh result", viewModel.translated.value)
        val lastPair = runner.translatePairs.last()
        assertEquals("ja", lastPair.target.normalizedCode)
    }

    @Test
    fun `double swap before observation does not stall or promote stale output`() {
        runTest { runDoubleSwapBeforeObservation(interposeRunCurrent = false) }
    }

    @Test
    fun `double swap collected between taps does not stall or promote stale output`() {
        runTest { runDoubleSwapBeforeObservation(interposeRunCurrent = true) }
    }

    private fun TestScope.runDoubleTapSubmitBeforeCompletion(interposeRunCurrent: Boolean) {
        val provider = FakeTranslationLanguageProvider()
        val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
        val viewModel = newViewModel(provider, runner)

        translateAndRelease(viewModel, runner, "Hello")
        val published = runner.translateCalls.size

        val firstSwap = viewModel.beginLanguageSwap()
        if (interposeRunCurrent) {
            runCurrent()
        }
        val secondSwap = viewModel.beginLanguageSwap()
        runCurrent()

        // Submit before either write completes: nothing may infer while the
        // swap outcome is still unknown.
        viewModel.translate("Hello")
        runCurrent()
        assertEquals(published, runner.translateCalls.size)

        // A superseded first callback is ignored; only the latest settles.
        viewModel.completeLanguageSwap(firstSwap, true)
        runCurrent()
        assertEquals(published, runner.translateCalls.size)

        viewModel.completeLanguageSwap(secondSwap, true)
        runCurrent()
        assertEquals(published + 1, runner.translateCalls.size)

        runner.release()
        runCurrent()

        assertEquals("fresh result", viewModel.translated.value)
        val translatedPair = runner.translatePairs.last()
        assertEquals("ja", translatedPair.target.normalizedCode)
        assertEquals("Hello", viewModel.input.value)
    }

    @Test
    fun `double tap submit before completion waits for settlement`() {
        runTest { runDoubleTapSubmitBeforeCompletion(interposeRunCurrent = false) }
    }

    @Test
    fun `double tap collected between taps waits for settlement`() {
        runTest { runDoubleTapSubmitBeforeCompletion(interposeRunCurrent = true) }
    }

    @Test
    fun `double tap failure settles without a stale inference`() {
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val published = runner.translateCalls.size

            val firstSwap = viewModel.beginLanguageSwap()
            runCurrent()
            val pendingSwap = viewModel.beginLanguageSwap()
            runCurrent()

            viewModel.translate("Hello")
            runCurrent()
            assertEquals(published, runner.translateCalls.size)

            // The latest operation fails first: nothing may infer until the
            // earlier write also reports, because tap parity is not evidence.
            viewModel.completeLanguageSwap(pendingSwap, false)
            runCurrent()
            assertEquals(published, runner.translateCalls.size)

            // Both writes failed, so the committed net is the baseline; only now
            // may the swap settle and one inference run.
            viewModel.completeLanguageSwap(firstSwap, false)
            runCurrent()
            assertEquals(published + 1, runner.translateCalls.size)

            runner.release()
            runCurrent()

            assertEquals("fresh result", viewModel.translated.value)
            val translatedPair = runner.translatePairs.last()
            assertEquals("ja", translatedPair.target.normalizedCode)
            assertEquals("Hello", viewModel.input.value)
        }
    }

    private fun TestScope.runFailedFirstSwapThenSuccessfulSecond(completeBeforeObservation: Boolean) {
        val provider = FakeTranslationLanguageProvider()
        val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
        val viewModel = newViewModel(provider, runner)

        translateAndRelease(viewModel, runner, "Hello")
        val failedSwap = viewModel.beginLanguageSwap()
        runCurrent()
        val successfulSwap = viewModel.beginLanguageSwap()
        runCurrent()

        // The first operation never writes; only the second commits the reverse.
        viewModel.completeLanguageSwap(failedSwap, false)
        if (completeBeforeObservation) {
            viewModel.completeLanguageSwap(successfulSwap, true)
            runCurrent()
            provider.setDirection("ja", "en")
            runCurrent()
        } else {
            provider.setDirection("ja", "en")
            runCurrent()
            viewModel.completeLanguageSwap(successfulSwap, true)
            runCurrent()
        }

        viewModel.setInput("new")
        runCurrent()
        viewModel.translate("new")
        runCurrent()

        assertEquals(listOf("Hello", "new"), runner.translateCalls)
        val translatedPair = runner.translatePairs.last()
        assertEquals("en", translatedPair.target.normalizedCode)

        runner.release()
        runCurrent()
        assertEquals("fresh result", viewModel.translated.value)
    }

    @Test
    fun `failed first swap does not skew a successful reverse when completion leads observation`() {
        runTest { runFailedFirstSwapThenSuccessfulSecond(completeBeforeObservation = true) }
    }

    @Test
    fun `failed first swap does not skew a successful reverse when observation leads completion`() {
        runTest { runFailedFirstSwapThenSuccessfulSecond(completeBeforeObservation = false) }
    }

    @Test
    fun `latest failure after a committed reverse settles toward the committed direction`() {
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val committedSwap = viewModel.beginLanguageSwap()
            runCurrent()
            val latestSwap = viewModel.beginLanguageSwap()
            runCurrent()

            viewModel.completeLanguageSwap(committedSwap, true)
            provider.setDirection("ja", "en")
            runCurrent()
            viewModel.completeLanguageSwap(latestSwap, false)
            runCurrent()

            viewModel.setInput("new")
            runCurrent()
            viewModel.translate("new")
            runCurrent()

            assertEquals(listOf("Hello", "new"), runner.translateCalls)
            val translatedPair = runner.translatePairs.last()
            assertEquals("en", translatedPair.target.normalizedCode)

            runner.release()
            runCurrent()
            assertEquals("fresh result", viewModel.translated.value)
        }
    }

    private fun TestScope.runOutOfOrderSwapCompletion(latestSucceeds: Boolean) {
        val provider = FakeTranslationLanguageProvider()
        val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
        val viewModel = newViewModel(provider, runner)

        translateAndRelease(viewModel, runner, "Hello")
        val firstSwap = viewModel.beginLanguageSwap()
        val secondSwap = viewModel.beginLanguageSwap()

        provider.setDirection("ja", "en")
        runCurrent()
        viewModel.completeLanguageSwap(secondSwap, latestSucceeds)
        runCurrent()
        viewModel.completeLanguageSwap(firstSwap, !latestSucceeds)
        runCurrent()

        // The input is unchanged, so settlement cannot lean on an edit revision
        // to emit a fresh selection: the resolved reverse must unblock the
        // submit by itself.
        viewModel.translate("Hello")
        runCurrent()

        assertEquals(listOf("Hello", "Hello"), runner.translateCalls)
        val translatedPair = runner.translatePairs.last()
        assertEquals("en", translatedPair.target.normalizedCode)

        runner.release()
        runCurrent()
        assertEquals("fresh result", viewModel.translated.value)
    }

    @Test
    fun `out of order completion settles when the latest callback succeeds`() {
        runTest { runOutOfOrderSwapCompletion(latestSucceeds = true) }
    }

    @Test
    fun `out of order completion settles when the latest callback fails`() {
        runTest { runOutOfOrderSwapCompletion(latestSucceeds = false) }
    }

    @Test
    fun `delayed intermediate reverse does not release the swap early`() {
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val published = runner.translateCalls.size

            val firstSwap = viewModel.beginLanguageSwap()
            runCurrent()
            val pendingSwap = viewModel.beginLanguageSwap()
            runCurrent()

            viewModel.translate("Hello")
            runCurrent()
            assertEquals(published, runner.translateCalls.size)

            // The first swap's reverse arrives late, after the second tap
            // flipped the expected direction back to the baseline.
            provider.setDirection("ja", "en")
            runCurrent()
            assertEquals(published, runner.translateCalls.size)

            // The latest write reports while only the stale intermediate reverse
            // is visible; the earlier write is still outstanding so nothing may
            // settle yet.
            viewModel.completeLanguageSwap(pendingSwap, true)
            runCurrent()
            assertEquals(published, runner.translateCalls.size)
            assertEquals("", viewModel.translated.value)

            // The earlier write also commits, but the committed net is still the
            // baseline, which the visible reverse does not match.
            viewModel.completeLanguageSwap(firstSwap, true)
            runCurrent()
            assertEquals(published, runner.translateCalls.size)
            assertEquals("", viewModel.translated.value)

            // The real final direction settles the swap and allows one inference.
            provider.setDirection("en", "ja")
            runCurrent()
            assertEquals(published + 1, runner.translateCalls.size)

            runner.release()
            runCurrent()

            assertEquals("fresh result", viewModel.translated.value)
            val translatedPair = runner.translatePairs.last()
            assertEquals("ja", translatedPair.target.normalizedCode)
            assertEquals("Hello", viewModel.input.value)
        }
    }

    @Test
    fun `reserved submit waits for a superseded failure before the reverse settles`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val published = runner.translateCalls.size

            val firstSwap = viewModel.beginLanguageSwap()
            val secondSwap = viewModel.beginLanguageSwap()
            runCurrent()

            // Reserve and submit while the swap is unresolved: no inference may
            // run while the outcome is unknown.
            val request = viewModel.reserveTranslation("Hello")!!
            val submission = async { viewModel.submitTranslation("Hello", request, allowPrompt = true) }
            runCurrent()
            assertEquals(published, runner.translateCalls.size)
            assertEquals(false, submission.isCompleted)

            // The latest write commits first while the baseline is still visible.
            // Tap parity would look settled here, but one write has not reported.
            viewModel.completeLanguageSwap(secondSwap, true)
            runCurrent()
            assertEquals(published, runner.translateCalls.size)
            assertEquals(false, submission.isCompleted)
            assertEquals("", viewModel.translated.value)

            // The earlier write fails: only one write committed, so the net
            // direction is the reverse, not the still-visible baseline.
            viewModel.completeLanguageSwap(firstSwap, false)
            runCurrent()
            assertEquals(published, runner.translateCalls.size)

            provider.setDirection("ja", "en")
            runCurrent()

            // The reserved request targeted the baseline, so it must go stale
            // rather than translate the opposite direction.
            assertEquals(SubmitResult.Stale, submission.await())
            assertEquals(published, runner.translateCalls.size)
            assertEquals("", viewModel.translated.value)
            assertEquals("Hello", viewModel.input.value)

            // A fresh unchanged-text submit translates once toward the new target.
            viewModel.translate("Hello")
            runCurrent()
            assertEquals(published + 1, runner.translateCalls.size)
            val translatedPair = runner.translatePairs.last()
            assertEquals("en", translatedPair.target.normalizedCode)

            runner.release()
            runCurrent()
            assertEquals("fresh result", viewModel.translated.value)
        }

    @Test
    fun `reserved submit waits for the earlier success after the latest failure`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val published = runner.translateCalls.size

            val firstSwap = viewModel.beginLanguageSwap()
            val secondSwap = viewModel.beginLanguageSwap()
            runCurrent()

            val request = viewModel.reserveTranslation("Hello")!!
            val submission = async { viewModel.submitTranslation("Hello", request, allowPrompt = true) }
            runCurrent()
            assertEquals(published, runner.translateCalls.size)
            assertEquals(false, submission.isCompleted)

            // The latest write fails first; the earlier write has not reported so
            // the committed outcome is still unknown.
            viewModel.completeLanguageSwap(secondSwap, false)
            runCurrent()
            assertEquals(published, runner.translateCalls.size)
            assertEquals(false, submission.isCompleted)

            // The earlier write succeeds, making the committed net the reverse.
            viewModel.completeLanguageSwap(firstSwap, true)
            runCurrent()
            assertEquals(published, runner.translateCalls.size)

            provider.setDirection("ja", "en")
            runCurrent()

            assertEquals(SubmitResult.Stale, submission.await())
            assertEquals(published, runner.translateCalls.size)
            assertEquals("", viewModel.translated.value)

            viewModel.translate("Hello")
            runCurrent()
            assertEquals(published + 1, runner.translateCalls.size)
            val translatedPair = runner.translatePairs.last()
            assertEquals("en", translatedPair.target.normalizedCode)

            runner.release()
            runCurrent()
            assertEquals("fresh result", viewModel.translated.value)
        }

    @Test
    fun `delayed reverse echo after two successes preserves the settled result`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val published = runner.translateCalls.size

            val firstSwap = viewModel.beginLanguageSwap()
            val secondSwap = viewModel.beginLanguageSwap()
            runCurrent()

            viewModel.translate("Hello")
            runCurrent()
            assertEquals(published, runner.translateCalls.size)

            // Both writes commit in order; the committed net is the baseline, so
            // the reserved request starts toward the baseline exactly once.
            viewModel.completeLanguageSwap(firstSwap, true)
            runCurrent()
            assertEquals(published, runner.translateCalls.size)

            viewModel.completeLanguageSwap(secondSwap, true)
            runCurrent()
            assertEquals(published + 1, runner.translateCalls.size)
            val settledPair = runner.translatePairs.last()
            assertEquals("ja", settledPair.target.normalizedCode)

            // The first write's reverse arrives late, then the net baseline.
            // The echo is not an authoritative selection and must not clear the
            // in-flight result.
            provider.setDirection("ja", "en")
            runCurrent()
            assertEquals(published + 1, runner.translateCalls.size)

            provider.setDirection("en", "ja")
            runCurrent()
            assertEquals(published + 1, runner.translateCalls.size)

            runner.release()
            runCurrent()

            assertEquals("fresh result", viewModel.translated.value)
            assertEquals("Hello", viewModel.input.value)
            val translatedPair = runner.translatePairs.last()
            assertEquals("ja", translatedPair.target.normalizedCode)
        }

    @Test
    fun `fully conflated baseline after two successes preserves the settled result`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            val published = runner.translateCalls.size

            val firstSwap = viewModel.beginLanguageSwap()
            val secondSwap = viewModel.beginLanguageSwap()
            runCurrent()

            viewModel.translate("Hello")
            runCurrent()

            viewModel.completeLanguageSwap(firstSwap, true)
            viewModel.completeLanguageSwap(secondSwap, true)
            // The pair toggles back to the baseline without an intermediate
            // collector turn, so only the net baseline is observed.
            provider.setDirection("ja", "en")
            provider.setDirection("en", "ja")
            runCurrent()

            assertEquals(published + 1, runner.translateCalls.size)
            val settledPair = runner.translatePairs.last()
            assertEquals("ja", settledPair.target.normalizedCode)

            runner.release()
            runCurrent()

            assertEquals("fresh result", viewModel.translated.value)
            assertEquals("Hello", viewModel.input.value)
        }

    @Test
    fun `a completed swap settles on a third direction without stale promotion`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            val swapId = viewModel.beginLanguageSwap()
            runCurrent()
            viewModel.completeLanguageSwap(swapId, true)
            // The reverse and then a direct fr choice arrive conflated, so only
            // ja→fr reaches the collector. The direct choice must supersede the
            // completed swap without inferring for the stale direction.
            provider.setDirection("ja", "en")
            provider.setDirection("ja", "fr")
            runCurrent()

            assertEquals("", viewModel.translated.value)
            assertEquals("Hello", viewModel.input.value)
            assertEquals(listOf("Hello"), runner.translateCalls)

            viewModel.setInput("new")
            runCurrent()
            viewModel.translate("new")
            runCurrent()
            assertEquals(listOf("Hello", "new"), runner.translateCalls)
            val translatedPair = runner.translatePairs.last()
            assertEquals("fr", translatedPair.target.normalizedCode)

            runner.release()
            runCurrent()
            assertEquals("fresh result", viewModel.translated.value)
        }

    @Test
    fun `swap completion settles when the reverse was observed with no expectation`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")

            provider.setOptions("en", "fr")
            runCurrent()
            assertEquals("", viewModel.translated.value)

            // No live direction means no expected reverse; the observed
            // direction alone must settle the swap once the latest completion
            // arrives, even though promotion was not requested.
            val swapId = viewModel.beginLanguageSwap(promote = false)
            runCurrent()
            provider.setDirection("fr", "en")
            runCurrent()
            viewModel.completeLanguageSwap(swapId, true)
            runCurrent()

            assertEquals("", viewModel.translated.value)
            assertEquals("Hello", viewModel.input.value)

            viewModel.setInput("new")
            runCurrent()
            viewModel.translate("new")
            runCurrent()
            assertEquals(listOf("Hello", "new"), runner.translateCalls)
            val translatedPair = runner.translatePairs.last()
            assertEquals("en", translatedPair.target.normalizedCode)

            runner.release()
            runCurrent()
            assertEquals("fresh result", viewModel.translated.value)
        }

    @Test
    fun `auto detection split from the matching pair waits instead of prompting`() {
        runTest {
            val provider =
                FakeTranslationLanguageProvider(
                    pair = null,
                    options =
                        LanguageOptionPair(
                            source = AutoDetectLanguage(),
                            target = Language.fromIsoCode("ja"),
                        ),
                )
            val runner = GatedTranslationRunner(listOf("translated"))
            val viewModel = newViewModel(provider, runner)

            viewModel.setInput("Hello")
            runCurrent()
            val request = viewModel.reserveTranslation("Hello")!!
            val submission = async { viewModel.submitTranslation("Hello", request, allowPrompt = true) }
            runCurrent()

            // Detection for the current revision arrives before the pair flow.
            provider.emitAutoDetection(revision = provider.lastAutoDetectRevision, language = "de")
            runCurrent()

            assertTrue(runner.errors.isEmpty())
            assertEquals(false, submission.isCompleted)

            // The matching pair catches up; exactly one translation runs and no
            // prompt or unavailable error is emitted.
            provider.setPair("de", "ja")
            runCurrent()
            runner.release()
            runCurrent()

            assertEquals(SubmitResult.Started, submission.await())
            assertEquals(listOf("Hello"), runner.translateCalls)
            assertEquals("translated", viewModel.translated.value)
            assertTrue(runner.errors.isEmpty())
            val translatedPair = runner.translatePairs.single()
            assertEquals("de", translatedPair.source.normalizedCode)
            assertEquals("ja", translatedPair.target.normalizedCode)
        }
    }

    @Test
    fun `stale sheet expansion is not started when input changes during transliteration`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "changed result"))
            val transliteration = GatedTransliteration { text -> "romaji:$text" }
            val factory =
                TransliteratorFactory { locale ->
                    if (locale.language == "ja") transliteration else null
                }
            val viewModel = newViewModel(provider, runner, factory)

            viewModel.setInput("Hello")
            runCurrent()
            val request = viewModel.reserveTranslation("Hello")!!

            val submission =
                async { viewModel.submitTranslation("Hello", request, allowPrompt = true) }
            runCurrent()

            // Translation finishes and the result is published before the worker
            // transliteration suspension resumes.
            runner.release()
            runCurrent()
            assertEquals("こんにちは", viewModel.translated.value)

            // The user edits while transliteration is still suspended.
            viewModel.setInput("Changed")
            runCurrent()

            transliteration.release()
            runCurrent()

            // Obsolete work must report Stale, so the legacy sheet expand and UI
            // callback are never fired for it.
            assertEquals(SubmitResult.Stale, submission.await())

            // A responsive current submit still completes normally.
            viewModel.translate("Changed")
            runCurrent()
            runner.release()
            runCurrent()
            transliteration.release()
            runCurrent()
            assertEquals("changed result", viewModel.translated.value)
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TextTranslationSwapEchoTest : TranslationTestFixture() {
    @Test
    fun `genuine reverse after a settled double swap replaces the published result`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            val firstSwap = viewModel.beginLanguageSwap()
            val secondSwap = viewModel.beginLanguageSwap()
            runCurrent()

            viewModel.translate("Hello")
            runCurrent()

            viewModel.completeLanguageSwap(firstSwap, true)
            viewModel.completeLanguageSwap(secondSwap, true)
            runCurrent()

            runner.release()
            runCurrent()
            assertEquals("fresh result", viewModel.translated.value)
            val settledRevision = viewModel.resultRevision.value

            // A later direct reverse is a genuine choice, not a delayed echo.
            provider.setDirection("ja", "en")
            runCurrent()

            assertEquals("", viewModel.translated.value)
            assertTrue(viewModel.resultRevision.value > settledRevision)
        }

    @Test
    fun `genuine reverse after two failed swap writes replaces the published result`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)

            translateAndRelease(viewModel, runner, "Hello")
            assertEquals("こんにちは", viewModel.translated.value)

            val firstSwap = viewModel.beginLanguageSwap()
            val secondSwap = viewModel.beginLanguageSwap()
            runCurrent()

            viewModel.translate("Hello")
            runCurrent()

            viewModel.completeLanguageSwap(firstSwap, false)
            viewModel.completeLanguageSwap(secondSwap, false)
            runCurrent()

            runner.release()
            runCurrent()
            assertEquals("fresh result", viewModel.translated.value)
            val settledRevision = viewModel.resultRevision.value

            provider.setDirection("ja", "en")
            runCurrent()

            assertEquals("", viewModel.translated.value)
            assertTrue(viewModel.resultRevision.value > settledRevision)
        }
}
