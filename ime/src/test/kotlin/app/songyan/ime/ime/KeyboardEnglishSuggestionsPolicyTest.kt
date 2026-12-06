package app.songyan.ime.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import app.songyan.ime.keyboard.session.InputMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardEnglishSuggestionsPolicyTest {
    private fun policy(
        inputType: Int,
        imeOptions: Int = EditorInfo.IME_ACTION_NONE,
    ): EditorPolicy = EditorPolicy.fromInputType(inputType, imeOptions)

    @Test
    fun noSuggestionsEditorStillAllowsReadOnlyEnglishCompletions() {
        val search =
            policy(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                EditorInfo.IME_ACTION_SEARCH,
            )
        assertTrue(
            englishSuggestionsAllowed(
                mode = InputMode.ENGLISH,
                isAsciiMode = false,
                policy = search,
                privateDirectInput = false,
                panelSearching = false,
            ),
        )
    }

    @Test
    fun passwordAndNoPersonalizedLearningSuppressEnglishCompletions() {
        val password = policy(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val noLearn =
            policy(
                InputType.TYPE_CLASS_TEXT,
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            )
        assertFalse(
            englishSuggestionsAllowed(
                mode = InputMode.ENGLISH,
                isAsciiMode = false,
                policy = password,
                privateDirectInput = false,
                panelSearching = false,
            ),
        )
        assertFalse(
            englishSuggestionsAllowed(
                mode = InputMode.ENGLISH,
                isAsciiMode = false,
                policy = noLearn,
                privateDirectInput = false,
                panelSearching = false,
            ),
        )
    }

    @Test
    fun rimeAsciiModeEnablesEnglishCompletions() {
        val normal = policy(InputType.TYPE_CLASS_TEXT)
        assertTrue(
            englishSuggestionsAllowed(
                mode = InputMode.CHINESE,
                isAsciiMode = true,
                policy = normal,
                privateDirectInput = false,
                panelSearching = false,
            ),
        )
        assertFalse(
            englishSuggestionsAllowed(
                mode = InputMode.CHINESE,
                isAsciiMode = false,
                policy = normal,
                privateDirectInput = false,
                panelSearching = false,
            ),
        )
    }
}
