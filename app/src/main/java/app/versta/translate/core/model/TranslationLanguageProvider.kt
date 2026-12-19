package app.versta.translate.core.model

import app.versta.translate.core.entity.Language
import app.versta.translate.core.entity.LanguageOptionPair
import app.versta.translate.core.entity.LanguagePair
import app.versta.translate.core.entity.PivotPairModelFiles
import kotlinx.coroutines.flow.Flow

/**
 * Result of auto-detecting a specific input revision. Callers must discard a
 * detection whose [revision] does not match the input revision they requested,
 * and must not reuse a language detected for earlier text.
 */
data class AutoDetection(
    val revision: Long,
    val language: Language?,
)

/**
 * The selected-language surface the translation view models need: the chosen
 * pair, its installed model files, and auto-detect input propagation.
 * Implemented by [LanguageViewModel]; fakes back the JVM unit tests.
 */
interface TranslationLanguageProvider {
    val languageOptions: Flow<LanguageOptionPair?>
    val languagePair: Flow<LanguagePair?>
    val languageModelFiles: Flow<PivotPairModelFiles?>

    /**
     * Auto-detection tied to the input revision supplied to [setAutoDetectInput].
     */
    val autoDetection: Flow<AutoDetection>

    /**
     * Resolves the installed model files for the exact ordered [pair]. Unlike
     * [languageModelFiles], this is never tagged to a different (older or
     * untagged) selection, so callers can safely gate translation on the same
     * pair they are about to translate.
     */
    suspend fun modelFilesFor(pair: LanguagePair): PivotPairModelFiles?

    fun setAutoDetectInput(
        text: String,
        revision: Long,
    )
}
