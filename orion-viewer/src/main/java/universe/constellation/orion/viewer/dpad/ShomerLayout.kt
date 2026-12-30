package universe.constellation.orion.viewer.dpad

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import com.google.android.material.color.MaterialColors
import com.google.android.material.tabs.TabLayout
import universe.constellation.orion.viewer.R

internal fun Context.shomerColor(attr: Int): Int =
    MaterialColors.getColor(this, attr, 0xff14202e.toInt())

internal fun Context.shomerDp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()

internal fun Toolbar.applyShomerToolbar() {
    setBackgroundColor(context.shomerColor(R.attr.shomerBar))
    setTitleTextAppearance(context, R.style.ShomerTitleText)
    setTitleTextColor(context.shomerColor(R.attr.shomerText))
    setSubtitleTextColor(context.shomerColor(R.attr.shomerDim))
    setContentInsetsRelative(context.shomerDp(4), context.shomerDp(4))
    minimumHeight = 0
    layoutParams = layoutParams.apply { height = context.shomerDp(32) }
}

internal fun TabLayout.applyShomerTabs(labels: List<CharSequence>) {
    setBackgroundColor(context.shomerColor(R.attr.shomerBar))
    isFocusable = false
    isFocusableInTouchMode = false
    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    fun paint(tab: TabLayout.Tab, active: Boolean) {
        val label = tab.customView as? TextView ?: return
        label.setTextColor(context.shomerColor(if (active) R.attr.shomerFocusText else R.attr.shomerText))
        label.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        label.background = if (active) GradientDrawable().apply {
            cornerRadius = context.shomerDp(6).toFloat()
            setColor(context.shomerColor(R.attr.shomerFocus))
        } else null
    }
    for (i in 0 until tabCount) {
        val tab = getTabAt(i) ?: continue
        val label = labels.getOrElse(i) { tab.text ?: "" }
        tab.icon = null
        tab.contentDescription = label
        tab.customView = TextView(context).apply {
            id = R.id.shomer_tab_label
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.shomerDp(5), context.shomerDp(4), context.shomerDp(5), context.shomerDp(4))
            isFocusable = false
        }
        tab.view.isFocusable = false
        tab.view.isFocusableInTouchMode = false
        paint(tab, tab.isSelected)
    }
    addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
        override fun onTabSelected(tab: TabLayout.Tab) = paint(tab, true)
        override fun onTabUnselected(tab: TabLayout.Tab) = paint(tab, false)
        override fun onTabReselected(tab: TabLayout.Tab) = paint(tab, true)
    })
    visibility = if (tabCount > 1) View.VISIBLE else View.GONE
}
