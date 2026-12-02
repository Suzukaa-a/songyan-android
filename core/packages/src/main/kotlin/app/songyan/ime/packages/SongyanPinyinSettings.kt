package app.songyan.ime.packages

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Detection gate and schema inventory for the dedicated `songyan-pinyin` scheme package.
 *
 * Non-`songyan-pinyin` packages (built-in `songyan_quanpin`, `rime-ice`, `rime-frost`, `wanxiang`,
 * etc.) must never match this gate so their existing UI and deployment stay untouched.
 */
object SongyanPinyinScheme {
    const val PRIMARY_SCHEMA_ID = "songyan_pinyin"
    const val PRIMARY_SCHEMA_FILE = "songyan_pinyin.schema.yaml"
    const val SETTINGS_FILE_NAME = "songyan_app_settings.yaml"

    /** Full-pinyin and double-pinyin input methods that share `songyan_pinyin.dict.yaml` and accept alphabetic fuzzy rules. */
    val ALPHABETIC_SCHEMA_IDS: List<String> =
        listOf(
            "songyan_pinyin",
            "songyan_flypy",
            "songyan_double_pinyin",
            "songyan_mspy",
            "songyan_sogou",
            "songyan_abc",
            "songyan_ziguang",
        )

    const val T9_SCHEMA_ID = "songyan_t9"

    /** Every canonical input method ID in the `songyan-pinyin` package. */
    val ALL_SCHEMA_IDS: List<String> = ALPHABETIC_SCHEMA_IDS + T9_SCHEMA_ID

    private val ALL_SCHEMA_SET: Set<String> = ALL_SCHEMA_IDS.toSet()
    private val ALPHABETIC_SCHEMA_SET: Set<String> = ALPHABETIC_SCHEMA_IDS.toSet()

    /** True only when the scheme package explicitly includes the `songyan_pinyin` primary schema. */
    fun isSongyanPinyin(schemaIds: Collection<String>): Boolean = PRIMARY_SCHEMA_ID in schemaIds

    /**
     * Source-tree detection for packages inspected before deployment: requires
     * `songyan_pinyin.schema.yaml` whose declared `schema/schema_id` is literally `songyan_pinyin`.
     */
    fun isSongyanPinyinSource(files: Map<String, ByteArray>): Boolean {
        val raw = files[PRIMARY_SCHEMA_FILE] ?: return false
        if (raw.size > RecipeResourceBudget.SOURCE_FILE) return false
        val text = decodeUtf8(raw) ?: return false
        val root =
            try {
                BoundedYaml.load(text).asStringMap()
            } catch (_: Exception) {
                return false
            } ?: return false
        val schema = root["schema"].asStringMap() ?: return false
        return (schema["schema_id"] as? String) == PRIMARY_SCHEMA_ID
    }

    /** Returns the canonical `songyan-pinyin` schemas present in [schemaIds], or empty when not a `songyan-pinyin` package. */
    fun targetSchemaIds(schemaIds: Collection<String>): List<String> {
        if (!isSongyanPinyin(schemaIds)) return emptyList()
        val present = schemaIds.toSet()
        return ALL_SCHEMA_IDS.filter { it in present }
    }

    fun supportsAlphabeticFuzzy(schemaId: String): Boolean = schemaId in ALPHABETIC_SCHEMA_SET

    fun isKnownSchema(schemaId: String): Boolean = schemaId in ALL_SCHEMA_SET
}

/**
 * Centralized Rime YAML patch paths for `songyan-pinyin` App-managed settings.
 *
 * Keeping every schema key here ensures that any schema contract path adjustment is a single-file update.
 */
object SongyanPinyinPatchContract {
    const val RECIPE_NAME = "songyan-pinyin-settings"
    const val SETTINGS_VERSION = 1

    const val FUZZY_ALGEBRA_KEY = "speller/algebra"
    const val FUZZY_INSERT_PREFIX = "speller/algebra/@before "

    const val SCRIPT_SWITCH_RESET_KEY = "switches/@traditionalization/reset"
    const val SCRIPT_OPENCC_CONFIG_KEY = "traditionalization/opencc_config"
    const val OPENCC_S2T = "s2t.json"
    const val OPENCC_S2HK = "s2hk.json"
    const val OPENCC_S2TW = "s2tw.json"

    const val ENGLISH_MIXED_KEY = "switches/@songyan_en/reset"
    const val EMOJI_ENABLED_KEY = "switches/@emoji/reset"
    const val PUNCTUATION_ASCII_KEY = "switches/@ascii_punct/reset"
    const val PAIRED_PUNCTUATION_KEY = "songyan_punct/paired_symbols"
    const val QUICK_DATE_TIME_KEY = "songyan_quick_triggers/date_time"

    fun fuzzyInsertKey(index: Int): String = FUZZY_INSERT_PREFIX + (if (index < 10) "0" else "") + index
}

/**
 * User-configurable `songyan-pinyin` preferences managed by the app without overwriting
 * hand-written rules in `<schema>.custom.yaml`.
 */
@Serializable
data class SongyanPinyinSettings(
    @SerialName("fuzzyPairs") val fuzzyPairs: List<String> = emptyList(),
    @SerialName("scriptMode") val scriptMode: ScriptMode = ScriptMode.SIMPLIFIED,
    @SerialName("englishMixed") val englishMixed: Boolean = true,
    @SerialName("emojiEnabled") val emojiEnabled: Boolean = true,
    @SerialName("punctuationMode") val punctuationMode: PunctuationMode = PunctuationMode.CHINESE_FULL,
    @SerialName("smartPairedPunctuation") val smartPairedPunctuation: Boolean = true,
    @SerialName("quickDateTime") val quickDateTime: Boolean = true,
) {
    /** Output script conversion mode backed by OpenCC. */
    @Serializable
    enum class ScriptMode(
        val id: String,
        val resetValue: Int,
        val openccConfig: String,
    ) {
        @SerialName("simplified")
        SIMPLIFIED("simplified", 0, SongyanPinyinPatchContract.OPENCC_S2T),

        @SerialName("traditional")
        TRADITIONAL("traditional", 1, SongyanPinyinPatchContract.OPENCC_S2T),

        @SerialName("traditional_hk")
        TRADITIONAL_HK("traditional_hk", 1, SongyanPinyinPatchContract.OPENCC_S2HK),

        @SerialName("traditional_tw")
        TRADITIONAL_TW("traditional_tw", 1, SongyanPinyinPatchContract.OPENCC_S2TW),
        ;

        companion object {
            fun fromId(id: String?): ScriptMode? = entries.firstOrNull { it.id == id }
        }
    }

    /** Default Chinese vs English punctuation state. */
    @Serializable
    enum class PunctuationMode(
        val id: String,
        val asciiPunctReset: Int,
    ) {
        @SerialName("chinese_full")
        CHINESE_FULL("chinese_full", 0),

        @SerialName("english_half")
        ENGLISH_HALF("english_half", 1),
        ;

        companion object {
            fun fromId(id: String?): PunctuationMode? = entries.firstOrNull { it.id == id }
        }
    }

    /** Independent feature groups for fine-grained hand-edited `.custom.yaml` conflict detection. */
    enum class FeatureGroup {
        FUZZY_PINYIN,
        SCRIPT_MODE,
        ENGLISH_MIXED,
        EMOJI,
        PUNCTUATION,
        QUICK_TRIGGERS,
    }

    /** Bounded bidirectional fuzzy-pinyin confusion pair using Rime's native `fuzz` calculus. */
    data class FuzzyPair(
        val id: String,
        val label: String,
        val isInitial: Boolean,
        val rules: List<String>,
    ) {
        companion object {
            val Z_ZH = FuzzyPair("z-zh", "z／zh", true, listOf("fuzz/^zh/z/", "fuzz/^z(?!h)/zh/"))
            val C_CH = FuzzyPair("c-ch", "c／ch", true, listOf("fuzz/^ch/c/", "fuzz/^c(?!h)/ch/"))
            val S_SH = FuzzyPair("s-sh", "s／sh", true, listOf("fuzz/^sh/s/", "fuzz/^s(?!h)/sh/"))
            val N_L = FuzzyPair("n-l", "n／l", true, listOf("fuzz/^n/l/", "fuzz/^l/n/"))
            val R_L = FuzzyPair("r-l", "r／l", true, listOf("fuzz/^r/l/", "fuzz/^l/r/"))
            val F_H = FuzzyPair("f-h", "f／h", true, listOf("fuzz/^f/h/", "fuzz/^h/f/"))
            val AN_ANG = FuzzyPair("an-ang", "an／ang", false, listOf("fuzz/an(?!g)/ang/", "fuzz/ang/an/"))
            val EN_ENG = FuzzyPair("en-eng", "en／eng", false, listOf("fuzz/en(?!g)/eng/", "fuzz/eng/en/"))
            val IN_ING = FuzzyPair("in-ing", "in／ing", false, listOf("fuzz/in(?!g)/ing/", "fuzz/ing/in/"))
            val IAN_IANG = FuzzyPair("ian-iang", "ian／iang", false, listOf("fuzz/ian(?!g)/iang/", "fuzz/iang/ian/"))
            val UAN_UANG = FuzzyPair("uan-uang", "uan／uang", false, listOf("fuzz/uan(?!g)/uang/", "fuzz/uang/uan/"))

            val ALL: List<FuzzyPair> =
                listOf(
                    Z_ZH,
                    C_CH,
                    S_SH,
                    N_L,
                    R_L,
                    F_H,
                    AN_ANG,
                    EN_ENG,
                    IN_ING,
                    IAN_IANG,
                    UAN_UANG,
                )

            /** Frequently confused southern-accent preset offered as a one-tap chip helper. */
            val COMMON_IDS: Set<String> = setOf("z-zh", "c-ch", "s-sh", "an-ang", "en-eng", "in-ing")

            fun byId(id: String): FuzzyPair? = ALL.firstOrNull { it.id == id }
        }
    }

    /** Normalized copy with deduplicated, canonical-order fuzzy pair IDs. */
    fun normalized(): SongyanPinyinSettings {
        val valid = fuzzyPairs.toSet()
        val ordered = FuzzyPair.ALL.map { it.id }.filter { it in valid }
        return if (ordered == fuzzyPairs) this else copy(fuzzyPairs = ordered)
    }

    val normalizedFuzzyPairs: Set<String>
        get() = fuzzyPairs.filter { FuzzyPair.byId(it) != null }.toSet()

    val isDefault: Boolean
        get() = normalized() == DEFAULT

    fun encode(): String = json.encodeToString(serializer(), normalized())

    companion object {
        val DEFAULT = SongyanPinyinSettings()

        private val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        fun decode(text: String?): SongyanPinyinSettings =
            text?.let {
                try {
                    json.decodeFromString(serializer(), it).normalized()
                } catch (_: IllegalArgumentException) {
                    null
                }
            } ?: DEFAULT
    }
}

/**
 * Generates and inspects strictly isolated app-managed patches for `songyan-pinyin`.
 *
 * Non-destructive guarantees:
 * 1. User-written YAML in `<schema>.custom.yaml` (comments, `patch:`, foreign `# Rx:` blocks) is
 *    never overwritten, reformatted, or removed.
 * 2. Each feature group checks whether anything outside our own `# Rx: <ref>:songyan-pinyin-settings:`
 *    block already assigns its keys; if so, our managed block omits those keys so user rules win.
 * 3. App-managed settings are also rendered to `songyan_app_settings.yaml` as a clean standalone
 *    artifact for inspection or optional schema `__include`.
 */
object SongyanPinyinPatch {
    fun rx(packageReference: String): String = packageReference + ":" + SongyanPinyinPatchContract.RECIPE_NAME + ":"

    /** Ordered native `fuzz/.../` rules for [pairIds]; unknown IDs are ignored. */
    fun fuzzyRules(pairIds: Collection<String>): List<String> {
        val chosen = pairIds.toSet()
        return SongyanPinyinSettings.FuzzyPair.ALL
            .filter { it.id in chosen }
            .flatMap { it.rules }
    }

    /**
     * Feature groups explicitly configured outside our own managed block in [customYaml].
     *
     * An unclosed managed block fails closed by treating every group as user-owned so a damaged
     * file is never silently rewritten.
     */
    fun userOwnedFeatures(
        customYaml: ByteArray?,
        packageReference: String,
    ): Set<SongyanPinyinSettings.FeatureGroup> {
        val bytes = customYaml ?: return emptySet()
        val text = decodeUtf8(bytes) ?: return SongyanPinyinSettings.FeatureGroup.entries.toSet()
        val marker = RecipePlanSupport.MANAGED_MARKER_PREFIX + rx(packageReference) + " {"
        val owned = LinkedHashSet<SongyanPinyinSettings.FeatureGroup>()
        var inOurs = false
        for (line in splitLinesKeepingEmpty(text)) {
            if (inOurs) {
                if (line == RecipePlanSupport.MANAGED_BLOCK_END) {
                    inOurs = false
                } else if (line.startsWith(RecipePlanSupport.MANAGED_MARKER_PREFIX)) {
                    return SongyanPinyinSettings.FeatureGroup.entries.toSet()
                }
                continue
            }
            if (line == marker) {
                inOurs = true
                continue
            }
            val content = line.substringBefore('#')
            classifyUserOwnedLine(content, owned)
        }
        if (inOurs) return SongyanPinyinSettings.FeatureGroup.entries.toSet()
        return owned
    }

    private fun classifyUserOwnedLine(
        content: String,
        out: MutableSet<SongyanPinyinSettings.FeatureGroup>,
    ) {
        if (FuzzyPinyin.touchesAlgebraKey(content)) {
            out += SongyanPinyinSettings.FeatureGroup.FUZZY_PINYIN
        }
        val key = extractYamlKey(content) ?: return
        when {
            key == SongyanPinyinPatchContract.SCRIPT_SWITCH_RESET_KEY ||
                key == SongyanPinyinPatchContract.SCRIPT_OPENCC_CONFIG_KEY ||
                key == "traditionalization" ||
                key.startsWith("traditionalization/") ->
                out += SongyanPinyinSettings.FeatureGroup.SCRIPT_MODE
            key == SongyanPinyinPatchContract.ENGLISH_MIXED_KEY ||
                key == "songyan_en" ||
                key.startsWith("songyan_en/") ->
                out += SongyanPinyinSettings.FeatureGroup.ENGLISH_MIXED
            key == SongyanPinyinPatchContract.EMOJI_ENABLED_KEY ||
                key == "emoji" ||
                key.startsWith("emoji/") ->
                out += SongyanPinyinSettings.FeatureGroup.EMOJI
            key == SongyanPinyinPatchContract.PUNCTUATION_ASCII_KEY ||
                key == SongyanPinyinPatchContract.PAIRED_PUNCTUATION_KEY ||
                key == "songyan_punct" ||
                key.startsWith("songyan_punct/") ->
                out += SongyanPinyinSettings.FeatureGroup.PUNCTUATION
            key == SongyanPinyinPatchContract.QUICK_DATE_TIME_KEY ||
                key == "songyan_quick_triggers" ||
                key.startsWith("songyan_quick_triggers/") ->
                out += SongyanPinyinSettings.FeatureGroup.QUICK_TRIGGERS
        }
    }

    private fun extractYamlKey(content: String): String? {
        var trimmed = content.trimFoundationWhitespace()
        while (trimmed.startsWith("- ")) trimmed = trimmed.drop(2).trimFoundationWhitespace()
        if (trimmed.isEmpty()) return null
        val quote = trimmed.first()
        val raw =
            if (quote == '"' || quote == '\'') {
                val body = trimmed.drop(1)
                val close = body.indexOf(quote)
                if (close < 0) return null
                val rest = body.substring(close + 1).trimFoundationWhitespace()
                if (!rest.startsWith(":")) return null
                body.substring(0, close)
            } else {
                val colon = trimmed.indexOf(':')
                if (colon <= 0) return null
                trimmed.substring(0, colon).trimFoundationWhitespace()
            }
        return raw.removePrefix("patch/").removeSuffix("/+")
    }

    /**
     * Builds the declarative recipe patching a single verified `songyan-pinyin` schema [schemaId].
     * Callers must check [SongyanPinyinScheme.isSongyanPinyin] at the package level before calling.
     */
    fun makeRecipeForSchema(
        settings: SongyanPinyinSettings,
        schemaId: String,
        customYaml: ByteArray? = null,
        packageReference: String,
    ): DeclarativeRecipe? {
        if (!SongyanPinyinScheme.isKnownSchema(schemaId)) return null
        val normalized = settings.normalized()
        val owned = userOwnedFeatures(customYaml, packageReference)
        val entries = patchEntriesForSchema(normalized, schemaId, owned)
        val lines = mutableListOf<String>()
        lines.add("recipe:")
        lines.add("  Rx: " + SongyanPinyinPatchContract.RECIPE_NAME)
        lines.add("  description: Songyan Pinyin settings")
        lines.add("patch_files:")
        lines.add("  $schemaId.custom.yaml:")
        if (entries.isEmpty()) {
            lines.add("    - patch/+: {}")
        } else {
            lines.add("    - patch/+:")
            for ((key, value) in entries) {
                lines.add("        ${FuzzyPinyin.quoted(key)}: $value")
            }
        }
        return DeclarativeRecipe.parse(
            SongyanPinyinPatchContract.RECIPE_NAME + ".recipe.yaml",
            (lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8),
        )
    }

    /**
     * Builds the declarative recipe patching every present `songyan-pinyin` schema in [schemaIds].
     * Returns null when [schemaIds] does not identify a `songyan-pinyin` package.
     */
    fun makeRecipe(
        settings: SongyanPinyinSettings,
        schemaIds: Collection<String>,
        customFiles: Map<String, ByteArray> = emptyMap(),
        packageReference: String,
    ): DeclarativeRecipe? {
        val targets = SongyanPinyinScheme.targetSchemaIds(schemaIds)
        if (targets.isEmpty()) return null
        val normalized = settings.normalized()
        val lines = mutableListOf<String>()
        lines.add("recipe:")
        lines.add("  Rx: " + SongyanPinyinPatchContract.RECIPE_NAME)
        lines.add("  description: Songyan Pinyin settings")
        lines.add("patch_files:")
        for (schemaId in targets) {
            val owned = userOwnedFeatures(customFiles["$schemaId.custom.yaml"], packageReference)
            val entries = patchEntriesForSchema(normalized, schemaId, owned)
            lines.add("  $schemaId.custom.yaml:")
            if (entries.isEmpty()) {
                lines.add("    - patch/+: {}")
            } else {
                lines.add("    - patch/+:")
                for ((key, value) in entries) {
                    lines.add("        ${FuzzyPinyin.quoted(key)}: $value")
                }
            }
        }
        return DeclarativeRecipe.parse(
            SongyanPinyinPatchContract.RECIPE_NAME + ".recipe.yaml",
            (lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8),
        )
    }

    /**
     * Renders the standalone `songyan_app_settings.yaml` file. Kept deterministic so checksums
     * and deploy overlays stay stable across identical settings.
     */
    fun renderSettingsYaml(settings: SongyanPinyinSettings): String {
        val n = settings.normalized()
        val lines = mutableListOf<String>()
        lines.add("# Managed by Songyan app. User rules belong in <schema>.custom.yaml.")
        lines.add("songyan_app_settings_version: ${SongyanPinyinPatchContract.SETTINGS_VERSION}")
        lines.add("songyan_app_settings:")
        lines.add("  script_mode: ${n.scriptMode.id}")
        lines.add("  english_mixed: ${n.englishMixed}")
        lines.add("  emoji_enabled: ${n.emojiEnabled}")
        lines.add("  punctuation_mode: ${n.punctuationMode.id}")
        lines.add("  smart_paired_punctuation: ${n.smartPairedPunctuation}")
        lines.add("  quick_date_time: ${n.quickDateTime}")
        if (n.fuzzyPairs.isEmpty()) {
            lines.add("  fuzzy_pairs: []")
        } else {
            lines.add("  fuzzy_pairs:")
            for (pair in n.fuzzyPairs) {
                lines.add("    - $pair")
            }
        }
        lines.add("common_patch:")
        for ((k, v) in commonPatchEntries(n, emptySet())) {
            lines.add("  ${FuzzyPinyin.quoted(k)}: $v")
        }
        val fuzzyEntries = fuzzyPatchEntries(n)
        if (fuzzyEntries.isEmpty()) {
            lines.add("fuzzy_patch: {}")
        } else {
            lines.add("fuzzy_patch:")
            for ((k, v) in fuzzyEntries) {
                lines.add("  ${FuzzyPinyin.quoted(k)}: $v")
            }
        }
        return lines.joinToString("\n") + "\n"
    }

    /** Parses a `songyan_app_settings.yaml` document back into [SongyanPinyinSettings], or null when invalid. */
    fun parseSettingsYaml(text: String): SongyanPinyinSettings? {
        val root =
            try {
                BoundedYaml.load(text).asStringMap()
            } catch (_: Exception) {
                return null
            } ?: return null
        val section = root["songyan_app_settings"].asStringMap() ?: return null
        val scriptMode =
            SongyanPinyinSettings.ScriptMode.fromId(section["script_mode"] as? String)
                ?: SongyanPinyinSettings.ScriptMode.SIMPLIFIED
        val englishMixed = section["english_mixed"] as? Boolean ?: true
        val emojiEnabled = section["emoji_enabled"] as? Boolean ?: true
        val punctuationMode =
            SongyanPinyinSettings.PunctuationMode.fromId(section["punctuation_mode"] as? String)
                ?: SongyanPinyinSettings.PunctuationMode.CHINESE_FULL
        val smartPaired = section["smart_paired_punctuation"] as? Boolean ?: true
        val quickDateTime = section["quick_date_time"] as? Boolean ?: true
        val fuzzyPairs = section["fuzzy_pairs"].asStringList().orEmpty()
        return SongyanPinyinSettings(
            fuzzyPairs = fuzzyPairs,
            scriptMode = scriptMode,
            englishMixed = englishMixed,
            emojiEnabled = emojiEnabled,
            punctuationMode = punctuationMode,
            smartPairedPunctuation = smartPaired,
            quickDateTime = quickDateTime,
        ).normalized()
    }

    /**
     * Applies [settings] non-destructively to an in-memory map of package/custom files:
     * writes `songyan_app_settings.yaml` and updates only our delimited `# Rx:` block in each
     * present `songyan-pinyin` `<schema>.custom.yaml`, keeping all user-written rules intact.
     */
    fun applyToFiles(
        existingFiles: Map<String, ByteArray>,
        settings: SongyanPinyinSettings,
        schemaIds: Collection<String>,
        packageReference: String,
    ): Map<String, ByteArray> {
        val recipe = makeRecipe(settings, schemaIds, existingFiles, packageReference) ?: return existingFiles
        val updated = LinkedHashMap(existingFiles)
        updated[SongyanPinyinScheme.SETTINGS_FILE_NAME] = renderSettingsYaml(settings).toByteArray(Charsets.UTF_8)
        return recipe.applyPatches(updated, packageReference, SongyanPinyinPatchContract.RECIPE_NAME).files
    }

    private fun patchEntriesForSchema(
        settings: SongyanPinyinSettings,
        schemaId: String,
        owned: Set<SongyanPinyinSettings.FeatureGroup>,
    ): List<Pair<String, String>> {
        val entries = ArrayList<Pair<String, String>>()
        if (SongyanPinyinScheme.supportsAlphabeticFuzzy(schemaId) &&
            SongyanPinyinSettings.FeatureGroup.FUZZY_PINYIN !in owned
        ) {
            entries += fuzzyPatchEntries(settings)
        }
        entries += commonPatchEntries(settings, owned)
        return entries
    }

    private fun fuzzyPatchEntries(settings: SongyanPinyinSettings): List<Pair<String, String>> =
        fuzzyRules(settings.fuzzyPairs).mapIndexed { index, rule ->
            SongyanPinyinPatchContract.fuzzyInsertKey(index) to FuzzyPinyin.quoted(rule)
        }

    private fun commonPatchEntries(
        settings: SongyanPinyinSettings,
        owned: Set<SongyanPinyinSettings.FeatureGroup>,
    ): List<Pair<String, String>> {
        val entries = ArrayList<Pair<String, String>>()
        if (SongyanPinyinSettings.FeatureGroup.SCRIPT_MODE !in owned) {
            entries +=
                SongyanPinyinPatchContract.SCRIPT_SWITCH_RESET_KEY to settings.scriptMode.resetValue.toString()
            entries +=
                SongyanPinyinPatchContract.SCRIPT_OPENCC_CONFIG_KEY to
                FuzzyPinyin.quoted(settings.scriptMode.openccConfig)
        }
        if (SongyanPinyinSettings.FeatureGroup.ENGLISH_MIXED !in owned) {
            entries +=
                SongyanPinyinPatchContract.ENGLISH_MIXED_KEY to (if (settings.englishMixed) "1" else "0")
        }
        if (SongyanPinyinSettings.FeatureGroup.EMOJI !in owned) {
            entries +=
                SongyanPinyinPatchContract.EMOJI_ENABLED_KEY to (if (settings.emojiEnabled) "1" else "0")
        }
        if (SongyanPinyinSettings.FeatureGroup.PUNCTUATION !in owned) {
            entries +=
                SongyanPinyinPatchContract.PUNCTUATION_ASCII_KEY to
                settings.punctuationMode.asciiPunctReset.toString()
            entries +=
                SongyanPinyinPatchContract.PAIRED_PUNCTUATION_KEY to settings.smartPairedPunctuation.toString()
        }
        if (SongyanPinyinSettings.FeatureGroup.QUICK_TRIGGERS !in owned) {
            entries +=
                SongyanPinyinPatchContract.QUICK_DATE_TIME_KEY to settings.quickDateTime.toString()
        }
        return entries
    }
}
