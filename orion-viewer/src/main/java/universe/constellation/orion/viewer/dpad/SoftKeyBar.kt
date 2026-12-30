package universe.constellation.orion.viewer.dpad

import android.app.Activity
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import universe.constellation.orion.viewer.R

/*
 * Shomer copy (TCL Flip 2): a label bar at the bottom of every screen saying what the two soft keys
 * do. The keys themselves are handled in OrionBaseActivity (left = menu, right = back) and in the
 * viewer's key bindings.
 */

/** Puts the bar under the screen's content once; later calls only return. */
fun installSoftKeyBar(activity: Activity) {
    val content = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
    if (content.findViewById<View>(R.id.dpad_softkey_bar) != null) return
    val children = (0 until content.childCount).map { content.getChildAt(it) }
    if (children.isEmpty()) return

    content.removeAllViews()
    val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    val body = FrameLayout(activity)
    children.forEach { body.addView(it) }
    column.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    column.addView(softKeyBar(activity), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    content.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
}

/** Sets the two labels; an empty label means the key does nothing on this screen. */
fun setSoftKeyLabels(activity: Activity, left: String, right: String, center: String = activity.getString(R.string.dpad_soft_select)) {
    activity.findViewById<TextView>(R.id.dpad_softkey_center)?.text = center
    activity.findViewById<TextView>(R.id.dpad_softkey_left)?.text = left
    activity.findViewById<TextView>(R.id.dpad_softkey_right)?.text = right
}

internal fun softKeyBar(activity: Activity): View {
    val dp = activity.resources.displayMetrics.density
    fun label(gravity: Int, id: Int) = TextView(activity).apply {
        this.id = id
        this.gravity = gravity or Gravity.CENTER_VERTICAL
        setTextColor(MaterialColors.getColor(activity, R.attr.shomerText, 0xff14202e.toInt()))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(null, android.graphics.Typeface.BOLD)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        isFocusable = false
        setPadding(((if (gravity == Gravity.START) 10 else 4) * dp).toInt(), 0, ((if (gravity == Gravity.END) 10 else 4) * dp).toInt(), 0)
    }
    return LinearLayout(activity).apply {
        id = R.id.dpad_softkey_bar
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(MaterialColors.getColor(activity, R.attr.shomerBar, 0xffcfdff0.toInt()))
        setPadding(0, 0, 0, 0)
        minimumHeight = (32 * dp).toInt()
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        isFocusable = false
        addView(label(Gravity.START, R.id.dpad_softkey_left), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        addView(label(Gravity.CENTER, R.id.dpad_softkey_center), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        addView(label(Gravity.END, R.id.dpad_softkey_right), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
    }
}
