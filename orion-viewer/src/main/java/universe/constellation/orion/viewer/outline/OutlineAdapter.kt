/*
 * Orion Viewer - pdf, djvu, xps and cbz file viewer for android devices
 *
 * Copyright (C) 2011-2026  Michael Bogdanov & Co
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package universe.constellation.orion.viewer.outline

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageView
import androidx.recyclerview.widget.RecyclerView
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.document.OutlineItem

/**
 * Outline tree as a flat RecyclerView list of the currently visible nodes.
 *
 * The tree structure is derived from [OutlineItem.level] of the document-ordered [items]:
 * a node's children are the following items with a greater level, up to the next item with
 * the same or smaller level.
 */
class OutlineAdapter(
    rawItems: Array<OutlineItem>,
    currentPage: Int,
    /** The label of a 0-based document page, see the book page numbering options. */
    private val pageLabel: (Int) -> String = { (it + 1).toString() },
    private val onNavigate: (OutlineItem) -> Unit
) : RecyclerView.Adapter<OutlineAdapter.Holder>() {

    private val items: Array<OutlineItem> = withoutSingleRoot(rawItems)

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val expander: AppCompatImageView = view.findViewById(R.id.expander)
        val title: TextView = view.findViewById(R.id.title)
        val page: TextView = view.findViewById(R.id.page)
    }

    private val hasChildren = BooleanArray(items.size)

    /** Index of the first item after i not belonging to i's subtree. */
    private val subtreeEnd = IntArray(items.size)

    private val expanded = BooleanArray(items.size)

    /** Item indices currently visible, in document order. */
    private val visible = ArrayList<Int>()

    /** Item highlighted as the current position, -1 if none. */
    private val currentIndex: Int

    /** Adapter position to scroll to initially, -1 if none. */
    val initialPosition: Int

    init {
        currentIndex = items.indexOfLast { it.page in 0..currentPage }
        val openNodes = IntArray(items.size)
        var openCount = 0
        for (i in items.indices) {
            // A node ends at the first following node of equal or smaller depth.
            while (openCount > 0 && items[openNodes[openCount - 1]].level >= items[i].level) {
                val ended = openNodes[--openCount]
                subtreeEnd[ended] = i
                hasChildren[ended] = i > ended + 1
            }
            if (i == currentIndex) {
                expanded[i] = true
                for (j in 0 until openCount) expanded[openNodes[j]] = true
            }
            openNodes[openCount++] = i
        }
        while (openCount > 0) {
            val ended = openNodes[--openCount]
            subtreeEnd[ended] = items.size
            hasChildren[ended] = items.size > ended + 1
        }
        rebuildVisible()
        initialPosition = visible.indexOf(currentIndex)
        setHasStableIds(true)
    }

    private fun rebuildVisible() {
        visible.clear()
        var i = 0
        while (i < items.size) {
            visible.add(i)
            i = if (hasChildren[i] && !expanded[i]) subtreeEnd[i] else i + 1
        }
    }

    /** Visible part of [index]'s subtree, honoring nested collapsed nodes. */
    private fun visibleSubtree(index: Int): List<Int> {
        val result = ArrayList<Int>()
        var i = index + 1
        while (i < subtreeEnd[index]) {
            result.add(i)
            i = if (hasChildren[i] && !expanded[i]) subtreeEnd[i] else i + 1
        }
        return result
    }

    fun toggle(position: Int) {
        val index = visible[position]
        if (!hasChildren[index]) return
        if (expanded[index]) {
            expanded[index] = false
            var count = 0
            while (position + 1 + count < visible.size && visible[position + 1 + count] < subtreeEnd[index]) count++
            if (count > 0) visible.subList(position + 1, position + 1 + count).clear()
            notifyItemRangeRemoved(position + 1, count)
        } else {
            expanded[index] = true
            val subtree = visibleSubtree(index)
            visible.addAll(position + 1, subtree)
            notifyItemRangeInserted(position + 1, subtree.size)
        }
        notifyItemChanged(position)
    }

    fun expandAll() {
        for (i in items.indices) expanded[i] = hasChildren[i]
        rebuildVisible()
        notifyDataSetChanged()
    }

    fun collapseAll() {
        expanded.fill(false)
        rebuildVisible()
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = visible.size

    fun item(position: Int): OutlineItem = items[visible[position]]

    override fun getItemId(position: Int): Long = visible[position].toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.outline_entry, parent, false)
        val holder = Holder(view)
        //Shomer copy: rows take D-pad focus (marked by markFocusedRow in showOutline)
        view.isFocusable = true
        view.setOnClickListener {
            val position = holder.bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION) return@setOnClickListener
            val item = items[visible[position]]
            if (item.page >= 0) onNavigate(item) else toggle(position)
        }
        holder.expander.setOnClickListener {
            val position = holder.bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) toggle(position)
        }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val index = visible[position]
        val item = items[index]

        val density = holder.itemView.resources.displayMetrics.density
        holder.itemView.setPadding(
            ((6 + INDENT_PER_LEVEL_DP * item.level) * density).toInt(), (3 * density).toInt(),
            holder.itemView.paddingRight, (3 * density).toInt()
        )

        if (hasChildren[index]) {
            holder.expander.visibility = View.VISIBLE
            holder.expander.setImageResource(
                if (expanded[index]) R.drawable.outline_chevron_down else R.drawable.outline_chevron_right
            )
        } else {
            holder.expander.visibility = View.INVISIBLE
        }

        holder.title.text = item.title
        holder.page.text = if (item.page < 0) " " else pageLabel(item.page)

        val isCurrent = index == currentIndex
        holder.page.setTextColor(com.google.android.material.color.MaterialColors.getColor(holder.itemView.context, if (isCurrent) R.attr.shomerAccent else R.attr.shomerDim, 0xff14202e.toInt()))
        holder.itemView.background = androidx.core.content.ContextCompat.getDrawable(holder.itemView.context, R.drawable.shomer_row)
        holder.title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", if (isCurrent) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL))
    }

    companion object {
        private const val INDENT_PER_LEVEL_DP = 20

        /**
         * DjVu outlines often open with a single root entry that has no link and holds the
         * whole tree, typically the file name (the spec's own example is "Table of Contents").
         * Showing it only pushes every real entry one level deeper, so such a root is dropped
         * and its subtree moved up. A linkless entry with siblings is a section header and stays.
         */
        internal fun withoutSingleRoot(items: Array<OutlineItem>): Array<OutlineItem> {
            if (items.size < 2) return items
            val root = items[0]
            if (root.page >= 0) return items
            if ((1 until items.size).any { items[it].level <= root.level }) return items
            return Array(items.size - 1) { i ->
                items[i + 1].let { OutlineItem(it.level - 1, it.title, it.page) }
            }
        }
    }
}

/* Falls back to orion_blue at 30% alpha for themes that don't define the attribute. */
internal val android.content.Context.listHighlightColor: Int
    get() {
        return  0x4D54759E
    }
