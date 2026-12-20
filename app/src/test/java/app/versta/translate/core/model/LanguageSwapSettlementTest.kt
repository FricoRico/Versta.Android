package app.versta.translate.core.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LanguageSwapSettlementTest : TranslationTestFixture() {
    @Test
    fun `completion outlives the disposed selector`() =
        runTest {
            val write = CompletableDeferred<Unit>()
            var settled: Boolean? = null
            val selectorScope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())

            selectorScope.launch {
                backgroundScope.launchLanguageSwap(
                    performSwap = { write.await() },
                    onComplete = { settled = it },
                )
            }
            runCurrent()

            // Recycling the selector cancels its scope while the preference
            // write is still in flight.
            selectorScope.cancel()
            runCurrent()
            assertNull(settled)

            write.complete(Unit)
            runCurrent()

            assertEquals(true, settled)
        }

    @Test
    fun `failed write reports failure to the retained owner`() =
        runTest {
            var settled: Boolean? = null
            backgroundScope.launchLanguageSwap(
                performSwap = { throw IOException("preference write failed") },
                onComplete = { settled = it },
            )
            runCurrent()

            assertEquals(false, settled)
        }

    @Test
    fun `cancelled write never reports a result`() =
        runTest {
            var settled: Boolean? = null
            val swap =
                backgroundScope.launchLanguageSwap(
                    performSwap = { awaitCancellation() },
                    onComplete = { settled = it },
                )
            runCurrent()

            swap.cancel()
            runCurrent()

            assertNull(settled)
            assertTrue(swap.isCancelled)
        }

    @Test
    fun `settlement from the retained owner unblocks a later submit`() =
        runTest {
            val provider = FakeTranslationLanguageProvider()
            val runner = GatedTranslationRunner(listOf("こんにちは", "fresh result"))
            val viewModel = newViewModel(provider, runner)
            translateAndRelease(viewModel, runner, "Hello")

            val swapId = viewModel.beginLanguageSwap()
            runCurrent()
            val write = CompletableDeferred<Unit>()
            val selectorScope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
            selectorScope.launch {
                backgroundScope.launchLanguageSwap(
                    performSwap = { write.await() },
                    onComplete = { success -> viewModel.completeLanguageSwap(swapId, success) },
                )
            }
            runCurrent()

            selectorScope.cancel()
            write.complete(Unit)
            runCurrent()

            provider.setDirection("ja", "en")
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
