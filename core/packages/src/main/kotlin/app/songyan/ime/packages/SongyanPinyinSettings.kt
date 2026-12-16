package app.songyan.ime.packages

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Detection gate and schema inventory for the dedicated `songyan-pinyin` scheme package
 * (Schema Settings Contract v1).
 *
 * Non-`songyan-pinyin` packages (built-in `songyan_quanpin`, `rime-ice`, `rime-frost`, `wanxiang`,
 * etc.) must never match this gate so their existing UI and deployment stay untouched.
 */
object SongyanPinyinScheme {
    const val PACKAGE_ID = "songyan-pinyin"
    const val PRIMARY_SCHEMA_ID = "songyan_pinyin"
    const val PRIMARY_SCHEMA_FILE = "songyan_pinyin.schema.yaml"
    const val MANIFEST_FILE = "manifest.yaml"
    const val SETTINGS_FILE_NAME = "songyan_app_settings.yaml"
    const val CONTRACT_VERSION = 1

    /** Latest Songyan Pinyin scheme package version expected by this app release. */
    const val LATEST_PACKAGE_VERSION = "1.0.6"

    /** Canonical input methods in the `songyan-pinyin` package (9-key & 14-key are folded natively via CompactSchemaAdapter). */
    val ALL_SCHEMA_IDS: List<String> =
        listOf(
            "songyan_pinyin",
            "songyan_flypy",
            "songyan_double_pinyin",
            "songyan_mspy",
            "songyan_jyutping",
        )

    private val ALL_SCHEMA_SET: Set<String> = ALL_SCHEMA_IDS.toSet()

    /** Schemas whose key layout supports broken-input neighbor typo repair inside `songyan_lm_filter`. */
    val TYPO_REPAIR_SCHEMA_IDS: Set<String> = ALL_SCHEMA_SET

    /** True only when the scheme package explicitly includes the `songyan_pinyin` primary schema. */
    fun isSongyanPinyin(schemaIds: Collection<String>): Boolean = PRIMARY_SCHEMA_ID in schemaIds

    /**
     * Source-tree detection for packages inspected before deployment: requires
     * `songyan_pinyin.schema.yaml` declaring `schema/schema_id: songyan_pinyin`, and if
     * `manifest.yaml` is present, requires `id: songyan-pinyin` and `schemaSettingsContractVersion: 1`.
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
        if ((schema["schema_id"] as? String) != PRIMARY_SCHEMA_ID) return false

        val manifestRaw = files[MANIFEST_FILE] ?: return true
        if (manifestRaw.size > RecipeResourceBudget.SOURCE_FILE) return false
        val manifestText = decodeUtf8(manifestRaw) ?: return false
        val manifest =
            try {
                BoundedYaml.load(manifestText).asStringMap()
            } catch (_: Exception) {
                return false
            } ?: return false
        val manifestId = manifest["id"] as? String
        val contractVersion = (manifest["schemaSettingsContractVersion"] as? Number)?.toInt()
        return manifestId == PACKAGE_ID && contractVersion == CONTRACT_VERSION
    }

    /** Returns the canonical `songyan-pinyin` schemas present in [schemaIds], or empty when not `songyan-pinyin`. */
    fun targetSchemaIds(schemaIds: Collection<String>): List<String> {
        if (!isSongyanPinyin(schemaIds)) return emptyList()
        val present = schemaIds.toSet()
        return ALL_SCHEMA_IDS.filter { it in present }
    }

    fun isKnownSchema(schemaId: String): Boolean = schemaId in ALL_SCHEMA_SET

    fun supportsTypoRepair(schemaId: String): Boolean = schemaId in TYPO_REPAIR_SCHEMA_IDS

    /** Reads and normalizes the `version` field from a `songyan-pinyin` `manifest.yaml`. */
    fun parseManifestVersion(yamlText: String): String? {
        val root =
            try {
                BoundedYaml.load(yamlText).asStringMap()
            } catch (_: Exception) {
                return null
            } ?: return null
        val raw =
            root["version"]
                ?.toString()
                ?.trim()
                ?.removePrefix("v")
                ?.removePrefix("V")
        return raw?.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns true when [installedVersion] is older than [latestVersion] (or missing/unparseable
     * on a legacy install). Never suggests a downgrade when the user already installed a newer build.
     */
    fun isUpdateAvailable(
        installedVersion: String?,
        latestVersion: String = LATEST_PACKAGE_VERSION,
    ): Boolean {
        val target = parseSemverTuple(latestVersion) ?: return false
        val current = installedVersion?.let(::parseSemverTuple) ?: return true
        val maxLen = maxOf(current.size, target.size)
        for (i in 0 until maxLen) {
            val a = current.getOrElse(i) { 0 }
            val b = target.getOrElse(i) { 0 }
            if (a != b) return a < b
        }
        return false
    }

    private fun parseSemverTuple(raw: String): List<Int>? {
        val core =
            raw
                .trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
                .trim()
        if (core.isEmpty()) return null
        val parts = core.split('.')
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        return numbers.takeIf { it.isNotEmpty() }
    }
}

/**
 * Frozen keys and values of `songyan_app_settings.yaml` (Schema Settings Contract v1).
 *
 * `librime` resolves `<user_data_dir>/songyan_app_settings.yaml` before the package default
 * via sub-node `__include` in `*.schema.yaml`, and THEN applies `<user_data_dir>/<schema_id>.custom.yaml`
 * on top — so the app writes ONLY `songyan_app_settings.yaml` and never modifies any `.custom.yaml`.
 */
object SongyanPinyinPatchContract {
    const val RECIPE_NAME = "songyan-pinyin-settings"
    const val SETTINGS_VERSION = 1

    const val KEY_VERSION = "schema_settings_version"
    const val KEY_SCRIPT_RESET = "script_reset"
    const val KEY_ZH_TW_OPENCC = "zh_tw_opencc_config"
    const val KEY_FULL_SHAPE_RESET = "full_shape_reset"
    const val KEY_ASCII_PUNCT_RESET = "ascii_punct_reset"
    const val KEY_PUNCT_HALF_SHAPE = "punct_half_shape"
    const val KEY_EMOJI_RESET = "emoji_reset"
    const val KEY_EN_TAG = "en_tag"
    const val KEY_EN_INITIAL_QUALITY = "en_initial_quality"
    const val KEY_DATE_ENABLED = "date_enabled"
    const val KEY_FUZZY_ALGEBRA = "fuzzy_algebra"
    const val KEY_TRANSLATOR_PATCH = "translator_patch"
    const val KEY_DICTIONARY = "dictionary"

    const val DICTIONARY_DEFAULT = "songyan_pinyin"
    const val DICTIONARY_CANTONESE = "songyan_pinyin_yue"

    const val OPENCC_TW_STANDARD = "s2tw.json"
    const val OPENCC_TW_PHRASES = "s2twp.json"

    const val EN_TAG_ENABLED = "abc"
    const val EN_TAG_DISABLED = "songyan_en_disabled"
    const val EN_INITIAL_QUALITY_DEFAULT = 1.2

    const val FUZZY_EMPTY_INCLUDE = "songyan_algebra:/fuzzy_empty"

    const val GRAMMAR_EDGE_PENALTY = -8.0
    const val GRAMMAR_NO_MODEL_EDGE_PENALTY = -5.0
    const val GRAMMAR_MAX_HOMOPHONES = 8
    const val LM_SENTENCE_PRIOR_WEIGHT = 0.25

    const val MODEL_BASE_URL = "https://huggingface.co/Suzukaa-a/songyan-lm/resolve/main/models/"
    const val SONGYAN_GRAM_12M_FILE = "songyan_gram_12m.sygr"
    const val SONGYAN_LM_18M_FILE = "songyan_lm_18m_q4.sylm"
    const val SONGYAN_LM_30M_FILE = "songyan_lm_30m_q4.sylm"
    const val SONGYAN_LM_50M_FILE = "songyan_lm_50m_q4.sylm"

    const val SONGYAN_GRAM_12M_BYTES = 187_000_000L
    const val SONGYAN_LM_18M_BYTES = 11_000_000L
    const val SONGYAN_LM_30M_BYTES = 18_000_000L
    const val SONGYAN_LM_50M_BYTES = 29_000_000L

    /** Legacy v9 managed language model filenames kept so future v10 upgrades still reclaim them. */
    val LEGACY_V9_NEURAL_FILES: Set<String> =
        setOf(
            SONGYAN_LM_18M_FILE,
            SONGYAN_LM_30M_FILE,
            SONGYAN_LM_50M_FILE,
        )

    /** Canonical grammar filenames managed automatically by `songyan-pinyin` performance tiers. */
    val MANAGED_GRAMMAR_FILES: Set<String>
        get() =
            (
                SongyanPinyinSettings.PerformanceTier.entries
                    .flatMap { it.requiredFiles() }
                    .filter { it.kind == SongyanPinyinSettings.ModelFileKind.GRAMMAR }
                    .map { it.fileName.lowercase() } + SONGYAN_GRAM_12M_FILE.lowercase()
            ).toSet()

    /** Canonical language model filenames managed automatically by `songyan-pinyin` (including legacy v9). */
    val MANAGED_NEURAL_FILES: Set<String>
        get() =
            (
                SongyanPinyinSettings.PerformanceTier.entries
                    .flatMap { it.requiredFiles() }
                    .filter { it.kind == SongyanPinyinSettings.ModelFileKind.LANGUAGE_MODEL }
                    .map { it.fileName.lowercase() } + LEGACY_V9_NEURAL_FILES.map { it.lowercase() }
            ).toSet()

    /** Canonical modular language pack filenames managed automatically by `songyan-pinyin`. */
    val MANAGED_PACK_FILES: Set<String>
        get() =
            SongyanPinyinSettings.PerformanceTier.entries
                .flatMap { it.requiredFiles() }
                .filter { it.kind == SongyanPinyinSettings.ModelFileKind.LANGUAGE_PACK }
                .map { it.fileName.lowercase() }
                .toSet()

    fun isManagedGrammarFileName(fileName: String): Boolean = fileName.lowercase() in MANAGED_GRAMMAR_FILES

    fun isManagedNeuralFileName(fileName: String): Boolean = fileName.lowercase() in MANAGED_NEURAL_FILES

    fun isManagedPackFileName(fileName: String): Boolean = fileName.lowercase() in MANAGED_PACK_FILES

    fun isLegacyV9NeuralFileName(fileName: String): Boolean =
        fileName.lowercase() in LEGACY_V9_NEURAL_FILES.map { it.lowercase() }
}

/**
 * User-configurable `songyan-pinyin` preferences serialized to `<user_data_dir>/songyan_app_settings.yaml`.
 * Never touches `<schema_id>.custom.yaml`.
 */
@Serializable
data class SongyanPinyinSettings(
    @SerialName("scriptMode") val scriptMode: ScriptMode = ScriptMode.SIMPLIFIED,
    @SerialName("taiwanPhrases") val taiwanPhrases: Boolean = false,
    @SerialName("fullShape") val fullShape: Boolean = false,
    @SerialName("englishMixed") val englishMixed: Boolean = true,
    /** Default off (0) to keep zero OpenCC emoji overhead on the hot path until enabled. */
    @SerialName("emojiEnabled") val emojiEnabled: Boolean = false,
    @SerialName("punctuationMode") val punctuationMode: PunctuationMode = PunctuationMode.CHINESE_FULL,
    @SerialName("pairedPunctuationStyle")
    val pairedPunctuationStyle: PairedPunctuationStyle = PairedPunctuationStyle.PAIRED,
    @SerialName("quickDateTime") val quickDateTime: Boolean = true,
    @SerialName("performanceTier") val performanceTier: PerformanceTier = PerformanceTier.OFF,
    @SerialName("neuralPrediction") val neuralPrediction: Boolean = true,
    /** Optional Cantonese lexicon expansion (`dicts/songyan_yue.dict.yaml`) via `songyan_pinyin_yue`. */
    @SerialName("cantoneseLexicon") val cantoneseLexicon: Boolean = false,
) {
    /** Storage category for a downloadable artifact required by a [PerformanceTier]. */
    enum class ModelFileKind {
        GRAMMAR,
        LANGUAGE_MODEL,
        LANGUAGE_PACK,
    }

    /** One downloadable model artifact required by a [PerformanceTier]. */
    data class ModelFileSpec(
        val fileName: String,
        val url: String,
        val approxBytes: Long,
        val kind: ModelFileKind,
    ) {
        val isGrammar: Boolean get() = kind == ModelFileKind.GRAMMAR
        val isLanguageModel: Boolean get() = kind == ModelFileKind.LANGUAGE_MODEL
        val isLanguagePack: Boolean get() = kind == ModelFileKind.LANGUAGE_PACK
    }

    /**
     * Four discrete on-device model performance tiers exclusively for `songyan-pinyin`.
     * All active tiers share `songyan_gram_12m.sygr` so upgrading or downgrading between tiers
     * only downloads the missing language model file.
     */
    @Serializable
    enum class PerformanceTier(
        val id: String,
        val grammarFileName: String?,
        val grammarApproxBytes: Long,
        val neuralFileName: String?,
        val neuralApproxBytes: Long,
        val tier3Enabled: Boolean,
        val tier3OnDemand: Boolean,
        val languagePacks: List<Pair<String, Long>> = emptyList(),
    ) {
        @SerialName("off")
        OFF(
            id = "off",
            grammarFileName = null,
            grammarApproxBytes = 0L,
            neuralFileName = null,
            neuralApproxBytes = 0L,
            tier3Enabled = false,
            tier3OnDemand = false,
        ),

        @SerialName("light")
        LIGHT(
            id = "light",
            grammarFileName = SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE,
            grammarApproxBytes = SongyanPinyinPatchContract.SONGYAN_GRAM_12M_BYTES,
            neuralFileName = SongyanPinyinPatchContract.SONGYAN_LM_18M_FILE,
            neuralApproxBytes = SongyanPinyinPatchContract.SONGYAN_LM_18M_BYTES,
            tier3Enabled = true,
            tier3OnDemand = false,
        ),

        @SerialName("balance")
        BALANCE(
            id = "balance",
            grammarFileName = SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE,
            grammarApproxBytes = SongyanPinyinPatchContract.SONGYAN_GRAM_12M_BYTES,
            neuralFileName = SongyanPinyinPatchContract.SONGYAN_LM_30M_FILE,
            neuralApproxBytes = SongyanPinyinPatchContract.SONGYAN_LM_30M_BYTES,
            tier3Enabled = true,
            // Synchronous confidence-gated Tier-3: candidates settle before display so top-1 never
            // mutates under the user's thumb while typing fast.
            tier3OnDemand = false,
        ),

        @SerialName("aggressive")
        AGGRESSIVE(
            id = "aggressive",
            grammarFileName = SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE,
            grammarApproxBytes = SongyanPinyinPatchContract.SONGYAN_GRAM_12M_BYTES,
            neuralFileName = SongyanPinyinPatchContract.SONGYAN_LM_50M_FILE,
            neuralApproxBytes = SongyanPinyinPatchContract.SONGYAN_LM_50M_BYTES,
            tier3Enabled = true,
            tier3OnDemand = false,
        ),
        ;

        val sliderIndex: Int get() = ordinal

        /** Required model artifacts in download order (grammar, language model, then language packs). */
        fun requiredFiles(): List<ModelFileSpec> =
            buildList {
                grammarFileName?.let { name ->
                    add(
                        ModelFileSpec(
                            fileName = name,
                            url = SongyanPinyinPatchContract.MODEL_BASE_URL + name,
                            approxBytes = grammarApproxBytes,
                            kind = ModelFileKind.GRAMMAR,
                        ),
                    )
                }
                neuralFileName?.let { name ->
                    add(
                        ModelFileSpec(
                            fileName = name,
                            url = SongyanPinyinPatchContract.MODEL_BASE_URL + name,
                            approxBytes = neuralApproxBytes,
                            kind = ModelFileKind.LANGUAGE_MODEL,
                        ),
                    )
                }
                for ((packName, approxBytes) in languagePacks) {
                    add(
                        ModelFileSpec(
                            fileName = packName,
                            url = SongyanPinyinPatchContract.MODEL_BASE_URL + packName,
                            approxBytes = approxBytes,
                            kind = ModelFileKind.LANGUAGE_PACK,
                        ),
                    )
                }
            }

        /** Required files that are not yet present in the local model store. */
        fun missingFiles(
            installedGrammarNames: Collection<String>,
            installedNeuralNames: Collection<String>,
            installedPackNames: Collection<String> = emptySet(),
        ): List<ModelFileSpec> {
            val grammarLower = installedGrammarNames.map { it.lowercase() }.toSet()
            val neuralLower = installedNeuralNames.map { it.lowercase() }.toSet()
            val packLower = installedPackNames.map { it.lowercase() }.toSet()
            return requiredFiles().filter { spec ->
                val target = spec.fileName.lowercase()
                when (spec.kind) {
                    ModelFileKind.GRAMMAR -> target !in grammarLower
                    ModelFileKind.LANGUAGE_MODEL -> target !in neuralLower
                    ModelFileKind.LANGUAGE_PACK -> target !in packLower
                }
            }
        }

        /**
         * True when a non-OFF tier is still running a superseded managed file (such as legacy v9
         * `.sylm` after a tier moves to v10 `.sybase`) or lacks any required artifact.
         */
        fun hasManagedUpgradePending(
            activeNeuralFileName: String?,
            installedGrammarNames: Collection<String>,
            installedNeuralNames: Collection<String>,
            installedPackNames: Collection<String> = emptySet(),
            targetFiles: List<ModelFileSpec> = requiredFiles(),
        ): Boolean {
            if (this == OFF) return false
            val targetNeural =
                targetFiles.firstOrNull { it.kind == ModelFileKind.LANGUAGE_MODEL }?.fileName
            if (targetNeural != null &&
                activeNeuralFileName != null &&
                !activeNeuralFileName.equals(targetNeural, ignoreCase = true) &&
                SongyanPinyinPatchContract.isManagedNeuralFileName(activeNeuralFileName)
            ) {
                return true
            }
            val grammarLower = installedGrammarNames.map { it.lowercase() }.toSet()
            val neuralLower = installedNeuralNames.map { it.lowercase() }.toSet()
            val packLower = installedPackNames.map { it.lowercase() }.toSet()
            return targetFiles.any { spec ->
                val target = spec.fileName.lowercase()
                when (spec.kind) {
                    ModelFileKind.GRAMMAR -> target !in grammarLower
                    ModelFileKind.LANGUAGE_MODEL -> target !in neuralLower
                    ModelFileKind.LANGUAGE_PACK -> target !in packLower
                }
            }
        }

        companion object {
            fun fromSliderIndex(index: Int): PerformanceTier = entries[index.coerceIn(0, entries.lastIndex)]
        }
    }

    /** Output script conversion mode matching `script_reset` (0/1/2/3) in Contract v1. */
    @Serializable
    enum class ScriptMode(
        val id: String,
        val resetValue: Int,
    ) {
        @SerialName("simplified")
        SIMPLIFIED("simplified", 0),

        @SerialName("traditional")
        TRADITIONAL("traditional", 1),

        @SerialName("traditional_tw")
        TRADITIONAL_TW("traditional_tw", 2),

        @SerialName("traditional_hk")
        TRADITIONAL_HK("traditional_hk", 3),
        ;

        companion object {
            fun fromResetValue(value: Int?): ScriptMode? = entries.firstOrNull { it.resetValue == value }
        }
    }

    /** Default Chinese vs English punctuation state (`ascii_punct_reset`). */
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
            fun fromResetValue(value: Int?): PunctuationMode? = entries.firstOrNull { it.asciiPunctReset == value }
        }
    }

    /** Half-shape paired punctuation preset (`punct_half_shape/__include`). */
    @Serializable
    enum class PairedPunctuationStyle(
        val id: String,
        val includeRef: String,
    ) {
        @SerialName("paired")
        PAIRED("paired", "songyan_symbols:/half_shape_paired"),

        @SerialName("corner")
        CORNER("corner", "songyan_symbols:/half_shape_corner"),

        @SerialName("standard")
        STANDARD("standard", "songyan_symbols:/half_shape_standard"),
        ;

        companion object {
            fun fromIncludeRef(ref: String?): PairedPunctuationStyle? = entries.firstOrNull { it.includeRef == ref }
        }
    }

    /** Independent feature groups for read-only `.custom.yaml` override awareness in the UI. */
    enum class FeatureGroup {
        SCRIPT_MODE,
        ENGLISH_MIXED,
        EMOJI,
        PUNCTUATION,
        QUICK_TRIGGERS,
        CANTONESE_LEXICON,
    }

    val zhTwOpenccConfig: String
        get() =
            if (taiwanPhrases) {
                SongyanPinyinPatchContract.OPENCC_TW_PHRASES
            } else {
                SongyanPinyinPatchContract.OPENCC_TW_STANDARD
            }

    fun normalized(): SongyanPinyinSettings = this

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
 * Renders and parses `<user_data_dir>/songyan_app_settings.yaml` (Contract v1) and inspects
 * `<schema_id>.custom.yaml` read-only for UI override awareness.
 *
 * Non-destructive guarantees:
 * 1. The app NEVER writes to, reformats, or modifies `<schema_id>.custom.yaml`.
 * 2. All app toggles live exclusively in `songyan_app_settings.yaml`, which `librime` compiles
 *    before `<schema_id>.custom.yaml` so user hand-edited rules always take precedence.
 */
object SongyanPinyinPatch {
    /**
     * Read-only inspection of a user's `<schema_id>.custom.yaml` to detect which feature groups
     * the user explicitly overrides. Because `librime` always applies `.custom.yaml` after
     * `songyan_app_settings.yaml`, the UI informs the user rather than claiming to override it.
     */
    fun userOwnedFeatures(customYaml: ByteArray?): Set<SongyanPinyinSettings.FeatureGroup> {
        val bytes = customYaml ?: return emptySet()
        val text = decodeUtf8(bytes) ?: return SongyanPinyinSettings.FeatureGroup.entries.toSet()
        val owned = LinkedHashSet<SongyanPinyinSettings.FeatureGroup>()
        for (line in splitLinesKeepingEmpty(text)) {
            val content = line.substringBefore('#')
            classifyUserOwnedLine(content, owned)
        }
        return owned
    }

    private fun classifyUserOwnedLine(
        content: String,
        out: MutableSet<SongyanPinyinSettings.FeatureGroup>,
    ) {
        val key = extractYamlKey(content) ?: return
        when {
            key == SongyanPinyinPatchContract.KEY_SCRIPT_RESET ||
                key == SongyanPinyinPatchContract.KEY_ZH_TW_OPENCC ||
                key == "switches/@0/reset" ||
                key == "zht" ||
                key.startsWith("zht/") ||
                key == "zh_tw" ||
                key.startsWith("zh_tw/") ||
                key == "zh_hk" ||
                key.startsWith("zh_hk/") ||
                key == "simplification" ||
                key.startsWith("simplification/") ||
                key == "traditionalization" ||
                key.startsWith("traditionalization/") ->
                out += SongyanPinyinSettings.FeatureGroup.SCRIPT_MODE
            key == SongyanPinyinPatchContract.KEY_EN_TAG ||
                key == SongyanPinyinPatchContract.KEY_EN_INITIAL_QUALITY ||
                key == "songyan_en" ||
                key.startsWith("songyan_en/") ->
                out += SongyanPinyinSettings.FeatureGroup.ENGLISH_MIXED
            key == SongyanPinyinPatchContract.KEY_EMOJI_RESET ||
                key == "emoji" ||
                key.startsWith("emoji/") ||
                key == "songyan_emoji" ||
                key.startsWith("songyan_emoji/") ->
                out += SongyanPinyinSettings.FeatureGroup.EMOJI
            key == SongyanPinyinPatchContract.KEY_FULL_SHAPE_RESET ||
                key == SongyanPinyinPatchContract.KEY_ASCII_PUNCT_RESET ||
                key == SongyanPinyinPatchContract.KEY_PUNCT_HALF_SHAPE ||
                key.startsWith("${SongyanPinyinPatchContract.KEY_PUNCT_HALF_SHAPE}/") ||
                key == "punctuator" ||
                key.startsWith("punctuator/") ->
                out += SongyanPinyinSettings.FeatureGroup.PUNCTUATION
            key == SongyanPinyinPatchContract.KEY_DATE_ENABLED ||
                key == "songyan_date" ||
                key.startsWith("songyan_date/") ->
                out += SongyanPinyinSettings.FeatureGroup.QUICK_TRIGGERS
            key == SongyanPinyinPatchContract.KEY_TRANSLATOR_PATCH ||
                key.startsWith("${SongyanPinyinPatchContract.KEY_TRANSLATOR_PATCH}/") ||
                key == "translator/dictionary" ->
                out += SongyanPinyinSettings.FeatureGroup.CANTONESE_LEXICON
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
     * Renders `<user_data_dir>/songyan_app_settings.yaml` matching Schema Settings Contract v1
     * verbatim. Output is deterministic so deploy overlay digests remain stable.
     */
    fun renderSettingsYaml(settings: SongyanPinyinSettings): String {
        val n = settings.normalized()
        val lines = mutableListOf<String>()
        lines.add("# Songyan Pinyin App-Managed Settings — Schema Settings Contract v1")
        lines.add("# Managed by Songyan app. Hand-edited <schema_id>.custom.yaml files are never modified.")
        lines.add("${SongyanPinyinPatchContract.KEY_VERSION}: ${SongyanPinyinPatchContract.SETTINGS_VERSION}")
        lines.add("${SongyanPinyinPatchContract.KEY_SCRIPT_RESET}: ${n.scriptMode.resetValue}")
        lines.add("${SongyanPinyinPatchContract.KEY_ZH_TW_OPENCC}: ${n.zhTwOpenccConfig}")
        lines.add("${SongyanPinyinPatchContract.KEY_FULL_SHAPE_RESET}: ${if (n.fullShape) 1 else 0}")
        lines.add("${SongyanPinyinPatchContract.KEY_ASCII_PUNCT_RESET}: ${n.punctuationMode.asciiPunctReset}")
        lines.add("${SongyanPinyinPatchContract.KEY_PUNCT_HALF_SHAPE}:")
        lines.add("  __include: ${n.pairedPunctuationStyle.includeRef}")
        lines.add("${SongyanPinyinPatchContract.KEY_EMOJI_RESET}: ${if (n.emojiEnabled) 1 else 0}")
        lines.add(
            "${SongyanPinyinPatchContract.KEY_EN_TAG}: " +
                if (n.englishMixed) {
                    SongyanPinyinPatchContract.EN_TAG_ENABLED
                } else {
                    SongyanPinyinPatchContract.EN_TAG_DISABLED
                },
        )
        lines.add(
            "${SongyanPinyinPatchContract.KEY_EN_INITIAL_QUALITY}: " +
                "${SongyanPinyinPatchContract.EN_INITIAL_QUALITY_DEFAULT}",
        )
        lines.add("${SongyanPinyinPatchContract.KEY_DATE_ENABLED}: ${n.quickDateTime}")
        lines.add("${SongyanPinyinPatchContract.KEY_FUZZY_ALGEBRA}:")
        lines.add("  __include: ${SongyanPinyinPatchContract.FUZZY_EMPTY_INCLUDE}")
        lines.add("  __patch: []")
        lines.add("songyan_grammar:")
        lines.add("  edge_penalty: ${SongyanPinyinPatchContract.GRAMMAR_EDGE_PENALTY}")
        lines.add("  no_model_edge_penalty: ${SongyanPinyinPatchContract.GRAMMAR_NO_MODEL_EDGE_PENALTY}")
        lines.add("  max_homophones: ${SongyanPinyinPatchContract.GRAMMAR_MAX_HOMOPHONES}")
        lines.add("songyan_lm:")
        lines.add("  sentence_prior_weight: ${SongyanPinyinPatchContract.LM_SENTENCE_PRIOR_WEIGHT}")
        lines.add("  tier3: ${n.performanceTier.tier3Enabled}")
        lines.add("  tier3_on_demand: ${n.performanceTier.tier3OnDemand}")
        if (n.cantoneseLexicon) {
            lines.add("${SongyanPinyinPatchContract.KEY_TRANSLATOR_PATCH}:")
            lines.add(
                "  ${SongyanPinyinPatchContract.KEY_DICTIONARY}: ${SongyanPinyinPatchContract.DICTIONARY_CANTONESE}",
            )
        } else {
            lines.add("${SongyanPinyinPatchContract.KEY_TRANSLATOR_PATCH}: {}")
        }
        return lines.joinToString("\n") + "\n"
    }

    /** Parses a Contract v1 `songyan_app_settings.yaml` document back into [SongyanPinyinSettings]. */
    fun parseSettingsYaml(text: String): SongyanPinyinSettings? {
        val root =
            try {
                BoundedYaml.load(text).asStringMap()
            } catch (_: Exception) {
                return null
            } ?: return null
        val version = (root[SongyanPinyinPatchContract.KEY_VERSION] as? Number)?.toInt() ?: return null
        if (version != SongyanPinyinPatchContract.SETTINGS_VERSION) return null
        val scriptMode =
            SongyanPinyinSettings.ScriptMode.fromResetValue(
                (root[SongyanPinyinPatchContract.KEY_SCRIPT_RESET] as? Number)?.toInt(),
            ) ?: SongyanPinyinSettings.ScriptMode.SIMPLIFIED
        val taiwanPhrases =
            (root[SongyanPinyinPatchContract.KEY_ZH_TW_OPENCC] as? String) ==
                SongyanPinyinPatchContract.OPENCC_TW_PHRASES
        val fullShape = ((root[SongyanPinyinPatchContract.KEY_FULL_SHAPE_RESET] as? Number)?.toInt() ?: 0) != 0
        val punctuationMode =
            SongyanPinyinSettings.PunctuationMode.fromResetValue(
                (root[SongyanPinyinPatchContract.KEY_ASCII_PUNCT_RESET] as? Number)?.toInt(),
            ) ?: SongyanPinyinSettings.PunctuationMode.CHINESE_FULL
        val punctInclude =
            root[SongyanPinyinPatchContract.KEY_PUNCT_HALF_SHAPE].asStringMap()?.get("__include") as? String
        val pairedStyle =
            SongyanPinyinSettings.PairedPunctuationStyle.fromIncludeRef(punctInclude)
                ?: SongyanPinyinSettings.PairedPunctuationStyle.PAIRED
        val emojiEnabled = ((root[SongyanPinyinPatchContract.KEY_EMOJI_RESET] as? Number)?.toInt() ?: 0) != 0
        val englishMixed =
            (root[SongyanPinyinPatchContract.KEY_EN_TAG] as? String) !=
                SongyanPinyinPatchContract.EN_TAG_DISABLED
        val quickDateTime = root[SongyanPinyinPatchContract.KEY_DATE_ENABLED] as? Boolean ?: true
        val cantoneseLexicon =
            (
                root[SongyanPinyinPatchContract.KEY_TRANSLATOR_PATCH]
                    .asStringMap()
                    ?.get(SongyanPinyinPatchContract.KEY_DICTIONARY) as? String
            ) == SongyanPinyinPatchContract.DICTIONARY_CANTONESE
        return SongyanPinyinSettings(
            scriptMode = scriptMode,
            taiwanPhrases = taiwanPhrases,
            fullShape = fullShape,
            englishMixed = englishMixed,
            emojiEnabled = emojiEnabled,
            punctuationMode = punctuationMode,
            pairedPunctuationStyle = pairedStyle,
            quickDateTime = quickDateTime,
            cantoneseLexicon = cantoneseLexicon,
        ).normalized()
    }

    /**
     * Applies [settings] non-destructively to an in-memory file map for a `songyan-pinyin` package:
     * writes ONLY `songyan_app_settings.yaml` and leaves every `<schema_id>.custom.yaml` untouched.
     */
    fun applyToFiles(
        existingFiles: Map<String, ByteArray>,
        settings: SongyanPinyinSettings,
        schemaIds: Collection<String>,
    ): Map<String, ByteArray> {
        if (!SongyanPinyinScheme.isSongyanPinyin(schemaIds)) return existingFiles
        val updated = LinkedHashMap(existingFiles)
        updated[SongyanPinyinScheme.SETTINGS_FILE_NAME] = renderSettingsYaml(settings).toByteArray(Charsets.UTF_8)
        return updated
    }
}
