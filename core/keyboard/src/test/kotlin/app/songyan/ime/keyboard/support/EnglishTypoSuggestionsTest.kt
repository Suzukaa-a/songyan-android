package app.songyan.ime.keyboard.support

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishTypoSuggestionsTest {
    @Test
    fun eligibilityChecksLengthAndAsciiLetters() {
        assertFalse(EnglishTypoSuggestions.isEligible(""))
        assertFalse(EnglishTypoSuggestions.isEligible("ab"))
        assertTrue(EnglishTypoSuggestions.isEligible("teh"))
        assertTrue(EnglishTypoSuggestions.isEligible("Becuase"))
        assertFalse(EnglishTypoSuggestions.isEligible("don't"))
        assertFalse(EnglishTypoSuggestions.isEligible("abc1"))
        assertFalse(EnglishTypoSuggestions.isEligible("a".repeat(21)))
    }

    @Test
    fun editTierPrioritizesTranspositionAndQwertyNeighbors() {
        assertEquals(0, EnglishTypoSuggestions.editTier("becuase", "because"))
        assertEquals(1, EnglishTypoSuggestions.editTier("wprld", "world"))
        assertEquals(2, EnglishTypoSuggestions.editTier("helo", "hello"))
        assertEquals(2, EnglishTypoSuggestions.editTier("helllo", "hello"))
        assertEquals(3, EnglishTypoSuggestions.editTier("heqlo", "hello"))
        assertNull(EnglishTypoSuggestions.editTier("hello", "hello"))
        assertNull(EnglishTypoSuggestions.editTier("hexxo", "hello"))
    }

    @Test
    fun rankPrefixBucketPrefersBestEditTierAndDictionaryOrder() {
        val bucket = listOf("hezo", "hello", "healed", "hell")
        assertEquals(
            listOf("hell", "hello", "hezo"),
            EnglishTypoSuggestions.rankPrefixBucket("helo", bucket, limit = 3),
        )

        val subBucket = listOf("wzrld", "world", "would")
        assertEquals(listOf("world", "wzrld"), EnglishTypoSuggestions.rankPrefixBucket("wprld", subBucket, limit = 2))

        val transBucket = listOf("because", "becames", "became")
        assertEquals(listOf("because"), EnglishTypoSuggestions.rankPrefixBucket("becuase", transBucket, limit = 2))
    }

    @Test
    fun exactEditProbesCoverTranspositionsDeletionsAndNeighbors() {
        assertTrue(EnglishTypoSuggestions.exactEditProbes("becuase").contains("because"))
        assertTrue(EnglishTypoSuggestions.exactEditProbes("recieve").contains("receive"))
        assertTrue(EnglishTypoSuggestions.exactEditProbes("teh").contains("the"))
        assertEquals("the", EnglishTypoSuggestions.exactEditProbes("hte").firstOrNull())
        assertTrue(EnglishTypoSuggestions.exactEditProbes("wprld").contains("world"))
        assertTrue(EnglishTypoSuggestions.exactEditProbes("tthe").contains("the"))
        assertTrue(EnglishTypoSuggestions.exactEditProbes("helllo").contains("hello"))
        assertEquals("bec", EnglishTypoSuggestions.bucketPrefix("becuase"))
        assertEquals("ht", EnglishTypoSuggestions.bucketPrefix("hte"))
    }
}
