package app.versta.translate.adapter.outbound

import android.os.Build
import androidx.annotation.RequiresApi
import java.util.Locale

fun interface Transliteration {
    /**
     * Suspending so callers can run the adapter off the main thread and tests can
     * deterministically gate completion. Production implementations remain
     * synchronous ICU calls.
     */
    suspend fun transliterate(text: String): String
}

/**
 * Builds a [Transliteration] for a target locale off the main thread. The seam
 * lets pure-JVM tests exercise adapter installation and targeting without the
 * Android ICU runtime (see [DefaultTransliteratorFactory]).
 */
fun interface TransliteratorFactory {
    suspend fun create(locale: Locale): Transliteration?
}

/**
 * Production factory. Returns `null` on API levels without the ICU
 * transliterator so callers never construct an unavailable adapter.
 */
object DefaultTransliteratorFactory : TransliteratorFactory {
    override suspend fun create(locale: Locale): Transliteration? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return null
        }

        return TransliterationAdapter(locale)
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
class TransliterationAdapter(
    locale: Locale,
) : Transliteration {
    private var _transliterator: Transliteration? = null
    private val _latinRegex = Regex("^[\\p{IsLatin}\\p{Punct}\\p{Digit}\\s]+$")

    override suspend fun transliterate(text: String): String {
        if (isLatin(text)) {
            return ""
        }

        return _transliterator?.transliterate(text) ?: ""
    }

    private fun isLatin(text: String): Boolean = _latinRegex.matches(text)

    init {
        _transliterator =
            when (locale) {
                Locale.JAPAN,
                Locale.JAPANESE,
                -> JapaneseTransliterator()

                else -> GenericTransliterator(locale)
            }
    }
}
