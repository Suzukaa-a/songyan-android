package app.songyan.ime.keyboard.glide

import app.songyan.ime.keyboard.support.EnglishNextWordModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
