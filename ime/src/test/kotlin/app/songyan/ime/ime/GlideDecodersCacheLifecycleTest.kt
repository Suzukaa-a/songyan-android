package app.songyan.ime.ime

import app.songyan.ime.keyboard.glide.GlideKeyCenter
import app.songyan.ime.keyboard.glide.GlidePoint
import app.songyan.ime.keyboard.glide.SongyanGlideProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideDecodersCacheLifecycleTest {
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

    private fun swipePath(word: String): List<GlidePoint> {
        val byChar = qwerty.associateBy { it.ch }
        val keys = word.map { byChar.getValue(it) }
        val pts = ArrayList<GlidePoint>(keys.size * 5)
        for (i in 0 until keys.size - 1) {
            val a = keys[i]
            val b = keys[i + 1]
            for (s in 0 until 5) {
                val t = s / 5f
                pts.add(GlidePoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
            }
        }
        pts.add(GlidePoint(keys.last().x, keys.last().y))
        return pts
    }

    @Test
    fun trimMemoryReleasesEnglishAndPinyinTemplateCaches() =
        runBlocking {
            val english = GlideDecoders.english()
            val quanpin = GlideDecoders.pinyin(SongyanGlideProfile.QUANPIN)

            english.decode(swipePath("hello"), qwerty, limit = 4)
            quanpin.decode(swipePath("nihao"), qwerty, limit = 4)
            assertTrue(english.hasCachedTemplates)
            assertTrue(quanpin.hasCachedTemplates)

            GlideDecoders.trimMemory()
            assertFalse(english.hasCachedTemplates)
            assertFalse(quanpin.hasCachedTemplates)

            // Rebuilding after trimMemory succeeds with accurate results.
            val enAfter = english.decode(swipePath("hello"), qwerty, limit = 4)
            val pyAfter = quanpin.decode(swipePath("nihao"), qwerty, limit = 4)
            assertTrue(enAfter.any { it.text == "hello" })
            assertTrue(pyAfter.any { it.text == "nihao" })
            assertTrue(english.hasCachedTemplates)
            assertTrue(quanpin.hasCachedTemplates)

            GlideDecoders.trimMemory()
        }

    @Test
    fun switchingPinyinProfileRetainsTemplatesOnlyForActiveProfile() =
        runBlocking {
            GlideDecoders.trimMemory()
            val quanpin = GlideDecoders.pinyin(SongyanGlideProfile.QUANPIN)
            quanpin.decode(swipePath("nihao"), qwerty, limit = 4)
            assertTrue(quanpin.hasCachedTemplates)

            // Switching to Xiaohe (Flypy) releases Quanpin's templates.
            val flypy = GlideDecoders.pinyin(SongyanGlideProfile.FLYPY)
            assertFalse(quanpin.hasCachedTemplates)
            flypy.decode(swipePath("nihc"), qwerty, limit = 4)
            assertTrue(flypy.hasCachedTemplates)
            assertFalse(quanpin.hasCachedTemplates)

            // Switching back via retainOnlyTemplatesFor releases Flypy's templates.
            GlideDecoders.retainOnlyTemplatesFor(SongyanGlideProfile.QUANPIN)
            assertFalse(flypy.hasCachedTemplates)

            // Clearing active profile (e.g., non-pinyin schema) releases all pinyin templates.
            quanpin.decode(swipePath("nihao"), qwerty, limit = 4)
            assertTrue(quanpin.hasCachedTemplates)
            GlideDecoders.retainOnlyTemplatesFor(null)
            assertFalse(quanpin.hasCachedTemplates)

            GlideDecoders.trimMemory()
        }
}
