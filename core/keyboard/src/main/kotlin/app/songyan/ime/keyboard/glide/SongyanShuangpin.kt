package app.songyan.ime.keyboard.glide

import app.songyan.ime.keyboard.engine.KeyboardSchemaDescriptor
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind

/**
 * The four canonical input methods of the dedicated `songyan-pinyin` scheme package supported by
 * Songyan's glide typing engine.
 */
enum class SongyanGlideProfile(
    val schemaId: String,
) {
    QUANPIN("songyan_pinyin"),
    FLYPY("songyan_flypy"),
    ZIRANMA("songyan_double_pinyin"),
    MSPY("songyan_mspy"),
    ;

    companion object {
        const val PACKAGE_PRIMARY_SCHEMA_ID: String = "songyan_pinyin"

        fun fromSchemaId(schemaId: String): SongyanGlideProfile? = entries.firstOrNull { it.schemaId == schemaId }

        /** True only when the active deployed scheme package is `songyan-pinyin`. */
        fun isSongyanPinyinPackage(availableSchemas: List<KeyboardSchemaDescriptor>): Boolean =
            availableSchemas.any { it.id == PACKAGE_PRIMARY_SCHEMA_ID }

        /**
         * 9-key folds 3-4 letters onto each digit key, so a single glide trajectory cannot
         * distinguish same-key repeats (e.g. `sha` 742 vs `shi a` 7442) and cannot target exact T9
         * digit lengths. Switching 9-key to its 26-key English page remains eligible.
         */
        fun supportsLayout(
            layout: KeyboardLayoutKind,
            isEnglishMode: Boolean,
        ): Boolean = isEnglishMode || layout != KeyboardLayoutKind.PHONE9
    }
}

/**
 * Exact Mandarin syllable -> key-sequence encoder matching `songyan-pinyin/schema/songyan_algebra.yaml`
 * for `songyan_pinyin`, `songyan_flypy` (小鹤), `songyan_double_pinyin` (自然码), and `songyan_mspy` (微软).
 *
 * Implementing the same ordered xform rules lets a single space-separated Pinyin lexicon power
 * full pinyin and all three Songyan double-pinyin layouts with zero asset duplication.
 */
object SongyanShuangpin {
    /** Encodes one canonical lowercase Pinyin syllable (e.g. `hao`, `zhong`, `qing`, `ang`). */
    fun encodeSyllable(
        syllable: String,
        profile: SongyanGlideProfile,
    ): String? {
        if (syllable.isEmpty() || !syllable.all { it in 'a'..'z' }) return null
        return when (profile) {
            SongyanGlideProfile.QUANPIN -> syllable
            SongyanGlideProfile.FLYPY -> encodeFlypy(syllable)
            SongyanGlideProfile.ZIRANMA -> encodeZiranma(syllable)
            SongyanGlideProfile.MSPY -> encodeMspy(syllable)
        }
    }

    /** Encodes a space-separated syllable sequence into the continuous key string sent to Rime. */
    fun encodeSyllables(
        syllables: List<String>,
        profile: SongyanGlideProfile,
    ): String? {
        if (syllables.isEmpty()) return null
        val sb = StringBuilder(syllables.size * 3)
        for (syl in syllables) {
            val encoded = encodeSyllable(syl, profile) ?: return null
            sb.append(encoded)
        }
        return sb.toString()
    }

    // Mirrors `patch_flypy_base` in songyan_algebra.yaml.
    private fun encodeFlypy(raw: String): String {
        var s = raw
        if (s == "a" || s == "e" || s == "o") return "$s$s"
        if (s == "ang") return "ah"
        if (s == "eng") return "eg"
        if (s in ZERO_INITIAL_KEEP_TWO) return s

        val initial: Char
        val rest: String
        when {
            s.startsWith("zh") -> {
                initial = 'v'
                rest = s.substring(2)
            }
            s.startsWith("ch") -> {
                initial = 'i'
                rest = s.substring(2)
            }
            s.startsWith("sh") -> {
                initial = 'u'
                rest = s.substring(2)
            }
            else -> {
                initial = s[0]
                rest = s.substring(1)
            }
        }
        val finalKey = FLYPY_FINALS[rest] ?: return s
        return "$initial$finalKey"
    }

    // Mirrors `patch_double_pinyin_base` (Ziranma) in songyan_algebra.yaml.
    private fun encodeZiranma(raw: String): String {
        val s = raw
        if (s == "a" || s == "e" || s == "o") return "$s$s"
        if (s == "ang") return "ah"
        if (s == "eng") return "eg"
        if (s in ZERO_INITIAL_KEEP_TWO) return s

        val initial: Char
        val rest: String
        when {
            s.startsWith("zh") -> {
                initial = 'v'
                rest = s.substring(2)
            }
            s.startsWith("ch") -> {
                initial = 'i'
                rest = s.substring(2)
            }
            s.startsWith("sh") -> {
                initial = 'u'
                rest = s.substring(2)
            }
            else -> {
                initial = s[0]
                rest = s.substring(1)
            }
        }
        val finalKey = ZIRANMA_FINALS[rest] ?: return s
        return "$initial$finalKey"
    }

    // Mirrors `patch_mspy_base` (Microsoft) in songyan_algebra.yaml.
    private fun encodeMspy(raw: String): String {
        val s = raw
        if (s[0] == 'a' || s[0] == 'o' || s[0] == 'e') {
            val finalKey = MSPY_FINALS[s] ?: return "o$s"
            return "o$finalKey"
        }

        val initial: Char
        val rest: String
        when {
            s.startsWith("zh") -> {
                initial = 'v'
                rest = s.substring(2)
            }
            s.startsWith("ch") -> {
                initial = 'i'
                rest = s.substring(2)
            }
            s.startsWith("sh") -> {
                initial = 'u'
                rest = s.substring(2)
            }
            else -> {
                initial = s[0]
                rest = s.substring(1)
            }
        }
        val finalKey = MSPY_FINALS[rest] ?: return s
        return "$initial$finalKey"
    }

    private val ZERO_INITIAL_KEEP_TWO = setOf("ai", "an", "ao", "ei", "en", "er", "ou")

    private val FLYPY_FINALS: Map<String, Char> =
        mapOf(
            "a" to 'a',
            "o" to 'o',
            "e" to 'e',
            "i" to 'i',
            "u" to 'u',
            "v" to 'v',
            "iu" to 'q',
            "ei" to 'w',
            "uan" to 'r',
            "ue" to 't',
            "ve" to 't',
            "un" to 'y',
            "uo" to 'o',
            "ie" to 'p',
            "ong" to 's',
            "iong" to 's',
            "ai" to 'd',
            "en" to 'f',
            "eng" to 'g',
            "ang" to 'h',
            "an" to 'j',
            "ing" to 'k',
            "uai" to 'k',
            "iang" to 'l',
            "uang" to 'l',
            "ou" to 'z',
            "ia" to 'x',
            "ua" to 'x',
            "ao" to 'c',
            "ui" to 'v',
            "in" to 'b',
            "iao" to 'n',
            "ian" to 'm',
        )

    private val ZIRANMA_FINALS: Map<String, Char> =
        mapOf(
            "a" to 'a',
            "o" to 'o',
            "e" to 'e',
            "i" to 'i',
            "u" to 'u',
            "v" to 'v',
            "iu" to 'q',
            "ia" to 'w',
            "ua" to 'w',
            "uan" to 'r',
            "van" to 'r',
            "ue" to 't',
            "ve" to 't',
            "ing" to 'y',
            "uai" to 'y',
            "uo" to 'o',
            "un" to 'p',
            "vn" to 'p',
            "ong" to 's',
            "iong" to 's',
            "iang" to 'd',
            "uang" to 'd',
            "en" to 'f',
            "eng" to 'g',
            "ang" to 'h',
            "an" to 'j',
            "ao" to 'k',
            "ai" to 'l',
            "ei" to 'z',
            "ie" to 'x',
            "iao" to 'c',
            "ui" to 'v',
            "ou" to 'b',
            "in" to 'n',
            "ian" to 'm',
        )

    private val MSPY_FINALS: Map<String, Char> =
        mapOf(
            "a" to 'a',
            "o" to 'o',
            "e" to 'e',
            "i" to 'i',
            "u" to 'u',
            "v" to 'y',
            "iu" to 'q',
            "ia" to 'w',
            "ua" to 'w',
            "er" to 'r',
            "uan" to 'r',
            "ue" to 't',
            "ve" to 'v',
            "uai" to 'y',
            "uo" to 'o',
            "un" to 'p',
            "ong" to 's',
            "iong" to 's',
            "iang" to 'd',
            "uang" to 'd',
            "en" to 'f',
            "eng" to 'g',
            "ang" to 'h',
            "an" to 'j',
            "ao" to 'k',
            "ai" to 'l',
            "ing" to ';',
            "ei" to 'z',
            "ie" to 'x',
            "iao" to 'c',
            "ui" to 'v',
            "ou" to 'b',
            "in" to 'n',
            "ian" to 'm',
        )
}
