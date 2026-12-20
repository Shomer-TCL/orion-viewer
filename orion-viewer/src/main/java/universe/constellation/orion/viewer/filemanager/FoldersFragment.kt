package universe.constellation.orion.viewer.filemanager

import universe.constellation.orion.viewer.dpad.installDpad
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.AdapterView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import universe.constellation.orion.viewer.Permissions
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.analytics.PERMISSION_FROM_FOLDER
import java.io.File

class FoldersFragment : Fragment(R.layout.folder_view) {

    private fun getStartFolder(storages: List<Storage>): File {
        val lastOpenedDir =
            (activity as OrionFileManagerActivityBase).globalOptions.lastOpenedDirectory

        if (!lastOpenedDir.isNullOrEmpty() && File(lastOpenedDir).exists()) {
            return File(lastOpenedDir)
        }

        val startFolder = (storages.flatMap { it.folders + it }
            .map { it.file } + File("/system/media/sdcard/")).firstOrNull { it.exists() }

        if (startFolder != null) {
            return startFolder
        }

        return Environment.getRootDirectory()
    }

    private lateinit var listView: ListView

    private lateinit var pathView: TextView

    private lateinit var progressBar: ProgressBar

    private var refreshJob: Job? = null
    private var requestedFolder: File? = null
    private var refreshOwner: Any? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView = view.findViewById(R.id.folderList)
        pathView = view.findViewById(R.id.path)
        progressBar = view.findViewById(R.id.folder_loading_progress)

        val myActivity = requireActivity() as OrionFileManagerActivityBase

        listView.onItemClickListener =
            AdapterView.OnItemClickListener { parent, _, position, _ ->
                if (refreshJob?.isActive == true) return@OnItemClickListener
                val file = parent.getItemAtPosition(position) as? File ?: return@OnItemClickListener
                if (file.isDirectory) {
                    changeFolder(file)
                } else {
                    if (myActivity.showRecentsAndSavePath) {
                        val absolutePath = file.parentFile?.absolutePath
                        myActivity.prefs!!.edit().putString(OrionFileManagerActivity.LAST_OPENED_DIRECTORY, absolutePath)
                            .apply()
                    }
                    myActivity.openFile(file)
                }
            }
        //Shomer copy: D-pad steps one row, OK opens on release
        listView.installDpad()
        val storages = requireContext().describeStorages()
        val startFolder = getStartFolder(storages)
        pathView.text = startFolder.absolutePath

        val adapter = FileChooserAdapter(requireActivity(), startFolder, myActivity.fileNameFilter)
        listView.adapter = adapter
        changeFolder(startFolder)

        val panel = view.findViewById<LinearLayout>(R.id.file_manager_goto_panel)
        storages.flatMap { it.folders + it }.map {
            setupGotoButtonIfExists(panel, it)
        }

        val grant = requireView().findViewById<Button>(R.id.file_manager_grant)
        grant.setOnClickListener {
            myActivity.requestPermissions(PERMISSION_FROM_FOLDER)
        }
        myActivity.onFoldersPageAvailable(this)
    }

    private fun setupGotoButtonIfExists(panel: LinearLayout, folder: Folder) {
        if (folder.file.exists()) {
            val goto = AppCompatButton(requireContext())
            goto.text = folder.description
            goto.setOnClickListener {
                (requireActivity() as? OrionFileManagerActivityBase)?.analytics?.action("folderNavButton")
                changeFolder(folder.file)
            }
            panel.addView(goto)
        }
    }

    internal fun refreshFolder() {
        requestedFolder?.let(::changeFolder)
    }

    internal fun changeFolder(
        file: File
    ) {
        if (view == null) return
        val adapter = listView.adapter as? FileChooserAdapter ?: return
        val path = pathView
        val progress = progressBar
        val owner = Any()
        refreshOwner = owner
        requestedFolder = file
        refreshJob?.cancel()
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            val enableProgress = launch {
                delay(75)
                if (refreshOwner === owner) progress.visibility = View.VISIBLE
            }
            try {
                val readable = adapter.changeFolderAsync(file)
                if (refreshOwner === owner && readable != null) {
                    val folderPath = adapter.currentFolder.absolutePath
                    path.text = if (readable) folderPath else path.context.getString(R.string.file_manager_folder_unavailable, folderPath)
                }
            } finally {
                enableProgress.cancel()
                if (refreshOwner === owner) progress.visibility = View.GONE
            }
        }
    }

    override fun onDestroyView() {
        refreshOwner = null
        refreshJob?.cancel()
        refreshJob = null
        requestedFolder = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        if (activity !is OrionFileManagerActivity) {
            view?.findViewById<TextView>(R.id.file_manager_tip)?.visibility = View.GONE
        }
        view?.findViewById<TextView>(R.id.file_manager_grant)?.visibility =
            if (Permissions.hasReadStoragePermission(requireActivity())) View.GONE else View.VISIBLE
    }
}