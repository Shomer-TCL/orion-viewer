/*
 * Orion Viewer - pdf, djvu, xps and cbz file viewer for android devices
 *
 * Copyright (C) 2011-2013  Michael Bogdanov & Co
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

package universe.constellation.orion.viewer.prefs

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.preference.PreferenceManager
import android.view.View
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import universe.constellation.orion.viewer.Action
import universe.constellation.orion.viewer.OrionBaseActivity
import universe.constellation.orion.viewer.R
import java.util.UUID

class OrionTapActivity : OrionBaseActivity() {

    private class TapEdit(val token: String, val index: Int, val isLong: Boolean, val originalCode: Int) {
        val editType: Int get() = if (isLong) 1 else 0
    }

    private var pendingEdit: TapEdit? = null
    private val zones = arrayOfNulls<View>(9)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.tap)
        savedInstanceState?.getBundle(PENDING_EDIT)?.let { saved ->
            val index = saved.getInt("index", -1)
            val token = saved.getString("token")
            if (token != null && index in zones.indices) {
                pendingEdit = TapEdit(token, index, saved.getBoolean("long"), saved.getInt("original", -1))
            }
        }
        val table = findViewById<View>(R.id.tap_table) as TableLayout
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        for (i in 0 until table.childCount) {
            val row = table.getChildAt(i) as TableRow
            for (j in 0 until row.childCount) {
                val layout = row.getChildAt(j)
                layout.isClickable = true
                layout.isLongClickable = true
                val shortText = layout.findViewById<View>(R.id.shortClick) as TextView
                val longText = layout.findViewById<View>(R.id.longClick) as TextView

                var shortCode = prefs.readActionSlot(getKey(i, j, false), -1)
                var longCode = prefs.readActionSlot(getKey(i, j, true), -1)
                if (shortCode == -1) {
                    shortCode = getDefaultAction(i, j, false)
                }
                if (longCode == -1) {
                    longCode = getDefaultAction(i, j, true)
                }
                val shortAction = Action.getAction(shortCode)
                val longAction = Action.getAction(longCode)
                shortText.text = resources.getString(shortAction.nameRes)
                longText.text = resources.getString(longAction.nameRes)
                val index = i * 3 + j
                zones[index] = layout
                layout.setOnClickListener { selectAction(false, index) }
                layout.setOnLongClickListener { selectAction(true, index) }
            }
        }
    }

    private fun selectAction(isLong: Boolean, index: Int): Boolean {
        if (pendingEdit != null) return true
        val row = index / 3
        val column = index % 3
        val pref = PreferenceManager.getDefaultSharedPreferences(this)
        val previous = pref.readActionSlot(getKey(row, column, isLong), -1)
        val request = TapEdit(UUID.randomUUID().toString(), index, isLong, previous)
        val picker = Intent(this, ActionListActivity::class.java)
            .putExtra("code", if (previous == -1) getDefaultAction(row, column, isLong) else previous)
            .putExtra(ActionListActivity.EXTRA_EDIT_TYPE, request.editType)
            .putExtra(ActionListActivity.EXTRA_EDIT_TOKEN, request.token)
            .putExtra(ActionListActivity.EXTRA_TAP_CELL, request.index)
            .putExtra("isLong", request.isLong)
        pendingEdit = request
        try {
            startActivityForResult(picker, EDIT_TAP)
        } catch (e: RuntimeException) {
            if (pendingEdit === request) pendingEdit = null
            throw e
        }
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingEdit?.let { request ->
            outState.putBundle(PENDING_EDIT, Bundle().apply {
                putString("token", request.token)
                putInt("index", request.index)
                putBoolean("long", request.isLong)
                putInt("original", request.originalCode)
            })
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != EDIT_TAP) return
        val request = pendingEdit ?: return
        pendingEdit = null
        if (resultCode != Activity.RESULT_OK) return
        val extras = data?.extras ?: return
        if (extras.get(ActionListActivity.EXTRA_EDIT_TOKEN) != request.token ||
            extras.get(ActionListActivity.EXTRA_EDIT_TYPE) != request.editType ||
            extras.get(ActionListActivity.EXTRA_TAP_CELL) != request.index ||
            extras.get("isLong") != request.isLong) return
        val code = extras.get("code") as? Int ?: return
        val action = Action.getAction(code)
        if (action.code != code) return
        val key = getKey(request.index / 3, request.index % 3, request.isLong)
        val pref = PreferenceManager.getDefaultSharedPreferences(this)
        if (pref.readActionSlot(key, -1) != request.originalCode) return
        pref.edit().putInt(key, action.code).apply()
        zones[request.index]?.findViewById<TextView>(if (request.isLong) R.id.longClick else R.id.shortClick)
            ?.setText(action.nameRes)
    }

    companion object {
        private const val EDIT_TAP = 1
        private const val PENDING_EDIT = "orion.tap_pending"

        @JvmStatic
        fun getDefaultAction(row: Int, column: Int, isLong: Boolean): Int {
            return if (row == 1 && column == 1) {
                if (isLong) Action.OPTIONS.code else Action.MENU.code
            } else {
                if (2 - row < column) {
                    if (isLong) Action.NEXT.code else Action.NEXT.code
                } else {
                    if (isLong) Action.PREV.code else Action.PREV.code
                }
            }
        }

        @JvmStatic
        fun getKey(i: Int, j: Int, isLong: Boolean): String {
            return GlobalOptions.TAP_ZONE + (if (isLong) "_LONG_CLICK_" else "_SHORT_CLICK_") + i + "_" + j
        }
    }
}
