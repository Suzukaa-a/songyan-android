package app.songyan.ime.packages

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The files a Rime source tree needs, found the way librime resolves them. Ported from the iOS
 * `SchemeSourceCheck.missingDependencies`: a scheme that deploys with a missing dependency only
 * fails at runtime (no candidates, a crashed Lua component), so imports check the closure first.
 *
 * [read] returns a file's bytes, or null when the tree has no such file; only YAML, Lua and
 * OpenCC JSON files are ever read, and each is already bounded by the import budget.
 */
internal class SchemeSourceDependencies(
    private val paths: Set<String>,
    private val cache: MutableMap<String, ParseResult> = HashMap(),
    private val read: (String) -> ByteArray?,
) {
    /** Thrown when a dependency path itself is unsafe or a config cannot be read as UTF-8 / YAML. */
    class Invalid(
        val path: String,
        val encoding: Boolean,
        message: String,
    ) : Exception(message)

    internal sealed interface ParseResult {
        data object Missing : ParseResult

        class Parsed(
            val file: ParsedFile,
        ) : ParseResult

        class Failed(
            val error: Invalid,
        ) : ParseResult
    }

    internal sealed interface DefaultSchemaListState {
        data object NotAMap : DefaultSchemaListState

        data object NoList : DefaultSchemaListState

        class Ids(
            val ids: List<String>?,
        ) : DefaultSchemaListState
    }

    internal sealed interface CustomSchemaListPatch {
        data object Unknown : CustomSchemaListPatch

        data object KeepOriginal : CustomSchemaListPatch

        class Replace(
            val ids: List<String>?,
        ) : CustomSchemaListPatch
    }

    internal class ParsedFile(
        val required: List<String> = emptyList(),
        val conditionalIncludes: List<String> = emptyList(),
        val optional: List<String> = emptyList(),
        val lookups: List<String> = emptyList(),
        val relaxedDictionaries: List<String> = emptyList(),
        val luaModules: List<String> = emptyList(),
        val defaultSchemaList: DefaultSchemaListState = DefaultSchemaListState.NotAMap,
        val customSchemaListPatch: CustomSchemaListPatch = CustomSchemaListPatch.Unknown,
        val customLeavesEngineAlone: Boolean = false,
    )

    /**
     * Schema ids the source enables through `default.yaml` (with a literal `default.custom.yaml`
     * replacement applied), or null when the list cannot be read literally.
     */
    fun listedSchemaIds(): List<String>? {
        if (DEFAULT_CONFIG !in paths) return null
        val defaultFile =
            when (val result = parseFile(DEFAULT_CONFIG)) {
                ParseResult.Missing -> return null
                is ParseResult.Failed -> throw result.error
                is ParseResult.Parsed -> result.file
            }
        val baseIds =
            when (val state = defaultFile.defaultSchemaList) {
                DefaultSchemaListState.NotAMap -> return null
                DefaultSchemaListState.NoList -> null
                is DefaultSchemaListState.Ids -> state.ids
            }
        if (DEFAULT_CUSTOM !in paths) return baseIds
        val customPatch =
            when (val result = parseFile(DEFAULT_CUSTOM)) {
                ParseResult.Missing -> return baseIds
                is ParseResult.Failed -> CustomSchemaListPatch.Unknown
                is ParseResult.Parsed -> result.file.customSchemaListPatch
            }
        return when (customPatch) {
            CustomSchemaListPatch.Unknown -> null
            CustomSchemaListPatch.KeepOriginal -> baseIds
            is CustomSchemaListPatch.Replace -> customPatch.ids
        }
    }

    /**
     * What the tree lacks. [missing] stops the import; [optional] does not: files reached only
     * through a schema's `dependencies` or a reverse-lookup dictionary (librime builds the lookup
     * when present, and its translator yields nothing when not), or a dictionary's
     * `use_preset_vocabulary`. librime deploys the input method without them and only that lookup,
     * or the preset vocabulary, is absent; packages such as 薄荷, 白霜 and rime-wubi rely on the
     * shared `luna_pinyin`, `pinyin_simp` and `essay` that a desktop Rime installs. [direct] are
     * the [optional] paths the package's own files name (not those of a lookup's own lookup), and
     * [lookups] the ones of them a reverse lookup needs.
     */
    class Closure(
        val missing: List<String>,
        val optional: List<String>,
        val direct: List<String> = optional,
        val lookups: List<String> = emptyList(),
    )

    /** Every referenced path the tree does not contain and the import cannot go without, sorted. */
    fun missing(): List<String> = closure().missing

    fun closure(): Closure {
        val missing = sortedSetOf<String>()
        val optional = sortedSetOf<String>()
        val lookups = sortedSetOf<String>()
        val softPending = ArrayList<String>()
        var selected: Set<String>? = null
        val listed = listedSchemaIds()
        if (listed != null) {
            val present = listed.filter { (it + SCHEMA_SUFFIX) in paths }.toSet()
            listed.filter { it !in present }.forEach { missing += it + SCHEMA_SUFFIX }
            if (present.isNotEmpty()) selected = present
        }
        val pending =
            ArrayList(
                paths.filter { path ->
                    val chosen = selected
                    if (chosen != null) {
                        if (path.endsWith(SCHEMA_SUFFIX)) return@filter path.removeSuffix(SCHEMA_SUFFIX) in chosen
                        if (path.endsWith(DICTIONARY_SUFFIX)) return@filter false
                        if (path.startsWith("lua/")) return@filter false
                    }
                    (path.endsWith(".yaml") && !path.contains('/')) ||
                        path == RIME_LUA ||
                        (path.startsWith("lua/") && path.endsWith(".lua")) ||
                        (path.startsWith("opencc/") && path.endsWith(".json"))
                },
            )
        val visited = HashSet<String>()
        var soft = false

        fun require(name: String) {
            if (!SchemeSourceCheck.safe(name)) throw Invalid(name, false, "unsafe dependency path: $name")
            if (name !in paths) {
                // A compiled-only package has no dictionary header or import_tables to traverse.
                if (name.endsWith(DICTIONARY_SUFFIX) &&
                    "build/${name.removeSuffix(DICTIONARY_SUFFIX)}.table.bin" in paths
                ) {
                    return
                }
                if (soft) optional += name else missing += name
            } else if (name !in visited) {
                pending += name
            }
        }

        fun requireSoft(name: String) {
            if (soft) {
                require(name)
            } else {
                if (!SchemeSourceCheck.safe(name)) throw Invalid(name, false, "unsafe dependency path: $name")
                softPending += name
            }
        }

        fun requireLookup(name: String) {
            // librime builds a lookup's dependencies one level deep; a lookup's own lookup is never built.
            if (!soft) lookups += name
            requireSoft(name)
        }

        fun requireModule(module: String) {
            val base = "lua/" + module.replace('.', '/')
            val path =
                when {
                    "$base.lua" in paths -> "$base.lua"
                    "$base/init.lua" in paths -> "$base/init.lua"
                    else -> "$base.lua"
                }
            require(path)
        }

        while (true) {
            if (pending.isEmpty()) {
                // The required closure is complete; what only the optional edges reach comes after it.
                if (soft || softPending.isEmpty()) break
                soft = true
                softPending.forEach(::require)
                continue
            }
            val path = pending.removeAt(pending.size - 1)
            if (!visited.add(path)) continue
            val parsed =
                when (val result = parseFile(path)) {
                    ParseResult.Missing -> continue
                    is ParseResult.Failed -> throw result.error
                    is ParseResult.Parsed -> result.file
                }
            parsed.required.forEach(::require)
            for (file in parsed.conditionalIncludes) {
                if (file in paths) require(file)
            }
            parsed.optional.forEach(::requireSoft)
            parsed.lookups.forEach(::requireLookup)
            if (parsed.relaxedDictionaries.isNotEmpty()) {
                val relaxedActive = customAllowsRelaxedDictionaries(path)
                for (dict in parsed.relaxedDictionaries) {
                    if (relaxedActive) requireSoft(dict) else require(dict)
                }
            }
            parsed.luaModules.forEach(::requireModule)
        }
        val absent = optional - missing
        val direct = absent.filter { it in softPending }
        return Closure(missing.toList(), absent.toList(), direct, lookups.filter { it in absent })
    }

    private fun parseFile(path: String): ParseResult =
        cache.getOrPut(path) {
            val data = read(path) ?: return@getOrPut ParseResult.Missing
            val yaml = path.endsWith(".yaml")
            val lua = path == RIME_LUA || (path.startsWith("lua/") && path.endsWith(".lua"))
            val opencc = path.startsWith("opencc/") && path.endsWith(".json")
            if (!yaml && !lua && !opencc) return@getOrPut ParseResult.Parsed(ParsedFile())
            val text =
                decodeUtf8(data)
                    ?: return@getOrPut ParseResult.Failed(Invalid(path, true, "$path is not UTF-8"))
            try {
                ParseResult.Parsed(
                    when {
                        yaml -> parseYamlFile(path, text)
                        lua ->
                            ParsedFile(
                                luaModules = LuaRequireScanner.modules(text).filter { it !in LUA_STANDARD_MODULES },
                            )
                        else -> {
                            val element =
                                try {
                                    Json.parseToJsonElement(text)
                                } catch (error: Exception) {
                                    throw Invalid(path, false, "$path is not JSON: ${error.message}")
                                }
                            val required = ArrayList<String>()
                            openccFiles(element) { required += "opencc/$it" }
                            ParsedFile(required = required)
                        }
                    },
                )
            } catch (error: Invalid) {
                ParseResult.Failed(error)
            }
        }

    private fun parseYamlFile(
        path: String,
        text: String,
    ): ParsedFile {
        val source = if (path.endsWith(DICTIONARY_SUFFIX)) dictionaryHeader(text) else text
        val root = parseYaml(path, source)
        val required = ArrayList<String>()
        val conditionalIncludes = ArrayList<String>()
        val optional = ArrayList<String>()
        val lookups = ArrayList<String>()
        val relaxedDictionaries = ArrayList<String>()
        val luaModules = ArrayList<String>()

        if (root != null) {
            visitConfig(
                root = root,
                relaxed = candidateRelaxedDictionaryNamespaces(path, root),
                lookup = lookupNamespaces(path, root),
                require = { required += it },
                requireConditional = { conditionalIncludes += it },
                requireOptional = { optional += it },
                requireLookup = { lookups += it },
                requireRelaxed = { relaxedDictionaries += it },
            )
            luaReferences(
                root = root,
                require = { required += it },
                requireModule = { luaModules += it },
            )
        }

        val rootMap = root.asStringMap()
        val defaultSchemaList =
            if (path == DEFAULT_CONFIG) {
                if (rootMap == null) {
                    DefaultSchemaListState.NotAMap
                } else {
                    val list = rootMap["schema_list"] as? List<*>
                    if (list == null) {
                        DefaultSchemaListState.NoList
                    } else {
                        DefaultSchemaListState.Ids(extractSchemaIds(list))
                    }
                }
            } else {
                DefaultSchemaListState.NotAMap
            }

        val customSchemaListPatch =
            if (path == DEFAULT_CUSTOM) {
                extractCustomSchemaListPatch(rootMap)
            } else {
                CustomSchemaListPatch.Unknown
            }

        val customLeavesEngineAlone =
            if (path.endsWith(".custom.yaml")) {
                if (text.isBlank()) {
                    true
                } else {
                    (root as? Map<*, *>)?.let(::customPatchLeavesEngineAlone) == true
                }
            } else {
                false
            }

        return ParsedFile(
            required = required,
            conditionalIncludes = conditionalIncludes,
            optional = optional,
            lookups = lookups,
            relaxedDictionaries = relaxedDictionaries,
            luaModules = luaModules,
            defaultSchemaList = defaultSchemaList,
            customSchemaListPatch = customSchemaListPatch,
            customLeavesEngineAlone = customLeavesEngineAlone,
        )
    }

    private fun extractSchemaIds(list: List<*>): List<String>? {
        val ids = list.map { (it as? Map<*, *>)?.get("schema") as? String ?: return null }
        return ids.distinct()
    }

    private fun extractCustomSchemaListPatch(custom: Map<String, Any?>?): CustomSchemaListPatch {
        val patch = custom?.get("patch").asStringMap()
        val patches = custom?.get("__patch") as? List<*>
        return when {
            patch != null && custom?.get("__patch") == null && patch["schema_list"] is List<*> ->
                CustomSchemaListPatch.Replace(extractSchemaIds(patch["schema_list"] as List<*>))

            custom != null &&
                custom["patch"] == null &&
                patches != null &&
                patches.all {
                    (it as? Map<*, *>)?.let { item -> item.size == 1 && item["patch/+"] is Map<*, *> } == true
                } -> {
                var replaced: List<*>? = null
                for (item in patches) {
                    val replacement = ((item as Map<*, *>)["patch/+"] as Map<*, *>)["schema_list"]
                    if (replacement is List<*>) replaced = replacement
                }
                if (replaced != null) {
                    CustomSchemaListPatch.Replace(extractSchemaIds(replaced))
                } else {
                    CustomSchemaListPatch.KeepOriginal
                }
            }

            else -> CustomSchemaListPatch.Unknown
        }
    }

    private fun customAllowsRelaxedDictionaries(schemaPath: String): Boolean {
        if (!schemaPath.endsWith(SCHEMA_SUFFIX)) return false
        val customPath = schemaPath.removeSuffix(SCHEMA_SUFFIX) + ".custom.yaml"
        if (customPath !in paths) return true
        return when (val result = parseFile(customPath)) {
            ParseResult.Missing -> false
            is ParseResult.Failed -> if (result.error.encoding) false else throw result.error
            is ParseResult.Parsed -> result.file.customLeavesEngineAlone
        }
    }

    private fun parseYaml(
        path: String,
        text: String,
    ): Any? =
        try {
            BoundedYaml.load(text)
        } catch (error: Exception) {
            throw Invalid(path, false, "$path: ${error.message ?: "YAML error"}")
        }

    private fun visitConfig(
        root: Any?,
        relaxed: Set<String>,
        lookup: Set<String>,
        require: (String) -> Unit,
        requireConditional: (String) -> Unit,
        requireOptional: (String) -> Unit,
        requireLookup: (String) -> Unit,
        requireRelaxed: (String) -> Unit,
    ) {
        var budget = MAX_NODES
        val stack = ArrayDeque<Pair<Any?, String?>>()
        stack.addLast(root to null)
        while (stack.isNotEmpty()) {
            if (--budget < 0) throw Invalid("", false, "too many YAML nodes")
            val (node, top) = stack.removeLast()
            when (node) {
                is Map<*, *> -> {
                    for ((key, value) in node) {
                        val childTop = top ?: (key as? String) ?: ""
                        when (key) {
                            "__include" -> reference(value, require, requireConditional)
                            "__patch" ->
                                if (value is List<*>) {
                                    value.forEach {
                                        reference(
                                            it,
                                            require,
                                            requireConditional,
                                        )
                                    }
                                } else {
                                    reference(value, require, requireConditional)
                                }
                            "dictionary" ->
                                scalar(value)?.let { name ->
                                    if (name.isNotEmpty()) {
                                        // A namespace no engine entry claims is never loaded natively,
                                        // so its dictionary stays optional; a claimed one stays required.
                                        if (top != null && top in lookup) {
                                            requireLookup(name + DICTIONARY_SUFFIX)
                                        } else if (top != null && top in relaxed) {
                                            requireRelaxed(name + DICTIONARY_SUFFIX)
                                        } else {
                                            require(name + DICTIONARY_SUFFIX)
                                        }
                                    }
                                }
                            "use_preset_vocabulary" -> if (value == true) requireOptional(PRESET_VOCABULARY)
                            "import_preset" -> scalar(value)?.let { if (it.isNotEmpty()) require("$it.yaml") }
                            "opencc_config" -> scalar(value)?.let { if (it.isNotEmpty()) require("opencc/$it") }
                            "import_tables" ->
                                (value as? List<*>)?.forEach { item ->
                                    scalar(item)?.takeIf { it.isNotEmpty() }?.let { require(it + DICTIONARY_SUFFIX) }
                                }
                            "dependencies" ->
                                (value as? List<*>)?.forEach { item ->
                                    scalar(
                                        item,
                                    )?.takeIf { it.isNotEmpty() }?.let { requireLookup(it + SCHEMA_SUFFIX) }
                                }
                        }
                        if (value is Map<*, *> || value is List<*>) stack.addLast(value to childTop)
                    }
                }

                is List<*> -> node.forEach { if (it is Map<*, *> || it is List<*>) stack.addLast(it to top) }
                else -> Unit
            }
        }
    }

    /** librime ConfigCompiler::CreateReference: `file:/node`, optional with a trailing `?`. */
    private fun reference(
        value: Any?,
        require: (String) -> Unit,
        requireConditional: (String) -> Unit,
    ) {
        val text = scalar(value) ?: return
        val colon = text.indexOf(':')
        if (colon <= 0) return
        val name = text.substring(0, colon)
        val file = if (name.endsWith(".yaml")) name else "$name.yaml"
        if (!SchemeSourceCheck.safe(file)) throw Invalid(file, false, "unsafe dependency path: $file")
        if (text.contains('?')) requireConditional(file) else require(file)
    }

    /** Lua components named in parsed scalars; comments often mention the legacy syntax. */
    private fun luaReferences(
        root: Any?,
        require: (String) -> Unit,
        requireModule: (String) -> Unit,
    ) {
        var budget = MAX_NODES
        val stack = ArrayDeque<Any?>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            if (--budget < 0) throw Invalid("", false, "too many YAML nodes")
            when (val node = stack.removeLast()) {
                is Map<*, *> -> node.values.forEach { stack.addLast(it) }
                is List<*> -> node.forEach { stack.addLast(it) }
                is String -> {
                    LUA_MODULE_COMPONENT.find(node)?.let { requireModule(it.groupValues[1]) }
                    if (LUA_GLOBAL_COMPONENT.containsMatchIn(node)) require(RIME_LUA)
                }
                else -> Unit
            }
        }
    }

    private fun openccFiles(
        element: JsonElement,
        require: (String) -> Unit,
    ) {
        when (element) {
            is JsonObject -> {
                (element["file"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let(require)
                element.values.forEach { openccFiles(it, require) }
            }
            is JsonArray -> element.forEach { openccFiles(it, require) }
            else -> Unit
        }
    }

    private fun scalar(value: Any?): String? =
        when (value) {
            null, is Map<*, *>, is List<*> -> null
            else -> value.toString()
        }

    /**
     * Root namespaces whose dictionary no native component can name: librime creates a Dictionary
     * with ticket.name_space + "/dictionary", and components exist only for the engine lists, so no
     * native component reads it. Empty whenever the engine block or a sibling custom file is not
     * fully literal; the caller then keeps the old closure. A Lua component that builds a native
     * translator for such a namespace at run time is not proven either way, which is why the edge is
     * optional and still reported, never ignored.
     */
    private fun candidateRelaxedDictionaryNamespaces(
        schemaPath: String,
        root: Any?,
    ): Set<String> {
        if (!schemaPath.endsWith(SCHEMA_SUFFIX)) return emptySet()
        val document = root as? Map<*, *> ?: return emptySet()
        // A missing or null engine block proves nothing about the deployed components.
        if (!document.containsKey("engine")) return emptySet()
        val engine = document["engine"] as? Map<*, *> ?: return emptySet()
        // Only literal lists can be read: a directive composes an engine this checker cannot see.
        for (key in engine.keys) {
            val name = key as? String ?: return emptySet()
            if (name.startsWith("__")) return emptySet()
        }
        val active = RESERVED_SECTIONS.toMutableSet()
        for ((kind, key) in ENGINE_LISTS) {
            if (!engine.containsKey(key)) continue
            val list = engine[key] as? List<*> ?: return emptySet()
            for (item in list) {
                val name = scalar(item) ?: return emptySet()
                val at = name.indexOf('@')
                val klass = if (at < 0) name else name.substring(0, at)
                // Lua components name no config namespace of their own; a native translator they
                // build at run time stays an optional lookup, never a proven one.
                if (klass.startsWith("lua_")) continue
                // A class this checker cannot interpret may remap its config namespace.
                if (klass !in KNOWN_ENGINE_COMPONENTS) return emptySet()
                if (at < 0) {
                    active += kind
                    COMPONENT_SECTIONS[klass]?.let { active += it }
                } else {
                    val namespace = name.substring(at + 1)
                    if (namespace.isEmpty() || namespace.startsWith("*")) return emptySet()
                    active += namespace
                }
            }
        }
        return document.keys.mapNotNull { it as? String }.toSet() - active
    }

    /**
     * Root sections only a reverse lookup reads: `reverse_lookup` and the `@name` of a
     * reverse_lookup_translator or reverse_lookup_filter. librime builds the lookup when its
     * dictionary is there and the lookup yields nothing when it is not; the input method itself is
     * unaffected. A section another component also names (a translator reading the same namespace)
     * stays strict.
     */
    private fun lookupNamespaces(
        schemaPath: String,
        root: Any?,
    ): Set<String> {
        if (!schemaPath.endsWith(SCHEMA_SUFFIX)) return emptySet()
        val document = root as? Map<*, *> ?: return emptySet()
        val lookups = mutableSetOf(REVERSE_LOOKUP)
        val claimed = mutableSetOf("translator")
        val engine = document["engine"] as? Map<*, *>
        for ((_, key) in ENGINE_LISTS) {
            for (item in engine?.get(key) as? List<*> ?: continue) {
                val name = scalar(item) ?: continue
                val at = name.indexOf('@')
                val klass = if (at < 0) name else name.substring(0, at)
                val namespace = if (at < 0) null else name.substring(at + 1)
                if (klass in LOOKUP_COMPONENTS) {
                    namespace?.let { lookups += it }
                } else if (namespace != null) {
                    claimed += namespace
                }
            }
        }
        return lookups - claimed
    }

    /** Only a literal patch that leaves engine alone keeps a custom file's effect provable. */
    private fun customPatchLeavesEngineAlone(root: Map<*, *>): Boolean {
        for ((key, value) in root) {
            when (key) {
                "patch" -> {
                    val patch = value as? Map<*, *> ?: return false
                    if (!patchKeysLeaveEngineAlone(patch)) return false
                }
                "__patch" -> {
                    // plume-style list of patch entries; only fully literal maps are modelable.
                    val list = value as? List<*> ?: return false
                    for (item in list) {
                        val entry = item as? Map<*, *> ?: return false
                        if (entry.size != 1) return false
                        val patch = entry["patch/+"] as? Map<*, *> ?: return false
                        if (!patchKeysLeaveEngineAlone(patch)) return false
                    }
                }
                else -> if ((key as? String)?.startsWith("__") == true) return false
            }
        }
        return true
    }

    private fun patchKeysLeaveEngineAlone(patch: Map<*, *>): Boolean {
        var budget = MAX_NODES
        val stack = ArrayDeque<Any?>()
        stack.addLast(patch)
        while (stack.isNotEmpty()) {
            if (--budget < 0) return false
            when (val node = stack.removeLast()) {
                is Map<*, *> ->
                    for ((key, value) in node) {
                        val name = key as? String ?: return false
                        if (name.startsWith("__")) return false
                        if (name == "engine" ||
                            name.startsWith("engine/") ||
                            name.split('/').contains("engine")
                        ) {
                            return false
                        }
                        if (value is Map<*, *> || value is List<*>) stack.addLast(value)
                    }

                is List<*> -> node.forEach { if (it is Map<*, *> || it is List<*>) stack.addLast(it) }
                else -> Unit
            }
        }
        return true
    }

    companion object {
        const val SCHEMA_SUFFIX = ".schema.yaml"
        const val DICTIONARY_SUFFIX = ".dict.yaml"
        const val DEFAULT_CONFIG = "default.yaml"
        const val DEFAULT_CUSTOM = "default.custom.yaml"
        private const val RIME_LUA = "rime.lua"
        private const val REVERSE_LOOKUP = "reverse_lookup"
        private val LOOKUP_COMPONENTS = setOf("reverse_lookup_translator", "reverse_lookup_filter")
        private const val PRESET_VOCABULARY = "essay.txt"
        private const val MAX_NODES = 4_000_000
        private val LUA_STANDARD_MODULES = setOf("math", "string", "table", "utf8", "rime")
        private val LUA_MODULE_COMPONENT =
            Regex("""^lua_(?:processor|translator|filter|segmentor)@\*([A-Za-z0-9_./-]+)""")
        private val LUA_GLOBAL_COMPONENT =
            Regex("""^lua_(?:processor|translator|filter|segmentor)@(?!\*)([A-Za-z0-9_]+)""")
        private val HEADER_END = Regex("""(?m)^\.\.\.[ \t]*(?:#[^\r\n]*)?\r?$""")

        /** kind of an engine list to the config section a component of that kind reads. */
        private val ENGINE_LISTS =
            listOf(
                "processor" to "processors",
                "segmentor" to "segmentors",
                "translator" to "translators",
                "filter" to "filters",
            )

        /**
         * Engine component classes this checker can reason about. A class outside this set may remap
         * its config namespace the way reverse_lookup_translator does, so nothing is relaxed for a
         * schema mounting one. Keep in sync with the pinned librime / librime-lua build.
         */
        private val KNOWN_ENGINE_COMPONENTS =
            setOf(
                "abc_segmentor",
                "affix_segmentor",
                "ascii_composer",
                "ascii_segmentor",
                "charset_filter",
                "chord_composer",
                "cjk_minifier",
                "echo_translator",
                "express_editor",
                "fallback_segmentor",
                "fluency_editor",
                "fluid_editor",
                "grammar",
                "history_translator",
                "key_binder",
                "lua_filter",
                "lua_processor",
                "lua_segmentor",
                "lua_translator",
                "matcher",
                "navigator",
                "predict_translator",
                "predictor",
                "punct_segmentor",
                "punct_translator",
                "punctuator",
                "recognizer",
                "reverse_lookup_filter",
                "reverse_lookup_translator",
                "schema_list_translator",
                "script_translator",
                "selector",
                "shape_formatter",
                "shape_processor",
                "simplifier",
                "single_char_filter",
                "speller",
                "switch_translator",
                "t9_processor",
                "table_translator",
                "uniquifier",
            )

        /**
         * Root config sections a native component reads without an alias, or that this checker must
         * keep strict: translator/dictionary is what deployment compiles, whatever the engine says.
         */
        private val RESERVED_SECTIONS =
            setOf(
                "schema",
                "engine",
                "switches",
                "speller",
                "punctuator",
                "recognizer",
                "key_binder",
                "editor",
                "menu",
                "style",
                "translator",
                "reverse_lookup",
                "history",
                "simplifier",
                "var",
                "__build_info",
            )

        /** A gear constructed without an alias reads its own section instead of the component kind. */
        private val COMPONENT_SECTIONS =
            mapOf(
                "history_translator" to "history",
                "matcher" to "recognizer",
                "recognizer" to "recognizer",
                "reverse_lookup_filter" to "reverse_lookup",
                "reverse_lookup_translator" to "reverse_lookup",
                "simplifier" to "simplifier",
            )

        /** Dictionary rows after the YAML document terminator are tabular text, not YAML. */
        fun dictionaryHeader(text: String): String =
            HEADER_END.find(text)?.let { text.substring(0, it.range.first) } ?: text

        /** macOS Finder / Archive Utility artifacts: `__MACOSX/` trees, `._*` AppleDouble, `.DS_Store`. */
        fun isFinderMetadata(path: String): Boolean {
            val components = path.split('/').filter { it.isNotEmpty() }
            val first = components.firstOrNull() ?: return false
            val last = components.last()
            return first == "__MACOSX" || last.startsWith("._") || last == ".DS_Store"
        }
    }
}
