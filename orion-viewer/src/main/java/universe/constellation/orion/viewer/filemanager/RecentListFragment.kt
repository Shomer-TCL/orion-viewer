package universe.constellation.orion.viewer.filemanager

import androidx.appcompat.app.AlertDialog
import universe.constellation.orion.viewer.dpad.installDpad
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ImageView
import android.widget.ListView
import android.widget.Toast
import androidx.fragment.app.Fragment
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.prefs.GlobalOptions
import java.io.File

class RecentListFragment : Fragment(R.layout.history_view) {

    private lateinit var listView: ListView
    private var removeConfirmation: AlertDialog? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView = view.findViewById(R.id.list)
        listView.onItemClickListener = AdapterView.OnItemClickListener { parent, _, position, _ ->
            val adapter = parent.adapter as? RecentListAdapter ?: return@OnItemClickListener
            val entry = parent.getItemAtPosition(position) as? GlobalOptions.RecentEntry ?: return@OnItemClickListener
            if (!adapter.globalOptions.hasRecentEntry(entry)) return@OnItemClickListener
            val file = File(entry.path)
            if (file.exists()) {
                (requireActivity() as OrionFileManagerActivityBase).openFile(file)
            } else {
                Toast.makeText(
                    parent.context,
                    getString(R.string.recent_book_not_found),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        //Shomer copy: D-pad steps one row, OK opens on release, a held OK offers to remove the entry
        listView.installDpad { position -> confirmRemove(position) }

        view.findViewById<ImageView>(R.id.enableTrash).setOnClickListener {
            (listView.adapter as? RecentListAdapter)?.showTrashButton = !((listView.adapter as? RecentListAdapter)?.showTrashButton ?: false)
            (listView.adapter as? RecentListAdapter)?.notifyDataSetChanged()
        }
    }

    private fun confirmRemove(position: Int) {
        val owner = listView
        val adapter = owner.adapter as? RecentListAdapter ?: return
        val entry = adapter.getItem(position) ?: return
        if (!adapter.globalOptions.hasRecentEntry(entry)) return
        closeRemoveConfirmation()
        val dialog = AlertDialog.Builder(requireActivity())
            .setTitle(entry.lastPathElement)
            .setMessage(R.string.dpad_recent_remove)
            .setPositiveButton(R.string.dpad_remove) { clickedDialog, _ ->
                if (removeConfirmation === clickedDialog) {
                    removeCurrentEntry(owner, adapter, entry)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        removeConfirmation = dialog
        dialog.setOnDismissListener {
            if (removeConfirmation === dialog) removeConfirmation = null
        }
        dialog.show()
    }

    private fun removeCurrentEntry(owner: ListView, adapter: RecentListAdapter, entry: GlobalOptions.RecentEntry) {
        if (view == null || listView !== owner || owner.adapter !== adapter) return
        if (adapter.globalOptions.removeRecentEntryIfCurrent(entry)) {
            adapter.remove(entry)
        }
    }

    private fun closeRemoveConfirmation() {
        val previous = removeConfirmation
        removeConfirmation = null
        previous?.dismiss()
    }

    override fun onDestroyView() {
        closeRemoveConfirmation()
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        updateRecentListAdapter()
    }

    private fun updateRecentListAdapter() {
        closeRemoveConfirmation()
        val owner = listView
        owner.adapter = RecentListAdapter(
            requireActivity(),
            (requireActivity() as OrionFileManagerActivityBase).globalOptions
        ) { adapter, entry -> removeCurrentEntry(owner, adapter, entry) }
    }

}