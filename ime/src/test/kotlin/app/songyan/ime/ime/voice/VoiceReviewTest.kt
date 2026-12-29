package app.songyan.ime.ime.voice

import app.songyan.ime.ime.voice.VoiceReview.Choice
import app.songyan.ime.keyboard.engine.VoiceReplacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceReviewTest {
    @Test
    fun editsKeepTheSpacingAroundEnglish() {
        fun edited(
            text: String,
            word: String,
            replacement: String,
            spaced: Boolean = false,
        ): String {
            val review = VoiceReview(text, emptyList(), spaced)
            review.select(review.words.indexOfFirst { it.original == word })
            review.replaceSelected(replacement)
            val result = review.text
            review.restoreSelected()
            assertEquals(text, review.text)
            return result
        }
        // Two English words must not run together once the Chinese between them is gone.
        assertEquals("app UI", edited("app的UI", "的", ""))
        assertEquals("我really like你", edited("我很like你", "我很", "我really"))
        assertEquals("app喜欢UI", edited("app like UI", "like", "喜欢"))
        assertEquals("app 喜欢 UI", edited("app like UI", "like", "喜欢", spaced = true))
        assertEquals("app like UI", edited("app的UI", "的", "like"))
        assertEquals("很喜欢你", edited("很 like 你", "like", "喜欢", spaced = true))
        assertEquals("很你", edited("很 like 你", "like", "", spaced = true))
        assertEquals("I love it", edited("I like it", "like", "love"))
        assertEquals("你好 明天", edited("你好 今天", "今天", "明天"))
    }

    @Test
    fun tappingChineseAddsOnlyDistinctKeyboardChoicesWithoutChangingTheDraft() {
        val text = "🧑‍💻 查 李明 GPU。"
        val at = text.indexOf("李明")
        val review = VoiceReview(text, listOf(Choice(at, at + 2, "黎明"), Choice(at, at + 2, "李铭", true)))
        val initial = review.words.toList()
        review.select(review.words.indexOfFirst { it.original == "GPU" })
        assertEquals(null, review.beginLookup())
        val index = review.words.indexOfFirst { it.original == "李明" }
        review.select(index)
        val query = requireNotNull(review.beginLookup())
        assertEquals("李明", query.text.substring(query.start, query.end))
        val replies =
            listOf(
                VoiceReplacement(1, query.end, "错"),
                VoiceReplacement(query.start, query.text.indexOf('。'), "李明 CPU"),
            ) +
                listOf("李明", "黎明", "李铭", "李鸣", "李鸣", "里明", "礼明", "李茗")
                    .map { VoiceReplacement(query.start, query.end, it) }
        assertTrue(review.finishLookup(query, query.choices(replies)))
        assertEquals(initial, review.words)
        assertEquals(text, review.text)
        assertFalse(review.canUndo)
        assertEquals(listOf("黎明", "李铭"), review.words[index].alternatives)
        assertEquals(listOf("李鸣", "里明", "礼明"), review.keyboardChoices.map { it.replacement })
        val chosen = review.keyboardChoices.first()
        review.applyKeyboardChoice(chosen)
        assertEquals("🧑‍💻 查 李鸣 GPU。", review.text)
        // Restoring the original is already available separately from the three keyboard suggestions.
        val edited = requireNotNull(review.beginLookup())
        assertEquals(listOf("里明", "礼明", "李茗"), edited.choices(replies).map { it.replacement })
        review.undo()
        review.applyKeyboardChoice(chosen)
        assertEquals(initial, review.words)
        assertEquals(text, review.text)
    }

    @Test
    fun contextInAChoiceLabelIsNotPartOfTheEdit() {
        val review = VoiceReview("🙂深。", emptyList())
        review.select(review.words.lastIndex)
        review.replaceSelected("真")
        val query = requireNotNull(review.beginLookup())
        val choices = query.choices(listOf(VoiceReplacement(3, 4, "圳", "深圳"), VoiceReplacement(3, 4, "圳")))
        assertTrue(review.finishLookup(query, choices))
        val city = review.keyboardChoices.single()
        assertEquals("深圳", city.label)
        review.applyKeyboardChoice(city)
        assertEquals("🙂深圳", review.text)
        review.undo()
        assertEquals("🙂深真", review.text)
    }

    @Test
    fun crossWordChoicesKeepModelPhrasesAndCannotUndoAnEarlierUserEdit() {
        val text = "查 李 明。"
        val review = VoiceReview(text, listOf(Choice(2, 5, "黎明", true), Choice(4, 5, "鸣")))
        val first = review.words.indexOfFirst { it.original == "李" }
        val last = review.words.indexOfFirst { it.original == "明" }
        review.select(first)
        val query = requireNotNull(review.beginLookup())
        val replies = listOf("李 铭", "黎明", "里 鸣").map { VoiceReplacement(2, 5, it) }
        review.finishLookup(query, query.choices(replies))
        assertEquals("黎明", review.selectedPhrases.single().replacement)
        assertEquals("里 鸣", review.keyboardChoices.single().replacement)
        review.applyKeyboardChoice(review.keyboardChoices.single())
        assertEquals("查 里 鸣。", review.text)
        review.undo()
        assertEquals(text, review.text)
        assertEquals(listOf("鸣"), review.words[last].alternatives)
        review.select(last)
        review.replaceSelected("茗")
        review.select(first)
        val edited = requireNotNull(review.beginLookup())
        assertTrue(edited.choices(replies).isEmpty())
        review.select(last)
        review.deleteSelected()
        review.select(first)
        assertEquals("查 李", review.beginLookup()?.text)
    }

    @Test
    fun editingOrReselectingTheSameWordInvalidatesRepliesEvenAfterUndo() {
        val review = VoiceReview("李明 GPU", listOf(Choice(0, 6, "黎明 CPU")))
        review.select(0)
        val original = requireNotNull(review.beginLookup())
        val reply = original.choices(listOf(VoiceReplacement(0, 2, "李铭")))
        review.select(null)
        review.select(0)
        val again = requireNotNull(review.beginLookup())
        assertFalse(review.finishLookup(original, reply))
        review.replaceSelected("李明 RTX")
        review.undo()
        assertFalse(review.finishLookup(again, reply))
        val opening = requireNotNull(review.beginLookup())
        review.clearKeyboardChoices()
        assertFalse(review.finishLookup(opening, reply))
        review.replaceSelected("李明 RTX e\u0301")
        val fresh = requireNotNull(review.beginLookup())
        val accent = fresh.text.indexOf('e')
        val options = fresh.choices(listOf(VoiceReplacement(0, 2, "李铭"), VoiceReplacement(accent, accent + 1, "x")))
        assertTrue(review.finishLookup(fresh, options))
        review.applyKeyboardChoice(review.keyboardChoices.single())
        assertEquals("李铭 RTX e\u0301", review.text)
        review.undo()
        assertEquals("李明 RTX e\u0301", review.text)
    }

    @Test
    fun theLookupWindowContainsOnlyNearbyWholeChips() {
        val emoji = "🧑‍💻"
        val text = "开头" + emoji.repeat(12) + "李明" + emoji.repeat(12) + "结尾"
        val start = text.indexOf("李明")
        val review = VoiceReview(text, listOf(Choice(start, start + 2, "黎明")))
        review.select(review.words.indexOfFirst { it.original == "李明" })
        val window = requireNotNull(review.beginLookup())
        assertEquals("李明", window.text.substring(window.start, window.end))
        assertTrue(window.start <= 24 && window.text.length - window.end <= 17)
        assertTrue(window.text.startsWith(emoji) && window.text.endsWith(emoji))
    }

    @Test
    fun tapOnlyChoicesKeepWordBoundariesAndLeaveUncertainWordsMarked() {
        val review =
            VoiceReview(
                "GitHub Play",
                listOf(
                    Choice(0, 6, "GitLab", secondary = true),
                    Choice(0, 11, "GitLab Pro", secondary = true),
                    Choice(7, 11, "Place"),
                ),
            )
        assertEquals(listOf("GitHub", "Play"), review.words.map { it.original })
        assertEquals(listOf("GitLab"), review.words[0].alternatives)
        assertFalse(review.words[0].highlighted)
        assertTrue(review.words[1].highlighted)
        review.select(1)
        val phrase = review.selectedPhrases.single()
        review.replaceSelected("Place")
        assertFalse(review.words[1].highlighted)
        review.select(0)
        assertTrue(review.selectedPhrases.isEmpty())
        review.applyPhrase(phrase)
        assertEquals("GitHub Place", review.text)
        review.undo()
        assertTrue(review.words[1].highlighted)
        assertEquals("GitHub Play", review.text)
    }

    @Test
    fun acceptingACrossWordChoiceKeepsTheSurroundingTextAndUndoesAsOneEdit() {
        val text = "  🧑‍💻  Go to New York, then York.\n"
        val start = text.indexOf("New")
        val end = text.indexOf(',')
        val review = VoiceReview(text, listOf(Choice(start, end, "Newark", secondary = true)))
        val first = review.words.indexOfFirst { it.original == "New" }
        val second = review.words.indexOfFirst { it.original == "York" }
        review.select(first)
        val phrase = review.selectedPhrases.single()
        review.select(second)
        assertEquals(listOf(phrase), review.selectedPhrases)
        review.applyPhrase(phrase)
        assertEquals("  🧑‍💻  Go to Newark, then York.\n", review.text)
        review.select(review.words.indexOfLast { it.original == "York" })
        review.replaceSelected("Leeds")
        review.select(first)
        review.restoreSelected()
        assertEquals("  🧑‍💻  Go to New York, then Leeds.\n", review.text)
        review.undo()
        assertEquals("  🧑‍💻  Go to Newark, then Leeds.\n", review.text)
        review.undo()
        assertEquals("  🧑‍💻  Go to Newark, then York.\n", review.text)
        review.undo()
        assertEquals(second, review.selectedIndex)
        assertEquals(text, review.text)
        assertFalse(review.canUndo)
    }

    @Test
    fun onlyTheChosenOccurrenceChangesAfterEarlierEditsAndUndoReselectsIt() {
        val text = "🧑‍💻换 GPU，再换 GPU。"
        val at = text.lastIndexOf("GPU")
        val review = VoiceReview(text, listOf("CPU", "CPU", "GPU", "TPU").map { Choice(at, at + 3, it) })
        val first = review.words.indexOfFirst { it.original == "GPU" }
        val last = review.words.indexOfLast { it.original == "GPU" }
        assertTrue(review.words[first].alternatives.isEmpty())
        assertEquals(listOf("CPU", "TPU"), review.words[last].alternatives)
        review.select(first)
        review.replaceSelected("RTX 4080")
        review.select(last)
        review.replaceSelected(review.words[last].alternatives.first())
        assertEquals("🧑‍💻换 RTX 4080，再换 CPU。", review.text)
        review.select(null)
        review.undo()
        assertEquals(last, review.selectedIndex)
        assertEquals("🧑‍💻换 RTX 4080，再换 GPU。", review.text)
        review.undo()
        assertEquals(text, review.text)
        assertFalse(review.canUndo)
    }

    @Test
    fun phraseAndPartialWordChoicesKeepUnchangedLettersAndSeparators() {
        val review =
            VoiceReview(
                "  去 New York 吧。\n\t23 岁  ",
                listOf(Choice(4, 12, "Newark"), Choice(8, 9, "W")),
            )
        val phrase = review.words.single { it.alternatives.isNotEmpty() }
        assertEquals("New York", phrase.original)
        assertEquals(listOf("Newark", "New Work"), phrase.alternatives)
        review.select(review.words.indexOf(phrase))
        review.replaceSelected(phrase.alternatives.last())
        assertEquals("  去 New Work 吧。\n\t23 岁  ", review.text)
        review.restoreSelected()
        assertEquals("  去 New York 吧。\n\t23 岁  ", review.text)
    }

    @Test
    fun partialChoicesKeepEditsAtEitherEndOfTheSameWord() {
        val text = "🧑‍💻 查 李明 GPU。"
        val start = text.indexOf("李明")
        val end = text.indexOf('。')
        val review =
            VoiceReview(
                text,
                listOf(
                    Choice(start, end, "黎明 CPU"),
                    Choice(end - 3, end, "TPU"),
                    Choice(start, start + 2, "李铭", secondary = true),
                    Choice(start, start + 2, "李铭", secondary = true),
                ),
            )
        val index = review.words.indexOfFirst { it.original == "李明 GPU" }
        val initial = listOf("黎明 CPU", "李明 TPU", "李铭 GPU")
        assertEquals(initial, review.words[index].alternatives)
        review.select(index)
        review.replaceSelected("李明 RTX 4080")
        assertEquals(listOf("黎明 CPU", "李铭 RTX 4080"), review.words[index].alternatives)
        review.replaceSelected(review.words[index].alternatives.last())
        assertEquals("🧑‍💻 查 李铭 RTX 4080。", review.text)
        assertEquals(listOf("黎明 CPU"), review.words[index].alternatives)
        review.undo()
        assertEquals(listOf("黎明 CPU", "李铭 RTX 4080"), review.words[index].alternatives)
        review.replaceSelected("李同学 GPU")
        assertEquals(listOf("黎明 CPU", "李同学 TPU"), review.words[index].alternatives)
        review.replaceSelected(review.words[index].alternatives.first())
        assertEquals("🧑‍💻 查 黎明 CPU。", review.text)
        review.restoreSelected()
        assertEquals(text, review.text)
        assertEquals(initial, review.words[index].alternatives)
    }

    @Test
    fun partialChoicesRequireAnUnambiguousIntactFragmentAndAnUnchangedSide() {
        val original = "A GPU B"
        val review = VoiceReview(original, listOf(Choice(0, original.length, "whole"), Choice(2, 5, "CPU")))
        review.select(0)
        for (edit in listOf("A GPU GPU", "X GPU Y", "A GPU\u0301", "A TPU B")) {
            review.replaceSelected(edit)
            assertEquals(listOf("whole"), review.words.single().alternatives)
        }
        val repeated = VoiceReview("GPU GPU", listOf(Choice(0, 7, "whole"), Choice(0, 3, "CPU")))
        assertEquals(listOf("whole", "CPU GPU"), repeated.words.single().alternatives)
        repeated.select(0)
        repeated.replaceSelected("GPU RTX")
        assertEquals(listOf("whole"), repeated.words.single().alternatives)
    }

    @Test
    fun deletionRemovesOnlyTheWordsSeparatorAndKeepsPunctuationEditable() {
        val text = "I want tea, please.\n谢谢！"
        val review = VoiceReview(text, emptyList())
        val removed = listOf("want", "I", ",").map { target -> review.words.indexOfFirst { it.original == target } }
        for (index in removed) {
            review.select(index)
            review.deleteSelected()
        }
        assertEquals("tea please.\n谢谢！", review.text)
        for (index in removed) {
            review.select(index)
            review.restoreSelected()
        }
        assertEquals(text, review.text)
    }

    @Test
    fun malformedModelOffsetsCannotSplitGraphemesOrAlterTheTranscript() {
        val text = "🧑‍💻e\u0301好"
        val review =
            VoiceReview(
                text,
                listOf(
                    Choice(-1, 5, "A"),
                    Choice(0, 1, "B"),
                    Choice(0, 2, "C"),
                    Choice(5, 6, "D"),
                    Choice(7, 7, "E"),
                    Choice(8, 7, "F"),
                    Choice(0, Int.MAX_VALUE, "G"),
                    Choice(7, 8, ""),
                ),
            )
        assertEquals(text, review.text)
        assertTrue(review.words.all { it.alternatives.isEmpty() })
        assertEquals("🧑‍💻", review.words.first().original)
    }
}
