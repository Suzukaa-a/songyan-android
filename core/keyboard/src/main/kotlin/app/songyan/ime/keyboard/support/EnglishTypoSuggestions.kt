package app.songyan.ime.keyboard.support

import kotlinx.coroutines.CancellationException

/**
 * Pure 1-edit QWERTY typo suggestion helpers for English direct input (ABC mode).
 * Used only as a read-only fallback when exact prefix completions are empty.
 */
object EnglishTypoSuggestions {
    const val MIN_LENGTH = 3
    const val MAX_LENGTH = 20
    const val PREFIX_BUCKET_LIMIT = 120
    const val MAX_EXACT_PROBES = 28

    /** QWERTY neighbors ordered by proximity (same-row horizontal neighbors first). */
    private val qwertyNeighbors: Map<Char, String> =
        mapOf(
            'q' to "wa",
            'w' to "qesa",
            'e' to "wrds",
            'r' to "etfd",
            't' to "rygf",
            'y' to "tuhg",
            'u' to "yijh",
            'i' to "uokj",
            'o' to "iplk",
            'p' to "ol",
            'a' to "sqwz",
            's' to "adwexz",
            'd' to "sfecrx",
            'f' to "dgrtcv",
            'g' to "fhtybv",
            'h' to "gjyunb",
            'j' to "hkiumn",
            'k' to "jloim",
            'l' to "kop",
            'z' to "xas",
            'x' to "zcsd",
            'c' to "xvdf",
            'v' to "cbfg",
            'b' to "vngh",
            'n' to "bmhj",
            'm' to "njk",
        )

    /** True when [word] is an ASCII-letter word eligible for 1-edit typo fallback. */
    fun isEligible(word: String): Boolean {
        if (word.length !in MIN_LENGTH..MAX_LENGTH) return false
        return word.all { it in 'a'..'z' || it in 'A'..'Z' }
    }

    /** True when two lowercase ASCII letters are adjacent on a standard QWERTY layout. */
    fun isQwertyNeighbor(
        a: Char,
        b: Char,
    ): Boolean = qwertyNeighbors[a]?.indexOf(b)?.let { it >= 0 } == true

    /**
     * Edit quality tier for a single Damerau-Levenshtein edit between lowercase ASCII strings:
     * 0 = adjacent transposition, 1 = QWERTY-neighbor substitution, 2 = insertion/deletion,
     * 3 = non-neighbor substitution; null if identical or distance > 1.
     */
    fun editTier(
        typed: String,
        candidate: String,
    ): Int? {
        val n = typed.length
        val m = candidate.length
        if (n == m) {
            var i = 0
            while (i < n && typed[i] == candidate[i]) i++
            if (i == n) return null
            if (i + 1 < n && typed[i] == candidate[i + 1] && typed[i + 1] == candidate[i]) {
                var j = i + 2
                while (j < n && typed[j] == candidate[j]) j++
                return if (j == n) 0 else null
            }
            var j = i + 1
            while (j < n && typed[j] == candidate[j]) j++
            if (j == n) {
                return if (isQwertyNeighbor(typed[i], candidate[i])) 1 else 3
            }
            return null
        }
        if (n + 1 == m) {
            var i = 0
            while (i < n && typed[i] == candidate[i]) i++
            var j = i
            while (j < n && typed[j] == candidate[j + 1]) j++
            return if (j == n) 2 else null
        }
        if (n == m + 1) {
            var i = 0
            while (i < m && typed[i] == candidate[i]) i++
            var j = i
            while (j < m && typed[j + 1] == candidate[j]) j++
            return if (j == m) 2 else null
        }
        return null
    }

    /**
     * Prefix string to query for omission/tail-edit bucket scanning: uses 3 letters for words of
     * length >= 4 so high-frequency 2-letter prefixes ("be", "co", "re") do not overflow the scan limit.
     */
    fun bucketPrefix(typed: String): String {
        val lower = typed.lowercase()
        val take = if (lower.length >= 4) 3 else 2
        return lower.take(take)
    }

    private data class RankedWord(
        val word: String,
        val tier: Int,
        val rank: Int,
    )

    /** Ranks 1-edit typo matches from a dictionary candidate bucket (preserving dictionary order within a tier). */
    fun rankPrefixBucket(
        typed: String,
        candidates: List<String>,
        limit: Int = 2,
    ): List<String> {
        if (limit <= 0 || !isEligible(typed)) return emptyList()
        val lowerTyped = typed.lowercase()
        val bestByLower = LinkedHashMap<String, RankedWord>()
        for ((rank, candidate) in candidates.withIndex()) {
            if (kotlin.math.abs(candidate.length - lowerTyped.length) > 1) continue
            val lowerCand = candidate.lowercase()
            val tier = editTier(lowerTyped, lowerCand) ?: continue
            val existing = bestByLower[lowerCand]
            if (existing == null || tier < existing.tier || (tier == existing.tier && rank < existing.rank)) {
                bestByLower[lowerCand] = RankedWord(candidate, tier, rank)
            }
        }
        return bestByLower.values
            .sortedWith(compareBy<RankedWord> { it.tier }.thenBy { it.rank })
            .take(limit)
            .map { it.word }
    }

    /**
     * Prioritized exact-lookup probe strings covering adjacent transpositions, extra-key deletions,
     * and horizontal-first QWERTY neighbor substitutions across the whole word.
     */
    fun exactEditProbes(
        typed: String,
        limit: Int = MAX_EXACT_PROBES,
    ): List<String> {
        if (limit <= 0 || !isEligible(typed)) return emptyList()
        val lower = typed.lowercase()
        val chars = lower.toCharArray()
        val n = chars.size
        val seen = HashSet<String>().apply { add(lower) }
        val probes = ArrayList<String>(limit)

        fun emit(mutated: String) {
            if (probes.size < limit && seen.add(mutated)) {
                probes.add(mutated)
            }
        }

        // 1. All adjacent transpositions (e.g. "becuase" -> "because", "wrold" -> "world", "hte" -> "the").
        for (i in 0 until n - 1) {
            if (chars[i] == chars[i + 1]) continue
            val swapped = chars.copyOf()
            swapped[i] = chars[i + 1]
            swapped[i + 1] = chars[i]
            emit(String(swapped))
        }
        // 2. Duplicate-letter deletions first (e.g. "helllo" -> "hello", "tthe" -> "the").
        if (n >= 4) {
            for (i in 0 until n - 1) {
                if (chars[i] == chars[i + 1]) {
                    emit(lower.removeRange(i, i + 1))
                }
            }
        }
        // 3. Same-row horizontal QWERTY neighbor substitutions (first 2 neighbors per key).
        for (pass in 0 until 2) {
            for (i in 0 until n) {
                val neighbors = qwertyNeighbors[chars[i]] ?: continue
                if (pass >= neighbors.length) continue
                val sub = chars.copyOf()
                sub[i] = neighbors[pass]
                emit(String(sub))
            }
        }
        // 4. General 1-char deletions.
        if (n >= 4) {
            for (i in 0 until n) {
                emit(lower.removeRange(i, i + 1))
            }
        }
        return probes
    }
}

/**
 * Runs English typo fallback probes in bounded cooperative hops so interactive keystrokes
 * and mode switches can interleave on the serial engine thread without publishing partial repairs.
 */
object EnglishTypoProbeBatch {
    const val DEFAULT_HOP_SIZE = 2
    const val MAX_HOP_SIZE = 4
    const val REPAIR_LIMIT = 2
    const val PER_PROBE_LIMIT = 4

    suspend fun resolveRepairs(
        word: String,
        hopSize: Int = DEFAULT_HOP_SIZE,
        repairLimit: Int = REPAIR_LIMIT,
        isCurrent: () -> Boolean,
        probeChunk: suspend (chunk: List<String>, remaining: Int) -> List<String>,
        fetchBucket: suspend (prefix: String, limit: Int) -> List<String>,
    ): List<String> {
        require(hopSize in 1..MAX_HOP_SIZE) { "hopSize must be in 1..$MAX_HOP_SIZE, was $hopSize" }
        require(repairLimit > 0) { "repairLimit must be positive, was $repairLimit" }
        if (!isCurrent()) throw CancellationException("English typo probe batch superseded")
        val probes = EnglishTypoSuggestions.exactEditProbes(word)
        val repairs = ArrayList<String>(repairLimit)
        val seen = HashSet<String>()
        var index = 0
        while (index < probes.size && repairs.size < repairLimit) {
            if (!isCurrent()) throw CancellationException("English typo probe batch superseded")
            val end = minOf(index + hopSize, probes.size)
            val chunk = probes.subList(index, end).toList()
            index = end
            val remaining = repairLimit - repairs.size
            val matches = probeChunk(chunk, remaining)
            if (!isCurrent()) throw CancellationException("English typo probe batch superseded")
            for (match in matches) {
                if (repairs.size >= repairLimit) break
                if (seen.add(match.lowercase())) {
                    repairs.add(match)
                }
            }
        }
        if (repairs.size < repairLimit) {
            if (!isCurrent()) throw CancellationException("English typo probe batch superseded")
            val bucketPrefix = EnglishTypoSuggestions.bucketPrefix(word)
            val bucketWords = fetchBucket(bucketPrefix, EnglishTypoSuggestions.PREFIX_BUCKET_LIMIT)
            if (!isCurrent()) throw CancellationException("English typo probe batch superseded")
            for (match in EnglishTypoSuggestions.rankPrefixBucket(
                typed = word,
                candidates = bucketWords,
                limit = repairLimit,
            )) {
                if (repairs.size >= repairLimit) break
                if (seen.add(match.lowercase())) {
                    repairs.add(match)
                }
            }
        }
        if (!isCurrent()) throw CancellationException("English typo probe batch superseded")
        return repairs
    }
}
