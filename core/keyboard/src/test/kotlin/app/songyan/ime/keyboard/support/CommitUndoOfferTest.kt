package app.songyan.ime.keyboard.support

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommitUndoOfferTest {
    @Test
    fun eligibleChineseCommitProducesOfferWithExpiry() {
        val offer =
            CommitUndoPolicy.offer(
                committedText = "比如",
                rawInput = "bieu",
                wasComposing = true,
                nowComposing = false,
                isEnglish = false,
                isPrivate = false,
                nowMs = 1_000L,
            )
        assertNotNull(offer)
        assertEquals("比如", offer!!.committedText)
        assertEquals("bieu", offer.rawInput)
        assertEquals(9_000L, offer.expiresAtMs)
        assertFalse(offer.isExpired(8_999L))
        assertTrue(offer.isExpired(9_000L))
    }

    @Test
    fun supportsDoublePinyinSemicolonAndNineKeyDigits() {
        assertNotNull(
            CommitUndoPolicy.offer(
                committedText = "晴天",
                rawInput = "q;tm",
                wasComposing = true,
                nowComposing = false,
                isEnglish = false,
                isPrivate = false,
                nowMs = 0L,
            ),
        )
        assertNotNull(
            CommitUndoPolicy.offer(
                committedText = "你好",
                rawInput = "64426",
                wasComposing = true,
                nowComposing = false,
                isEnglish = false,
                isPrivate = false,
                nowMs = 0L,
            ),
        )
        assertNotNull(
            CommitUndoPolicy.offer(
                committedText = "西安",
                rawInput = "xi'an",
                wasComposing = true,
                nowComposing = false,
                isEnglish = false,
                isPrivate = false,
                nowMs = 0L,
            ),
        )
    }

    @Test
    fun rejectsPrivateEnglishPartialSingleCharAndRawAsciiCommits() {
        assertNull(
            CommitUndoPolicy.offer(
                committedText = "比如",
                rawInput = "bieu",
                wasComposing = true,
                nowComposing = false,
                isEnglish = false,
                isPrivate = true,
                nowMs = 0L,
            ),
        )
        assertNull(
            CommitUndoPolicy.offer(
                committedText = "hello",
                rawInput = "hello",
                wasComposing = true,
                nowComposing = false,
                isEnglish = true,
                isPrivate = false,
                nowMs = 0L,
            ),
        )
        assertNull(
            CommitUndoPolicy.offer(
                committedText = "今天",
                rawInput = "jintianwan",
                wasComposing = true,
                nowComposing = true,
                isEnglish = false,
                isPrivate = false,
                nowMs = 0L,
            ),
        )
        assertNull(
            CommitUndoPolicy.offer(
                committedText = "别",
                rawInput = "bie",
                wasComposing = true,
                nowComposing = false,
                isEnglish = false,
                isPrivate = false,
                nowMs = 0L,
            ),
        )
        assertNull(
            CommitUndoPolicy.offer(
                committedText = "hello",
                rawInput = "hello",
                wasComposing = true,
                nowComposing = false,
                isEnglish = false,
                isPrivate = false,
                nowMs = 0L,
            ),
        )
    }

    @Test
    fun labelTruncatesLongCommitsCleanly() {
        val offer = CommitUndoOffer("今天天气真不错呀啊", "jintiantianqi", 10_000L)
        assertEquals("今天天气真不错…", offer.label(maxChars = 8))
    }
}
