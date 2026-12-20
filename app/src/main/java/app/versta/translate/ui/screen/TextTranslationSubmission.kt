package app.versta.translate.ui.screen

import app.versta.translate.core.model.LanguageViewModel
import app.versta.translate.core.model.SubmitResult
import app.versta.translate.core.model.TextTranslationViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Single submission path shared by the text, minimal and bubble screens. When
 * the model for the submitted input/pair is missing it prompts at most once;
 * the retry is consumed by [TextTranslationViewModel.submitTranslation], so a
 * duplicate prompt callback cannot translate twice and the final failed retry
 * surfaces a recoverable error.
 *
 * @param onStarted invoked whenever a translation actually starts, including a
 * prompted retry, so each screen can apply its own post-submit UI.
 * @return true when this call started a translation.
 */
suspend fun TextTranslationViewModel.submitTextTranslation(
    languageViewModel: LanguageViewModel,
    scope: CoroutineScope,
    text: String,
    request: Long,
    onStarted: () -> Unit = {},
): Boolean =
    when (
        submitTranslation(
            text = text,
            request = request,
            allowPrompt = true,
        )
    ) {
        SubmitResult.Started -> {
            onStarted()
            true
        }

        SubmitResult.ModelUnavailable -> {
            if (isRequestCurrent(request)) {
                languageViewModel.setLanguageSuggestionState(true) {
                    if (isRequestCurrent(request)) {
                        scope.launch {
                            this@submitTextTranslation.submitTextTranslationRetry(
                                text = text,
                                request = request,
                                onStarted = onStarted,
                            )
                        }
                    }
                }
            }
            false
        }

        SubmitResult.Stale,
        SubmitResult.DuplicateRetry,
        -> {
            false
        }
    }

private suspend fun TextTranslationViewModel.submitTextTranslationRetry(
    text: String,
    request: Long,
    onStarted: () -> Unit,
): Boolean =
    when (
        submitTranslation(
            text = text,
            request = request,
            allowPrompt = false,
        )
    ) {
        SubmitResult.Started -> {
            onStarted()
            true
        }

        SubmitResult.ModelUnavailable,
        SubmitResult.Stale,
        SubmitResult.DuplicateRetry,
        -> {
            false
        }
    }
