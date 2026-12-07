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
        val syllableCount: Int = 1,
    )

    internal data class RawLexiconEntry(
        val syllables: List<String>,
        val weight: Int,
    )

    private data class BeamState(
        val code: String,
        val pathIdx: Int,
        val syllables: Int,
        val cost: Float,
    )

    private val buckets: Array<MutableList<Entry>> =
        Array(GlideGeometry.KEY_COUNT * GlideGeometry.KEY_COUNT) { ArrayList() }

    private val syllablesByFirst: Array<List<String>> = buildSyllablesByFirst(profile)

    init {
        for (entry in entries) {
            val idx = bucketIndex(entry.code)
            if (idx >= 0) buckets[idx].add(entry)
        }
    }

    fun decode(
        points: List<GlidePoint>,
        keyCenters: List<GlideKeyCenter>,
        limit: Int = 4,
    ): List<GlideCandidate> {
        if (points.size < 2 || keyCenters.isEmpty() || limit <= 0) return emptyList()
        val keyMap = GlideGeometry.KeyMap(keyCenters)
        val path = GlideGeometry.resample(points, keyMap) ?: return emptyList()

        val startKeys = keyMap.nearbyKeys(path.rawStartX, path.rawStartY, maxDistKeys = 1.35f, limit = 4)
        val endKeys = keyMap.nearbyKeys(path.rawEndX, path.rawEndY, maxDistKeys = 1.35f, limit = 4)
        if (startKeys.isEmpty() || endKeys.isEmpty()) return emptyList()

        val m = GlideGeometry.SAMPLE_COUNT
        val tmpRawX = FloatArray(32)
        val tmpRawY = FloatArray(32)
        val tplLocX = FloatArray(m)
        val tplLocY = FloatArray(m)
        val tplShapeX = FloatArray(m)
        val tplShapeY = FloatArray(m)

        val scored = ArrayList<GlideCandidate>(64)
        val seen = HashSet<String>(128)

        // Stage 1: Fast SHARK2 scoring over frequency-ranked Mandarin Pinyin/Shuangpin buckets.
        for ((sChar, sDist) in startKeys) {
            val sIdx = GlideGeometry.keyIndex(sChar)
            if (sIdx !in 0 until GlideGeometry.KEY_COUNT) continue
            for ((eChar, eDist) in endKeys) {
                val eIdx = GlideGeometry.keyIndex(eChar)
                if (eIdx !in 0 until GlideGeometry.KEY_COUNT) continue
                val bucket = buckets[sIdx * GlideGeometry.KEY_COUNT + eIdx]
                for (entry in bucket) {
                    if (!seen.add(entry.code)) continue
                    val tplLen =
                        GlideGeometry.buildWordTemplate(
                            word = entry.code,
                            keyMap = keyMap,
                            tmpRawX = tmpRawX,
                            tmpRawY = tmpRawY,
                            outLocX = tplLocX,
                            outLocY = tplLocY,
                            outShapeX = tplShapeX,
                            outShapeY = tplShapeY,
                        )
                    if (tplLen <= 0f) continue
                    val geomCost =
                        GlideGeometry.templateCost(
                            path = path,
                            tplLocX = tplLocX,
                            tplLocY = tplLocY,
                            tplShapeX = tplShapeX,
                            tplShapeY = tplShapeY,
                            tplLengthKeys = tplLen,
                        )
                    val totalGeom = geomCost + (sDist + eDist) * 0.45f
                    if (totalGeom > MAX_PINYIN_COST) continue
                    val score = -totalGeom + entry.logFreq * FREQ_WEIGHT
                    scored.add(GlideCandidate(text = entry.code, score = score, syllableCount = entry.syllableCount))
                }
            }
        }

        // Stage 2: Out-of-lexicon syllable beam fallback when the primary lexicon has no tight match.
        val bestLexiconScore = scored.maxOfOrNull { it.score } ?: Float.NEGATIVE_INFINITY
        if (scored.size < limit || bestLexiconScore < -0.55f) {
            decodeBeamFallback(
                path = path,
                keyMap = keyMap,
                startKeys = startKeys,
                endKeys = endKeys,
                seen = seen,
                out = scored,
                tmpRawX = tmpRawX,
                tmpRawY = tmpRawY,
                tplLocX = tplLocX,
                tplLocY = tplLocY,
                tplShapeX = tplShapeX,
                tplShapeY = tplShapeY,
            )
        }

        scored.sortByDescending { it.score }
        return scored.take(limit)
    }

    private fun decodeBeamFallback(
        path: GlideGeometry.ResampledPath,
        keyMap: GlideGeometry.KeyMap,
        startKeys: List<Pair<Char, Float>>,
        endKeys: List<Pair<Char, Float>>,
        seen: HashSet<String>,
        out: MutableList<GlideCandidate>,
        tmpRawX: FloatArray,
        tmpRawY: FloatArray,
        tplLocX: FloatArray,
        tplLocY: FloatArray,
        tplShapeX: FloatArray,
        tplShapeY: FloatArray,
    ) {
        val endKeyDist = endKeys.associate { it.first to it.second }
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
        val finished = HashMap<String, Pair<Float, Int>>(48)

        for ((sChar, sDist) in startKeys) {
            val sIdx = GlideGeometry.keyIndex(sChar)
            if (sIdx !in 0 until keyCount) continue
            for (syl in syllablesByFirst[sIdx]) {
                val aligned = alignSyllable(syl, 0, distTable, m) ?: continue
                val nextIdx = aligned.first
                val stepCost = sDist * 0.7f + aligned.second
                beam.add(BeamState(syl, nextIdx, 1, stepCost))
                if (nextIdx >= m - 4) {
                    val eDist = endKeyDist[syl.last()]
                    if (eDist != null) {
                        val total = stepCost + eDist * 0.7f
                        val prev = finished[syl]
                        if (prev == null || total < prev.first) finished[syl] = total to 1
                    }
                }
            }
        }
        beam.sortBy { it.cost }
        if (beam.size > BEAM_WIDTH) beam = ArrayList(beam.subList(0, BEAM_WIDTH))

        for (step in 2..MAX_SYLLABLES) {
            if (beam.isEmpty()) break
            val bestPerKey = HashMap<Long, BeamState>(BEAM_WIDTH * 2)
            for (st in beam) {
                if (st.pathIdx >= m - 1) continue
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
                        val aligned = alignSyllable(syl, bestStartIdx, distTable, m) ?: continue
                        val nextIdx = aligned.first
                        val newCost = st.cost + aligned.second + SYLLABLE_PENALTY
                        val combined = st.code + syl
                        if (nextIdx >= m - 4) {
                            val eDist = endKeyDist[syl.last()]
                            if (eDist != null) {
                                val total = newCost + eDist * 0.7f
                                val prev = finished[combined]
                                if (prev == null || total < prev.first) finished[combined] = total to step
                            }
                        }
                        if (step < MAX_SYLLABLES && nextIdx < m - 1) {
                            val dedupKey = (combined.hashCode().toLong() shl 6) or nextIdx.toLong()
                            val existing = bestPerKey[dedupKey]
                            if (existing == null || newCost < existing.cost) {
                                bestPerKey[dedupKey] = BeamState(combined, nextIdx, step, newCost)
                            }
                        }
                    }
                }
            }
            val nextBeam = ArrayList(bestPerKey.values)
            nextBeam.sortBy { it.cost }
            beam = if (nextBeam.size > BEAM_WIDTH) ArrayList(nextBeam.subList(0, BEAM_WIDTH)) else nextBeam
        }

        for ((code, meta) in finished.entries.sortedBy { it.value.first }.take(RESCORE_LIMIT)) {
            if (!seen.add(code)) continue
            val tplLen =
                GlideGeometry.buildWordTemplate(
                    word = code,
                    keyMap = keyMap,
                    tmpRawX = tmpRawX,
                    tmpRawY = tmpRawY,
                    outLocX = tplLocX,
                    outLocY = tplLocY,
                    outShapeX = tplShapeX,
                    outShapeY = tplShapeY,
                )
            if (tplLen <= 0f) continue
            val geomCost =
                GlideGeometry.templateCost(
                    path = path,
                    tplLocX = tplLocX,
                    tplLocY = tplLocY,
                    tplShapeX = tplShapeX,
                    tplShapeY = tplShapeY,
                    tplLengthKeys = tplLen,
                )
            val sDist = keyMap.keyDistance(path.rawStartX, path.rawStartY, code.first())
            val eDist = keyMap.keyDistance(path.rawEndX, path.rawEndY, code.last())
            val totalGeom = geomCost + (sDist + eDist) * 0.45f
            if (totalGeom <= MAX_PINYIN_COST) {
                // OOV syllable sequences receive a modest prior below known lexicon words.
                out.add(GlideCandidate(text = code, score = -totalGeom - OOV_PENALTY, syllableCount = meta.second))
            }
        }
    }

    private fun alignSyllable(
        syl: String,
        startIdx: Int,
        distTable: Array<FloatArray>,
        m: Int,
    ): Pair<Int, Float>? {
        var cur = startIdx
        var sumDist = 0f
        val len = syl.length
        for (i in 0 until len) {
            val kIdx = GlideGeometry.keyIndex(syl[i])
            if (kIdx !in 0 until GlideGeometry.KEY_COUNT) return null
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
            if (bestD > MAX_LETTER_DIST) return null
            sumDist += bestD + LETTER_STEP_COST
            cur = bestI
        }
        return cur to sumDist
    }

    companion object {
        private const val FREQ_WEIGHT = 0.20f
        private const val OOV_PENALTY = 0.25f
        private const val BEAM_WIDTH = 36
        private const val MAX_SYLLABLES = 4
        private const val MAX_STEP_PER_LETTER = 7
        private const val MAX_LETTER_DIST = 1.40f
        private const val LETTER_STEP_COST = 0.08f
        private const val SYLLABLE_PENALTY = 0.16f
        private const val RESCORE_LIMIT = 32
        private const val MAX_PINYIN_COST = 2.55f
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
            val aggregated = LinkedHashMap<String, Pair<Long, Int>>(20000)
            for (raw in rawBundledLexicon) {
                val code = SongyanShuangpin.encodeSyllables(raw.syllables, profile) ?: continue
                if (!hasDistinctKeys(code)) continue
                val existing = aggregated[code]
                val totalWeight = (existing?.first ?: 0L) + raw.weight.toLong()
                // Lexicon is sorted descending by weight, so the first entry's syllable count is primary.
                val sylCount = existing?.second ?: raw.syllables.size
                aggregated[code] = totalWeight to sylCount
            }
            val out = ArrayList<Entry>(aggregated.size)
            for ((code, meta) in aggregated) {
                val logFreq = (ln(meta.first.coerceAtLeast(1L).toDouble()) / 2.8).toFloat()
                out.add(Entry(code = code, logFreq = logFreq, syllableCount = meta.second))
            }
            return out
        }

        private fun buildSyllablesByFirst(profile: SongyanGlideProfile): Array<List<String>> {
            val groups = Array(GlideGeometry.KEY_COUNT) { LinkedHashSet<String>() }
            for (syl in VALID_SYLLABLES) {
                val encoded = SongyanShuangpin.encodeSyllable(syl, profile) ?: continue
                val idx = GlideGeometry.keyIndex(encoded.first())
                if (idx in 0 until GlideGeometry.KEY_COUNT) {
                    groups[idx].add(encoded)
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
