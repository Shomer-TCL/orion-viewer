package universe.constellation.orion.viewer.dpad

import android.app.Activity
import android.os.Build
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import universe.constellation.orion.viewer.R

/** The visible, enabled items of [menu], in menu order (action bar icons included); empty sub menus are left out. */
fun menuItemsOf(menu: Menu): List<MenuItem> =
    (0 until menu.size()).map { menu.getItem(it) }.filter {
        val sub = it.subMenu
        it.isVisible && it.isEnabled && (!it.hasSubMenu() || sub == null || menuItemsOf(sub).isNotEmpty())
    }

private class MenuRowAdapter(private val items: List<MenuItem>) : BaseAdapter() {
    override fun getCount() = items.size
    override fun getItem(position: Int): Any = items[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView
            ?: LayoutInflater.from(parent.context).inflate(R.layout.dpad_key_row, parent, false)
        view.findViewById<TextView>(R.id.dpad_row_key).text =
            if (position < 9) (position + 1).toString() else ""
        view.findViewById<TextView>(R.id.dpad_row_name).text = items[position].title
        return view
    }
}

/**
 * Shows a toolbar or drawer menu as a key friendly list: Up/Down step a row, OK picks it,
 * 1-9 pick the first nine rows straight away, Back or the left soft key close it.
 * An item with a sub menu opens that as a second list.
 */
fun showMenuList(activity: Activity, title: CharSequence?, menu: Menu, onPick: (MenuItem) -> Unit): Boolean {
    val items = menuItemsOf(menu)
    if (items.isEmpty()) return false
    fun pick(item: MenuItem) {
        val sub = item.subMenu
        if (item.hasSubMenu() && sub != null) {
            showMenuList(activity, item.title, sub, onPick)
        } else {
            onPick(item)
        }
    }

    val builder = AlertDialog.Builder(activity)
    if (title != null) builder.setTitle(title)
    val dialog = builder
        .setAdapter(MenuRowAdapter(items)) { _, which -> pick(items[which]) }
        .create()
    dialog.show()
    dialog.bindMenuShortcuts(activity, { it in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 || isMenuKey(it) }) { keyCode ->
        if (isMenuKey(keyCode)) {
            { dialog.dismiss() }
        } else {
            val index = keyCode - KeyEvent.KEYCODE_1
            val item = items.getOrNull(index) ?: return@bindMenuShortcuts null
            val select: () -> Unit = {
                if (menuItemsOf(menu).getOrNull(index) === item) {
                    dialog.dismiss()
                    pick(item)
                }
            }
            select
        }
    }
    dialog.listView?.installDpad()
    return true
}

/** Shortcuts belong to the exact shown window and physical down/up, not its predecessor. */
internal fun AlertDialog.bindMenuShortcuts(
    activity: Activity,
    matches: (Int) -> Boolean,
    capture: (Int) -> (() -> Unit)?,
) {
    val decor = window?.decorView ?: return
    val owner = OkHold()
    owner.bindTo(decor)
    setOnKeyListener { _, keyCode, event ->
        if (!matches(keyCode)) {
            owner.clear()
            return@setOnKeyListener false
        }
        owner.onKey(event) captureTarget@{
            val action = capture(keyCode) ?: return@captureTarget null
            OkHold.Target(
                stillOwns = {
                    isShowing && window?.decorView === decor && decor.hasWindowFocus() &&
                        !activity.isFinishing && (Build.VERSION.SDK_INT < 17 || !activity.isDestroyed)
                },
                click = action,
                hold = null,
                release = {},
            )
        }
        // Out-of-range menu numbers and orphaned releases still belong to this visible menu.
        true
    }
}
