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
import android.widget.ListView
import android.widget.LinearLayout
import android.view.Gravity
import android.text.TextUtils
import androidx.core.content.ContextCompat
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
fun showMenuList(activity: Activity, title: CharSequence?, menu: Menu, onPick: (MenuItem) -> Unit): Boolean =
    showMenuListInternal(activity, title, menu, null, onPick)

private fun showMenuListInternal(activity: Activity, title: CharSequence?, menu: Menu, parent: (() -> Unit)?, onPick: (MenuItem) -> Unit): Boolean {
    val items = menuItemsOf(menu)
    if (items.isEmpty()) return false
    fun pick(item: MenuItem) {
        val sub = item.subMenu
        if (item.hasSubMenu() && sub != null) {
            showMenuListInternal(activity, item.title, sub, { showMenuListInternal(activity, title, menu, parent, onPick) }, onPick)
        } else {
            onPick(item)
        }
    }

    val shown = showShomerMenu(activity, title ?: activity.getString(R.string.dpad_menu_title), MenuRowAdapter(items)) { dialog, which ->
        val item = items.getOrNull(which)
        if (item != null && menuItemsOf(menu).getOrNull(which) === item) {
            dialog.dismiss()
            pick(item)
        }
    }
    val dialog = shown.dialog
    if (parent != null) dialog.setOnCancelListener { parent() }
    dialog.bindMenuShortcuts(activity, { it in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 || isMenuKey(it) || it == KeyEvent.KEYCODE_SOFT_RIGHT }) { keyCode ->
        if (isMenuKey(keyCode) || keyCode == KeyEvent.KEYCODE_SOFT_RIGHT) {
            { dialog.dismiss(); if (keyCode == KeyEvent.KEYCODE_SOFT_RIGHT) parent?.invoke(); Unit }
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

/** A single native Shomer sheet: 32dp title, scrollable 36dp rows and one 32dp softkey bar.
 * No legacy alert title, duplicated buttons, reparenting or over-height measurement. */
internal class ShomerMenu(val dialog: AlertDialog, val list: ListView)

internal fun showShomerMenu(
    activity: Activity,
    title: CharSequence,
    adapter: BaseAdapter,
    left: String = "",
    center: String = activity.getString(R.string.dpad_soft_select),
    onPick: (AlertDialog, Int) -> Unit,
): ShomerMenu {
    val dp = activity.resources.displayMetrics.density
    val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(activity, R.drawable.shomer_menu)
        setPadding(activity.shomerDp(1), activity.shomerDp(1), activity.shomerDp(1), activity.shomerDp(1))
    }
    val header = TextView(activity).apply {
        id = R.id.shomer_menu_header
        text = title
        setTextAppearance(activity, R.style.ShomerTitleText)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.shomerDp(10), 0, activity.shomerDp(10), 0)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isFocusable = false
    }
    body.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.shomerDp(32)))
    val list = ListView(activity).apply {
        id = R.id.shomer_menu_list
        this.adapter = adapter
        isFocusable = true
        dividerHeight = activity.shomerDp(2)
        setPadding(activity.shomerDp(4), 0, activity.shomerDp(4), 0)
        clipToPadding = false
        isVerticalScrollBarEnabled = adapter.count > 4
    }
    // Header/footer always fit in the available 240x320 dialog body; the list alone scrolls.
    val cap = (activity.resources.displayMetrics.heightPixels - activity.shomerDp(120)).coerceAtLeast(activity.shomerDp(36))
    val rows = (adapter.count.coerceAtLeast(1).coerceAtMost(8) * activity.shomerDp(38)).coerceAtMost(cap)
    body.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rows))
    val bar = softKeyBar(activity)
    bar.findViewById<TextView>(R.id.dpad_softkey_left).text = left
    bar.findViewById<TextView>(R.id.dpad_softkey_center).text = center
    bar.findViewById<TextView>(R.id.dpad_softkey_right).text = activity.getString(R.string.dpad_key_back)
    body.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.shomerDp(32)))
    val dialog = AlertDialog.Builder(activity).setView(body).create()
    list.setOnItemClickListener { _, _, position, _ -> onPick(dialog, position) }
    dialog.show()
    dialog.window?.apply {
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        setGravity(Gravity.BOTTOM)
        setLayout((activity.resources.displayMetrics.widthPixels - activity.shomerDp(8)).coerceAtLeast(1), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    list.installDpad()
    list.post {
        if (dialog.isShowing) {
            list.requestFocus()
            if (list.selectedItemPosition < 0 && list.count > 0) list.setSelection(0)
        }
    }
    return ShomerMenu(dialog, list)
}
