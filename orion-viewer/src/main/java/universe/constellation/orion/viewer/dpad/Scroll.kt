package universe.constellation.orion.viewer.dpad

import android.graphics.Rect
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.widget.ScrollView
import androidx.viewpager.widget.ViewPager

/** The nearest [ScrollView] holding [view], or [view] itself if it is one. */
fun scrollViewOf(view: View?): ScrollView? {
    var current: View? = view
    while (current != null) {
        if (current is ScrollView) return current
        current = current.parent as? View
    }
    return null
}

/**
 * Up/Down on a scroll page (help, about, contribution): go to the next focusable view if it is
 * on screen or within one step of it, otherwise scroll one step (about 60dp). A focused view that
 * scrolls out of sight hands focus back to the page. At the top Up is not used, so focus can go on
 * to the tabs above; at the bottom Down is used and does nothing.
 */
fun ScrollView.stepScroll(event: KeyEvent): Boolean {
    val keyCode = event.keyCode
    if (!isUpDown(keyCode) || event.action != KeyEvent.ACTION_DOWN) return false
    val down = keyCode == KeyEvent.KEYCODE_DPAD_DOWN
    val step = (60 * resources.displayMetrics.density).toInt()
    val focused = findFocus()?.takeIf { it !== this }

    val next = FocusFinder.getInstance().findNextFocus(this, focused, if (down) View.FOCUS_DOWN else View.FOCUS_UP)
    if (next != null) {
        val rect = Rect()
        next.getDrawingRect(rect)
        offsetDescendantRectToMyCoords(next, rect)
        val near = if (down) rect.top <= scrollY + height + step else rect.bottom >= scrollY - step
        if (near) {
            //the scroll view brings a newly focused child on screen by itself
            next.requestFocus(if (down) View.FOCUS_DOWN else View.FOCUS_UP)
            return true
        }
    }

    if (!canScrollVertically(if (down) 1 else -1)) return down
    //not smooth: the focus check below needs the new position
    scrollBy(0, if (down) step else -step)
    if (focused != null) {
        val rect = Rect()
        focused.getDrawingRect(rect)
        offsetDescendantRectToMyCoords(focused, rect)
        if (rect.bottom <= scrollY || rect.top >= scrollY + height) {
            //takes a child still in sight, else the scroll view itself
            requestFocus()
        }
    }
    return true
}

/**
 * Keys of a tabbed screen (file manager, help): Left/Right switch tabs, Up/Down on a scroll page
 * step through it. Call from dispatchKeyEvent; true when the event was used.
 */
fun tabbedScreenKey(pager: ViewPager?, event: KeyEvent, focus: View?): Boolean {
    if (pager != null && stepPager(pager, event, focus)) return true
    if (isTyping(focus)) return false
    return scrollViewOf(focus)?.stepScroll(event) ?: false
}
