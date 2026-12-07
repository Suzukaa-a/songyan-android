package app.songyan.ime.content

import app.songyan.ime.keyboard.support.EnglishNextWordModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class EnglishMemoryStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun roundTripsLearnedWordsAndBigrams() {
        val dir = temp.root.toPath()
        val store = EnglishMemoryStore(dir)
        val model = EnglishNextWordModel()
        model.learnWord("emmmm")
        model.learnWord("emmmm")
        model.learnWord("HyperOS")
        model.learn("love", "Songyan")

        store.write(model.snapshot())
        assertTrue(Files.exists(store.file))

        val restored = EnglishNextWordModel()
        restored.load(store.read())
        assertEquals(listOf("emmmm"), restored.wordMatches("emm"))
        assertEquals(listOf("HyperOS"), restored.wordMatches("hyp"))
        assertEquals("songyan", restored.predictions("love").first())
    }

    @Test
    fun corruptFileFailsClosedToEmptySnapshot() {
        val dir = temp.root.toPath()
        val store = EnglishMemoryStore(dir)
        Files.writeString(store.file, "{not valid json")
        val snap = store.read()
        assertTrue(snap.words.isEmpty())
        assertTrue(snap.bigrams.isEmpty())
    }
}
