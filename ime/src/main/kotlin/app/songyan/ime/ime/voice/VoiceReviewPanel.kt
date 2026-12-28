package app.songyan.ime.ime.voice

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.doOnLayout
import app.songyan.ime.ime.KeyboardPalette
import app.songyan.ime.ime.R
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Only the keys are covered. The microphone above the panel remains available for replacing a word. */
internal class VoiceReviewPanel(
    context: Context,
    onInsert: () -> Unit,
    onCancel: () -> Unit,
    private val onSelectionChanged: () -> Unit = {},
    private val onWordTapped: () -> Unit = {},
) : FrameLayout(context) {
    private val words = WordFlow(context)
    private val controls = LinearLayout(context)
    private val controlsMinWidth: Int
    private val footer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val transcript = ScrollView(context).apply { addView(words) }
    private val options = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val choices =
        HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(options)
        }
    private val cancel = button(context.getString(R.string.ime_tool_panel_cancel), onCancel)
    private val undo =
        button(context.getString(R.string.ime_tool_panel_undo)) {
            change { undo() }
            onSelectionChanged()
        }
    private val insert = button(context.getString(R.string.ime_voice_review_insert), onInsert)

    private lateinit var review: VoiceReview
    private lateinit var palette: KeyboardPalette
    private var recording = false
    private var displayedSelection: Int? = null
    private var displayedWord: VoiceReview.Word? = null
    private var displayedChoices: List<VoiceReview.Phrase> = emptyList()

    init {
        val maxText = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics).roundToInt()
        val minimum = TextPaint(cancel.paint).apply { textSize = dp(10).toFloat() }
        var total = 0
        for (button in listOf(cancel, undo, insert)) {
            // Single-line buttons scroll horizontally by default, hiding the real width from autosizing.
            button.setHorizontallyScrolling(false)
            button.setAutoSizeTextTypeUniformWithConfiguration(dp(10), maxText, 1, TypedValue.COMPLEX_UNIT_PX)
            val labelWidth = ceil(minimum.measureText(button.text.toString())).toInt() + 2 * dp(4)
            val width = maxOf(dp(48), labelWidth)
            total += width
            controls.addView(button, LinearLayout.LayoutParams(width, LayoutParams.MATCH_PARENT, 1f))
        }
        controlsMinWidth = total
        footer.addView(choices, LayoutParams.MATCH_PARENT, dp(48))
        footer.addView(controls, LayoutParams.MATCH_PARENT, dp(48))
        val body =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6), dp(2), dp(6), dp(4))
                addView(transcript, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
                addView(footer, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // Gaps between the word buttons must never pass taps to an underlying letter key.
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        // A short landscape keyboard can fit just one row below the transcript.
        val width = MeasureSpec.getSize(widthMeasureSpec) - 2 * dp(6)
        val short = MeasureSpec.getSize(heightMeasureSpec) < dp(168)
        val inline = short && width >= controlsMinWidth + dp(48) && choices.visibility == VISIBLE
        footer.orientation = if (inline) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val buttonsWidth =
            if (inline) (width - dp(88)).coerceIn(controlsMinWidth, dp(264)) else LayoutParams.MATCH_PARENT
        choices.layoutParams.width = if (inline) width - buttonsWidth else LayoutParams.MATCH_PARENT
        controls.layoutParams.width = buttonsWidth
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun bind(
        review: VoiceReview,
        palette: KeyboardPalette,
        recording: Boolean = false,
    ) {
        val fresh = !::review.isInitialized || this.review !== review
        val restyle = fresh || this.palette != palette || this.recording != recording
        val selected = review.selectedIndex
        val word = selected?.let { review.words[it] }
        if (recording) review.clearKeyboardChoices()
        val newChoices = displayedChoices !== review.keyboardChoices
        this.review = review
        this.palette = palette
        this.recording = recording
        if (fresh || words.childCount != review.words.size) {
            words.removeAllViews()
            for (index in review.words.indices) {
                words.addView(
                    button("") {
                        change { select(if (index == selectedIndex) null else index) }
                        onSelectionChanged()
                        if (review.selectedIndex != null) onWordTapped()
                    }.apply {
                        setSingleLine(false)
                        textSize = 17f
                    },
                )
            }
            if (fresh) transcript.scrollTo(0, 0)
        }
        if (restyle) {
            setBackgroundColor(palette.background)
            style(cancel, palette.control, palette.text)
            style(undo, palette.control, palette.text)
            style(insert, palette.accent, palette.accentText)
        }
        val phrases = review.selectedPhrases
        var edited = false
        for ((index, token) in review.words.withIndex()) {
            val button = words.getChildAt(index) as Button
            val active = index == selected
            if (!restyle && button.tag === token && button.isSelected == active && !(active && newChoices)) continue
            edited = true
            button.tag = token
            button.text = if (token.deleted) token.original else token.text
            button.paint.isStrikeThruText = token.deleted
            button.isSelected = active
            val hasOptions =
                token.alternatives.isNotEmpty() || phrases.isNotEmpty() || review.keyboardChoices.isNotEmpty()
            val alternatives = token.highlighted || (active && !token.deleted && hasOptions)
            button.stateDescription =
                when {
                    token.deleted -> context.getString(R.string.ime_voice_review_deleted)
                    alternatives -> context.getString(R.string.ime_voice_review_has_choices)
                    else -> null
                }
            style(
                button,
                fill = if (active) palette.accent else palette.key,
                ink =
                    when {
                        active -> palette.accentText
                        token.deleted -> palette.muted
                        else -> palette.text
                    },
                outline = token.highlighted && !active,
            )
            button.available(!recording)
        }
        val selectionChanged = displayedSelection != selected || displayedWord !== word
        if (!restyle && !edited && !selectionChanged && !newChoices) return
        if (!restyle && !selectionChanged && displayedChoices.isEmpty() && newChoices && word != null) {
            // Keep an ASR button under the user's finger alive as the extra choices arrive.
            displayedChoices = review.keyboardChoices
            addKeyboardChoices(word)
            return
        }
        if (selectionChanged) choices.scrollTo(0, 0)
        displayedSelection = selected
        displayedWord = word
        displayedChoices = review.keyboardChoices
        undo.available(!recording && review.canUndo)
        insert.available(!recording && review.text.isNotBlank())
        showChoices(word, phrases)
        if (selected != null && !recording) {
            val token = words.getChildAt(selected)
            doOnLayout {
                if (token.isSelected) token.requestRectangleOnScreen(Rect(0, 0, token.width, token.height), true)
            }
        }
    }

    private inline fun change(edit: VoiceReview.() -> Unit) {
        review.edit()
        bind(review, palette, recording)
    }

    private fun showChoices(
        word: VoiceReview.Word?,
        phrases: List<VoiceReview.Phrase>,
    ) {
        options.removeAllViews()
        choices.visibility = if (word == null) GONE else VISIBLE
        if (word == null) return
        if (word.modified) {
            option(context.getString(R.string.ime_voice_review_restore, word.original)) {
                change { restoreSelected() }
            }
        }
        for (candidate in word.alternatives) {
            if (candidate == word.text) continue
            option(candidate) { change { replaceSelected(candidate) } }
                .contentDescription = context.getString(R.string.ime_voice_review_use, candidate)
        }
        for (phrase in phrases) {
            option(context.getString(R.string.ime_voice_review_phrase, phrase.original, phrase.replacement)) {
                change { applyPhrase(phrase) }
                onSelectionChanged()
            }
        }
        if (!word.deleted) {
            option(context.getString(R.string.ime_delete)) { change { deleteSelected() } }
            addKeyboardChoices(word)
        }
    }

    private fun addKeyboardChoices(word: VoiceReview.Word) {
        for (choice in review.keyboardChoices) {
            val single = choice.ids == word.ids
            val label =
                if (single) {
                    choice.label ?: choice.replacement
                } else {
                    context.getString(R.string.ime_voice_review_phrase, choice.original, choice.replacement)
                }
            val button =
                option(label, index = options.childCount - 1) {
                    change { applyKeyboardChoice(choice) }
                    onSelectionChanged()
                }
            if (single) button.contentDescription = context.getString(R.string.ime_voice_review_use, label)
        }
    }

    private fun option(
        label: String,
        index: Int = -1,
        onClick: () -> Unit,
    ): Button {
        val action = button(label, onClick)
        style(action, palette.control, palette.text)
        action.available(!recording)
        options.addView(action, index, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        return action
    }

    private fun button(
        label: String,
        onClick: () -> Unit,
    ): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            isSingleLine = true
            textSize = 15f
            // TextView and View each keep a minimum. The platform button theme can reserve
            // 88 dp even for a single character unless both use the touch target width.
            minimumWidth = dp(48)
            minWidth = minimumWidth
            minHeight = dp(48)
            gravity = Gravity.CENTER
            stateListAnimator = null
            // A posted click can arrive after the user has switched words.
            setOnClickListener { if (isEnabled && parent != null) onClick() }
        }

    private fun style(
        button: Button,
        fill: Int,
        ink: Int,
        outline: Boolean = false,
    ) {
        val shape =
            GradientDrawable().apply {
                cornerRadius = dp(if (button.parent === words) 15 else 10).toFloat()
                setColor(fill)
                if (outline) setStroke(dp(1), palette.accent)
            }
        button.background = InsetDrawable(RippleDrawable(ColorStateList.valueOf(palette.pressed), shape, null), dp(2))
        val inset = if (button.parent === controls) dp(4) else dp(10)
        button.setPadding(inset, dp(4), inset, dp(4))
        button.setTextColor(ink)
    }

    private fun Button.available(value: Boolean) {
        isEnabled = value
        alpha = if (value) 1f else 0.45f
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    /** Measuring each word against the viewport also lets a single long replacement wrap on narrow keyboards. */
    private class WordFlow(
        context: Context,
    ) : ViewGroup(context) {
        override fun onMeasure(
            widthMeasureSpec: Int,
            heightMeasureSpec: Int,
        ) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val maxWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST)
            val anyHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            for (i in 0 until childCount) getChildAt(i).measure(maxWidth, anyHeight)
            setMeasuredDimension(width, resolveSize(arrange(width, false), heightMeasureSpec))
        }

        override fun onLayout(
            changed: Boolean,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) {
            arrange(right - left, true)
        }

        private fun arrange(
            width: Int,
            place: Boolean,
        ): Int {
            var x = 0
            var y = 0
            var row = 0
            for (i in 0 until childCount) {
                val word = getChildAt(i)
                val w = word.measuredWidth
                val h = word.measuredHeight
                if (x > 0 && x + w > width) {
                    x = 0
                    y += row
                    row = 0
                }
                if (place) word.layout(x, y, x + w, y + h)
                x += w
                row = maxOf(row, h)
            }
            return y + row
        }
    }
}
