package universe.constellation.orion.viewer.dpad

import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.SeekBar
import androidx.viewpager.widget.ViewPager
import com.google.android.material.tabs.TabLayout

/** OK on a keypad phone: the D-pad centre, or Enter. */
fun isOk(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

/** The keys that open a screen's menu: left soft key and MENU. */
fun isMenuKey(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_SOFT_LEFT || keyCode == KeyEvent.KEYCODE_MENU

fun isUpDown(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN

fun isLeftRight(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT

/** A text field has focus: digits, * and # are typed, not shortcuts. */
fun isTyping(focus: View?): Boolean = focus is EditText

/**
 * Whether a text field keeps Left/Right for its cursor. An empty field never does;
 * otherwise it does unless the caret already sits at the end it moves to.
 */
fun cursorOwns(focus: View?, keyCode: Int): Boolean {
    if (focus !is EditText) return false
    val length = focus.text?.length ?: 0
    if (length == 0) return false
    val start = focus.selectionStart
    if (start != focus.selectionEnd) return true
    return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> start > 0
        KeyEvent.KEYCODE_DPAD_RIGHT -> start < length
        else -> false
    }
}

/** True if [view] or one of its parents is a [T]. */
inline fun <reified T : View> View.isInside(): Boolean {
    var current: View? = this
    while (current != null) {
        if (current is T) return true
        current = current.parent as? View
    }
    return false
}

/**
 * Left/Right switch the pages of a tabbed pager, one per press and wrapping around.
 * Text cursors, seek bars and horizontal button rows keep their own Left/Right
 * (the tab strip itself is one too, but there Left/Right switch pages as well).
 * Returns true when the event was used.
 */
fun stepPager(pager: ViewPager, event: KeyEvent, focus: View?): Boolean {
    val keyCode = event.keyCode
    if (!isLeftRight(keyCode) || cursorOwns(focus, keyCode)) return false
    if (focus is SeekBar) return false
    if (focus != null && focus.isInside<HorizontalScrollView>() && !focus.isInside<TabLayout>()) return false
    val count = pager.adapter?.count ?: 0
    if (count < 2) return false
    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
        val step = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
        pager.currentItem = (pager.currentItem + step + count) % count
        //the old page may still hold focus: hand it to the new one once it is laid out
        pager.post { pager.requestFocus(View.FOCUS_DOWN) }
    }
    return true
}

/**
 * OK clicks on release, holding OK runs the context action once instead (no click then).
 * Give it every OK event of one view; it uses them all. A release without its press
 * (OK pressed on the screen before) does nothing.
 */
class OkHold {
    private var pressed = false
    private var held = false

    fun onKey(event: KeyEvent, onClick: () -> Unit, onHold: (() -> Unit)?): Boolean {
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                pressed = true
                held = false
            } else if (pressed && !held && onHold != null) {
                held = true
                onHold()
            }
            KeyEvent.ACTION_UP -> {
                val click = pressed && !held
                pressed = false
                held = false
                if (click) onClick()
            }
        }
        return true
    }
}
