package app.songyan.ime.ime

import app.songyan.ime.keyboard.support.EnglishNextWordModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LastGlideEnglishCommitTest {
    private fun commit(
        word: String = "hello",
        previous: String? = "say",
        learns: Boolean = true,
        leadingSpace: Boolean = true,
    ) = LastGlideEnglishCommit(
        inserted = if (leadingSpace) " $word" else word,
        hadLeadingSpace = leadingSpace,
        alternates = listOf("help", "hell"),
        word = word,
        previousWord = previous,
        learns = learns,
    )

    @Test
    fun aGlidedWordIsLearnedOnlyWhenConfirmed() {
        val model = EnglishNextWordModel()
        val pending = commit()
        // Writing it learns nothing: a misrecognition must not reinforce itself before it is kept.
        assertTrue(model.learnedWords().isEmpty())
        pending.learnInto(model)
        assertEquals(listOf("hello"), model.learnedWords().map { it.display })
        assertEquals(listOf("hello"), model.predictions("say", limit = 1))
    }

    @Test
    fun anAlternateReplacesTheWordAndItsPair() {
        val model = EnglishNextWordModel()
        val replaced = commit().replacedBy("help")
        assertEquals(" help", replaced.inserted)
        assertEquals("help", replaced.word)
        replaced.learnInto(model)
        assertEquals(listOf("help"), model.learnedWords().map { it.display })
        assertEquals(listOf("help"), model.predictions("say", limit = 1))
        assertEquals("hell", commit(leadingSpace = false).replacedBy("hell").inserted)
    }

    @Test
    fun aFieldThatForbidsLearningLearnsNothing() {
        val model = EnglishNextWordModel()
        commit(learns = false).learnInto(model)
        assertTrue(model.learnedWords().isEmpty())
        assertTrue(model.snapshot().bigrams.isEmpty())
    }

    @Test
    fun onlyAWordCharacterTakesThePendingSpace() {
        assertTrue(LastGlideEnglishCommit.startsNewWord("w"))
        assertTrue(LastGlideEnglishCommit.startsNewWord("W"))
        assertTrue(LastGlideEnglishCommit.startsNewWord("2"))
        for (text in listOf(",", ".", "?", "'", " ", "\n", "")) {
            assertFalse("'$text' attaches to the word", LastGlideEnglishCommit.startsNewWord(text))
        }
    }
}
