package universe.constellation.orion.viewer.dpad

import android.content.Context
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import universe.constellation.orion.viewer.Action
import universe.constellation.orion.viewer.Controller
import universe.constellation.orion.viewer.OrionViewerActivity
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.getPrefKey
import universe.constellation.orion.viewer.prefs.GlobalOptions
import universe.constellation.orion.viewer.prefs.KeyBindingPreferences
import universe.constellation.orion.viewer.prefs.KeyEventNamer

/** Set in the global options once the Flip key map below was written into the key bindings. */
private const val FLIP_KEYS_SEEDED = "SHOMER_FLIP_KEYS_V1"
private const val FLIP_KEYS_V2 = "SHOMER_FLIP_KEYS_V2"

private class Binding(val keyCode: Int, val isLong: Boolean, val action: Action)

/** The default viewer key map for a keypad phone (TCL Flip 2): D-pad, OK, soft keys, volume, 0-9, * and #. */
private fun flipKeyMap(): List<Binding> {
    fun key(keyCode: Int, press: Action, hold: Action? = null) =
        listOfNotNull(Binding(keyCode, false, press), hold?.let { Binding(keyCode, true, it) })
    return listOf(
        key(KeyEvent.KEYCODE_DPAD_UP, Action.SCROLL_UP),
        key(KeyEvent.KEYCODE_DPAD_DOWN, Action.SCROLL_DOWN),
        key(KeyEvent.KEYCODE_DPAD_LEFT, Action.SCROLL_LEFT),
        key(KeyEvent.KEYCODE_DPAD_RIGHT, Action.SCROLL_RIGHT),
        key(KeyEvent.KEYCODE_DPAD_CENTER, Action.NEXT, Action.KEYS_HELP),
        key(KeyEvent.KEYCODE_SOFT_LEFT, Action.KEY_MENU, Action.OPTIONS),
        key(KeyEvent.KEYCODE_SOFT_RIGHT, Action.OPEN_BOOK),
        key(KeyEvent.KEYCODE_VOLUME_UP, Action.ZOOM_IN),
        key(KeyEvent.KEYCODE_VOLUME_DOWN, Action.ZOOM_OUT),
        key(KeyEvent.KEYCODE_1, Action.SHOW_OUTLINE, Action.NAVIGATE_BACK),
        key(KeyEvent.KEYCODE_2, Action.GOTO),
        key(KeyEvent.KEYCODE_3, Action.SEARCH, Action.NAVIGATE_FORWARD),
        key(KeyEvent.KEYCODE_4, Action.PREV, Action.FIRST_PAGE),
        key(KeyEvent.KEYCODE_5, Action.FIT_WIDTH, Action.FIT_PAGE),
        key(KeyEvent.KEYCODE_6, Action.NEXT, Action.LAST_PAGE),
        key(KeyEvent.KEYCODE_7, Action.OPEN_BOOKMARKS, Action.BOOK_OPTIONS),
        key(KeyEvent.KEYCODE_8, Action.ADD_BOOKMARK, Action.FIT_HEIGHT),
        key(KeyEvent.KEYCODE_9, Action.NIGHT_MODE, Action.ZOOM),
        key(KeyEvent.KEYCODE_0, Action.OPEN_BOOK, Action.OPTIONS),
        key(KeyEvent.KEYCODE_STAR, Action.ROTATE_90, Action.CROP),
        key(KeyEvent.KEYCODE_POUND, Action.FULL_SCREEN, Action.KEYS_HELP),
    ).flatten()
}

/**
 * Writes the Flip key map into the key bindings once (fresh install, or first start of this
 * version over old settings). Keys the user already bound keep their binding, and later changes
 * in the key binder stay: the flag stops a second run.
 */
fun seedFlipKeys(options: GlobalOptions, keys: KeyBindingPreferences) {
    if (options.getBooleanProperty(FLIP_KEYS_V2, false)) return
    if (options.getBooleanProperty(FLIP_KEYS_SEEDED, false)) {
        // Only migrate the complete, byte-for-value V1 default map. Any missing, extra,
        // wrong-typed, or re-bound slot indicates customization; leave every slot untouched.
        val old = flipKeyMap()
            .filterNot { it.keyCode == KeyEvent.KEYCODE_SOFT_RIGHT }
            .associate { binding ->
                val action = if (binding.keyCode == KeyEvent.KEYCODE_DPAD_CENTER && !binding.isLong)
                    Action.KEY_MENU else binding.action
                getPrefKey(binding.keyCode, binding.isLong) to action.code
            }
        if (keys.allProperties == old) {
            keys.prefs.edit()
                .putInt(getPrefKey(KeyEvent.KEYCODE_DPAD_CENTER, false), Action.NEXT.code)
                .putInt(getPrefKey(KeyEvent.KEYCODE_SOFT_RIGHT, false), Action.OPEN_BOOK.code)
                .apply()
        }
    } else {
        val editor = keys.prefs.edit()
        for (binding in flipKeyMap()) {
            val name = getPrefKey(binding.keyCode, binding.isLong)
            if (!keys.prefs.contains(name)) editor.putInt(name, binding.action.code)
        }
        editor.apply()
        options.saveBooleanProperty(FLIP_KEYS_SEEDED, true)
    }
    options.saveBooleanProperty(FLIP_KEYS_V2, true)
}

/** Drops every key binding and puts the Flip key map back. */
fun resetFlipKeys(keys: KeyBindingPreferences) {
    val editor = keys.prefs.edit().clear()
    for (binding in flipKeyMap()) {
        editor.putInt(getPrefKey(binding.keyCode, binding.isLong), binding.action.code)
    }
    editor.apply()
}

/** Held D-pad scrolling repeats instead of running a long press binding. */
val Action.repeatsWhenHeld: Boolean
    get() = this == Action.SCROLL_UP || this == Action.SCROLL_DOWN ||
            this == Action.SCROLL_LEFT || this == Action.SCROLL_RIGHT

/** 0-9, * and #: the shortcut keys, never used while a text field has focus. */
fun isShortcutKey(keyCode: Int): Boolean =
    keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ||
            keyCode == KeyEvent.KEYCODE_STAR || keyCode == KeyEvent.KEYCODE_POUND

private val KEY_ORDER = intArrayOf(
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SOFT_LEFT,
    KeyEvent.KEYCODE_SOFT_RIGHT, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
    KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_4,
    KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_8,
    KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_POUND
)

private fun keyRank(keyCode: Int): Int =
    KEY_ORDER.indexOf(keyCode).let { if (it >= 0) it else KEY_ORDER.size + keyCode }

/** Short key names that fit a 240 px wide screen. */
fun keyLabel(context: Context, keyCode: Int, isLong: Boolean): String {
    val name = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> (keyCode - KeyEvent.KEYCODE_0).toString()
        KeyEvent.KEYCODE_STAR -> "*"
        KeyEvent.KEYCODE_POUND -> "#"
        KeyEvent.KEYCODE_DPAD_CENTER -> context.getString(R.string.dpad_key_ok)
        KeyEvent.KEYCODE_DPAD_UP -> context.getString(R.string.dpad_key_up)
        KeyEvent.KEYCODE_DPAD_DOWN -> context.getString(R.string.dpad_key_down)
        KeyEvent.KEYCODE_DPAD_LEFT -> context.getString(R.string.dpad_key_left)
        KeyEvent.KEYCODE_DPAD_RIGHT -> context.getString(R.string.dpad_key_right)
        KeyEvent.KEYCODE_SOFT_LEFT -> context.getString(R.string.dpad_key_soft_left)
        KeyEvent.KEYCODE_SOFT_RIGHT -> context.getString(R.string.dpad_key_soft_right)
        KeyEvent.KEYCODE_VOLUME_UP -> context.getString(R.string.dpad_key_volume_up)
        KeyEvent.KEYCODE_VOLUME_DOWN -> context.getString(R.string.dpad_key_volume_down)
        KeyEvent.KEYCODE_BACK -> context.getString(R.string.dpad_key_back)
        else -> KeyEventNamer.getKeyName(keyCode)
    }
    return if (isLong) context.getString(R.string.dpad_key_hold, name) else name
}

/** The current key bindings, in key pad order, presses before holds. */
private fun currentBindings(keys: KeyBindingPreferences): List<Binding> =
    keys.allProperties.mapNotNull { (name, value) ->
        val code = value as? Int ?: return@mapNotNull null
        val action = Action.getAction(code)
        if (action == Action.NONE) return@mapNotNull null
        val isLong = name.endsWith("long")
        val keyCode = name.removeSuffix("long").toIntOrNull() ?: return@mapNotNull null
        Binding(keyCode, isLong, action)
    }.sortedWith(compareBy<Binding>({ keyRank(it.keyCode) }, { it.isLong }))

/** The action a short press of [keyCode] is bound to, [Action.NONE] if none. */
fun boundAction(keys: KeyBindingPreferences, keyCode: Int): Action =
    Action.getAction(keys.getInt(getPrefKey(keyCode, false), -1))

private class KeyRow(val key: String, val name: String, val run: (() -> Unit)? = null)

private class KeyRowAdapter(private val rows: List<KeyRow>) : BaseAdapter() {
    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView
            ?: LayoutInflater.from(parent.context).inflate(R.layout.dpad_key_row, parent, false)
        val row = rows[position]
        view.findViewById<TextView>(R.id.dpad_row_key).text = row.key
        view.findViewById<TextView>(R.id.dpad_row_name).text = row.name
        return view
    }
}

/** Short visible menu, with the same complete actions in small predictable groups. */
fun showKeyMenu(activity: OrionViewerActivity) {
    val keys = activity.orionApplication.keyBindingPrefs
    val bindings = currentBindings(keys)
    val controller = activity.controller
    val hasBook = controller != null
    fun keyOf(action: Action): String =
        (bindings.firstOrNull { it.action == action && !it.isLong } ?: bindings.firstOrNull { it.action == action })
            ?.let { keyLabel(activity, it.keyCode, it.isLong) } ?: ""
    fun row(action: Action) = KeyRow(keyOf(action), activity.getString(action.nameRes)) {
        if (activity.controller === controller) activity.doAction(action)
    }

    lateinit var openMain: () -> Unit
    fun display(title: CharSequence, rows: List<KeyRow>, parent: (() -> Unit)? = null) {
        if (rows.isEmpty() || activity.isFinishing) return
        val shown = showShomerMenu(activity, title, KeyRowAdapter(rows)) { dialog, position ->
            rows.getOrNull(position)?.run?.let { action -> dialog.dismiss(); action() }
        }
        val dialog = shown.dialog
        if (parent != null) dialog.setOnCancelListener { parent() }
        dialog.bindMenuShortcuts(activity, { isShortcutKey(it) || it == KeyEvent.KEYCODE_SOFT_LEFT || it == KeyEvent.KEYCODE_SOFT_RIGHT }) { keyCode ->
            if (keyCode == KeyEvent.KEYCODE_SOFT_LEFT || keyCode == KeyEvent.KEYCODE_SOFT_RIGHT) {
                { dialog.dismiss(); if (keyCode == KeyEvent.KEYCODE_SOFT_RIGHT) parent?.invoke(); Unit }
            } else {
                val action = boundAction(keys, keyCode)
                val run: () -> Unit = {
                    if (activity.controller === controller && boundAction(keys, keyCode) == action) {
                        dialog.dismiss()
                        if (action != Action.NONE) activity.doAction(action)
                    }
                }
                run
            }
        }
    }
    fun group(title: Int, actions: List<Action>): KeyRow {
        val label = activity.getString(title)
        return KeyRow("›", label) {
            display(label, actions.filter { hasBook || !it.needsBook }.map(::row), { openMain() })
        }
    }
    val main = buildList {
        if (hasBook) {
            add(row(Action.GOTO)); add(row(Action.SEARCH))
            add(group(R.string.shomer_menu_navigation, listOf(Action.FIRST_PAGE, Action.LAST_PAGE, Action.SHOW_OUTLINE, Action.NAVIGATE_BACK, Action.NAVIGATE_FORWARD)))
            add(group(R.string.shomer_menu_bookmarks, listOf(Action.OPEN_BOOKMARKS, Action.ADD_BOOKMARK)))
            add(group(R.string.shomer_menu_view, listOf(Action.ZOOM_IN, Action.ZOOM_OUT, Action.FIT_WIDTH, Action.FIT_HEIGHT, Action.FIT_PAGE, Action.ZOOM, Action.ROTATE_90, Action.ROTATION, Action.PAGE_LAYOUT, Action.CROP, Action.NIGHT_MODE, Action.SWITCH_COLOR_MODE, Action.FULL_SCREEN)))
        }
        add(row(Action.OPEN_BOOK))
        add(row(Action.OPTIONS))
        add(KeyRow("›", activity.getString(R.string.shomer_menu_more)) {
            val more = buildList {
                if (hasBook) addAll(listOf(Action.BOOK_OPTIONS, Action.SHARE_FILE, Action.SELECT_TEXT, Action.DICTIONARY).map(::row))
                add(row(Action.KEYS_HELP))
                add(KeyRow("", activity.getString(R.string.menu_help_text)) { activity.openHelpActivity(R.id.help_menu_item) })
                add(KeyRow("", activity.getString(R.string.menu_about_text)) { activity.openHelpActivity(R.id.about_menu_item) })
            }
            display(activity.getString(R.string.shomer_menu_more), more, { openMain() })
        })
        add(KeyRow("", activity.getString(R.string.menu_exit_text)) { activity.doAction(Action.CLOSE_ACTION) })
    }
    openMain = { display(activity.getString(R.string.dpad_menu_title), main) }
    openMain()
}

/**
 * The key map as it is now (after any rebinding), one key per line, with the keys the app
 * handles itself. "Reset keys" puts the Flip key map back after a confirmation.
 */
fun showKeysHelp(activity: OrionViewerActivity) {
    val keys = activity.orionApplication.keyBindingPrefs
    val bindings = currentBindings(keys)
    val rows = ArrayList<KeyRow>()
    bindings.mapTo(rows) { KeyRow(keyLabel(activity, it.keyCode, it.isLong), activity.getString(it.action.nameRes)) }
    if (bindings.none { it.keyCode == KeyEvent.KEYCODE_SOFT_LEFT && !it.isLong }) {
        rows += KeyRow(keyLabel(activity, KeyEvent.KEYCODE_SOFT_LEFT, false), activity.getString(R.string.action_key_menu))
    }
    if (bindings.none { it.keyCode == KeyEvent.KEYCODE_SOFT_RIGHT && !it.isLong }) {
        rows += KeyRow(keyLabel(activity, KeyEvent.KEYCODE_SOFT_RIGHT, false), activity.getString(R.string.action_next_page))
    }
    rows += KeyRow(keyLabel(activity, KeyEvent.KEYCODE_BACK, false), activity.getString(R.string.dpad_back_meaning))

    fun reset() {
        AlertDialog.Builder(activity)
            .setMessage(R.string.dpad_reset_keys_question)
            .setPositiveButton(R.string.dpad_reset_keys) { _, _ ->
                resetFlipKeys(keys)
                activity.refreshSoftKeys()
                activity.showFastMessage(R.string.dpad_keys_reset_done)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
    // The small screen has room for one action footer, not an additional alert button panel.
    rows += KeyRow(keyLabel(activity, KeyEvent.KEYCODE_SOFT_LEFT, false), activity.getString(R.string.dpad_reset_keys), ::reset)
    if (activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)) {
        rows += KeyRow("", activity.getString(R.string.dpad_touch_zones)) {
            if (!activity.supportFragmentManager.isStateSaved) {
                universe.constellation.orion.viewer.dialog.TapHelpDialog().show(activity.supportFragmentManager, "TAP_HELP")
            }
        }
    }
    rows += KeyRow(keyLabel(activity, KeyEvent.KEYCODE_SOFT_RIGHT, false), activity.getString(R.string.dpad_close)) {}
    val shown = showShomerMenu(activity, activity.getString(R.string.dpad_keys_title), KeyRowAdapter(rows),
        left = activity.getString(R.string.shomer_reset_short), center = "") { dialog, position ->
        rows.getOrNull(position)?.run?.let { action -> dialog.dismiss(); action() }
    }
    val dialog = shown.dialog
    dialog.bindMenuShortcuts(activity, { it == KeyEvent.KEYCODE_SOFT_LEFT || it == KeyEvent.KEYCODE_SOFT_RIGHT || it == KeyEvent.KEYCODE_MENU }) { code ->
        if (code == KeyEvent.KEYCODE_SOFT_LEFT) {
            { dialog.dismiss(); reset() }
        } else {
            { dialog.dismiss() }
        }
    }
}

/** Zoom by [factor] from the current zoom, also from a fit mode (its actual zoom), 10% to 500%. */
fun zoomStep(controller: Controller, factor: Double) {
    val current = controller.zoom10000Factor.takeIf { it > 0 } ?: (controller.currentPageZoom * 10000).toInt()
    controller.changeZoom((current * factor).toInt().coerceIn(1000, 50000))
}

/** Scrolls the page by a third of the screen up or down. */
fun scrollPage(activity: OrionViewerActivity, down: Boolean) {
    val scene = activity.view
    val step = scene.sceneHeight / 3f
    scene.pageLayoutManager?.doScroll(scene.sceneWidth / 2f, scene.sceneHeight / 2f, 0f, if (down) -step else step)
}

/** Pans a page wider than the screen by a third of it, or turns the page when it fits or is at that edge. */
fun panOrTurn(activity: OrionViewerActivity, controller: Controller, right: Boolean) {
    val scene = activity.view
    val manager = scene.pageLayoutManager ?: return
    val middle = scene.sceneHeight / 2f
    val current = manager.visiblePages.firstOrNull { it.pageNum == controller.currentPage }
    val page = if (manager.isSinglePageMode) current else
        manager.visiblePages.firstOrNull { it.layoutData.containsY(middle) } ?: current
    val layout = page?.layoutData
    val canPan = layout != null && if (right) {
        layout.globalRight > manager.sceneRect.right + 1
    } else {
        layout.globalLeft < manager.sceneRect.left - 1
    }
    if (canPan && page != null) {
        val step = scene.sceneWidth / 3f
        manager.panHorizontalWithKeys(page, if (right) -step else step)
    } else if (right) {
        controller.drawNext()
    } else {
        controller.drawPrev()
    }
}
