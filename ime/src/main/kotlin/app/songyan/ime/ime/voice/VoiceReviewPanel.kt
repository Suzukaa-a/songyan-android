package app.songyan.ime.ime.voice

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.doOnLayout
import app.songyan.ime.ime.FloatingPanelChrome
import app.songyan.ime.ime.KeyboardPalette
import app.songyan.ime.ime.R
import app.songyan.ime.ime.ToolbarView
import kotlin.math.roundToInt

/**
 * The words of a dictated take before they reach the editor. It covers the keyboard like the other
 * panels: a title bar with the actions, one row for the chosen word, then the words themselves.
 */
internal class VoiceReviewPanel(
    context: Context,
    onInsert: () -> Unit,
    onCancel: () -> Unit,
    private val onSelectionChanged: () -> Unit = {},
    private val onWordTapped: () -> Unit = {},
) : LinearLayout(context) {
    private val words = WordFlow(context)
    private val transcript = ScrollView(context).apply { addView(words) }
    private val options = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val choices =
        HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(options)
        }
    private val title = label(16f).apply { setText(R.string.ime_voice_review_title) }
    private val hint = label(14f).apply { setText(R.string.ime_voice_choose_word) }
    private val undo =
        icon(R.drawable.ic_edit_undo, R.string.ime_tool_panel_undo) {
            change { undo() }
            onSelectionChanged()
        }
    private val cancel = button(context.getString(R.string.ime_tool_panel_cancel), onCancel)
    private val insert = button(context.getString(R.string.ime_voice_review_insert), onInsert)
    private val delete =
        icon(R.drawable.ic_voice_delete, R.string.ime_delete) { change { deleteSelected() } }
    private val separator = View(context)

    /** One height whether or not a word is chosen, so choosing one never moves the words. */
    private val wordRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }

    private var toolbar: ToolbarView? = null
    private lateinit var review: VoiceReview
    private lateinit var palette: KeyboardPalette
    private var recording = false
    private var floating = false
    private var displayedSelection: Int? = null
    private var displayedWord: VoiceReview.Word? = null
    private var displayedChoices: List<VoiceReview.Phrase> = emptyList()

    init {
        orientation = VERTICAL
        title.setTypeface(title.typeface, Typeface.BOLD)
        insert.setTypeface(insert.typeface, Typeface.BOLD)
        // A narrow one-handed board gives up the title before an action, whatever the font size.
        val largest = dp(18).toFloat()
        for (action in listOf(cancel, insert)) {
            if (action.textSize > largest) action.setTextSize(TypedValue.COMPLEX_UNIT_PX, largest)
        }
        val titleBar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        titleBar.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        titleBar.addView(undo, LayoutParams(dp(48), LayoutParams.MATCH_PARENT))
        titleBar.addView(cancel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        titleBar.addView(insert, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        wordRow.addView(hint, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        wordRow.addView(choices, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        wordRow.addView(delete, LayoutParams(dp(48), LayoutParams.MATCH_PARENT))
        options.setPadding(dp(8), 0, dp(4), 0)
        words.setPadding(dp(8), 0, dp(8), dp(8))
        addView(titleBar, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))
        addView(separator, LayoutParams(LayoutParams.MATCH_PARENT, maxOf(1, dp(1) / 2)))
        addView(wordRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        addView(transcript, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // Gaps between the word buttons must never pass taps to an underlying letter key.
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Seats the keyboard's own toolbar in the word row, where its microphone replaces a word. */
    fun seat(toolbar: ToolbarView) {
        (toolbar.parent as? ViewGroup)?.removeView(toolbar)
        this.toolbar = toolbar
        toolbar.microphoneOnly = true
        wordRow.layoutParams.height = maxOf(dp(48), toolbar.height)
        wordRow.addView(toolbar, wordRow.indexOfChild(delete), LayoutParams(dp(48), LayoutParams.WRAP_CONTENT))
        syncWordRow()
    }

    fun unseat() {
        toolbar?.let(wordRow::removeView)
        toolbar = null
    }

    /** The microphone takes the whole row while it has something to say. */
    fun syncWordRow() {
        val chosen = ::review.isInitialized && review.selectedIndex != null
        val speaking = toolbar?.voiceStatus != null
        hint.visibility = if (chosen || speaking) GONE else VISIBLE
        choices.visibility = if (chosen && !speaking) VISIBLE else GONE
        delete.visibility = choices.visibility
        val bar = toolbar ?: return
        bar.visibility = if (chosen || speaking) VISIBLE else GONE
        val params = bar.layoutParams as LayoutParams
        val weight = if (speaking) 1f else 0f
        if (params.weight != weight) {
            params.weight = weight
            params.width = if (speaking) 0 else dp(48)
            bar.layoutParams = params
        }
    }

    fun bind(
        review: VoiceReview,
        palette: KeyboardPalette,
        recording: Boolean = false,
        floating: Boolean = this.floating,
    ) {
        val fresh = !::review.isInitialized || this.review !== review
        val restyle = fresh || this.palette != palette || this.recording != recording || this.floating != floating
        val selected = review.selectedIndex
        val word = selected?.let { review.words[it] }
        if (recording) review.clearKeyboardChoices()
        val newChoices = displayedChoices !== review.keyboardChoices
        this.review = review
        this.palette = palette
        this.recording = recording
        this.floating = floating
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
            background =
                FloatingPanelChrome.panelBackground(
                    palette,
                    floating,
                    resources.displayMetrics.density,
                )
            separator.setBackgroundColor(palette.divider)
            title.setTextColor(palette.text)
            hint.setTextColor(palette.muted)
            flat(cancel).setTextColor(palette.text)
            flat(insert).setTextColor(palette.accent)
            flat(undo).imageTintList = ColorStateList.valueOf(palette.muted)
            flat(delete).imageTintList = ColorStateList.valueOf(palette.muted)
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
        delete.available(!recording && word?.deleted == false)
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
        syncWordRow()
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
        if (!word.deleted) addKeyboardChoices(word)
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
                option(label) {
                    change { applyKeyboardChoice(choice) }
                    onSelectionChanged()
                }
            if (single) button.contentDescription = context.getString(R.string.ime_voice_review_use, label)
        }
    }

    private fun option(
        label: String,
        onClick: () -> Unit,
    ): Button {
        val action = button(label, onClick)
        style(action, palette.control, palette.text)
        action.available(!recording)
        options.addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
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
            // A scrolling line starts out of view and is only brought back once attached and drawn.
            setHorizontallyScrolling(false)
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

    private fun label(size: Float): TextView =
        TextView(context).apply {
            textSize = size
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(16), 0, 0, 0)
        }

    private fun icon(
        drawable: Int,
        description: Int,
        onClick: () -> Unit,
    ): ImageButton =
        ImageButton(context).apply {
            setImageResource(drawable)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(13), dp(10), dp(13), dp(10))
            contentDescription = context.getString(description)
            setOnClickListener { if (isEnabled) onClick() }
        }

    /** A title bar action: no fill of its own, only the press. */
    private fun <V : View> flat(view: V): V =
        view.apply {
            background = RippleDrawable(ColorStateList.valueOf(palette.pressed), null, keycap(Color.WHITE))
            if (this is Button) setPadding(dp(8), 0, dp(8), 0)
        }

    private fun keycap(fill: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = palette.tokens.keyRadiusDp * resources.displayMetrics.density
            setColor(fill)
        }

    private fun style(
        button: Button,
        fill: Int,
        ink: Int,
        outline: Boolean = false,
    ) {
        val shape = keycap(fill)
        val border = if (fill == palette.control) palette.controlBorder else palette.keyBorder
        when {
            outline -> shape.setStroke(dp(1), palette.accent)
            fill != palette.accent && border != 0 -> shape.setStroke(maxOf(1, dp(1) / 2), border)
        }
        button.background = InsetDrawable(RippleDrawable(ColorStateList.valueOf(palette.pressed), shape, null), dp(2))
        button.setPadding(dp(12), dp(4), dp(12), dp(4))
        button.setTextColor(ink)
    }

    private fun View.available(value: Boolean) {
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
            val room = width - paddingLeft - paddingRight
            val maxWidth = MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST)
            val anyHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            for (i in 0 until childCount) getChildAt(i).measure(maxWidth, anyHeight)
            setMeasuredDimension(
                width,
                resolveSize(arrange(room, false) + paddingTop + paddingBottom, heightMeasureSpec),
            )
        }

        override fun onLayout(
            changed: Boolean,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) {
            arrange(right - left - paddingLeft - paddingRight, true)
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
                if (place) {
                    val left = paddingLeft + x
                    val top = paddingTop + y
                    word.layout(left, top, left + w, top + h)
                }
                x += w
                row = maxOf(row, h)
            }
            return y + row
        }
    }
}
