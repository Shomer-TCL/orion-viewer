package universe.constellation.orion.viewer.dpad

import android.content.Context
import android.database.DataSetObserver
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.ViewCompat
import android.widget.ListView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceFragmentCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import universe.constellation.orion.viewer.R

/** The high contrast D-pad row mark: blue frame over a light blue wash (modern-1), text stays readable. */
fun rowMark(context: Context): Drawable =
    android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = 6 * context.resources.displayMetrics.density
        val accent = com.google.android.material.color.MaterialColors.getColor(context, R.attr.shomerAccent, 0xff3d8bff.toInt())
        setColor(android.graphics.Color.TRANSPARENT)
        setStroke((2 * context.resources.displayMetrics.density).toInt(), accent)
    }

/**
 * D-pad for a [ListView]: Up/Down move exactly one enabled row and keep it on screen,
 * the selected row is marked, OK opens it on release and a held OK runs [onHold] with
 * the row's position. At the first or last row Up/Down are left to the platform, so focus
 * can go on to the tabs or buttons around the list.
 */
fun ListView.installDpad(onHold: ((position: Int) -> Unit)? = null) {
    selector = rowMark(context)
    divider = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
    dividerHeight = (2 * resources.displayMetrics.density).toInt()
    setPadding((4 * resources.displayMetrics.density).toInt(), paddingTop, (4 * resources.displayMetrics.density).toInt(), paddingBottom)
    clipToPadding = false
    setDrawSelectorOnTop(true)
    itemsCanFocus = false
    val ok = OkHold()
    ok.bindTo(this)
    setOnKeyListener { _, keyCode, event ->
        if (!isOk(keyCode)) {
            ok.clear()
            return@setOnKeyListener isUpDown(keyCode) && event.action == KeyEvent.ACTION_DOWN &&
                stepRow(keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
        }
        ok.onKey(event) capture@{
            val list = adapter ?: return@capture null
            val position = selectedItemPosition
            if (position !in 0 until list.count || !list.isEnabled(position)) return@capture null
            val row = selectedView ?: return@capture null
            val id = list.getItemId(position)
            val item = list.getItem(position)
            val updates = object : DataSetObserver() {
                override fun onChanged() = ok.clear()
                override fun onInvalidated() = ok.clear()
            }
            list.registerDataSetObserver(updates)
            OkHold.Target(
                stillOwns = {
                    hasWindowFocus() && hasFocus() && adapter === list && selectedView === row &&
                        selectedItemPosition == position && position in 0 until list.count &&
                        list.isEnabled(position) && list.getItemId(position) == id && list.getItem(position) === item
                },
                click = { performItemClick(row, position, id) },
                hold = onHold?.let { hold -> { hold(position) } },
                release = { list.unregisterDataSetObserver(updates) },
            )
        }
    }
}

private fun ListView.stepRow(down: Boolean): Boolean {
    val list = adapter ?: return false
    val from = selectedItemPosition.takeIf { it != ListView.INVALID_POSITION }
        ?: (if (down) firstVisiblePosition - 1 else lastVisiblePosition + 1)
    var target = if (down) from + 1 else from - 1
    while (target in 0 until list.count && !list.isEnabled(target)) {
        target += if (down) 1 else -1
    }
    if (target !in 0 until list.count) return false

    val top = listPaddingTop
    val bottom = height - listPaddingBottom
    val row = getChildAt(target - firstVisiblePosition)
    val rowHeight = row?.height ?: selectedView?.height ?: 0
    val offset = when {
        row != null && row.top >= top && row.bottom <= bottom -> row.top - top
        down -> bottom - top - rowHeight
        else -> 0
    }
    setSelectionFromTop(target, offset.coerceAtLeast(0))
    return true
}

/**
 * Draws [rowMark] over the focused row of a [RecyclerView] (settings, outline). Drawn by the
 * list, not set as the row background, so rebinding or recycling a row can't drop or leak it.
 */
fun RecyclerView.markFocusedRow() {
    val mark = rowMark(context)
    addItemDecoration(object : RecyclerView.ItemDecoration() {
        override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            val row = parent.focusedChild ?: return
            mark.setBounds(
                row.left + row.translationX.toInt(), row.top + row.translationY.toInt(),
                row.right + row.translationX.toInt(), row.bottom + row.translationY.toInt()
            )
            mark.draw(c)
        }
    })
    // A row taking focus redraws only itself; invalidate the list while it owns a window.
    val listener = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> invalidate() }
    var installed: ViewTreeObserver? = null
    fun observe() {
        if (installed != null) return
        installed = viewTreeObserver.also { it.addOnGlobalFocusChangeListener(listener) }
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = observe()
        override fun onViewDetachedFromWindow(v: View) {
            installed?.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(listener)
            installed = null
        }
    })
    if (ViewCompat.isAttachedToWindow(this)) observe()
}

/**
 * Moves focus exactly one row of a focusable-row [RecyclerView] with a [LinearLayoutManager].
 * Returns false at the first or last row, or if no row has focus.
 */
fun RecyclerView.stepFocusedRow(down: Boolean): Boolean {
    val manager = layoutManager as? LinearLayoutManager ?: return false
    val focused = focusedChild ?: return false
    val from = getChildAdapterPosition(focused)
    val count = adapter?.itemCount ?: 0
    if (from == RecyclerView.NO_POSITION) return false
    val target = if (down) from + 1 else from - 1
    if (target !in 0 until count) return false

    val row = manager.findViewByPosition(target)
    if (row != null && row.top >= paddingTop && row.bottom <= height - paddingBottom) {
        row.requestFocus()
        return true
    }
    val offset = if (down) height - paddingTop - paddingBottom - focused.height else 0
    manager.scrollToPositionWithOffset(target, offset.coerceAtLeast(0))
    post { manager.findViewByPosition(target)?.requestFocus() }
    return true
}

/** Marks the focused row of every settings list this activity shows (all settings screens). */
fun FragmentActivity.markPreferenceRows() {
    supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentViewCreated(fm: FragmentManager, f: Fragment, v: View, savedInstanceState: Bundle?) {
            if (f is PreferenceFragmentCompat) f.listView?.let { list ->
                list.markFocusedRow()
                list.setPadding((4 * list.resources.displayMetrics.density).toInt(), list.paddingTop, (4 * list.resources.displayMetrics.density).toInt(), list.paddingBottom)
                list.clipToPadding = false
                list.addItemDecoration(object : RecyclerView.ItemDecoration() {
                    override fun getItemOffsets(outRect: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                        outRect.bottom = parent.context.shomerDp(2)
                    }
                })
                fun styleRow(row: View) {
                    val title = row.findViewById<android.widget.TextView>(android.R.id.title)
                    val summary = row.findViewById<android.widget.TextView>(android.R.id.summary)
                    val section = row.id == R.id.shomer_pref_category || (!row.isFocusable && !row.isClickable)
                    if (section) {
                        row.background = null
                        row.minimumHeight = row.context.shomerDp(24)
                        title?.apply {
                            textSize = 12f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                            setTextColor(row.context.shomerColor(R.attr.shomerAccent))
                        }
                    } else {
                        row.background = ContextCompat.getDrawable(row.context, R.drawable.shomer_row)
                        row.minimumHeight = row.context.shomerDp(44)
                        if (row.id == R.id.shomer_pref_row) {
                            row.setPadding(row.context.shomerDp(6), row.context.shomerDp(3), row.context.shomerDp(6), row.context.shomerDp(3))
                            row.findViewById<android.widget.CheckBox>(android.R.id.checkbox)?.apply {
                                minimumHeight = row.context.shomerDp(32)
                                minimumWidth = row.context.shomerDp(32)
                                layoutParams = layoutParams.apply { height = row.context.shomerDp(32) }
                                setPadding(0, 0, 0, 0)
                            }
                        } else row.setPadding(row.context.shomerDp(6), row.context.shomerDp(4), row.context.shomerDp(6), row.context.shomerDp(4))
                        title?.apply {
                            textSize = 15f
                            setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL))
                            setTextColor(row.context.shomerColor(R.attr.shomerText))
                        }
                        summary?.apply { textSize = 13f; setTextColor(row.context.shomerColor(R.attr.shomerDim)) }
                    }
                }
                list.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
                    override fun onChildViewAttachedToWindow(view: View) = styleRow(view)
                    override fun onChildViewDetachedFromWindow(view: View) {}
                })
                for (i in 0 until list.childCount) styleRow(list.getChildAt(i))
            }
        }
    }, true)
}
