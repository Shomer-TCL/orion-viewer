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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView = view.findViewById(R.id.list)
        listView.onItemClickListener = AdapterView.OnItemClickListener { parent, _, position, _ ->
            val entry = parent.getItemAtPosition(position) as GlobalOptions.RecentEntry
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
        val adapter = listView.adapter as? RecentListAdapter ?: return
        val entry = adapter.getItem(position) ?: return
        AlertDialog.Builder(requireActivity())
            .setTitle(entry.lastPathElement)
            .setMessage(R.string.dpad_recent_remove)
            .setPositiveButton(R.string.dpad_remove) { _, _ ->
                adapter.remove(entry)
                adapter.globalOptions.removeRecentEntry(entry)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        updateRecentListAdapter()
    }

    private fun updateRecentListAdapter() {
        listView.adapter = RecentListAdapter(
            requireActivity(),
            (requireActivity() as OrionFileManagerActivityBase).globalOptions
        )
    }

}