package app.songyan.ime.keyboard.glide

import app.songyan.ime.keyboard.support.EnglishNextWordModel
import kotlin.math.ln

/**
 * Fast English glide decoder backed by a frequency-ranked lexicon (`glide_en_lexicon.txt`) plus
 * guarded user-learned words and next-word bigrams from [EnglishNextWordModel].
 *
 * Words are bucketed by `(firstLetter, lastLetter)` into 26x26 = 676 buckets so each swipe only
 * evaluates ~150-250 candidate templates (< 1 ms on mobile CPU).
 */
class EnglishGlideDecoder(
    entries: List<Entry> = loadBundledLexicon(),
) {
    data class Entry(
        val word: String,
        val normalized: String,
        val logFreq: Float,
    )

    private val buckets: Array<MutableList<Entry>> = Array(26 * 26) { ArrayList() }

    init {
        for (entry in entries) {
            val idx = bucketIndex(entry.normalized)
            if (idx >= 0) buckets[idx].add(entry)
        }
    }

    /**
     * Decodes a glide [points] over [keyCenters] into up to [limit] ranked English words.
     *
     * Convenience overload for single-threaded callers; multi-threaded callers should snapshot
     * [learnedWords] and [bigramBoosts] on the owning thread and call the snapshot overload below.
     */
    fun decode(
        points: List<GlidePoint>,
        keyCenters: List<GlideKeyCenter>,
        previousWord: String? = null,
        nextWordModel: EnglishNextWordModel? = null,
        limit: Int = 4,
    ): List<GlideCandidate> {
        val learnedWords = nextWordModel?.snapshot()?.words.orEmpty()
        val bigramBoosts: Set<String> =
            if (previousWord != null && nextWordModel != null) {
                nextWordModel.predictions(previousWord, limit = 5).mapTo(HashSet()) { it.lowercase() }
            } else {
                emptySet()
            }
        return decode(
            points = points,
            keyCenters = keyCenters,
            learnedWords = learnedWords,
            bigramBoosts = bigramBoosts,
            limit = limit,
        )
    }

    /**
     * Thread-safe decode overload taking immutable snapshots of [learnedWords] and [bigramBoosts]
     * captured on the UI thread, so custom words (`emmmm`, `HyperOS`) and next-word bigrams fuse
     * with the static lexicon on a worker dispatcher without touching mutable UI state.
     */
    fun decode(
        points: List<GlidePoint>,
        keyCenters: List<GlideKeyCenter>,
        learnedWords: List<EnglishNextWordModel.LearnedWord>,
        bigramBoosts: Set<String>,
        limit: Int = 4,
    ): List<GlideCandidate> {
        if (points.size < 2 || keyCenters.isEmpty() || limit <= 0) return emptyList()
        val keyMap = GlideGeometry.KeyMap(keyCenters)
        val path = GlideGeometry.resample(points, keyMap) ?: return emptyList()

        val startKeys = keyMap.nearbyKeys(path.rawStartX, path.rawStartY, maxDistKeys = 1.60f, limit = 5)
        val endKeys = keyMap.nearbyKeys(path.rawEndX, path.rawEndY, maxDistKeys = 1.60f, limit = 5)
        if (startKeys.isEmpty() || endKeys.isEmpty()) return emptyList()

        // Scratch arrays reused across all candidate templates (zero GC churn inside scoring loop).
        val tmpRawX = FloatArray(32)
        val tmpRawY = FloatArray(32)
        val tplLocX = FloatArray(GlideGeometry.SAMPLE_COUNT)
        val tplLocY = FloatArray(GlideGeometry.SAMPLE_COUNT)
        val tplShapeX = FloatArray(GlideGeometry.SAMPLE_COUNT)
        val tplShapeY = FloatArray(GlideGeometry.SAMPLE_COUNT)

        val scored = ArrayList<GlideCandidate>(64)
        val seen = HashSet<String>(128)

        fun consider(
            display: String,
            norm: String,
            logFreq: Float,
            startPenalty: Float,
            endPenalty: Float,
        ) {
            if (!seen.add(norm)) return
            val tplLen =
                GlideGeometry.buildWordTemplate(
                    word = norm,
                    keyMap = keyMap,
                    tmpRawX = tmpRawX,
                    tmpRawY = tmpRawY,
                    outLocX = tplLocX,
                    outLocY = tplLocY,
                    outShapeX = tplShapeX,
                    outShapeY = tplShapeY,
                )
            if (tplLen < 0f || (tplLen <= 0f && path.totalLengthKeys > 0.5f)) return
            val geomCost =
                GlideGeometry.templateCost(
                    path = path,
                    tplLocX = tplLocX,
                    tplLocY = tplLocY,
                    tplShapeX = tplShapeX,
                    tplShapeY = tplShapeY,
                    tplLengthKeys = tplLen,
                )
            // Anchor distance directly penalizes starting/ending far from the word's true endpoints.
            val anchorCost = (startPenalty + endPenalty) * 0.45f
            val totalGeom = geomCost + anchorCost
            if (totalGeom > MAX_ACCEPTED_COST) return
            val bigramBonus = if (norm in bigramBoosts) 0.45f else 0f
            val score = -totalGeom + logFreq * FREQ_WEIGHT + bigramBonus
            scored.add(GlideCandidate(text = display, score = score))
        }

        // 1. Score learned user words first so custom casing/vocabulary can win or deduplicate cleanly.
        if (learnedWords.isNotEmpty()) {
            val startMap = startKeys.associate { it.first to it.second }
            val endMap = endKeys.associate { it.first to it.second }
            for (lw in learnedWords) {
                val norm = lw.display.lowercase()
                if (norm.length < 2 || !norm.all { it in 'a'..'z' }) continue
                val sp = startMap[norm.first()] ?: continue
                val ep = endMap[norm.last()] ?: continue
                val userLogFreq = (ln((lw.count + 1).toDouble()).toFloat() * 0.65f + 2.2f).coerceAtMost(5.5f)
                consider(lw.display, norm, userLogFreq, sp, ep)
            }
        }

        // 2. Score static lexicon buckets matching nearby start & end keys.
        for ((sChar, sDist) in startKeys) {
            val sIdx = sChar - 'a'
            if (sIdx !in 0..25) continue
            for ((eChar, eDist) in endKeys) {
                val eIdx = eChar - 'a'
                if (eIdx !in 0..25) continue
                val bucket = buckets[sIdx * 26 + eIdx]
                for (entry in bucket) {
                    consider(entry.word, entry.normalized, entry.logFreq, sDist, eDist)
                }
            }
        }

        scored.sortByDescending { it.score }
        return scored.take(limit)
    }

    companion object {
        private const val FREQ_WEIGHT = 0.24f
        private const val MAX_ACCEPTED_COST = 3.05f
        private const val LEXICON_RESOURCE = "/glide_en_lexicon.txt"

        private fun bucketIndex(norm: String): Int {
            if (norm.length < 2) return -1
            val s = norm.first() - 'a'
            val e = norm.last() - 'a'
            if (s !in 0..25 || e !in 0..25) return -1
            return s * 26 + e
        }

        /** Loads the bundled top-12,000 English frequency lexicon from classpath resources. */
        fun loadBundledLexicon(): List<Entry> {
            val stream = EnglishGlideDecoder::class.java.getResourceAsStream(LEXICON_RESOURCE) ?: return emptyList()
            val out = ArrayList<Entry>(12000)
            stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val word = line.substring(0, tab)
                    val weight = line.substring(tab + 1).toIntOrNull() ?: continue
                    val norm = word.lowercase()
                    if (norm.length < 2 || !norm.all { it in 'a'..'z' }) continue
                    // Normalize log(weight) to roughly [0..5] so geometric cost stays primary.
                    val logFreq = (ln(weight.coerceAtLeast(1).toDouble()) / 2.6).toFloat()
                    out.add(Entry(word = word, normalized = norm, logFreq = logFreq))
                }
            }
            return out
        }
    }
}
