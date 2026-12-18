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

package universe.constellation.orion.viewer

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import universe.constellation.orion.viewer.FallbackDialogs.Companion.saveFileByUri
import universe.constellation.orion.viewer.Permissions.checkWritePermission
import universe.constellation.orion.viewer.android.isContentUri
import universe.constellation.orion.viewer.filemanager.FileChooserAdapter
import universe.constellation.orion.viewer.filemanager.OrionFileManagerActivityBase
import java.io.File
import java.io.FilenameFilter
import java.util.Locale

class OrionSaveFileActivity : OrionFileManagerActivityBase(
    false, FilenameFilter { dir, filename ->
        File(dir, filename).isDirectory
    }) {

    companion object {
        const val SUGGESTED_FILE_NAME = "SUGGESTED_FILE_NAME"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        findViewById<View>(R.id.saveFileIdView).visibility = View.VISIBLE
        findViewById<Button>(R.id.saveFile).setOnClickListener {
            if (checkWritePermission(this)) {
                val nameField = findViewById<TextView>(R.id.fileName)
                val fileName = nameField.text.toString()
                // This field names one file; the Folders tab supplies its directory.
                if (fileName.isEmpty() || fileName == "." || fileName == ".." ||
                    File.separatorChar in fileName || '\u0000' in fileName) {
                    nameField.error = getString(R.string.save_file_invalid_name)
                    nameField.requestFocus()
                    return@setOnClickListener
                }
                val currentFolder = (findViewById<ListView>(R.id.folderList).adapter as FileChooserAdapter).currentFolder
                val targetFile = File(currentFolder, fileName)
                if (targetFile.exists()) {
                    if (targetFile.isDirectory) {
                        AlertDialog.Builder(this).
                        setMessage("Can't save file into '${targetFile.name}' because there is a directory with same name").
                        setPositiveButton("OK") { _, _ -> }.show()
                    }
                    else {
                        AlertDialog.Builder(this).
                        setMessage("File '${targetFile.name}' already exists.\nDo you want to overwrite it?").
                        setPositiveButton("Yes") { _, _ -> saveFile(targetFile) }.
                        setNegativeButton("No") { _, _ -> }.show()
                    }
                } else {
                    saveFile(targetFile)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.let {
            it.getStringExtra(SUGGESTED_FILE_NAME)?.let { name ->
                findViewById<TextView>(R.id.fileName).text = name
            }
        }
        checkWritePermission(this)
    }

    private fun saveFile(targetFile: File) {
        val fileUri = intent.extras!!.get(FallbackDialogs.URI) as Uri
        saveFile(intent, targetFile, fileUri)
    }

    private fun saveFile(intent: Intent, target: File, fileUri: Uri) {
        saveFileByUri(intent, fileUri, target.toUri()) {
            openFile(target)
        }
    }
}

class OrionFileSelectorActivity : OrionFileManagerActivityBase(
    false, FilenameFilter { dir, filename ->
        File(dir, filename).isDirectory || filename.lowercase(Locale.getDefault()).endsWith(".xml")
    },
    enableSystemOptionAction = true
) {

    override val systemSelectMimeTypes: Array<String> = XML_MIME_TYPES

    override fun openFile(file: File) {
        returnFile(file.toUri())
    }

    override fun openFile(uri: Uri, isFromSystemFM: Boolean) {
        returnFile(uri)
    }

    private fun returnFile(uri: Uri) {
        val result = Intent().apply {
            //the uri itself always travels in the extra, both for content and for file uris
            putExtra(RESULT_FILE_URI, uri.toString())
            if (uri.isContentUri) {
                //The read grant the system picker gave to this activity dies when it finishes, so
                //the caller needs a grant of its own. The system creates one only for the uri in
                //the intent data - an uri inside an extra is plain text to it.
                //File uris stay out of the data: they need no grant and would trip the StrictMode
                //file uri exposure check.
                data = uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    companion object {

        const val RESULT_FILE_URI = "RESULT_FILE_URI"

        private val XML_MIME_TYPES = arrayOf("text/xml", "application/xml")
    }
}
