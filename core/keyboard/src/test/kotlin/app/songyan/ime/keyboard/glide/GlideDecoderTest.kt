package app.songyan.ime.keyboard.glide

import app.songyan.ime.keyboard.support.EnglishNextWordModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class GlideDecoderTest {
    /** Standard 26-key QWERTY layout in pixel coordinates (100px x 120px keys). */
    private val qwerty: List<GlideKeyCenter> =
        buildList {
            val kw = 100f
            val kh = 120f
            val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 50f, "zxcvbnm" to 150f)
            rows.forEachIndexed { r, (letters, xOffset) ->
                letters.forEachIndexed { c, ch ->
                    add(GlideKeyCenter(ch, xOffset + c * kw + kw / 2f, r * kh + kh / 2f, kw, kh))
                }
            }
        }

    /** Standard 26-key QWERTY layout + `;` to the right of `l` (matching `songyan_mspy`'s 26+`;` layout). */
    private val qwertyWithSemicolon: List<GlideKeyCenter> =
        qwerty + GlideKeyCenter(';', 50f + 9 * 100f + 50f, 1 * 120f + 60f, 100f, 120f)

    /** Synthesizes a realistic slightly-noisy curved finger swipe through [word]. */
    private fun swipePath(
        word: String,
        jitterX: Float = 0f,
        jitterY: Float = 0f,
        layout: List<GlideKeyCenter> = qwerty,
    ): List<GlidePoint> {
        val byChar = layout.associateBy { it.ch }
        val anchors = word.lowercase().mapNotNull { byChar[it] }
        val out = ArrayList<GlidePoint>()
        for (i in 0 until anchors.size - 1) {
            val a = anchors[i]
            val b = anchors[i + 1]
            val steps = 8
            for (s in 0 until steps) {
                val u = s.toFloat() / steps
                // Subtle thumb drift & curve so tests don't rely on robotic center-to-center lines.
                val ox = if (s % 2 == 0) jitterX else -jitterX * 0.5f
                val oy = if (s % 2 == 0) jitterY else -jitterY * 0.5f
                out.add(GlidePoint(a.x + (b.x - a.x) * u + ox, a.y + (b.y - a.y) * u + oy))
            }
        }
        val last = anchors.last()
        out.add(GlidePoint(last.x + jitterX * 0.5f, last.y + jitterY * 0.5f))
        return out
    }

    @Test
    fun englishDecoderDecodesCommonWordsWithRealisticThumbJitter() {
        val decoder = EnglishGlideDecoder()
        val cases = listOf("hello", "world", "thanks", "android", "keyboard", "please", "morning", "quick")
        for (word in cases) {
            val cands = decoder.decode(swipePath(word, jitterX = 14f, jitterY = 12f), qwerty, limit = 3)
            assertTrue("Expected $word in top-3, got $cands", cands.any { it.text.equals(word, ignoreCase = true) })
            assertEquals("Expected $word as top-1, got $cands", word, cands.first().text.lowercase())
        }
    }

    @Test
    fun englishDecoderFusesLearnedCustomWordsAndBigrams() {
        val decoder = EnglishGlideDecoder()
        val memory = EnglishNextWordModel()
        repeat(3) { memory.learnWord("HyperOS") }
        repeat(3) { memory.learnWord("emmmm") }

        val learned = memory.snapshot().words

        val hyper = decoder.decode(swipePath("hyperos", jitterX = 10f, jitterY = 10f), qwerty, learnedWords = learned)
        assertEquals("HyperOS", hyper.firstOrNull()?.text)

        val emm = decoder.decode(swipePath("emmmm", jitterX = 8f, jitterY = 8f), qwerty, learnedWords = learned)
        assertTrue("Expected emmmm in top-3, got $emm", emm.any { it.text == "emmmm" })
    }

    @Test
    fun pinyinDecoderDecodesCommonMultiSyllableWords() {
        val decoder = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN)
        val cases = listOf("nihao", "zhongguo", "xiexie", "women", "shenme", "jintian", "keyi", "zhidao")
        for (pinyin in cases) {
            val cands = decoder.decode(swipePath(pinyin, jitterX = 12f, jitterY = 10f), qwerty, limit = 4)
            assertTrue("Expected $pinyin in top-4, got $cands", cands.any { it.text == pinyin })
        }
    }

    @Test
    fun songyanShuangpinMatchesSongyanAlgebraForAll414Syllables() {
        // Every canonical Mandarin syllable encodes to a clean 2-char double-pinyin key pair.
        for (profile in listOf(SongyanGlideProfile.FLYPY, SongyanGlideProfile.ZIRANMA, SongyanGlideProfile.MSPY)) {
            for (syl in PinyinGlideDecoder.VALID_SYLLABLES) {
                val encoded = SongyanShuangpin.encodeSyllable(syl, profile)
                assertTrue(
                    "Bad encoding for $syl in $profile: $encoded",
                    encoded != null && encoded.length == 2 && encoded.all { GlideGeometry.keyIndex(it) >= 0 },
                )
            }
        }
        // Spot-check exact `songyan_algebra.yaml` mappings across Flypy, Ziranma, and MSPY.
        assertEquals("nihc", SongyanShuangpin.encodeSyllables(listOf("ni", "hao"), SongyanGlideProfile.FLYPY))
        assertEquals("vsgo", SongyanShuangpin.encodeSyllables(listOf("zhong", "guo"), SongyanGlideProfile.FLYPY))
        assertEquals("jbtm", SongyanShuangpin.encodeSyllables(listOf("jin", "tian"), SongyanGlideProfile.FLYPY))
        assertEquals("ahee", SongyanShuangpin.encodeSyllables(listOf("ang", "e"), SongyanGlideProfile.FLYPY))

        assertEquals("nihk", SongyanShuangpin.encodeSyllables(listOf("ni", "hao"), SongyanGlideProfile.ZIRANMA))
        assertEquals("vsgo", SongyanShuangpin.encodeSyllables(listOf("zhong", "guo"), SongyanGlideProfile.ZIRANMA))
        assertEquals("jntm", SongyanShuangpin.encodeSyllables(listOf("jin", "tian"), SongyanGlideProfile.ZIRANMA))
        assertEquals("vidk", SongyanShuangpin.encodeSyllables(listOf("zhi", "dao"), SongyanGlideProfile.ZIRANMA))

        assertEquals("nihk", SongyanShuangpin.encodeSyllables(listOf("ni", "hao"), SongyanGlideProfile.MSPY))
        assertEquals("q;", SongyanShuangpin.encodeSyllables(listOf("qing"), SongyanGlideProfile.MSPY))
        assertEquals("ojqr", SongyanShuangpin.encodeSyllables(listOf("an", "quan"), SongyanGlideProfile.MSPY))
        assertEquals("or", SongyanShuangpin.encodeSyllables(listOf("er"), SongyanGlideProfile.MSPY))
        assertEquals("ny", SongyanShuangpin.encodeSyllables(listOf("nv"), SongyanGlideProfile.MSPY))
    }

    @Test
    fun flypyZiranmaAndMspyShuangpinDecodersDecodeCommonWordsWithThumbJitter() {
        val flypy = PinyinGlideDecoder(SongyanGlideProfile.FLYPY)
        for (code in listOf("nihc", "vsgo", "womf", "ufme", "jbtm", "vidc")) {
            val cands = flypy.decode(swipePath(code, jitterX = 12f, jitterY = 10f), qwerty, limit = 4)
            assertTrue("Flypy expected $code in top-4, got $cands", cands.any { it.text == code })
        }

        val ziranma = PinyinGlideDecoder(SongyanGlideProfile.ZIRANMA)
        for (code in listOf("nihk", "vsgo", "womf", "ufme", "jntm", "vidk")) {
            val cands = ziranma.decode(swipePath(code, jitterX = 12f, jitterY = 10f), qwerty, limit = 4)
            assertTrue("Ziranma expected $code in top-4, got $cands", cands.any { it.text == code })
        }

        val mspy = PinyinGlideDecoder(SongyanGlideProfile.MSPY)
        for (code in listOf("nihk", "vsgo", "q;", "ojqr", "jntm")) {
            val path = swipePath(code, jitterX = 10f, jitterY = 10f, layout = qwertyWithSemicolon)
            val cands = mspy.decode(path, qwertyWithSemicolon, limit = 4)
            assertTrue("MSPY expected $code in top-4, got $cands", cands.any { it.text == code })
        }
    }

    @Test
    fun fullPinyinGlideMatchesTheLueSpellingTheSchemeAccepts() {
        // The scheme types 略/虐 as `lue`/`nue` as well as `lve`/`nve`; a finger travelling l, u, e
        // must reach the same words.
        val decoder = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN)
        for (code in listOf("zhanlue", "celue")) {
            val cands = decoder.decode(swipePath(code, jitterX = 12f, jitterY = 10f), qwerty, limit = 4)
            assertEquals("Expected $code as top-1, got $cands", code, cands.first().text)
        }
        val nue = decoder.decode(swipePath("nue", jitterX = 12f, jitterY = 10f), qwerty, limit = 4)
        assertTrue("Expected nue in top-4, got $nue", nue.any { it.text == "nue" })
        val zhanlve = decoder.decode(swipePath("zhanlve", jitterX = 12f, jitterY = 10f), qwerty, limit = 4)
        assertEquals("the lve spelling still decodes", "zhanlve", zhanlve.first().text)
    }

    @Test
    fun overshootOntoReturnOrSpaceStillDecodesPinyinAndEnglish() {
        val pinyin = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN)
        val returnCorner = GlidePoint(960f, 380f)
        val spaceCenter = GlidePoint(500f, 400f)

        // Exact gesture from real-device report: `m -> a -> n` momentum carrying past `m` onto Return.
        val manOvershoot =
            swipePath("man", jitterX = 6f, jitterY = 6f) +
                listOf(
                    GlidePoint(790f, 310f),
                    GlidePoint(840f, 330f),
                    GlidePoint(900f, 355f),
                    returnCorner,
                )
        val manCands = pinyin.decode(manOvershoot, qwerty, limit = 4)
        assertEquals(
            "man with Return overshoot should decode to man, got $manCands",
            "man",
            manCands.firstOrNull()?.text,
        )

        // Multi-syllable words ending on `n` (`women`, `jintian`) overshooting past `m` onto Return.
        for (word in listOf("women", "jintian")) {
            val overshot =
                swipePath(word, jitterX = 6f, jitterY = 6f) +
                    listOf(GlidePoint(820f, 325f), GlidePoint(890f, 355f), returnCorner)
            val cands = pinyin.decode(overshot, qwerty, limit = 4)
            assertTrue("$word with Return overshoot should stay in top-4, got $cands", cands.any { it.text == word })
        }

        // Overshooting straight down onto Space after `hao`.
        val haoOvershoot =
            swipePath("hao", jitterX = 6f, jitterY = 6f) +
                listOf(GlidePoint(750f, 240f), GlidePoint(620f, 330f), spaceCenter)
        val haoCands = pinyin.decode(haoOvershoot, qwerty, limit = 4)
        assertTrue("hao with Space overshoot should keep decoding, got $haoCands", haoCands.isNotEmpty())

        // English word `man` overshooting past `m` onto Return still recovers `man` in top-4 (instead of dropping).
        val english = EnglishGlideDecoder()
        val enCands = english.decode(manOvershoot, qwerty, limit = 4)
        assertTrue(
            "English man with Return overshoot should keep man in top-4, got $enCands",
            enCands.any { it.text.equals("man", ignoreCase = true) },
        )
        // English `hello` overshooting upward above `o` into the candidate bar still decodes `hello` as top-1.
        val helloOvershoot =
            swipePath("hello", jitterX = 6f, jitterY = 6f) +
                listOf(GlidePoint(855f, -70f), GlidePoint(860f, -160f))
        val helloCands = english.decode(helloOvershoot, qwerty, limit = 4)
        assertEquals(
            "English hello with top-edge overshoot should decode to hello, got $helloCands",
            "hello",
            helloCands.firstOrNull()?.text,
        )

        // A short 2-key stub (`h -> g -> f`) must not jump to a sprawling multi-syllable word like `gongneng`.
        val shortStub = swipePath("hgf", jitterX = 4f, jitterY = 4f)
        val stubCands = pinyin.decode(shortStub, qwerty, limit = 1)
        assertTrue(
            "short stub should not decode to gongneng, got $stubCands",
            stubCands.firstOrNull()?.text != "gongneng",
        )
    }

    @Test
    fun cancelledDecodeStopsAndReturnsNothing() {
        val english = EnglishGlideDecoder()
        assertTrue(english.decode(swipePath("hello"), qwerty, isCancelled = { true }).isEmpty())
        val pinyin = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN)
        assertTrue(pinyin.decode(swipePath("nihao"), qwerty, isCancelled = { true }).isEmpty())
        var polls = 0
        pinyin.decode(swipePath("qwpzm"), qwerty, isCancelled = { ++polls > 3 })
        assertEquals("the decoder stops at the first poll after cancellation", 4, polls)
    }

    @Test
    fun nearbyKeysKeepsEveryLetterOnMergedPhysicalKeysWithinLimit() {
        val groups =
            listOf(
                Triple("abc", 0f, 0f),
                Triple("def", 100f, 0f),
                Triple("ghi", 200f, 0f),
                Triple("jkl", 0f, 100f),
                Triple("mno", 100f, 100f),
            )
        val centers =
            groups.flatMap { (letters, x, y) ->
                letters.map { ch -> GlideKeyCenter(ch = ch, x = x, y = y, width = 100f, height = 100f) }
            }
        val keyMap = GlideGeometry.KeyMap(centers)
        val nearby = keyMap.nearbyKeys(100f, 0f, maxDistKeys = 1.5f, limit = 4)
        assertEquals("abcdefghimno".toSet(), nearby.map { it.first }.toSet())
    }

    /** Reference uncached English static-lexicon decode using [GlideGeometry.Gesture.score] directly. */
    private fun decodeEnglishUncached(
        entries: List<EnglishGlideDecoder.Entry>,
        points: List<GlidePoint>,
        keyCenters: List<GlideKeyCenter>,
        limit: Int = 4,
    ): List<GlideCandidate> {
        val buckets = Array(26 * 26) { ArrayList<EnglishGlideDecoder.Entry>() }
        for (entry in entries) {
            if (entry.normalized.length < 2) continue
            val s = entry.normalized.first() - 'a'
            val e = entry.normalized.last() - 'a'
            if (s in 0..25 && e in 0..25) buckets[s * 26 + e].add(entry)
        }
        return decodeEnglishBucketsUncached(buckets, points, keyCenters, limit)
    }

    private fun decodeEnglishBucketsUncached(
        buckets: Array<ArrayList<EnglishGlideDecoder.Entry>>,
        points: List<GlidePoint>,
        keyCenters: List<GlideKeyCenter>,
        limit: Int = 4,
    ): List<GlideCandidate> {
        val gesture = GlideGeometry.Gesture.prepare(points, keyCenters) ?: return emptyList()
        val allowPointTemplate = gesture.path.totalLengthKeys <= 0.5f
        val weights = GlideGeometry.Weights(anchor = 0.45f, frequency = 0.24f, maxCost = 3.05f)
        val scored = ArrayList<GlideCandidate>(64)
        val seen = HashSet<String>(128)
        for ((sChar, sDist) in gesture.startKeys) {
            val sIdx = sChar - 'a'
            if (sIdx !in 0..25) continue
            for ((eChar, eDist) in gesture.endKeys) {
                val eIdx = eChar - 'a'
                if (eIdx !in 0..25) continue
                for (entry in buckets[sIdx * 26 + eIdx]) {
                    if (!seen.add(entry.normalized)) continue
                    val score =
                        gesture.score(
                            entry.normalized,
                            entry.logFreq,
                            sDist,
                            eDist,
                            weights,
                            allowPointTemplate,
                        )
                    if (!score.isNaN()) scored.add(GlideCandidate(text = entry.word, score = score))
                }
            }
        }
        scored.sortByDescending { it.score }
        return scored.take(limit)
    }

    /** Reference uncached Pinyin Stage 1 decode using [GlideGeometry.Gesture.score] directly. */
    private fun decodePinyinBucketsUncached(
        buckets: Array<ArrayList<PinyinGlideDecoder.Entry>>,
        points: List<GlidePoint>,
        keyCenters: List<GlideKeyCenter>,
        limit: Int = 4,
    ): List<GlideCandidate> {
        val gesture = GlideGeometry.Gesture.prepare(points, keyCenters) ?: return emptyList()
        val weights = GlideGeometry.Weights(anchor = 0.28f, frequency = 0.25f, maxCost = 2.95f)
        val scored = ArrayList<GlideCandidate>(64)
        val seen = HashSet<String>(128)
        for ((sChar, sDist) in gesture.startKeys) {
            val sIdx = GlideGeometry.keyIndex(sChar)
            if (sIdx !in 0 until GlideGeometry.KEY_COUNT) continue
            for ((eChar, eDist) in gesture.endKeys) {
                val eIdx = GlideGeometry.keyIndex(eChar)
                if (eIdx !in 0 until GlideGeometry.KEY_COUNT) continue
                for (entry in buckets[sIdx * GlideGeometry.KEY_COUNT + eIdx]) {
                    if (!seen.add(entry.code)) continue
                    val score = gesture.score(entry.code, entry.logFreq, sDist, eDist, weights)
                    if (!score.isNaN()) scored.add(GlideCandidate(text = entry.code, score = score))
                }
            }
        }
        scored.sortByDescending { it.score }
        return scored.take(limit)
    }

    private fun buildPinyinBuckets(
        entries: List<PinyinGlideDecoder.Entry>,
    ): Array<ArrayList<PinyinGlideDecoder.Entry>> {
        val buckets = Array(GlideGeometry.KEY_COUNT * GlideGeometry.KEY_COUNT) { ArrayList<PinyinGlideDecoder.Entry>() }
        for (entry in entries) {
            if (entry.code.length < 2) continue
            val s = GlideGeometry.keyIndex(entry.code.first())
            val e = GlideGeometry.keyIndex(entry.code.last())
            if (s in 0 until GlideGeometry.KEY_COUNT && e in 0 until GlideGeometry.KEY_COUNT) {
                buckets[s * GlideGeometry.KEY_COUNT + e].add(entry)
            }
        }
        return buckets
    }

    private fun assertCandidatesMatch(
        label: String,
        expected: List<GlideCandidate>,
        actual: List<GlideCandidate>,
    ) {
        assertEquals("$label: candidate count mismatch", expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("$label[$i] text mismatch", expected[i].text, actual[i].text)
            assertEquals("$label[$i] score mismatch", expected[i].score, actual[i].score, 1e-6f)
        }
    }

    @Test
    fun cachedDecodeMatchesUncachedScoringForEnglishAndPinyin() {
        val enEntries = EnglishGlideDecoder.loadBundledLexicon()
        val english = EnglishGlideDecoder(enEntries)
        for (word in listOf("hello", "world", "android", "keyboard", "please", "quick")) {
            val path = swipePath(word, jitterX = 11f, jitterY = 9f)
            val expected = decodeEnglishUncached(enEntries, path, qwerty, limit = 6)
            val cold = english.decode(path, qwerty, limit = 6)
            val warm = english.decode(path, qwerty, limit = 6)
            assertCandidatesMatch("English cold $word", expected, cold)
            assertCandidatesMatch("English warm $word", expected, warm)
        }

        // Point-template path (`allowPointTemplate == true`) must also match uncached scoring.
        val oKey = qwerty.first { it.ch == 'o' }
        val pointPath = listOf(GlidePoint(oKey.x, oKey.y), GlidePoint(oKey.x + 2f, oKey.y + 1f))
        val pointExpected = decodeEnglishUncached(enEntries, pointPath, qwerty, limit = 4)
        val pointCold = english.decode(pointPath, qwerty, limit = 4)
        val pointWarm = english.decode(pointPath, qwerty, limit = 4)
        assertCandidatesMatch("English point cold", pointExpected, pointCold)
        assertCandidatesMatch("English point warm", pointExpected, pointWarm)

        // Pinyin Stage 1 equivalence on common words (bestLexiconScore >= -0.55f, so Stage 2 is not triggered).
        val pyEntries = PinyinGlideDecoder.encodeBundledLexicon(SongyanGlideProfile.QUANPIN)
        val pyBuckets = buildPinyinBuckets(pyEntries)
        val pinyin = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN, pyEntries)
        for (code in listOf("nihao", "zhongguo", "women", "shenme", "jintian", "zhidao")) {
            val path = swipePath(code, jitterX = 6f, jitterY = 5f)
            val expected = decodePinyinBucketsUncached(pyBuckets, path, qwerty, limit = 4)
            val cold = pinyin.decode(path, qwerty, limit = 4)
            val warm = pinyin.decode(path, qwerty, limit = 4)
            assertCandidatesMatch("Pinyin cold $code", expected, cold)
            assertCandidatesMatch("Pinyin warm $code", expected, warm)
        }
    }

    @Test
    fun templateCacheReusesWarmBucketsAndIgnoresTransportField() {
        val english = EnglishGlideDecoder()
        val helloPath = swipePath("hello", jitterX = 8f, jitterY = 6f)
        val first = english.decode(helloPath, qwerty, limit = 4)
        val buildsAfterFirst = english.templateCache.bucketBuildCount
        val templatesAfterFirst = english.templateCache.templateBuildCount
        assertTrue("First decode should lazily materialize accessed buckets", buildsAfterFirst > 0)
        assertTrue(
            "Only accessed buckets should materialize (bounded memory)",
            english.templateCache.materializedBucketCount < 64,
        )

        // Repeat decode with identical keyCenters -> zero new bucket builds.
        val second = english.decode(helloPath, qwerty, limit = 4)
        assertCandidatesMatch("English repeat hit", first, second)
        assertEquals(buildsAfterFirst, english.templateCache.bucketBuildCount)
        assertEquals(templatesAfterFirst, english.templateCache.templateBuildCount)
        assertEquals(0L, english.templateCache.geometryInvalidationCount)

        // Changing only `transport` keeps the same geometry key -> cache hit.
        val differentTransport = qwerty.map { it.copy(transport = 'x') }
        val third = english.decode(helloPath, differentTransport, limit = 4)
        assertCandidatesMatch("English transport-only change hit", first, third)
        assertEquals(buildsAfterFirst, english.templateCache.bucketBuildCount)
        assertEquals(0L, english.templateCache.geometryInvalidationCount)

        // Same check for PinyinGlideDecoder.
        val pinyin = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN)
        val nihaoPath = swipePath("nihao", jitterX = 8f, jitterY = 6f)
        val pyFirst = pinyin.decode(nihaoPath, qwerty, limit = 4)
        val pyBuildsAfterFirst = pinyin.templateCache.bucketBuildCount
        assertTrue("First Pinyin decode should lazily materialize accessed buckets", pyBuildsAfterFirst > 0)
        val pySecond = pinyin.decode(nihaoPath, differentTransport, limit = 4)
        assertCandidatesMatch("Pinyin repeat hit", pyFirst, pySecond)
        assertEquals(pyBuildsAfterFirst, pinyin.templateCache.bucketBuildCount)
        assertEquals(0L, pinyin.templateCache.geometryInvalidationCount)
    }

    @Test
    fun layoutChangeInvalidatesPreviousGeometryCacheAndProducesAccurateScores() {
        val english = EnglishGlideDecoder()
        val pinyin = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN)

        // Landscape / rotated layout with wider keys and horizontally mirrored columns.
        val landscapeQwerty: List<GlideKeyCenter> =
            buildList {
                val kw = 160f
                val kh = 95f
                val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 80f, "zxcvbnm" to 240f)
                rows.forEachIndexed { r, (letters, xOffset) ->
                    letters.forEachIndexed { c, ch ->
                        add(GlideKeyCenter(ch, xOffset + c * kw + kw / 2f, r * kh + kh / 2f, kw, kh))
                    }
                }
            }

        // Warm portrait layout with several words.
        for (word in listOf("hello", "world", "keyboard", "android")) {
            english.decode(swipePath(word, layout = qwerty), qwerty, limit = 4)
        }
        val portraitBuilds = english.templateCache.bucketBuildCount
        val portraitMaterialized = english.templateCache.materializedBucketCount
        assertTrue(portraitMaterialized > 0)

        // Switch to landscape layout -> previous geometry snapshot must be discarded and invalidated.
        val landscapeHello = swipePath("hello", jitterX = 10f, jitterY = 8f, layout = landscapeQwerty)
        val enLandscape = english.decode(landscapeHello, landscapeQwerty, limit = 4)
        assertEquals("hello", enLandscape.firstOrNull()?.text)
        assertEquals(1L, english.templateCache.geometryInvalidationCount)
        assertTrue(english.templateCache.bucketBuildCount > portraitBuilds)
        assertTrue(
            "After invalidation, only buckets for the new layout should be materialized",
            english.templateCache.materializedBucketCount <= portraitMaterialized,
        )

        // Same invalidation test for PinyinGlideDecoder.
        pinyin.decode(swipePath("nihao", layout = qwerty), qwerty, limit = 4)
        val pyPortraitBuilds = pinyin.templateCache.bucketBuildCount
        val pyLandscapePath = swipePath("zhongguo", jitterX = 10f, jitterY = 8f, layout = landscapeQwerty)
        val pyLandscape = pinyin.decode(pyLandscapePath, landscapeQwerty, limit = 4)
        assertTrue("Expected zhongguo on landscape layout, got $pyLandscape", pyLandscape.any { it.text == "zhongguo" })
        assertEquals(1L, pinyin.templateCache.geometryInvalidationCount)
        assertTrue(pinyin.templateCache.bucketBuildCount > pyPortraitBuilds)
    }

    @Test
    fun concurrentDecodingIsThreadSafeAcrossSteadyAndChangingLayouts() {
        val english = EnglishGlideDecoder()
        val pinyin = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN)

        val scaledQwerty =
            qwerty.map {
                it.copy(x = it.x * 1.45f, y = it.y * 0.85f, width = it.width * 1.45f, height = it.height * 0.85f)
            }

        val enWords = listOf("hello", "world", "thanks", "android", "keyboard", "please")
        val pyWords = listOf("nihao", "zhongguo", "women", "shenme", "jintian", "zhidao")
        val enPathsA = enWords.map { swipePath(it, jitterX = 6f, jitterY = 5f, layout = qwerty) }
        val enPathsB = enWords.map { swipePath(it, jitterX = 6f, jitterY = 5f, layout = scaledQwerty) }
        val pyPathsA = pyWords.map { swipePath(it, jitterX = 6f, jitterY = 5f, layout = qwerty) }
        val pyPathsB = pyWords.map { swipePath(it, jitterX = 6f, jitterY = 5f, layout = scaledQwerty) }

        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val startGate = CountDownLatch(1)
            val tasks =
                (0 until threads).map { tid ->
                    Callable {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        for (iter in 0 until 20) {
                            val useAlt = (tid + iter) % 3 == 0
                            val layout = if (useAlt) scaledQwerty else qwerty
                            val idx = (tid + iter) % enWords.size
                            val enRes =
                                english.decode(
                                    if (useAlt) enPathsB[idx] else enPathsA[idx],
                                    layout,
                                    limit = 3,
                                )
                            assertEquals(
                                "Concurrent English mismatch for ${enWords[idx]}",
                                enWords[idx],
                                enRes.firstOrNull()?.text?.lowercase(),
                            )
                            val pyRes =
                                pinyin.decode(
                                    if (useAlt) pyPathsB[idx] else pyPathsA[idx],
                                    layout,
                                    limit = 4,
                                )
                            assertTrue(
                                "Concurrent Pinyin mismatch for ${pyWords[idx]}: $pyRes",
                                pyRes.any { it.text == pyWords[idx] },
                            )
                        }
                    }
                }
            val futures = tasks.map { pool.submit(it) }
            startGate.countDown()
            for (f in futures) {
                f.get(30, TimeUnit.SECONDS)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun warmTemplateCacheSignificantlyReducesDecodeLatencyBenchmark() {
        val enEntries = EnglishGlideDecoder.loadBundledLexicon()
        val enBuckets = Array(26 * 26) { ArrayList<EnglishGlideDecoder.Entry>() }
        for (entry in enEntries) {
            if (entry.normalized.length < 2) continue
            val s = entry.normalized.first() - 'a'
            val e = entry.normalized.last() - 'a'
            if (s in 0..25 && e in 0..25) enBuckets[s * 26 + e].add(entry)
        }
        val english = EnglishGlideDecoder(enEntries)

        val pyEntries = PinyinGlideDecoder.encodeBundledLexicon(SongyanGlideProfile.QUANPIN)
        val pyBuckets = buildPinyinBuckets(pyEntries)
        val pinyin = PinyinGlideDecoder(SongyanGlideProfile.QUANPIN, pyEntries)

        val enSwipes =
            listOf("hello", "world", "thanks", "android", "keyboard", "please", "morning", "quick")
                .map { swipePath(it, jitterX = 10f, jitterY = 8f) }
        val pySwipes =
            listOf("nihao", "zhongguo", "women", "shenme", "jintian", "zhidao", "keyi", "xiexie")
                .map { swipePath(it, jitterX = 8f, jitterY = 6f) }

        // Warm up JIT and materialize buckets for the fixed swipe sets.
        repeat(10) {
            for (path in enSwipes) {
                decodeEnglishBucketsUncached(enBuckets, path, qwerty, limit = 4)
                english.decode(path, qwerty, limit = 4)
            }
            for (path in pySwipes) {
                decodePinyinBucketsUncached(pyBuckets, path, qwerty, limit = 4)
                pinyin.decode(path, qwerty, limit = 4)
            }
        }

        val rounds = 30
        val enBuildsBefore = english.templateCache.bucketBuildCount
        val pyBuildsBefore = pinyin.templateCache.bucketBuildCount

        val enUncachedStart = System.nanoTime()
        var enUncachedSink = 0
        repeat(rounds) {
            for (path in enSwipes) {
                enUncachedSink += decodeEnglishBucketsUncached(enBuckets, path, qwerty, limit = 4).size
            }
        }
        val enUncachedNs = System.nanoTime() - enUncachedStart

        val enWarmStart = System.nanoTime()
        var enWarmSink = 0
        repeat(rounds) {
            for (path in enSwipes) {
                enWarmSink += english.decode(path, qwerty, limit = 4).size
            }
        }
        val enWarmNs = System.nanoTime() - enWarmStart

        val pyUncachedStart = System.nanoTime()
        var pyUncachedSink = 0
        repeat(rounds) {
            for (path in pySwipes) {
                pyUncachedSink += decodePinyinBucketsUncached(pyBuckets, path, qwerty, limit = 4).size
            }
        }
        val pyUncachedNs = System.nanoTime() - pyUncachedStart

        val pyWarmStart = System.nanoTime()
        var pyWarmSink = 0
        repeat(rounds) {
            for (path in pySwipes) {
                pyWarmSink += pinyin.decode(path, qwerty, limit = 4).size
            }
        }
        val pyWarmNs = System.nanoTime() - pyWarmStart

        assertEquals(enUncachedSink, enWarmSink)
        assertTrue(pyWarmSink >= pyUncachedSink)

        // Fail immediately if caching was bypassed during warm rounds.
        assertEquals(
            "English warm benchmark must not rebuild cached buckets",
            enBuildsBefore,
            english.templateCache.bucketBuildCount,
        )
        assertEquals(
            "Pinyin warm benchmark must not rebuild cached buckets",
            pyBuildsBefore,
            pinyin.templateCache.bucketBuildCount,
        )

        val enFrames = rounds * enSwipes.size
        val pyFrames = rounds * pySwipes.size
        val enUncachedUs = enUncachedNs / 1000.0 / enFrames
        val enWarmUs = enWarmNs / 1000.0 / enFrames
        val pyUncachedUs = pyUncachedNs / 1000.0 / pyFrames
        val pyWarmUs = pyWarmNs / 1000.0 / pyFrames

        println(
            String.format(
                "GlideTemplateCache benchmark: English uncached=%.1fus/frame warm=%.1fus/frame (%.2fx faster); " +
                    "Pinyin uncached=%.1fus/frame warm=%.1fus/frame (%.2fx faster)",
                enUncachedUs,
                enWarmUs,
                enUncachedUs / enWarmUs,
                pyUncachedUs,
                pyWarmUs,
                pyUncachedUs / pyWarmUs,
            ),
        )

        assertTrue(
            "Expected warm English decode (${enWarmUs}us) to be faster than uncached (${enUncachedUs}us)",
            enWarmNs < enUncachedNs,
        )
        assertTrue(
            "Expected warm Pinyin decode (${pyWarmUs}us) to be faster than uncached (${pyUncachedUs}us)",
            pyWarmNs < pyUncachedNs,
        )
    }
}
