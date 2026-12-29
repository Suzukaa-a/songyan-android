package app.songyan.ime.keyboard.glide

import kotlin.math.ln
import kotlin.math.min

/**
 * Songyan Pinyin glide decoder supporting Full Pinyin (`songyan_pinyin`) as well as all three
 * Songyan double-pinyin schemes (`songyan_flypy` 小鹤, `songyan_double_pinyin` 自然码,
 * `songyan_mspy` 微软双拼 including `;` for `ing`).
 *
 * Two-stage architecture:
 * 1. Primary: SHARK2 Location + Shape + frequency-prior scoring over the bundled top-20,000
 *    syllable-segmented Mandarin Pinyin lexicon (`glide_pinyin_lexicon.txt`), dynamically encoded
 *    for [profile] and bucketed by `(firstKey, lastKey)` across the 27 glide keys (`a`..`z`, `;`).
 * 2. Fallback: Monotonic beam search over the 414 canonical Mandarin syllables encoded for [profile],
 *    re-scored with SHARK2 so rare out-of-lexicon phrases still work.
 */
class PinyinGlideDecoder(
    val profile: SongyanGlideProfile = SongyanGlideProfile.QUANPIN,
    entries: List<Entry> = encodeBundledLexicon(profile),
) {
    data class Entry(
        val code: String,
        val logFreq: Float,
    )

    internal data class RawLexiconEntry(
        val syllables: List<String>,
        val weight: Int,
    )

    private class BeamState(
        val code: String,
        val pathIdx: Int,
        val cost: Float,
    )

    private val buckets: Array<MutableList<Entry>> =
        Array(GlideGeometry.KEY_COUNT * GlideGeometry.KEY_COUNT) { ArrayList() }

    internal val templateCache = GlideTemplateCache(buckets.size)

    /** Releases cached geometric templates so memory can be reclaimed; rebuilt lazily on next decode. */
    fun clearTemplateCache() {
        templateCache.clear()
    }

    /** Whether any geometric templates are currently retained in memory. */
    val hasCachedTemplates: Boolean
        get() = templateCache.materializedBucketCount > 0

    private val syllablesByFirst: Array<List<String>> = buildSyllablesByFirst(profile)

    init {
        for (entry in entries) {
            val idx = bucketIndex(entry.code)
            if (idx >= 0) buckets[idx].add(entry)
        }
    }

    /**
     * Decodes [points] over [keyCenters] into up to [limit] key sequences for [profile]. [isCancelled]
     * is polled between buckets and beam states so a superseded decode stops early; a cancelled decode
     * returns nothing.
     */
    fun decode(
        points: List<GlidePoint>,
        keyCenters: List<GlideKeyCenter>,
        limit: Int = 4,
        isCancelled: () -> Boolean = { false },
    ): List<GlideCandidate> {
        if (limit <= 0) return emptyList()
        val gesture = GlideGeometry.Gesture.prepare(points, keyCenters) ?: return emptyList()
        val scored = ArrayList<GlideCandidate>(64)
        val seen = HashSet<String>(128)

        // Stage 1: Fast SHARK2 scoring over frequency-ranked Mandarin Pinyin/Shuangpin buckets.
        val cacheSnapshot = templateCache.snapshotFor(gesture.keyMap)
        for ((sChar, sDist) in gesture.startKeys) {
            val sIdx = GlideGeometry.keyIndex(sChar)
            if (sIdx !in 0 until GlideGeometry.KEY_COUNT) continue
            for ((eChar, eDist) in gesture.endKeys) {
                val eIdx = GlideGeometry.keyIndex(eChar)
                if (eIdx !in 0 until GlideGeometry.KEY_COUNT) continue
                if (isCancelled()) return emptyList()
                val bucketIdx = sIdx * GlideGeometry.KEY_COUNT + eIdx
                val bucket = buckets[bucketIdx]
                if (bucket.isEmpty()) continue
                val templates = cacheSnapshot.getOrBuild(bucketIdx, gesture.keyMap, bucket.size) { bucket[it].code }
                val locX = templates.locX
                val locY = templates.locY
                val shapeX = templates.shapeX
                val shapeY = templates.shapeY
                val tplLengths = templates.tplLengthKeys
                for (i in 0 until bucket.size) {
                    val entry = bucket[i]
                    if (!seen.add(entry.code)) continue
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
                        )
                    if (!score.isNaN()) scored.add(GlideCandidate(text = entry.code, score = score))
                }
            }
        }

        // Stage 2: Out-of-lexicon syllable beam fallback when the primary lexicon has no tight match.
        val bestLexiconScore = scored.maxOfOrNull { it.score } ?: Float.NEGATIVE_INFINITY
        if (scored.size < limit || bestLexiconScore < -0.55f) {
            if (!decodeBeamFallback(gesture, seen, scored, isCancelled)) return emptyList()
        }

        scored.sortByDescending { it.score }
        return scored.take(limit)
    }

    /** Adds out-of-lexicon syllable sequences to [out]; false when cancelled. */
    private fun decodeBeamFallback(
        gesture: GlideGeometry.Gesture,
        seen: HashSet<String>,
        out: MutableList<GlideCandidate>,
        isCancelled: () -> Boolean,
    ): Boolean {
        val keyMap = gesture.keyMap
        val path = gesture.path
        val endKeyDist = gesture.endKeys.associate { it.first to it.second }
        val m = GlideGeometry.SAMPLE_COUNT
        val keyCount = GlideGeometry.KEY_COUNT
        val distTable = Array(keyCount) { FloatArray(m) }
        for (c in 0 until keyCount) {
            val ch = if (c < 26) ('a' + c) else ';'
            val k = keyMap[ch]
            val row = distTable[c]
            if (k == null) {
                row.fill(10f)
            } else {
                val kx = k.x / keyMap.keyWidth
                val ky = k.y / keyMap.keyHeight
                for (i in 0 until m) {
                    row[i] = kotlin.math.hypot(path.locX[i] - kx, path.locY[i] - ky)
                }
            }
        }

        var beam = ArrayList<BeamState>(BEAM_WIDTH * 2)
        val finished = HashMap<String, Float>(48)

        for ((sChar, sDist) in gesture.startKeys) {
            val sIdx = GlideGeometry.keyIndex(sChar)
            if (sIdx !in 0 until keyCount) continue
            for (syl in syllablesByFirst[sIdx]) {
                val aligned = alignSyllable(syl, 0, distTable, m)
                if (aligned == NO_ALIGNMENT) continue
                val nextIdx = alignedIndex(aligned)
                val stepCost = sDist * 0.7f + alignedCost(aligned)
                beam.add(BeamState(syl, nextIdx, stepCost))
                if (nextIdx >= m - 4) {
                    val eDist = endKeyDist[syl.last()]
                    if (eDist != null) {
                        val total = stepCost + eDist * 0.7f
                        val prev = finished[syl]
                        if (prev == null || total < prev) finished[syl] = total
                    }
                }
            }
        }
        beam.sortBy { it.cost }
        if (beam.size > BEAM_WIDTH) beam = ArrayList(beam.subList(0, BEAM_WIDTH))

        for (step in 2..MAX_SYLLABLES) {
            if (beam.isEmpty()) break
            // Keyed by the exact (code, path index) state: two states never share a slot.
            val bestPerKey = HashMap<Pair<String, Int>, BeamState>(BEAM_WIDTH * 2)
            for (st in beam) {
                if (st.pathIdx >= m - 1) continue
                if (isCancelled()) return false
                val searchEnd = min(m - 1, st.pathIdx + 5)
                for (c in 0 until keyCount) {
                    var bestStartDist = 10f
                    var bestStartIdx = st.pathIdx
                    val row = distTable[c]
                    for (i in st.pathIdx..searchEnd) {
                        if (row[i] < bestStartDist) {
                            bestStartDist = row[i]
                            bestStartIdx = i
                        }
                    }
                    if (bestStartDist > 1.35f) continue
                    for (syl in syllablesByFirst[c]) {
                        val aligned = alignSyllable(syl, bestStartIdx, distTable, m)
                        if (aligned == NO_ALIGNMENT) continue
                        val nextIdx = alignedIndex(aligned)
                        val newCost = st.cost + alignedCost(aligned) + SYLLABLE_PENALTY
                        val finishes = nextIdx >= m - 4
                        val continues = step < MAX_SYLLABLES && nextIdx < m - 1
                        if (!finishes && !continues) continue
                        val combined = st.code + syl
                        if (finishes) {
                            val eDist = endKeyDist[syl.last()]
                            if (eDist != null) {
                                val total = newCost + eDist * 0.7f
                                val prev = finished[combined]
                                if (prev == null || total < prev) finished[combined] = total
                            }
                        }
                        if (continues) {
                            val key = combined to nextIdx
                            val existing = bestPerKey[key]
                            if (existing == null || newCost < existing.cost) {
                                bestPerKey[key] = BeamState(combined, nextIdx, newCost)
                            }
                        }
                    }
                }
            }
            val nextBeam = ArrayList(bestPerKey.values)
            nextBeam.sortBy { it.cost }
            beam = if (nextBeam.size > BEAM_WIDTH) ArrayList(nextBeam.subList(0, BEAM_WIDTH)) else nextBeam
        }

        for ((code, _) in finished.entries.sortedBy { it.value }.take(RESCORE_LIMIT)) {
            if (!seen.add(code)) continue
            val sDist = keyMap.keyDistance(path.rawStartX, path.rawStartY, code.first())
            val eDist = keyMap.keyDistance(path.rawEndX, path.rawEndY, code.last())
            val score = gesture.score(code, 0f, sDist, eDist, WEIGHTS)
            // OOV syllable sequences receive a modest prior below known lexicon words.
            if (!score.isNaN()) out.add(GlideCandidate(text = code, score = score - OOV_PENALTY))
        }
        return true
    }

    /**
     * Walks [syl]'s letters along the path from [startIdx]; returns the end index and summed cost
     * packed by [packAlignment], or [NO_ALIGNMENT] when a letter is too far from the path.
     */
    private fun alignSyllable(
        syl: String,
        startIdx: Int,
        distTable: Array<FloatArray>,
        m: Int,
    ): Long {
        var cur = startIdx
        var sumDist = 0f
        val len = syl.length
        for (i in 0 until len) {
            val kIdx = GlideGeometry.keyIndex(syl[i])
            if (kIdx !in 0 until GlideGeometry.KEY_COUNT) return NO_ALIGNMENT
            val row = distTable[kIdx]
            val windowEnd = min(m - 1, cur + MAX_STEP_PER_LETTER)
            var bestD = 10f
            var bestI = cur
            for (p in cur..windowEnd) {
                val d = row[p]
                if (d < bestD) {
                    bestD = d
                    bestI = p
                }
            }
            if (bestD > MAX_LETTER_DIST) return NO_ALIGNMENT
            sumDist += bestD + LETTER_STEP_COST
            cur = bestI
        }
        return packAlignment(cur, sumDist)
    }

    companion object {
        private val WEIGHTS = GlideGeometry.Weights(anchor = 0.28f, frequency = 0.25f, maxCost = 2.95f)
        private const val OOV_PENALTY = 0.25f
        private const val BEAM_WIDTH = 36
        private const val MAX_SYLLABLES = 4
        private const val MAX_STEP_PER_LETTER = 7
        private const val MAX_LETTER_DIST = 1.40f
        private const val LETTER_STEP_COST = 0.08f
        private const val SYLLABLE_PENALTY = 0.16f
        private const val RESCORE_LIMIT = 32
        private const val NO_ALIGNMENT = Long.MIN_VALUE

        // An alignment travels as one Long (index high, cost bits low) so the beam's inner loop
        // does not box a pair per syllable.
        private fun packAlignment(
            index: Int,
            cost: Float,
        ): Long = (index.toLong() shl 32) or (cost.toRawBits().toLong() and 0xFFFFFFFFL)

        private fun alignedIndex(packed: Long): Int = (packed ushr 32).toInt()

        private fun alignedCost(packed: Long): Float = Float.fromBits(packed.toInt())

        private const val LEXICON_RESOURCE = "/glide_pinyin_lexicon.txt"

        private val rawBundledLexicon: List<RawLexiconEntry> by lazy { loadRawBundledLexicon() }

        private fun bucketIndex(code: String): Int {
            if (code.length < 2) return -1
            val s = GlideGeometry.keyIndex(code.first())
            val e = GlideGeometry.keyIndex(code.last())
            if (s !in 0 until GlideGeometry.KEY_COUNT || e !in 0 until GlideGeometry.KEY_COUNT) return -1
            return s * GlideGeometry.KEY_COUNT + e
        }

        private fun hasDistinctKeys(code: String): Boolean {
            if (code.length < 2) return false
            val first = code[0]
            for (i in 1 until code.length) {
                if (code[i] != first) return true
            }
            return false
        }

        private fun loadRawBundledLexicon(): List<RawLexiconEntry> {
            val stream = PinyinGlideDecoder::class.java.getResourceAsStream(LEXICON_RESOURCE) ?: return emptyList()
            val out = ArrayList<RawLexiconEntry>(20000)
            stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val rawPy = line.substring(0, tab).trim()
                    val weight = line.substring(tab + 1).toIntOrNull() ?: continue
                    val syllables = rawPy.split(' ').filter { it.isNotEmpty() }
                    if (syllables.isEmpty()) continue
                    out.add(RawLexiconEntry(syllables = syllables, weight = weight))
                }
            }
            return out
        }

        /** Encodes the shared bundled Pinyin lexicon into [profile]'s key sequences (deduplicated). */
        fun encodeBundledLexicon(profile: SongyanGlideProfile): List<Entry> {
            val aggregated = LinkedHashMap<String, Long>(20000)
            for (raw in rawBundledLexicon) {
                for (spelling in spellingsOf(raw.syllables, profile)) {
                    val code = SongyanShuangpin.encodeSyllables(spelling, profile) ?: continue
                    if (!hasDistinctKeys(code)) continue
                    aggregated[code] = (aggregated[code] ?: 0L) + raw.weight.toLong()
                }
            }
            val out = ArrayList<Entry>(aggregated.size)
            for ((code, weight) in aggregated) {
                val logFreq = (ln(weight.coerceAtLeast(1L).toDouble()) / 2.8).toFloat()
                out.add(Entry(code = code, logFreq = logFreq))
            }
            return out
        }

        /**
         * Full Pinyin spells 略 and 虐 both `lve`/`nve` and `lue`/`nue`, and the scheme accepts both.
         * The finger naturally travels l, u, e, so each spelling gets its own template.
         */
        private val QUANPIN_ALTERNATE_SPELLINGS = mapOf("lve" to "lue", "nve" to "nue")

        /** [syllables] as written, plus one copy per alternate Full Pinyin spelling it contains. */
        private fun spellingsOf(
            syllables: List<String>,
            profile: SongyanGlideProfile,
        ): List<List<String>> {
            if (profile != SongyanGlideProfile.QUANPIN || syllables.none { it in QUANPIN_ALTERNATE_SPELLINGS }) {
                return listOf(syllables)
            }
            return listOf(syllables, syllables.map { QUANPIN_ALTERNATE_SPELLINGS[it] ?: it })
        }

        private fun buildSyllablesByFirst(profile: SongyanGlideProfile): Array<List<String>> {
            val groups = Array(GlideGeometry.KEY_COUNT) { LinkedHashSet<String>() }
            for (syl in VALID_SYLLABLES) {
                for (spelling in spellingsOf(listOf(syl), profile)) {
                    val encoded = SongyanShuangpin.encodeSyllable(spelling.single(), profile) ?: continue
                    val idx = GlideGeometry.keyIndex(encoded.first())
                    if (idx in 0 until GlideGeometry.KEY_COUNT) {
                        groups[idx].add(encoded)
                    }
                }
            }
            return Array(GlideGeometry.KEY_COUNT) { groups[it].toList() }
        }

        /** Complete canonical inventory of valid Mandarin Pinyin syllables (without tones). */
        val VALID_SYLLABLES: List<String> =
            listOf(
                "a",
                "ai",
                "an",
                "ang",
                "ao",
                "ba",
                "bai",
                "ban",
                "bang",
                "bao",
                "bei",
                "ben",
                "beng",
                "bi",
                "bian",
                "biao",
                "bie",
                "bin",
                "bing",
                "bo",
                "bu",
                "ca",
                "cai",
                "can",
                "cang",
                "cao",
                "ce",
                "cen",
                "ceng",
                "cha",
                "chai",
                "chan",
                "chang",
                "chao",
                "che",
                "chen",
                "cheng",
                "chi",
                "chong",
                "chou",
                "chu",
                "chua",
                "chuai",
                "chuan",
                "chuang",
                "chui",
                "chun",
                "chuo",
                "ci",
                "cong",
                "cou",
                "cu",
                "cuan",
                "cui",
                "cun",
                "cuo",
                "da",
                "dai",
                "dan",
                "dang",
                "dao",
                "de",
                "dei",
                "den",
                "deng",
                "di",
                "dia",
                "dian",
                "diao",
                "die",
                "ding",
                "diu",
                "dong",
                "dou",
                "du",
                "duan",
                "dui",
                "dun",
                "duo",
                "e",
                "ei",
                "en",
                "eng",
                "er",
                "fa",
                "fan",
                "fang",
                "fei",
                "fen",
                "feng",
                "fo",
                "fou",
                "fu",
                "ga",
                "gai",
                "gan",
                "gang",
                "gao",
                "ge",
                "gei",
                "gen",
                "geng",
                "gong",
                "gou",
                "gu",
                "gua",
                "guai",
                "guan",
                "guang",
                "gui",
                "gun",
                "guo",
                "ha",
                "hai",
                "han",
                "hang",
                "hao",
                "he",
                "hei",
                "hen",
                "heng",
                "hong",
                "hou",
                "hu",
                "hua",
                "huai",
                "huan",
                "huang",
                "hui",
                "hun",
                "huo",
                "ji",
                "jia",
                "jian",
                "jiang",
                "jiao",
                "jie",
                "jin",
                "jing",
                "jiong",
                "jiu",
                "ju",
                "juan",
                "jue",
                "jun",
                "ka",
                "kai",
                "kan",
                "kang",
                "kao",
                "ke",
                "kei",
                "ken",
                "keng",
                "kong",
                "kou",
                "ku",
                "kua",
                "kuai",
                "kuan",
                "kuang",
                "kui",
                "kun",
                "kuo",
                "la",
                "lai",
                "lan",
                "lang",
                "lao",
                "le",
                "lei",
                "leng",
                "li",
                "lia",
                "lian",
                "liang",
                "liao",
                "lie",
                "lin",
                "ling",
                "liu",
                "lo",
                "long",
                "lou",
                "lu",
                "luan",
                "lun",
                "luo",
                "lv",
                "lve",
                "ma",
                "mai",
                "man",
                "mang",
                "mao",
                "me",
                "mei",
                "men",
                "meng",
                "mi",
                "mian",
                "miao",
                "mie",
                "min",
                "ming",
                "miu",
                "mo",
                "mou",
                "mu",
                "na",
                "nai",
                "nan",
                "nang",
                "nao",
                "ne",
                "nei",
                "nen",
                "neng",
                "ni",
                "nian",
                "niang",
                "niao",
                "nie",
                "nin",
                "ning",
                "niu",
                "nong",
                "nou",
                "nu",
                "nuan",
                "nuo",
                "nv",
                "nve",
                "o",
                "ou",
                "pa",
                "pai",
                "pan",
                "pang",
                "pao",
                "pei",
                "pen",
                "peng",
                "pi",
                "pian",
                "piao",
                "pie",
                "pin",
                "ping",
                "po",
                "pou",
                "pu",
                "qi",
                "qia",
                "qian",
                "qiang",
                "qiao",
                "qie",
                "qin",
                "qing",
                "qiong",
                "qiu",
                "qu",
                "quan",
                "que",
                "qun",
                "ran",
                "rang",
                "rao",
                "re",
                "ren",
                "reng",
                "ri",
                "rong",
                "rou",
                "ru",
                "rua",
                "ruan",
                "rui",
                "run",
                "ruo",
                "sa",
                "sai",
                "san",
                "sang",
                "sao",
                "se",
                "sen",
                "seng",
                "sha",
                "shai",
                "shan",
                "shang",
                "shao",
                "she",
                "shei",
                "shen",
                "sheng",
                "shi",
                "shou",
                "shu",
                "shua",
                "shuai",
                "shuan",
                "shuang",
                "shui",
                "shun",
                "shuo",
                "si",
                "song",
                "sou",
                "su",
                "suan",
                "sui",
                "sun",
                "suo",
                "ta",
                "tai",
                "tan",
                "tang",
                "tao",
                "te",
                "teng",
                "ti",
                "tian",
                "tiao",
                "tie",
                "ting",
                "tong",
                "tou",
                "tu",
                "tuan",
                "tui",
                "tun",
                "tuo",
                "wa",
                "wai",
                "wan",
                "wang",
                "wei",
                "wen",
                "weng",
                "wo",
                "wu",
                "xi",
                "xia",
                "xian",
                "xiang",
                "xiao",
                "xie",
                "xin",
                "xing",
                "xiong",
                "xiu",
                "xu",
                "xuan",
                "xue",
                "xun",
                "ya",
                "yan",
                "yang",
                "yao",
                "ye",
                "yi",
                "yin",
                "ying",
                "yo",
                "yong",
                "you",
                "yu",
                "yuan",
                "yue",
                "yun",
                "za",
                "zai",
                "zan",
                "zang",
                "zao",
                "ze",
                "zei",
                "zen",
                "zeng",
                "zha",
                "zhai",
                "zhan",
                "zhang",
                "zhao",
                "zhe",
                "zhei",
                "zhen",
                "zheng",
                "zhi",
                "zhong",
                "zhou",
                "zhu",
                "zhua",
                "zhuai",
                "zhuan",
                "zhuang",
                "zhui",
                "zhun",
                "zhuo",
                "zi",
                "zong",
                "zou",
                "zu",
                "zuan",
                "zui",
                "zun",
                "zuo",
            )
    }
}
