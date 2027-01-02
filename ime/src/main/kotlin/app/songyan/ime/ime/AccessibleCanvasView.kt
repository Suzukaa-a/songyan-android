package app.songyan.ime.ime

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider

abstract class AccessibleCanvasView(
    context: Context,
) : View(context) {
    protected abstract val itemCount: Int

    protected abstract fun itemBounds(index: Int): Rect

    protected abstract fun itemLabel(index: Int): String

    /** A changing value can accompany a stable action, such as a live transcript. */
    protected open fun itemText(index: Int): String? = null

    protected abstract fun activateItem(index: Int)

    protected abstract fun itemAt(
        x: Float,
        y: Float,
    ): Int

    /** Whether lifting the finger during touch exploration activates the last hovered item. */
    protected open val activateOnHoverExit: Boolean = false

    /** A dimmed item is announced as unavailable and takes no click. */
    protected open fun itemEnabled(index: Int): Boolean = true

    /** Whether item [index] can be activated with a click; false for disabled or informational items. */
    protected open fun itemClickable(index: Int): Boolean = itemEnabled(index)

    /** Role class name announced by accessibility services; defaults to a button. */
    protected open fun itemClassName(index: Int): CharSequence = "android.widget.Button"

    /** True when the item behaves like a long press, i.e. has a discrete action beyond click. */
    protected open fun itemLongClickable(index: Int): Boolean = false

    /** Performs the item's long-press behaviour; false means there is none. */
    protected open fun performItemLongClick(index: Int): Boolean = false

    /** An item took accessibility focus; a scrolling surface brings it into view. */
    protected open fun onItemAccessibilityFocused(index: Int) = Unit

    /** Extra actions of one item (alternates, overflow choices); empty by default. */
    protected open fun itemCustomActions(index: Int): List<AccessibilityNodeInfo.AccessibilityAction> = emptyList()

    /** Performs one action returned by [itemCustomActions]. */
    protected open fun performItemCustomAction(
        index: Int,
        actionId: Int,
    ): Boolean = false

    /**
     * Scroll actions of the surface as a whole (ACTION_SCROLL_FORWARD / BACKWARD); empty for a surface
     * that does not scroll. Assistive technology uses them to reach items that are off screen.
     */
    protected open fun hostScrollActions(): List<AccessibilityNodeInfo.AccessibilityAction> = emptyList()

    /** Performs one action returned by [hostScrollActions]. */
    protected open fun performHostAction(action: Int): Boolean = false

    /** The order TalkBack walks the items in; override when the visual order differs from the index order. */
    protected open fun itemOrder(): List<Int> = (0 until itemCount).toList()

    private var focused = -1

    /** The virtual item currently holding accessibility focus, or -1. */
    protected val accessibilityFocusedItem: Int get() = focused

    private var hovered = -1
    private val manager = context.getSystemService(AccessibilityManager::class.java)

    /** TalkBack's touch exploration is on: touches arrive as hovers, not as a continuous drag. */
    internal val touchExploring: Boolean get() = touchExplorationOverride ?: manager.isTouchExplorationEnabled

    /** Lets a test stand in for the system setting, which an app cannot switch on. */
    internal var touchExplorationOverride: Boolean? = null

    /** Lets a test observe virtual accessibility events without system TalkBack enabled. */
    internal var accessibilityEventObserver: ((id: Int, type: Int) -> Unit)? = null
    private val provider =
        object : AccessibilityNodeProvider() {
            override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
                if (id == View.NO_ID) {
                    return AccessibilityNodeInfo.obtain(this@AccessibleCanvasView).apply {
                        onInitializeAccessibilityNodeInfo(this)
                        for (i in itemOrder()) addChild(this@AccessibleCanvasView, i)
                        val scrolls = hostScrollActions()
                        if (scrolls.isNotEmpty()) {
                            isScrollable = true
                            scrolls.forEach { addAction(it) }
                        }
                    }
                }
                if (id !in 0 until itemCount) return null
                return AccessibilityNodeInfo.obtain().apply {
                    setSource(this@AccessibleCanvasView, id)
                    setParent(this@AccessibleCanvasView)
                    packageName = context.packageName
                    className = itemClassName(id)
                    contentDescription = itemLabel(id)
                    itemText(id)?.let { text = it }
                    val enabled = this@AccessibleCanvasView.isEnabled && itemEnabled(id)
                    val clickable = enabled && itemClickable(id)
                    isEnabled = enabled
                    isClickable = clickable
                    val longClickable = itemLongClickable(id)
                    isLongClickable = longClickable
                    isFocusable = true
                    val parentBounds = itemBounds(id)
                    isVisibleToUser = isShown && !parentBounds.isEmpty
                    isSelected = itemSelected(id)
                    liveRegion = itemLiveRegion(id)
                    isAccessibilityFocused = focused == id
                    setBoundsInParent(parentBounds)
                    val screen = IntArray(2)
                    getLocationOnScreen(screen)
                    val bounds = Rect(parentBounds)
                    bounds.offset(screen[0], screen[1])
                    setBoundsInScreen(bounds)
                    if (clickable) addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                    if (longClickable) addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
                    itemCustomActions(id).forEach { addAction(it) }
                    addAction(
                        if (focused == id) {
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                        } else {
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS
                        },
                    )
                }
            }

            override fun performAction(
                id: Int,
                action: Int,
                arguments: Bundle?,
            ): Boolean {
                if (id == View.NO_ID) return performHostAction(action)
                if (id !in 0 until itemCount) return false
                when (action) {
                    AccessibilityNodeInfo.ACTION_CLICK -> {
                        if (!isEnabled || !itemEnabled(id) || !itemClickable(id)) return false
                        activateItem(id)
                        emit(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    }
                    AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                        if (!performItemLongClick(id)) return false
                        emit(id, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED)
                    }
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                        if (focused >= 0) emit(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                        focused = id
                        onItemAccessibilityFocused(id)
                        emit(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                    }
                    AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                        focused = -1
                        emit(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    }
                    else -> return performItemCustomAction(id, action)
                }
                invalidate()
                return true
            }
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = provider

    /**
     * Tells accessibility clients that the virtual items moved. Their bounds are the ones the
     * provider returned when the node was created, so without this a surface that scrolls in place
     * keeps handing out the pre-scroll (possibly empty) bounds.
     */
    protected fun announceItemsMoved() {
        if (!manager.isEnabled) return
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
    }

    /**
     * Tells accessibility clients that the virtual items themselves were replaced (a page swapped
     * its cells), so cached labels and bounds from the previous items are not reused.
     */
    protected fun announceItemsChanged() {
        if (focused >= itemCount) focused = -1
        if (!manager.isEnabled) return
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        sendAccessibilityEventUnchecked(event)
    }

    /** Tells accessibility clients that virtual item [id] changed (e.g. a polite live region). */
    protected fun announceItemChanged(id: Int) {
        if (!manager.isEnabled || id !in 0 until itemCount) return
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
        event.setSource(this, id)
        event.packageName = context.packageName
        event.className = itemClassName(id)
        parent?.requestSendAccessibilityEvent(this, event)
    }

    /** Live-region mode of item [index]; [View.ACCESSIBILITY_LIVE_REGION_NONE] by default. */
    protected open fun itemLiveRegion(index: Int): Int = ACCESSIBILITY_LIVE_REGION_NONE

    /** Whether item [index] is the selected one; announced to accessibility clients. */
    protected open fun itemSelected(index: Int): Boolean = false

    private fun emit(
        id: Int,
        type: Int,
    ) {
        accessibilityEventObserver?.invoke(id, type)
        if (!manager.isEnabled) return
        val event = AccessibilityEvent.obtain(type)
        event.setSource(this, id)
        event.packageName = context.packageName
        event.className = if (id in 0 until itemCount) itemClassName(id) else "android.widget.Button"
        if (id in 0 until itemCount) event.contentDescription = itemLabel(id)
        parent?.requestSendAccessibilityEvent(this, event)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        if (!touchExploring) return super.dispatchHoverEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT &&
            activateOnHoverExit &&
            isEnabled &&
            hovered >= 0 &&
            itemAt(event.x, event.y) == hovered &&
            itemEnabled(hovered) &&
            itemClickable(hovered)
        ) {
            activateItem(hovered)
            emit(hovered, AccessibilityEvent.TYPE_VIEW_CLICKED)
        }
        val next = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) -1 else itemAt(event.x, event.y)
        if (next != hovered) {
            if (next >= 0) emit(next, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            if (hovered >= 0) emit(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hovered = next
        }
        return true
    }
}
