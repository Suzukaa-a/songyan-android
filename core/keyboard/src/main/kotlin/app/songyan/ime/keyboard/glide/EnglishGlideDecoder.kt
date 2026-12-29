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

    internal val templateCache = GlideTemplateCache(buckets.size)

    /** Releases cached geometric templates so memory can be reclaimed; rebuilt lazily on next decode. */
    fun clearTemplateCache() {
        templateCache.clear()
    }

    /** Whether any geometric templates are currently retained in memory. */
    val hasCachedTemplates: Boolean
        get() = templateCache.materializedBucketCount > 0

    init {
        for (entry in entries) {
            val idx = bucketIndex(entry.normalized)
            if (idx >= 0) buckets[idx].add(entry)
        }
    }

    /**
     * Decodes a glide [points] over [keyCenters] into up to [limit] ranked English words.
     *
     * [learnedWords] and [bigramBoosts] are immutable snapshots taken on the owning thread, so custom
     * words (`emmmm`, `HyperOS`) and next-word bigrams fuse with the static lexicon on a worker thread
     * without touching mutable UI state. [isCancelled] is polled between buckets so a superseded
     * decode stops early; a cancelled decode returns nothing.
     */
    fun decode(
        points: List<GlidePoint>,
        keyCenters: List<GlideKeyCenter>,
        learnedWords: List<EnglishNextWordModel.LearnedWord> = emptyList(),
        bigramBoosts: Set<String> = emptySet(),
        limit: Int = 4,
        isCancelled: () -> Boolean = { false },
    ): List<GlideCandidate> {
        if (limit <= 0) return emptyList()
        val gesture = GlideGeometry.Gesture.prepare(points, keyCenters) ?: return emptyList()
        val allowPointTemplate = gesture.path.totalLengthKeys <= 0.5f
        val scored = ArrayList<GlideCandidate>(64)
        val seen = HashSet<String>(128)

        fun consider(
            display: String,
            norm: String,
            logFreq: Float,
            startDist: Float,
            endDist: Float,
        ) {
            if (!seen.add(norm)) return
            val score = gesture.score(norm, logFreq, startDist, endDist, WEIGHTS, allowPointTemplate)
            if (score.isNaN()) return
            val bigramBonus = if (norm in bigramBoosts) 0.45f else 0f
            scored.add(GlideCandidate(text = display, score = score + bigramBonus))
        }

        // 1. Score learned user words first so custom casing/vocabulary can win or deduplicate cleanly.
        if (learnedWords.isNotEmpty()) {
            val startMap = gesture.startKeys.associate { it.first to it.second }
            val endMap = gesture.endKeys.associate { it.first to it.second }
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
        val cacheSnapshot = templateCache.snapshotFor(gesture.keyMap)
        for ((sChar, sDist) in gesture.startKeys) {
            val sIdx = sChar - 'a'
            if (sIdx !in 0..25) continue
            for ((eChar, eDist) in gesture.endKeys) {
                val eIdx = eChar - 'a'
                if (eIdx !in 0..25) continue
                if (isCancelled()) return emptyList()
                val bucketIdx = sIdx * 26 + eIdx
                val bucket = buckets[bucketIdx]
                if (bucket.isEmpty()) continue
                val templates =
                    cacheSnapshot.getOrBuild(
                        bucketIdx,
                        gesture.keyMap,
                        bucket.size,
                    ) { bucket[it].normalized }
                val locX = templates.locX
                val locY = templates.locY
                val shapeX = templates.shapeX
                val shapeY = templates.shapeY
                val tplLengths = templates.tplLengthKeys
                for (i in 0 until bucket.size) {
                    val entry = bucket[i]
                    if (!seen.add(entry.normalized)) continue
                    val score =
                        gesture.scoreTemplate(
                            tplLocX = locX,
                            tplLocY = locY,
                            tplShapeX = shapeX,
                            tplShapeY = shapeY,
                            tplLengthKeys = tplLengths[i],
                            offset = i * GlideGeometry.SAMPLE_COUNT,
                            logFreq = entry.logFreq,
                            startDist = sDist,
                            endDist = eDist,
                            weights = WEIGHTS,
                            allowPointTemplate = allowPointTemplate,
                        )
                    if (score.isNaN()) continue
                    val bigramBonus = if (entry.normalized in bigramBoosts) 0.45f else 0f
                    scored.add(GlideCandidate(text = entry.word, score = score + bigramBonus))
                }
            }
        }

        scored.sortByDescending { it.score }
        return scored.take(limit)
    }

    companion object {
        private val WEIGHTS = GlideGeometry.Weights(anchor = 0.45f, frequency = 0.24f, maxCost = 3.05f)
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
