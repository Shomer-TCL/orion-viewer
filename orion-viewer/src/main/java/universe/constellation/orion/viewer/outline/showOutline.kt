package universe.constellation.orion.viewer.outline

import android.view.KeyEvent
import universe.constellation.orion.viewer.dpad.OkHold
import universe.constellation.orion.viewer.dpad.isLeftRight
import universe.constellation.orion.viewer.dpad.isOk
import universe.constellation.orion.viewer.dpad.isUpDown
import universe.constellation.orion.viewer.dpad.markFocusedRow
import universe.constellation.orion.viewer.dpad.stepFocusedRow
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.TooltipCompat
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import universe.constellation.orion.viewer.Controller
import universe.constellation.orion.viewer.NavKind
import universe.constellation.orion.viewer.OrionViewerActivity
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.log
import universe.constellation.orion.viewer.safeDocumentDiagnostic

private const val OUTLINE_TAB = 0
private const val HISTORY_TAB = 1

private const val DISABLED_ICON_ALPHA = 0.35f

fun showOutline(controller: Controller, activity: OrionViewerActivity) {
    val request = activity.beginBookOption(controller, requiresForeground = true) ?: return
    controller.runInScope {
        log("obtaining outline...")
        var outlineUnavailable = false
        val outline = try {
            getOutline()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The outline is optional; its read must not cancel the document's reader scope.
            log("Couldn't read book outline: ${e.javaClass.simpleName}")
            outlineUnavailable = true
            null
        }

        withContext(Dispatchers.Main) {
            if (!activity.ownsBookOptionRequest(request)) return@withContext
            log("Show Outline...")
            val hasOutline = !outline.isNullOrEmpty()
            val outlineWarning = if (outlineUnavailable) R.string.warn_outline_unavailable else R.string.warn_no_outline
            val hasHistory = controller.history.canGoBack || controller.history.canGoForward
            if (!hasOutline && !hasHistory) {
                activity.clearBookOptionRequest(request)
                activity.showWarning(outlineWarning)
                return@withContext
            }

            val dialog = AppCompatDialog(activity)
            fun ownsDialog() = activity.ownsBookOption(dialog, controller)
            var initializing = true
            dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setContentView(R.layout.outline)

            val list = dialog.findViewById<RecyclerView>(R.id.mainTreeView)!!
            val emptyText = dialog.findViewById<TextView>(R.id.emptyText)!!
            val tabs = dialog.findViewById<TabLayout>(R.id.outlineTabs)!!
            val expandAll = dialog.findViewById<AppCompatImageButton>(R.id.expandAll)!!
            TooltipCompat.setTooltipText(expandAll, expandAll.contentDescription)
            list.layoutManager = LinearLayoutManager(activity)
            list.addItemDecoration(DividerItemDecoration(activity, DividerItemDecoration.VERTICAL))

            val outlineAdapter = if (hasOutline) {
                OutlineAdapter(outline!!, controller.currentPage, controller.pageNumbering::sheetLabel) { item ->
                    if (!ownsDialog()) return@OutlineAdapter
                    try {
                        controller.goToPage(item.page)
                        dialog.dismiss()
                    } catch (e: Exception) {
                        val diagnostic = e.safeDocumentDiagnostic()
                        log(diagnostic)
                        activity.analytics.error(diagnostic, "Outline navigation failed at page " + item.page)
                        activity.showWarning(activity.getString(R.string.wrong_outline_item, e.message))
                    }
                }
            } else null

            var toolbarExpanded = false
            fun setExpandAllEnabled(enabled: Boolean) {
                expandAll.isEnabled = enabled
                expandAll.alpha = if (enabled) 1f else DISABLED_ICON_ALPHA
            }

            fun showOutlineTab() {
                setExpandAllEnabled(outlineAdapter != null)
                list.adapter = outlineAdapter
                emptyText.setText(outlineWarning)
                emptyText.visibility = if (outlineAdapter == null) View.VISIBLE else View.GONE
                if (outlineAdapter != null && outlineAdapter.initialPosition >= 0) {
                    (list.layoutManager as LinearLayoutManager)
                        .scrollToPositionWithOffset(outlineAdapter.initialPosition, list.paddingTop)
                }
            }

            fun showHistoryTab(history: HistoryAdapter) {
                setExpandAllEnabled(false)
                list.adapter = history
                emptyText.setText(R.string.outline_history_empty)
                emptyText.visibility = if (history.itemCount == 0) View.VISIBLE else View.GONE
                if (history.currentPosition >= 0) {
                    (list.layoutManager as LinearLayoutManager)
                        .scrollToPositionWithOffset(history.currentPosition, list.paddingTop)
                }
            }

            fun createHistoryAdapter(): HistoryAdapter {
                return HistoryAdapter(
                    controller.history.backEntries(),
                    controller.currentPlace(),
                    controller.history.forwardEntries(),
                    outline,
                    controller.pageNumbering::sheetLabel
                ) { entry ->
                    if (!ownsDialog()) return@HistoryAdapter
                    val current = controller.currentPlace() ?: return@HistoryAdapter
                    val target = when (entry.kind) {
                        HistoryAdapter.Kind.BACK -> controller.history.backTo(entry.index, current)
                        HistoryAdapter.Kind.FORWARD -> controller.history.forwardTo(entry.index, current)
                        HistoryAdapter.Kind.CURRENT -> null
                    }
                    if (target != null) {
                        controller.goTo(target, NavKind.PAGING)
                        dialog.dismiss()
                    }
                }
            }

            val ok = OkHold()
            tabs.addTab(tabs.newTab().setText(R.string.menu_outline_text), OUTLINE_TAB)
            tabs.addTab(tabs.newTab().setText(R.string.outline_tab_history), HISTORY_TAB)
            tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    if (!initializing && !ownsDialog()) return
                    when (tab.position) {
                        OUTLINE_TAB -> showOutlineTab()
                        HISTORY_TAB -> showHistoryTab(createHistoryAdapter())
                    }
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = ok.clear()
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            })

            if (hasOutline) {
                showOutlineTab()
            } else {
                tabs.getTabAt(HISTORY_TAB)?.select()
            }

            dialog.setCanceledOnTouchOutside(true)
            initializing = false
            if (!activity.publishBookOption(request, dialog)) return@withContext

            /* The whole screen: a fixed size keeps the dialog from jumping between the long
             * outline and a short history on tab switches, and a narrower one wraps long or deeply
             * nested titles word by word in landscape and with large fonts (issue #246). */
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

            //Shomer copy: keypad. Up/Down one row, OK opens on release, a held OK folds or unfolds
            //an outline entry, Left/Right switch between outline and history
            list.markFocusedRow()
            ok.bindTo(list)
            fun focusRow(position: Int) {
                if (!ownsDialog()) return
                val manager = list.layoutManager as LinearLayoutManager
                val target = if (position >= 0) position else manager.findFirstVisibleItemPosition()
                if (target < 0) return
                val row = manager.findViewByPosition(target)
                if (row != null) row.requestFocus() else list.post {
                    if (ownsDialog()) manager.findViewByPosition(target)?.requestFocus()
                }
            }
            dialog.setOnKeyListener { _, keyCode, event ->
                val inList = list.focusedChild != null
                if (!inList || !isOk(keyCode)) ok.clear()
                when {
                    isLeftRight(keyCode) -> {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            val next = if (tabs.selectedTabPosition == OUTLINE_TAB) HISTORY_TAB else OUTLINE_TAB
                            tabs.getTabAt(next)?.select()
                            list.post { focusRow(-1) }
                        }
                        true
                    }
                    isUpDown(keyCode) && inList ->
                        event.action == KeyEvent.ACTION_DOWN && list.stepFocusedRow(keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
                    isOk(keyCode) && inList -> {
                        ok.onKey(event) capture@{
                            val row = list.focusedChild ?: return@capture null
                            val owner = list.adapter ?: return@capture null
                            val holder = list.getChildViewHolder(row)
                            val position = list.getChildAdapterPosition(row)
                            if (position !in 0 until owner.itemCount) return@capture null
                            val tab = tabs.selectedTabPosition
                            val updates = object : RecyclerView.AdapterDataObserver() {
                                override fun onChanged() = ok.clear()
                                override fun onItemRangeChanged(start: Int, count: Int) = ok.clear()
                                override fun onItemRangeInserted(start: Int, count: Int) = ok.clear()
                                override fun onItemRangeRemoved(start: Int, count: Int) = ok.clear()
                                override fun onItemRangeMoved(from: Int, to: Int, count: Int) = ok.clear()
                            }
                            owner.registerAdapterDataObserver(updates)
                            OkHold.Target(
                                stillOwns = {
                                    ownsDialog() &&
                                        list.hasWindowFocus() && list.focusedChild === row &&
                                        list.adapter === owner && tabs.selectedTabPosition == tab &&
                                        list.getChildViewHolder(row) === holder &&
                                        list.getChildAdapterPosition(row) == position
                                },
                                click = { row.performClick() },
                                // History has no hold action; keep its long press from opening a row.
                                hold = { if (owner === outlineAdapter) outlineAdapter?.toggle(position) },
                                release = { owner.unregisterAdapterDataObserver(updates) },
                            )
                        }
                    }
                    else -> false
                }
            }
            list.post {
                if (!ownsDialog()) return@post
                focusRow(
                    if (list.adapter === outlineAdapter) outlineAdapter?.initialPosition ?: -1
                    else (list.adapter as? HistoryAdapter)?.currentPosition ?: -1
                )
            }

            expandAll.setOnClickListener {
                if (!ownsDialog()) return@setOnClickListener
                val adapter = outlineAdapter ?: return@setOnClickListener
                if (toolbarExpanded) {
                    adapter.collapseAll()
                } else {
                    adapter.expandAll()
                }
                toolbarExpanded = !toolbarExpanded
                expandAll.setImageResource(
                    if (toolbarExpanded) R.drawable.outline_collapse_all else R.drawable.outline_expand_all
                )
                expandAll.contentDescription = activity.getString(
                    if (toolbarExpanded) R.string.outline_collapse_all else R.string.outline_expand_all
                )
                TooltipCompat.setTooltipText(expandAll, expandAll.contentDescription)
            }
        }
    }
}
