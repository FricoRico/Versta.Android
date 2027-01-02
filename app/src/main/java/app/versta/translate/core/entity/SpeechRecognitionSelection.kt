package app.versta.translate.core.entity

/**
 * The installed pack dictation must use for [language], which is one of the
 * pack's own declared codes, plus the whole pack so a bundle updated under the
 * same id is told apart from the previous one.
 */
data class SpeechRecognitionSelection(
    val model: SpeechRecognitionWithFiles,
    val language: String,
)

/**
 * Returns the installed pack that serves [source], or null when no pack may be
 * used.
 *
 * A pack serves only the languages it lists, compared in the same normalized
 * form as the source, so region and script variants and legacy locale codes
 * still match. Only a real [Language] selects a pack: an unset source or
 * Detect language never does. When several installed packs cover the language,
 * the smallest pack id wins, so the choice depends on neither install order nor
 * flow emission order.
 */
fun selectSpeechRecognition(
    packs: List<SpeechRecognitionWithFiles>,
    source: LanguageOption?,
): SpeechRecognitionSelection? {
    val language = (source as? Language)?.let { speechRecognitionLanguageCode(it.isoCode) }

    return language?.let { code ->
        packs
            .mapNotNull { pack -> pack.serving(code)?.let { served -> SpeechRecognitionSelection(pack, served) } }
            .minByOrNull { it.model.id }
    }
}

/**
 * Returns the pack's own code for [language], or null when it does not serve
 * it.
 */
private fun SpeechRecognitionWithFiles.serving(language: String): String? = languages.firstOrNull { speechRecognitionLanguageCode(it) == language }

/**
 * Returns a pack or catalog language code in the normalized form pack and
 * catalog language lists are compared in, or null when it is not a language
 * code at all. Codes shorter than two characters are skipped: they cannot form
 * a locale.
 */
fun speechRecognitionLanguageCode(code: String): String? {
    val trimmed = code.trim()
    if (trimmed.length < MIN_LANGUAGE_CODE_LENGTH) {
        return null
    }

    return when (val isoCode = Language.fromIsoCode(trimmed).isoCode) {
        "iw" -> "he"
        "in" -> "id"
        else -> isoCode
    }
}

private const val MIN_LANGUAGE_CODE_LENGTH = 2
