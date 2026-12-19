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
 * duplicate prompt callback cannot translate twice.
 *
 * @param onStarted invoked whenever a translation actually starts, including a
 * prompted retry, so each screen can apply its own post-submit UI.
 * @return true when this call started a translation.
 */
suspend fun submitTextTranslation(
    textTranslationViewModel: TextTranslationViewModel,
    languageViewModel: LanguageViewModel,
    scope: CoroutineScope,
    text: String,
    request: Long,
    allowPrompt: Boolean = true,
    onStarted: () -> Unit = {},
): Boolean {
    return when (
        textTranslationViewModel.submitTranslation(
            text = text,
            request = request,
            allowPrompt = allowPrompt,
        )
    ) {
        SubmitResult.Started -> {
            onStarted()
            true
        }

        SubmitResult.ModelUnavailable -> {
            if (allowPrompt && textTranslationViewModel.isRequestCurrent(request)) {
                languageViewModel.setLanguageSuggestionState(true) {
                    if (textTranslationViewModel.isRequestCurrent(request)) {
                        scope.launch {
                            submitTextTranslation(
                                textTranslationViewModel = textTranslationViewModel,
                                languageViewModel = languageViewModel,
                                scope = scope,
                                text = text,
                                request = request,
                                allowPrompt = false,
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
        -> false
    }
}
