package app.songyan.ime.keyboard.support

import app.songyan.ime.keyboard.engine.EngineSnapshot

/**
 * Learned English single-word frequency + next-word bigrams for ABC and guarded mixed-English input.
 *
 * The engine's own post-commit prediction only works on engine commits, never on letters typed
 * directly on the ABC page, so the keyboard carries a small built-in table alongside guarded user
 * learning (words and word pairs). Callers persist snapshots asynchronously off the main thread.
 */
class EnglishNextWordModel {
    /** One learned English word with its preferred display casing and commit count. */
    data class LearnedWord(
        val display: String,
        val count: Int,
    )

    /** Serializable snapshot of learned words and next-word bigrams. */
    data class Snapshot(
        val words: List<LearnedWord> = emptyList(),
        val bigrams: Map<String, Map<String, Int>> = emptyMap(),
    )

    private val words = HashMap<String, LearnedWord>()
    private val wordOrder = ArrayDeque<String>()
    private val learned = HashMap<String, MutableMap<String, Int>>()
    private val learnedOrder = ArrayDeque<String>()

    /** [learnedWords] as last built; dropped whenever a word changes. */
    private var learnedWordsCache: List<LearnedWord>? = null

    /** Invoked after a mutation so the host can schedule an asynchronous disk save. */
    var onChanged: (() -> Unit)? = null

    /** Up to [limit] continuations of [previous] (case-insensitive), learned ones first. */
    fun predictions(
        after: String,
        limit: Int = 3,
    ): List<String> {
        val key = normalized(after)
        if (key.isEmpty() || limit <= 0) return emptyList()
        val result = LinkedHashSet<String>()
        val typed =
            learned[key]?.entries?.sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key },
            )
        typed?.forEach { (word, _) -> result += words[word]?.display ?: word }
        SEED[key]?.forEach { result += it }
        return result.take(limit)
    }

    /** Up to [limit] learned words starting with [prefix] (case-insensitive), ranked by exact match then frequency. */
    fun wordMatches(
        prefix: String,
        limit: Int = 3,
    ): List<String> {
        val key = normalized(prefix)
        if (key.isEmpty() || limit <= 0) return emptyList()
        return words.entries
            .asSequence()
            .filter { (k, _) -> k.startsWith(key) }
            .sortedWith(
                compareByDescending<Map.Entry<String, LearnedWord>> { it.key == key }
                    .thenByDescending { it.value.count }
                    .thenBy { it.key.length }
                    .thenBy { it.key },
            ).map { it.value.display }
            .take(limit)
            .toList()
    }

    /** Records a guarded single English word (preserving intentional mixed casing like `HyperOS`). */
    fun learnWord(raw: String): Boolean {
        val trimmed = raw.trim()
        if (!isLearnableWord(trimmed)) return false
        val key = normalized(trimmed)
        if (key.isEmpty()) return false
        learnedWordsCache = null
        val existing = words[key]
        if (existing == null) {
            putNewWord(key, LearnedWord(display = preferredDisplay(null, trimmed), count = 1))
        } else {
            words[key] =
                LearnedWord(
                    display = preferredDisplay(existing.display, trimmed),
                    count = (existing.count + 1).coerceAtMost(MAX_COUNT),
                )
        }
        onChanged?.invoke()
        return true
    }

    /** Remembers that the user typed [next] right after [previous]. */
    fun learn(
        previous: String,
        next: String,
    ) {
        val key = normalized(previous)
        val value = normalized(next)
        if (key.isEmpty() || value.isEmpty() || value.length > MAX_BIGRAM_LENGTH) return
        addFollower(followersOf(key), value, 1)
        onChanged?.invoke()
    }

    /**
     * Learned words, oldest first. The list is shared until the next change, so glide decoding can
     * read it on every preview without copying the model.
     */
    fun learnedWords(): List<LearnedWord> =
        learnedWordsCache ?: wordOrder.mapNotNull { words[it] }.also { learnedWordsCache = it }

    /** Produces an immutable snapshot for off-thread persistence. */
    fun snapshot(): Snapshot {
        val orderedWords = learnedWords()
        val orderedBigrams = LinkedHashMap<String, Map<String, Int>>(learnedOrder.size)
        for (key in learnedOrder) {
            val map = learned[key] ?: continue
            if (map.isNotEmpty()) orderedBigrams[key] = HashMap(map)
        }
        return Snapshot(words = orderedWords, bigrams = orderedBigrams)
    }

    /** Merges a persisted snapshot into memory without discarding words learned during startup. */
    fun load(snapshot: Snapshot) {
        learnedWordsCache = null
        for (entry in snapshot.words.takeLast(WORD_CAPACITY)) {
            if (!isLearnableWord(entry.display) || entry.count <= 0) continue
            val key = normalized(entry.display)
            if (key.isEmpty()) continue
            val existing = words[key]
            if (existing == null) {
                putNewWord(key, LearnedWord(entry.display, entry.count.coerceAtMost(MAX_COUNT)))
            } else {
                words[key] =
                    LearnedWord(
                        display = preferredDisplay(entry.display, existing.display),
                        count = (existing.count + entry.count).coerceAtMost(MAX_COUNT),
                    )
            }
        }
        for ((prev, nexts) in snapshot.bigrams) {
            val key = normalized(prev)
            if (key.isEmpty() || key.length > MAX_WORD_LENGTH) continue
            val map = followersOf(key)
            for ((next, count) in nexts) {
                val nKey = normalized(next)
                if (nKey.isEmpty() || nKey.length > MAX_WORD_LENGTH || count <= 0) continue
                addFollower(map, nKey, count)
            }
        }
    }

    private fun putNewWord(
        key: String,
        word: LearnedWord,
    ) {
        wordOrder.addLast(key)
        if (wordOrder.size > WORD_CAPACITY) words.remove(wordOrder.removeFirst())
        words[key] = word
    }

    private fun followersOf(key: String): MutableMap<String, Int> =
        learned[key] ?: HashMap<String, Int>().also {
            learnedOrder.addLast(key)
            if (learnedOrder.size > LEARNED_CAPACITY) learned.remove(learnedOrder.removeFirst())
            learned[key] = it
        }

    /**
     * Adds [count] to [next] after a word. Each word keeps at most [FOLLOWER_CAPACITY] followers, so
     * the saved memory stays well under the file size limit; the rarest follower makes room.
     */
    private fun addFollower(
        followers: MutableMap<String, Int>,
        next: String,
        count: Int,
    ) {
        if (next !in followers && followers.size >= FOLLOWER_CAPACITY) {
            followers.remove(followers.minBy { it.value }.key)
        }
        followers[next] = ((followers[next] ?: 0) + count).coerceAtMost(MAX_COUNT)
    }

    private fun preferredDisplay(
        existing: String?,
        incoming: String,
    ): String {
        val hasInternalUpper = incoming.drop(1).any { it.isUpperCase() }
        val isAllUpper = incoming.length > 1 && incoming.all { !it.isLetter() || it.isUpperCase() }
        if (existing == null) {
            // Preserve acronyms (`AI`, `SDK`) and mixed-case brands (`HyperOS`, `iPhone`), but
            // normalize sentence-initial capitals (`Hello` -> `hello`) so mid-sentence matches stay natural.
            val sentenceInitialOnly =
                incoming.first().isUpperCase() && incoming.drop(1).all { !it.isLetter() || it.isLowerCase() }
            return if (sentenceInitialOnly) incoming.lowercase() else incoming
        }
        val existingHasInternalUpper = existing.drop(1).any { it.isUpperCase() }
        if (hasInternalUpper && !isAllUpper) return incoming
        if (existingHasInternalUpper) return existing
        if (isAllUpper && incoming.length <= 6) return incoming
        return existing
    }

    companion object {
        /** Learned single English words kept, oldest dropped first. */
        const val WORD_CAPACITY = 2048

        /** Learned pairs kept, oldest dropped first. */
        const val LEARNED_CAPACITY = 512

        /** Followers kept per word. */
        const val FOLLOWER_CAPACITY = 16

        const val MIN_WORD_LENGTH = 2
        const val MAX_WORD_LENGTH = 32
        private const val MAX_BIGRAM_LENGTH = 24
        private const val MAX_COUNT = 100_000

        /**
         * Guardrail for English word learning: ASCII letters with optional inner apostrophe or
         * hyphen, 2..32 chars, at least 2 letters, no digits or symbols (never learns passwords,
         * codes, or half-typed stray punctuation).
         */
        fun isLearnableWord(word: String): Boolean {
            if (word.length !in MIN_WORD_LENGTH..MAX_WORD_LENGTH) return false
            val first = word.first()
            val last = word.last()
            if (!isAsciiLetter(first) || !isAsciiLetter(last)) return false
            var letters = 0
            for (ch in word) {
                when {
                    isAsciiLetter(ch) -> letters++
                    ch == '\'' || ch == '’' || ch == '-' -> {}
                    else -> return false
                }
            }
            return letters >= 2
        }

        private fun isAsciiLetter(ch: Char): Boolean = ch in 'a'..'z' || ch in 'A'..'Z'

        /** Lowercased with typographic apostrophes folded, so `I’ve` and `i've` match. */
        fun normalized(word: String): String =
            word.replace('’', '\'').lowercase().trim { it.isWhitespace() || it == '\'' || it == '-' }

        /** Common continuations of frequent English words and contractions. */
        private val SEED: Map<String, List<String>> =
            mapOf(
                "i" to listOf("am", "have", "think", "will", "don't"),
                "i've" to listOf("been", "got", "never", "seen", "had"),
                "i'm" to listOf("not", "going", "so", "sure", "sorry"),
                "i'll" to listOf("be", "have", "see", "never", "try"),
                "i'd" to listOf("like", "love", "be", "rather", "have"),
                "you" to listOf("can", "are", "have", "know", "will"),
                "you're" to listOf("not", "welcome", "right", "going", "so"),
                "you've" to listOf("been", "got", "never", "done", "seen"),
                "you'll" to listOf("be", "see", "have", "need", "find"),
                "we" to listOf("are", "have", "can", "will", "need"),
                "we're" to listOf("going", "not", "all", "here", "still"),
                "we've" to listOf("been", "got", "had", "never", "done"),
                "we'll" to listOf("be", "see", "have", "need", "get"),
                "they" to listOf("are", "have", "were", "will", "can"),
                "they're" to listOf("not", "going", "all", "still", "just"),
                "they've" to listOf("been", "got", "never", "had", "done"),
                "he" to listOf("is", "was", "has", "said", "will"),
                "she" to listOf("is", "was", "has", "said", "will"),
                "he's" to listOf("not", "a", "been", "going", "just"),
                "she's" to listOf("not", "a", "been", "going", "just"),
                "it" to listOf("is", "was", "will", "has", "would"),
                "it's" to listOf("a", "not", "been", "the", "just"),
                "that" to listOf("is", "was", "the", "you", "it"),
                "that's" to listOf("a", "not", "the", "what", "why"),
                "there" to listOf("is", "are", "was", "were", "will"),
                "there's" to listOf("a", "no", "nothing", "something", "the"),
                "this" to listOf("is", "was", "one", "time", "week"),
                "what" to listOf("is", "are", "do", "about", "happened"),
                "what's" to listOf("the", "up", "going", "your", "new"),
                "how" to listOf("are", "to", "about", "do", "much"),
                "how's" to listOf("it", "your", "the", "everything", "work"),
                "where" to listOf("are", "is", "do", "did", "can"),
                "when" to listOf("you", "I", "is", "we", "are"),
                "why" to listOf("not", "is", "do", "did", "are"),
                "who" to listOf("is", "are", "was", "knows", "did"),
                "can" to listOf("you", "I", "we", "be", "not"),
                "can't" to listOf("wait", "be", "believe", "find", "help"),
                "could" to listOf("you", "be", "not", "have", "I"),
                "would" to listOf("you", "be", "like", "have", "love"),
                "should" to listOf("be", "have", "I", "we", "not"),
                "will" to listOf("be", "you", "not", "have", "do"),
                "won't" to listOf("be", "have", "let", "work", "happen"),
                "don't" to listOf("know", "have", "want", "think", "worry"),
                "doesn't" to listOf("matter", "work", "have", "mean", "make"),
                "didn't" to listOf("know", "have", "want", "see", "get"),
                "isn't" to listOf("it", "a", "the", "that", "working"),
                "wasn't" to listOf("a", "sure", "able", "the", "it"),
                "haven't" to listOf("been", "seen", "had", "got", "heard"),
                "do" to listOf("you", "not", "it", "we", "they"),
                "does" to listOf("it", "not", "that", "this", "anyone"),
                "did" to listOf("you", "not", "it", "I", "they"),
                "is" to listOf("it", "a", "the", "not", "there"),
                "are" to listOf("you", "we", "they", "not", "there"),
                "was" to listOf("a", "the", "not", "it", "so"),
                "were" to listOf("you", "not", "the", "in", "they"),
                "have" to listOf("a", "you", "been", "to", "the"),
                "has" to listOf("been", "a", "the", "to", "anyone"),
                "had" to listOf("a", "to", "been", "the", "no"),
                "been" to listOf("a", "the", "working", "there", "so"),
                "be" to listOf("a", "the", "able", "there", "careful"),
                "get" to listOf("the", "a", "it", "to", "back"),
                "got" to listOf("it", "a", "to", "the", "home"),
                "go" to listOf("to", "back", "home", "out", "for"),
                "going" to listOf("to", "on", "out", "home", "back"),
                "want" to listOf("to", "a", "it", "you", "the"),
                "need" to listOf("to", "a", "help", "the", "you"),
                "like" to listOf("a", "the", "to", "it", "this"),
                "love" to listOf("you", "it", "the", "to", "this"),
                "thank" to listOf("you", "god", "goodness"),
                "thanks" to listOf("for", "a", "so", "again", "man"),
                "let" to listOf("me", "us", "it", "you", "them"),
                "let's" to listOf("go", "do", "see", "get", "talk"),
                "see" to listOf("you", "the", "it", "what", "if"),
                "know" to listOf("what", "that", "how", "the", "you"),
                "think" to listOf("it", "so", "about", "that", "you"),
                "make" to listOf("sure", "it", "a", "the", "me"),
                "take" to listOf("a", "care", "the", "it", "your"),
                "come" to listOf("on", "back", "to", "here", "over"),
                "tell" to listOf("me", "you", "him", "her", "them"),
                "look" to listOf("at", "for", "like", "forward", "good"),
                "looking" to listOf("for", "forward", "at", "good", "into"),
                "talk" to listOf("to", "about", "later", "soon", "with"),
                "call" to listOf("me", "you", "it", "back", "him"),
                "please" to listOf("let", "send", "call", "check", "help"),
                "good" to listOf("morning", "night", "luck", "job", "idea"),
                "very" to listOf("much", "good", "well", "nice", "important"),
                "so" to listOf("much", "I", "the", "it", "that"),
                "not" to listOf("sure", "a", "the", "really", "yet"),
                "just" to listOf("a", "wanted", "the", "want", "got"),
                "all" to listOf("the", "of", "right", "day", "good"),
                "one" to listOf("of", "more", "day", "thing", "time"),
                "some" to listOf("of", "time", "people", "more", "other"),
                "any" to listOf("other", "more", "time", "of", "questions"),
                "no" to listOf("problem", "one", "worries", "longer", "idea"),
                "a" to listOf("lot", "few", "little", "good", "great"),
                "an" to listOf("hour", "idea", "email", "issue", "example"),
                "the" to listOf("same", "best", "first", "other", "end"),
                "my" to listOf("own", "friend", "name", "life", "phone"),
                "your" to listOf("own", "name", "help", "time", "phone"),
                "our" to listOf("own", "team", "new", "first", "best"),
                "their" to listOf("own", "new", "first", "best", "way"),
                "to" to listOf("be", "the", "do", "get", "see"),
                "of" to listOf("the", "a", "my", "course", "it"),
                "in" to listOf("the", "a", "my", "your", "order"),
                "on" to listOf("the", "a", "my", "your", "time"),
                "at" to listOf("the", "a", "least", "home", "work"),
                "for" to listOf("the", "a", "you", "me", "your"),
                "with" to listOf("the", "a", "you", "me", "my"),
                "from" to listOf("the", "a", "my", "your", "home"),
                "about" to listOf("the", "it", "a", "this", "that"),
                "and" to listOf("the", "I", "a", "then", "it"),
                "but" to listOf("I", "it", "the", "not", "we"),
                "or" to listOf("not", "the", "a", "something", "two"),
                "if" to listOf("you", "I", "it", "we", "the"),
                "because" to listOf("I", "it", "of", "the", "you"),
                "as" to listOf("well", "a", "soon", "the", "much"),
                "more" to listOf("than", "and", "time", "of", "information"),
                "right" to listOf("now", "away", "here", "there", "back"),
                "happy" to listOf("birthday", "new", "to", "holidays", "hour"),
                "nice" to listOf("to", "one", "work", "day", "job"),
                "sorry" to listOf("for", "I", "about", "to", "but"),
                "hope" to listOf("you", "it", "to", "that", "we"),
                "miss" to listOf("you", "it", "the", "my"),
                "wait" to listOf("for", "a", "until", "and", "there"),
                "every" to listOf("day", "time", "one", "week", "night"),
                "next" to listOf("week", "time", "year", "day", "month"),
                "last" to listOf("night", "week", "time", "year", "one"),
                "today" to listOf("is", "I", "and", "was", "we"),
                "tomorrow" to listOf("morning", "I", "is", "we", "night"),
                "yes" to listOf("I", "it", "we", "please", "sir"),
                "ok" to listOf("I", "thanks", "so", "let's", "sure"),
                "okay" to listOf("I", "thanks", "so", "let's", "sure"),
            )
    }
}

/**
 * What the ABC page's three suggestion slots show.
 *
 * Engine predictions exist only right after an engine commit and close on the next typed letter, so
 * when present they are the most recent context and take the row. Otherwise the controller uses
 * [EnglishNextWordModel] and word completions.
 */
object ABCSuggestionSlots {
    /** Distinct, non-empty prediction texts with their page-local candidate indices. */
    fun enginePredictions(
        snapshot: EngineSnapshot,
        limit: Int,
    ): List<Pair<Int, String>> {
        if (!snapshot.isPrediction || limit <= 0) return emptyList()
        val seen = HashSet<String>()
        return snapshot.candidates
            .filter { it.text.isNotEmpty() && seen.add(it.text) }
            .map { it.index to it.text }
            .take(limit)
    }
}
