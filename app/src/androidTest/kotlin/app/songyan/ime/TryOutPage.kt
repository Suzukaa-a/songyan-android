package app.songyan.ime

import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.ime.R as ImeR

/**
 * Opens the try-out page from the settings home and puts the caret in its field.
 *
 * The page raises the keyboard by itself, which moves the field while a test is about to tap it. A
 * tap at the old position then picks one of the field kinds above it, and the keyboard shows the
 * keys of an email field. Clicking the nodes instead does not depend on where they are.
 */
internal fun openTryOutField(rowTitle: String) {
    // A finger would leave the key navigation that an earlier test's hardware keys turned on.
    InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    awaitPage("the '$rowTitle' page") { root ->
        val title = find(root) { it.text?.toString() == rowTitle }
        val row = title?.clickable()
        row?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        // The page's own title is not clickable. The settings home has a text field too: the search box.
        title != null && row == null && find(root, ::isField) != null
    }
    // The page can still be sliding in; focus given to the field then goes back to the toolbar.
    awaitPage("the caret in the try-out field") { root ->
        find(root, ::isField)?.clickable()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true &&
            fieldKeepsFocus()
    }
}

/**
 * The keyboard's window, read afresh. Nodes read while the window is still coming up are cached as not
 * visible, and neither showing nor moving the window tells accessibility anything that would drop them.
 */
internal fun keyboardWindow(): AccessibilityWindowInfo? {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
    return automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
}

/**
 * Waits until the keyboard on screen takes presses. It can show its keys while the engine still starts:
 * it ignores them then, and a notice stands where the toolbar buttons will be.
 */
internal fun awaitKeyboardReady() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val button = context.getString(ImeR.string.ime_panel_clipboard)
    val deadline = SystemClock.elapsedRealtime() + ENGINE_TIMEOUT_MS
    while (SystemClock.elapsedRealtime() < deadline) {
        val keyboard = keyboardWindow()?.root
        if (keyboard != null && find(keyboard) { it.contentDescription?.toString() == button } != null) return
        SystemClock.sleep(POLL_MS)
    }
    throw AssertionError("the keyboard never became ready")
}

private fun awaitPage(
    what: String,
    reached: (AccessibilityNodeInfo) -> Boolean,
) {
    val deadline = SystemClock.elapsedRealtime() + PAGE_TIMEOUT_MS
    while (SystemClock.elapsedRealtime() < deadline) {
        if (rootNode()?.let(reached) == true) return
        SystemClock.sleep(POLL_MS)
    }
    throw AssertionError("$what never appeared")
}

private fun rootNode() = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow

private fun isField(node: AccessibilityNodeInfo) = node.className == "android.widget.EditText"

private fun AccessibilityNodeInfo.clickable() = generateSequence(this) { it.parent }.firstOrNull { it.isClickable }

private fun fieldKeepsFocus(): Boolean {
    repeat(FOCUS_CHECKS) {
        SystemClock.sleep(POLL_MS)
        val field = rootNode()?.let { find(it, ::isField) }
        // The cached node can still say what it said before the click.
        if (field?.refresh() != true || !field.isFocused) return false
    }
    return true
}

private fun find(
    node: AccessibilityNodeInfo,
    matches: (AccessibilityNodeInfo) -> Boolean,
): AccessibilityNodeInfo? {
    if (matches(node)) return node
    for (index in 0 until node.childCount) {
        node.getChild(index)?.let { child -> find(child, matches)?.let { return it } }
    }
    return null
}

private const val PAGE_TIMEOUT_MS = 30_000L

/** A debug reinstall redeploys; a large imported scheme can take minutes. */
private const val ENGINE_TIMEOUT_MS = 300_000L
private const val POLL_MS = 100L
private const val FOCUS_CHECKS = 8
