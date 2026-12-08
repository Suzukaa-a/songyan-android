package app.songyan.ime.keyboard.support

import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishNextWordTest {
    @Test
    fun seedPredictionsAreCaseInsensitiveAndApostropheAware() {
        val model = EnglishNextWordModel()
        assertEquals(listOf("been", "got", "never"), model.predictions("I've"))
        assertEquals(listOf("been", "got", "never"), model.predictions("i’ve"))
        assertEquals(listOf("been", "got", "never"), model.predictions("  I'VE  "))
    }

    @Test
    fun learnedPairsRankBeforeTheSeedTable() {
        val model = EnglishNextWordModel()
        repeat(2) { model.learn("Thanks", "a lot") }
        assertEquals("seed completions still follow", true, model.predictions("thanks").contains("for"))
        assertEquals("a lot", model.predictions("thanks").first())
    }

    @Test
    fun unknownWordAndEmptyInputProduceNoPrediction() {
        val model = EnglishNextWordModel()
        assertTrue(model.predictions("qwerty").isEmpty())
        assertTrue(model.predictions("").isEmpty())
        assertTrue(model.predictions("the", limit = 0).isEmpty())
    }

    @Test
    fun learnIgnoresEmptyAndOverlongWords() {
        val model = EnglishNextWordModel()
        model.learn("", "next")
        model.learn("prev", "")
        model.learn("prev", "x".repeat(25))
        assertTrue(model.predictions("prev").isEmpty())
    }

    @Test
    fun learnedCapacityDropsOldestFirst() {
        val model = EnglishNextWordModel()
        // Fill past the capacity with distinct previous words.
        for (index in 0..EnglishNextWordModel.LEARNED_CAPACITY) {
            model.learn("prev$index", "next$index")
        }
        assertEquals("the oldest pair is dropped", emptyList<String>(), model.predictions("prev0"))
        assertTrue(model.predictions("prev1").isNotEmpty())
    }

    @Test
    fun eachWordKeepsItsMostFrequentFollowersWithinCapacity() {
        val model = EnglishNextWordModel()
        repeat(3) { model.learn("prev", "common") }
        for (index in 0..EnglishNextWordModel.FOLLOWER_CAPACITY + 4) model.learn("prev", "rare$index")
        val followers = model.snapshot().bigrams.getValue("prev")
        assertEquals(EnglishNextWordModel.FOLLOWER_CAPACITY, followers.size)
        assertEquals(3, followers["common"])

        // A saved memory written before the cap loads back within it too.
        val restored = EnglishNextWordModel()
        restored.load(EnglishNextWordModel.Snapshot(bigrams = mapOf("prev" to (0..40).associate { "w$it" to it + 1 })))
        val loaded = restored.snapshot().bigrams.getValue("prev")
        assertEquals(EnglishNextWordModel.FOLLOWER_CAPACITY, loaded.size)
        assertTrue("the most frequent survive", "w40" in loaded)
    }

    @Test
    fun learnedWordsIsSharedUntilAWordChanges() {
        val model = EnglishNextWordModel()
        model.learnWord("hello")
        val first = model.learnedWords()
        assertSame(first, model.learnedWords())
        model.learn("hello", "world")
        assertSame("a bigram does not change the word list", first, model.learnedWords())
        model.learnWord("world")
        val second = model.learnedWords()
        assertEquals(listOf("hello", "world"), second.map { it.display })
        assertEquals(listOf("hello"), first.map { it.display })
        model.load(EnglishNextWordModel.Snapshot(words = listOf(EnglishNextWordModel.LearnedWord("again", 2))))
        assertEquals(listOf("hello", "world", "again"), model.learnedWords().map { it.display })
        assertEquals(model.snapshot().words, model.learnedWords())
    }

    @Test
    fun abcSlotsOnlyExposePredictionCandidates() {
        val candidates = listOf("的", "", "的", "了", "是", "在").mapIndexed { index, text -> Candidate(index, text) }
        val ordinary = EngineSnapshot(candidates = candidates)
        assertTrue(ABCSuggestionSlots.enginePredictions(ordinary, 3).isEmpty())

        val prediction = ordinary.copy(isPrediction = true)
        val slots = ABCSuggestionSlots.enginePredictions(prediction, 3)
        assertEquals(listOf("的", "了", "是"), slots.map { it.second })
        assertEquals(listOf(0, 3, 4), slots.map { it.first })
    }
}
