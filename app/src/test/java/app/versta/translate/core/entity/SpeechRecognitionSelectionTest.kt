package app.versta.translate.core.entity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Path
import java.util.Locale

class SpeechRecognitionSelectionTest {
    // The published TinyASR catalog; each id spells out the pack's languages.
    private val catalog =
        listOf(
            "am",
            "ar",
            "be",
            "bg-sr-hr-bs-sl-mk",
            "bn",
            "el",
            "en-es-it-pt",
            "en-fa",
            "en-km",
            "en-ru-uk",
            "fa",
            "fr-de",
            "gu-bn-pa-si-or-as",
            "he",
            "hi-mr-ur",
            "hu-fi-et",
            "id-ms",
            "ja",
            "ka-hy",
            "kk-ky",
            "ko",
            "ku",
            "lt-lv",
            "mn",
            "my",
            "nl-sv-no-da-is-af",
            "pl-cs-sk",
            "ro-sq",
            "ta-te-kn-ml",
            "tg",
            "th-lo",
            "tk",
            "tr-az",
            "tt-ba",
            "uz",
            "vi",
            "yue",
            "zh",
        ).map { pack(it) }

    private fun pack(
        id: String,
        languages: List<String> = id.split("-"),
        version: String = "v2.0.0",
    ): SpeechRecognitionWithFiles {
        val path = Path.of("/packs", version, id)
        return SpeechRecognitionWithFiles(
            id = id,
            path = path,
            baseModel = "TelegramMessenger/TinyASR",
            architectures = emptyList(),
            languages = languages,
            version = version,
            inference =
                SpeechRecognitionInferenceFiles(
                    model = path.resolve("$id.tzf"),
                    vad = path.resolve("silero_vad.onnx"),
                ),
        )
    }

    // AutoDetectLanguage reads an Android string resource, so JVM tests stand
    // in for it with another option that is not a Language.
    private fun detectOption(code: String): LanguageOption =
        object : LanguageOption {
            override val locale: Locale? = null
            override val name = "Detect language"
            override val isoCode = code
        }

    private fun select(
        packs: List<SpeechRecognitionWithFiles>,
        source: String,
    ): SpeechRecognitionSelection? = selectSpeechRecognition(packs, Language.fromIsoCode(source))

    @Test
    fun select_german_usesFrenchGermanPack() {
        val pack = pack("fr-de")

        val selection = checkNotNull(select(listOf(pack), "de"))

        assertSame(pack, selection.model)
        assertEquals("de", selection.language)
    }

    @Test
    fun select_french_usesSamePackWithItsOwnLanguage() {
        val selection = checkNotNull(select(listOf(pack("fr-de")), "fr"))

        assertEquals("fr-de", selection.model.id)
        assertEquals("fr", selection.language)
    }

    @Test
    fun select_japaneseWithOnlyFrenchGerman_picksNone() {
        assertNull(select(listOf(pack("fr-de")), "ja"))
    }

    @Test
    fun select_noInstalledPacks_picksNone() {
        assertNull(select(emptyList(), "de"))
    }

    @Test
    fun select_skipsInstalledPacksThatDoNotListSource() {
        val packs = listOf(pack("ar"), pack("ja"), pack("fr-de"))

        assertEquals("fr-de", select(packs, "de")?.model?.id)
    }

    @Test
    fun select_usesListedLanguagesRatherThanPackId() {
        val misnamed = pack("fr-de", languages = listOf("fr"))

        assertNull(select(listOf(misnamed), "de"))
    }

    @Test
    fun select_severalCoveringPacks_picksSmallestIdInAnyOrder() {
        val packs = listOf("en-ru-uk", "en-km", "en-es-it-pt", "en-fa").map { pack(it) }
        val orders = packs.indices.map { packs.drop(it) + packs.take(it) }

        (orders + orders.map { it.reversed() }).forEach {
            assertEquals("en-es-it-pt", select(it, "en")?.model?.id)
        }
    }

    @Test
    fun select_smallestPackNotInstalled_picksNextSmallestId() {
        val packs = listOf("en-ru-uk", "en-km", "en-fa").map { pack(it) }

        assertEquals("en-fa", select(packs, "en")?.model?.id)
        assertEquals("en-fa", select(packs.reversed(), "en")?.model?.id)
    }

    @Test
    fun select_unsetSource_picksNone() {
        assertNull(selectSpeechRecognition(catalog, null))
    }

    @Test
    fun select_detectLanguage_picksNone() {
        assertNull(selectSpeechRecognition(catalog, detectOption(AUTO_DETECT_ISO_CODE)))
    }

    @Test
    fun select_nonLanguageSourceWithCoveredCode_picksNone() {
        assertNull(selectSpeechRecognition(catalog, detectOption("de")))
    }

    @Test
    fun select_catalan_picksNoneFromWholeCatalog() {
        assertNull(select(catalog, "ca"))
    }

    @Test
    fun select_wholeCatalog_neverUsesPackForUnlistedLanguage() {
        val sources = listOf("en", "de", "es", "nl", "pl", "uk", "ar", "hi", "tr", "ja", "ko", "zh", "vi")

        sources.forEach {
            val selection = checkNotNull(select(catalog, it)) { "no pack for $it" }

            assertEquals(it, selection.language)
            assertTrue("${selection.model.id} does not list $it", it in selection.model.languages)
        }
    }

    @Test
    fun select_regionAndScriptVariants_returnPackLanguageCode() {
        listOf("zh", "zh-Hans", "zh_hant").forEach {
            assertEquals("zh", select(listOf(pack("zh")), it)?.language)
        }
        assertEquals("pt", select(listOf(pack("en-es-it-pt")), "pt-BR")?.language)
    }

    // Android still reports the legacy "iw" and "in" for these locales.
    @Test
    fun select_legacyLocaleCodes_returnPackLanguageCode() {
        val packs = listOf(pack("he"), pack("id-ms"))

        listOf("he", "iw").forEach { assertEquals("he", select(packs, it)?.language) }
        listOf("id", "in").forEach { assertEquals("id", select(packs, it)?.language) }
    }

    @Test
    fun select_packsOutsideTranslationCatalog_areSafeAndUnused() {
        val packs = listOf(pack("yue"), pack("ku"), pack("tt-ba"))

        listOf("zh", "zh_hant", "tr", "ru", "ar", "en").forEach {
            assertNull("unexpected pack for $it", select(packs, it))
        }
    }

    @Test
    fun select_blankAndShortCodes_areSkipped() {
        val malformed = pack("a-malformed", languages = listOf("", " ", "d"))
        val partial = pack("b-partial", languages = listOf("", "x", "de"))

        assertNull(select(listOf(malformed), "de"))

        val selection = checkNotNull(select(listOf(malformed, partial), "de"))
        assertSame(partial, selection.model)
        assertEquals("de", selection.language)
    }

    @Test
    fun select_packUpdatedUnderSameId_changesSelection() {
        val before = select(listOf(pack("fr-de")), "de")
        val same = select(listOf(pack("fr-de")), "de")
        val updated = select(listOf(pack("fr-de", version = "v2.1.0")), "de")

        assertEquals(before, same)
        assertNotEquals(before, updated)
    }
}
