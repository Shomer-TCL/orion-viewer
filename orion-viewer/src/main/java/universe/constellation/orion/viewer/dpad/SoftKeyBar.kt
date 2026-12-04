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
import androidx.core.content.ContextCompat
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
fun setSoftKeyLabels(activity: Activity, left: String, right: String) {
    activity.findViewById<TextView>(R.id.dpad_softkey_left)?.text = left
    activity.findViewById<TextView>(R.id.dpad_softkey_right)?.text = right
}

private fun softKeyBar(activity: Activity): View {
    val dp = activity.resources.displayMetrics.density
    fun label(gravity: Int, id: Int) = TextView(activity).apply {
        this.id = id
        this.gravity = gravity or Gravity.CENTER_VERTICAL
        setTextColor(ContextCompat.getColor(activity, R.color.shomer_fg))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        paint.isFakeBoldText = true
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        isFocusable = false
    }
    return LinearLayout(activity).apply {
        id = R.id.dpad_softkey_bar
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(ContextCompat.getColor(activity, R.color.shomer_surface))
        setPadding((8 * dp).toInt(), (2 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
        minimumHeight = (20 * dp).toInt()
        isFocusable = false
        addView(label(Gravity.START, R.id.dpad_softkey_left), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        addView(label(Gravity.END, R.id.dpad_softkey_right), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
    }
}
