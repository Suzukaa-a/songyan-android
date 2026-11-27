package app.songyan.ime.packages

import app.songyan.ime.keyboard.engine.SchemaKeyProfile
import app.songyan.ime.keyboard.engine.SchemaKeyProfile.Kind
import java.io.File

/**
 * Reads a [SchemaKeyProfile] from a compiled schema: the speller's alphabet, initials and
 * delimiter, the prefixes and suffixes of its translators, and the literal heads of the recognizer
 * patterns that route input to one of them. The primary translator, as in [CompactSchemaAdapter],
 * decides the kind.
 */
object SchemaKeyProfiles {
    private const val DEFAULT_ALPHABET = "abcdefghijklmnopqrstuvwxyz"
    private const val DEFAULT_DELIMITER = " '"
    private const val MAX_STROKES = 5

    /** Bumped whenever the rule that sorts codes into required and optional changes. */
    private const val OPTIONAL_REVISION = 3

    /** Never throws: a schema that cannot be read has an unknown profile. */
    fun compute(compiledSchema: String): SchemaKeyProfile {
        val root = YamsYaml.loadMap(compiledSchema) ?: return UNKNOWN
        val engine = root["engine"].asStringMap() ?: return UNKNOWN
        val processors = engine["processors"].asStringList().orEmpty()
        val translators = engine["translators"].asStringList().orEmpty()
        if ("speller" !in processors) return UNKNOWN
        val primary = CompactSchemaAdapter.primaryProducer(translators) ?: return UNKNOWN

        val speller = root["speller"].asStringMap().orEmpty()
        val alphabet = (speller["alphabet"] as? String) ?: DEFAULT_ALPHABET
        val codes = LinkedHashSet<String>()

        fun add(text: String?) {
            text?.codePoints()?.forEach { if (it != ' '.code) codes += String(Character.toChars(it)) }
        }
        add(alphabet)
        add(speller["initials"] as? String)
        // A symbol no spelling rule writes is no part of the spelling (rime-ice's backtick only opens the
        // auxiliary filter), and one a derive rule drops again (wanxiang's tone digits) can be left out,
        // so a board may go without either. With no rules to read, none is known.
        val rules = speller["algebra"].asStringList().orEmpty().mapNotNull(::parseRule)
        val required =
            if (rules.isEmpty()) codes.toSet() else codes.filter { it[0].isLetter() || spells(it, rules) }.toSet()
        add((speller["delimiter"] as? String) ?: DEFAULT_DELIMITER)

        val namespaces = namespacesOf(translators)
        for ((namespace, _) in namespaces) {
            val section = root[namespace].asStringMap() ?: continue
            add(section["prefix"] as? String)
            add(section["suffix"] as? String)
        }
        val tags = HashSet<String>()
        for ((namespace, defaultTag) in namespaces) {
            tags += (root[namespace].asStringMap()?.get("tag") as? String) ?: defaultTag
        }
        tags +=
            root["abc_segmentor"]
                .asStringMap()
                ?.get("extra_tags")
                .asStringList()
                .orEmpty()
        val patterns =
            root["recognizer"]
                .asStringMap()
                ?.get("patterns")
                .asStringMap()
                .orEmpty()
        for ((tag, pattern) in patterns) {
            if (tag in tags && pattern is String) add(literalHead(pattern))
        }

        if (primary.klass == CompactSchemaAdapter.ProducerClass.SCRIPT) {
            return SchemaKeyProfile(
                Kind.SYLLABIC,
                codes.toList(),
                optionalCodes = codes.filter { it !in required },
                optionalRevision = OPTIONAL_REVISION,
            )
        }
        val strokes = strokeCaptions(root[primary.namespace].asStringMap(), alphabet)
        if (strokes.isEmpty()) {
            return SchemaKeyProfile(
                Kind.SHAPE_CODE,
                codes.toList(),
                optionalCodes = codes.filter { it !in required },
                optionalRevision = OPTIONAL_REVISION,
            )
        }
        val strokeCodes = strokes.map { it.code }
        val rest = codes.filter { it !in strokeCodes && !it[0].isLetter() }
        val all = strokeCodes + rest
        return SchemaKeyProfile(
            Kind.STROKES,
            all,
            strokes,
            optionalCodes = all.filter { it !in required },
            optionalRevision = OPTIONAL_REVISION,
        )
    }

    /** The profiles of every `<id>.schema.yaml` in [buildDir] that [ids] names; unreadable ones are unknown. */
    fun computeAll(
        buildDir: File,
        ids: Collection<String>,
    ): Map<String, SchemaKeyProfile> =
        ids.associateWith { id ->
            val file = File(buildDir, "$id.schema.yaml")
            val text =
                if (file.isFile &&
                    file.length() <= RecipeResourceBudget.SOURCE_FILE
                ) {
                    runCatching { file.readText() }.getOrNull()
                } else {
                    null
                }
            if (text == null) UNKNOWN else compute(text)
        }

    /**
     * The profiles of [ids] in [buildDir]: the ones the deployment wrote, and for a build published
     * before profiles existed (or a schema the file lacks) the ones computed from its compiled
     * schema. Reads the disk; call off the main thread.
     */
    fun read(
        buildDir: File,
        ids: Collection<String>,
    ): Map<String, SchemaKeyProfile> {
        val file = File(buildDir, SchemaKeyProfile.FILE_NAME)
        val written =
            if (file.isFile && file.length() <= MAX_FILE_BYTES) {
                runCatching { SchemaKeyProfile.decode(file.readText()) }.getOrNull().orEmpty()
            } else {
                emptyMap()
            }
        // A profile written before the optional codes were told apart, or by an older rule for telling
        // them apart, is read again from the schema.
        val current =
            written.filter { (id, profile) ->
                id in ids &&
                    (profile.optionalRevision == OPTIONAL_REVISION || profile.kind == Kind.UNKNOWN)
            }
        val computed =
            computeAll(buildDir, ids.filter { it !in current }).mapValues { (id, profile) ->
                profile.copy(language = written[id]?.language)
            }
        return current + computed
    }

    /**
     * Writes the profiles of [ids] next to the compiled schemas of [buildDir]. With the package's
     * [sourceDir] the language of each primary dictionary is read into its profile as well.
     */
    fun write(
        buildDir: File,
        ids: Collection<String>,
        sourceDir: File? = null,
    ) {
        val profiles = computeAll(buildDir, ids)
        val withLanguage =
            if (sourceDir == null) {
                profiles
            } else {
                profiles.mapValues { (id, profile) -> profile.copy(language = languageOf(buildDir, id, sourceDir)) }
            }
        File(buildDir, SchemaKeyProfile.FILE_NAME).writeText(SchemaKeyProfile.encode(withLanguage))
    }

    /** The language the primary dictionary of [id] is written in; null when it cannot be told. */
    private fun languageOf(
        buildDir: File,
        id: String,
        sourceDir: File,
    ): String? {
        val file = File(buildDir, "$id.schema.yaml").takeIf { it.isFile } ?: return null
        val dictionary = runCatching { primaryDictionary(file.readText()) }.getOrNull() ?: return null
        return DictionaryLanguage.read(sourceDir, dictionary)
    }

    /** The dictionary the primary script or table translator of a compiled schema reads. */
    internal fun primaryDictionary(compiledSchema: String): String? {
        val root = YamsYaml.loadMap(compiledSchema) ?: return null
        val translators =
            root["engine"]
                .asStringMap()
                ?.get("translators")
                .asStringList()
                .orEmpty()
        val primary = CompactSchemaAdapter.primaryProducer(translators) ?: return null
        return root[primary.namespace].asStringMap()?.get("dictionary") as? String
    }

    private const val MAX_FILE_BYTES = 1L shl 20

    private val UNKNOWN = SchemaKeyProfile(Kind.UNKNOWN)

    /**
     * The sections that carry translator settings with the tag each one routes: the unnamed script,
     * table and reverse-lookup translators and every `class@name` one. Lua entries written
     * `@*module` have no section of their own.
     */
    private fun namespacesOf(translators: List<String>): List<Pair<String, String>> =
        translators
            .mapNotNull { entry ->
                val at = entry.indexOf('@')
                val klass = if (at < 0) entry else entry.substring(0, at)
                when {
                    at >= 0 -> entry.substring(at + 1).takeIf { !it.startsWith("*") }
                    klass == "script_translator" || klass == "table_translator" -> "translator"
                    klass == "reverse_lookup_translator" -> "reverse_lookup"
                    else -> null
                }?.let { it to (if (klass == "reverse_lookup_translator") "reverse_lookup" else "abc") }
            }.distinct()

    /** The part of [pattern] every match starts with, up to its first regular-expression operator. */
    private fun literalHead(pattern: String): String {
        val start = if (pattern.startsWith("^")) 1 else 0
        var end = start
        while (end < pattern.length && pattern[end] !in "[(.*+?{\\|$") end++
        return pattern.substring(start, end)
    }

    /**
     * The captions an `xlit` rule of the translator gives to one to five alphabet symbols: the
     * scheme's own stroke labels. Empty when it has no such rule.
     */
    private fun strokeCaptions(
        translator: Map<String, Any?>?,
        alphabet: String,
    ): List<SchemaKeyProfile.Stroke> {
        val rules = translator?.get("preedit_format").asStringList().orEmpty()
        for (rule in rules) {
            if (!rule.startsWith("xlit") || rule.length < 5) continue
            val parts = rule.substring(5).split(rule[4])
            if (parts.size < 2) continue
            val source = parts[0].codePointsList()
            val target = parts[1].codePointsList()
            if (source.size !in 1..MAX_STROKES || source.size != target.size) continue
            if (source.any { it !in alphabet.codePointsList() }) continue
            return source.zip(target) { code, label -> SchemaKeyProfile.Stroke(code, label) }
        }
        return emptyList()
    }

    /** One spelling-algebra rule: `op` + separator + pattern + separator + replacement. */
    private class AlgebraRule(
        val op: String,
        val pattern: String,
        val replacement: String,
    )

    private fun parseRule(text: String): AlgebraRule? {
        val opEnd = text.indexOfFirst { !it.isLetter() }
        if (opEnd <= 0) return null
        val parts = text.substring(opEnd + 1).split(text[opEnd])
        return AlgebraRule(text.substring(0, opEnd), parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" })
    }

    /** Group references (`$1`, `${1}`) and escapes in a replacement are syntax, not written text. */
    private val REPLACEMENT_SYNTAX = Regex("""\$\{?\d+\}?|\\(.)""")

    /** The text [rule] writes into a spelling; the pattern and regex syntax only match. */
    private fun written(rule: AlgebraRule): String =
        when (rule.op) {
            "xlit" -> rule.replacement
            "xform", "derive", "abbrev", "fuzz" -> REPLACEMENT_SYNTAX.replace(rule.replacement) { it.groupValues[1] }
            else -> ""
        }

    /**
     * Whether [code] must be typed for some spelling: a rule writes it and no derive rule drops it
     * again. Drops are tested on a code that ends or starts a syllable, where tones and markers sit.
     */
    private fun spells(
        code: String,
        rules: List<AlgebraRule>,
    ): Boolean {
        if (rules.none { code in written(it) }) return false
        val samples = listOf("a$code", "${code}a")
        return rules.none { rule ->
            rule.op == "derive" &&
                samples.any { sample ->
                    runCatching {
                        val regex = Regex(rule.pattern)
                        regex.containsMatchIn(sample) && code !in regex.replace(sample, rule.replacement)
                    }.getOrDefault(false)
                }
        }
    }

    private fun String.codePointsList(): List<String> = codePoints().toArray().map { String(Character.toChars(it)) }
}
