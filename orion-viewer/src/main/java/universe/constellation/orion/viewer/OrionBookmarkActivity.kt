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

import universe.constellation.orion.viewer.dpad.installDpad
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import universe.constellation.orion.viewer.Permissions.checkWritePermission
import universe.constellation.orion.viewer.bookmarks.BookNameAndSize
import universe.constellation.orion.viewer.bookmarks.Bookmark
import universe.constellation.orion.viewer.bookmarks.ALL_BOOKMARKS_SUFFIX
import universe.constellation.orion.viewer.bookmarks.BOOKMARKS_SUFFIX
import universe.constellation.orion.viewer.bookmarks.BookmarkExporter
import universe.constellation.orion.viewer.bookmarks.BookmarkImporter
import universe.constellation.orion.viewer.bookmarks.bookmarksExportFile
import java.io.*
import java.util.*

class OrionBookmarkActivity : OrionBaseActivity() {

    private class BookOrigin(
        val resultBookId: Long, val book: BookNameAndSize?, val path: String?, val numbering: PageNumbering,
    )

    private class ImportPicker(val code: Int, val origin: BookOrigin?)
    private class ImportPreview(val request: ImportPicker, val snapshot: RandomAccessFile) {
        var job: Job? = null
        var dialog: AlertDialog? = null
    }

    private var origin = BookOrigin(-1L, null, null, PageNumbering())
    private var bookId: Long = -1L
    private var pendingPicker: ImportPicker? = null
    private var activePreview: ImportPreview? = null
    private var bookmarkEditor: AlertDialog? = null

    @SuppressLint("MissingSuperCall")
    public override fun onCreate(savedInstanceState: Bundle?) {
        onOrionCreate(savedInstanceState, R.layout.bookmarks,
            displayHomeAsUpEnabled = true
        )

        onNewIntent(intent)
        val pickerCode = savedInstanceState?.getInt(PENDING_PICKER, -1) ?: -1
        if (pickerCode == IMPORT_CURRRENT || pickerCode == IMPORT_ALL) {
            pendingPicker = ImportPicker(pickerCode, origin.takeIf { savedInstanceState?.getBoolean(PICKER_IS_CURRENT) == true })
        }

        val view = findViewById<ListView>(R.id.bookmarks)
        view.onItemClickListener = AdapterView.OnItemClickListener { parent, _, position, _ ->
            val bookmark = parent.getItemAtPosition(position) as Bookmark
            val result = Intent()
            result.putExtra(OPEN_PAGE, bookmark.page)
            result.putExtra(BOOK_ID, origin.resultBookId)
            log("bookmark id = " + bookmark.id + " page = " + bookmark.page)
            setResult(Activity.RESULT_OK, result)
            finish()
        }
        //Shomer copy: D-pad steps one row, OK opens on release, a held OK edits the bookmark
        view.installDpad { position ->
            view.getChildAt(position - view.firstVisiblePosition)
                ?.findViewById<View>(R.id.bookmark_edit_entry)?.performClick()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        closeBookmarkEditor()
        closePreview()
        origin = BookOrigin(
            intent.getLongExtra(BOOK_ID, -1L),
            intent.getStringExtra(BOOK_NAME)?.let { BookNameAndSize(it, intent.getLongExtra(BOOK_SIZE, 0L)) },
            intent.getStringExtra(OPENED_FILE),
            PageNumbering(intent.getIntExtra(PAGE_OFFSET, 0), intent.getIntExtra(PAGES_PER_SHEET, 1)),
        )
        refreshOrigin(origin)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingPicker?.let {
            outState.putInt(PENDING_PICKER, it.code)
            outState.putBoolean(PICKER_IS_CURRENT, it.origin === origin)
        }
    }

    override fun onDestroy() {
        closeBookmarkEditor()
        closePreview()
        super.onDestroy()
    }

    private fun refreshOrigin(expected: BookOrigin) {
        if (origin !== expected) return
        bookId = expected.book?.let { orionApplication.getBookmarkAccessor().selectBookId(it.name, it.size) }
            ?: expected.resultBookId
        updateView(bookId)
    }

    private fun closeBookmarkEditor() {
        val previous = bookmarkEditor
        bookmarkEditor = null
        previous?.dismiss()
    }

    private fun updateView(bookId: Long) {
        closeBookmarkEditor()
        val expectedOrigin = origin
        val accessor = orionApplication.getBookmarkAccessor()
        val bookmarks = accessor.selectBookmarks(bookId)
        val view = findViewById<ListView>(R.id.bookmarks)
        view.adapter = object : ArrayAdapter<Bookmark>(this, R.layout.bookmark_entry, R.id.bookmark_entry, bookmarks) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val convertView = super.getView(position, convertView, parent)

                val item = getItem(position) ?: return convertView
                val page = convertView.findViewById<View>(R.id.bookmark_entry_page) as TextView
                page.text = if (item.page == -1) "*" else expectedOrigin.numbering.sheetLabel(item.page)

                val edit = convertView.findViewById<View>(R.id.bookmark_edit_entry) as ImageView
                fun ownsRow(): Boolean = !isFinishing && !isDestroyed && origin === expectedOrigin &&
                        this@OrionBookmarkActivity.bookId == bookId && view.adapter === this &&
                        position in 1 until count && getItem(position) === item
                edit.setOnClickListener {
                    if (ownsRow()) {
                        closeBookmarkEditor()

                        val builder = createThemedAlertBuilder().setIcon(R.drawable.edit_item)

                        builder.setTitle("Edit Bookmark")
                        val editText = EditText(this@OrionBookmarkActivity)
                        editText.setText(item.text)
                        builder.setView(editText)

                        builder.setPositiveButton("Save") { dialog, _ ->
                            if (bookmarkEditor !== dialog || !ownsRow()) return@setPositiveButton
                            if (editText.text.isEmpty()) {
                                this@OrionBookmarkActivity.showAlert("Warning", "Coudn't save empty bookmark")
                            } else {
                                orionApplication.getBookmarkAccessor().insertOrUpdateBookmark(bookId, item.page, editText.text.toString())
                                item.text = editText.text.toString()
                                notifyDataSetChanged()
                            }
                            dialog.dismiss()
                        }

                        builder.setNegativeButton("Cancel") { dialog, _ -> dialog.dismiss() }

                        builder.setNeutralButton("Delete") { dialog, _ ->
                            if (bookmarkEditor !== dialog || !ownsRow()) return@setNeutralButton
                            orionApplication.getBookmarkAccessor().deleteBookmark(item.id.toLong())
                            updateView(bookId)
                        }

                        val dialog = builder.create()
                        bookmarkEditor = dialog
                        dialog.setOnDismissListener {
                            if (bookmarkEditor === dialog) bookmarkEditor = null
                        }
                        dialog.show()
                    }
                }
                return convertView
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val result = super.onCreateOptionsMenu(menu)
        if (result) {
            menuInflater.inflate(R.menu.bookmarks_menu, menu)
        }
        return result
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {

            R.id.export_bookmarks_menu_item -> {
                //should be granted automatically
                checkWritePermission(this)
                if (bookId == -1L) {
                    showLongMessage("There is nothing to export!")
                } else {
                    exportBookmarks(bookId, BOOKMARKS_SUFFIX)
                }
                return true
            }

            R.id.export_all_bookmarks_menu_item -> {
                //should be granted automatically
                checkWritePermission(this)
                exportBookmarks(EXPORT_ALL_BOOKS, ALL_BOOKMARKS_SUFFIX)
                return true
            }

            R.id.import_current_bookmarks_menu_item -> {
                launchImportPicker(IMPORT_CURRRENT)
                return true
            }

            R.id.import_all_bookmarks_menu_item -> {
                launchImportPicker(IMPORT_ALL)
                return true
            }
        }

        return super.onOptionsItemSelected(item)
    }

    private fun launchImportPicker(code: Int) {
        if (pendingPicker != null) return
        if (code == IMPORT_CURRRENT && origin.book == null) {
            showWarning("There is no opened book to import into")
            return
        }
        closePreview()
        pendingPicker = ImportPicker(code, origin)
        try {
            startActivityForResult(Intent(this, OrionFileSelectorActivity::class.java), code)
        } catch (e: RuntimeException) {
            pendingPicker = null
            throw e
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val request = pendingPicker ?: return
        if (request.code != requestCode) return
        pendingPicker = null
        if (request.origin !== origin || resultCode != Activity.RESULT_OK) return
        val uri = data?.getStringExtra(OrionFileSelectorActivity.RESULT_FILE_URI)
            ?.takeIf { it.isNotEmpty() }?.toUri()
        if (uri == null) {
            showWarning("File name is empty")
            return
        }
        preparePreview(request, uri)
    }

    private fun ownsPreview(preview: ImportPreview): Boolean =
        activePreview === preview && preview.request.origin === origin && !isFinishing

    private fun closePreview() {
        val previous = activePreview ?: return
        activePreview = null
        previous.job?.cancel()
        previous.dialog?.dismiss()
        runCatching { previous.snapshot.close() }
    }

    // Use a seekable app-private snapshot with no directory entry once bytes are written.
    private fun openPrivateSnapshot(): RandomAccessFile {
        val temporary = File.createTempFile(".orion-bookmark-import-", ".xml", cacheDir)
        var unclaimed: RandomAccessFile? = null
        try {
            val opened = RandomAccessFile(temporary, "rw")
            unclaimed = opened
            if (!temporary.delete()) throw IOException("Couldn't isolate bookmark preview")
            unclaimed = null
            return opened
        } finally {
            runCatching { unclaimed?.close() }
            if (temporary.exists()) runCatching { temporary.delete() }
        }
    }

    private fun showBookmarkOperationError(message: String, error: Exception) {
        Toast.makeText(this, "$message: ${error.message}", Toast.LENGTH_LONG).show()
        log(error.safeDocumentDiagnostic())
    }

    private fun preparePreview(request: ImportPicker, uri: Uri) {
        closePreview()
        val snapshot = try {
            openPrivateSnapshot()
        } catch (e: Exception) {
            showBookmarkOperationError("Couldn't open file", e)
            return
        }
        val preview = ImportPreview(request, snapshot)
        activePreview = preview
        preview.job = lifecycleScope.launch {
            var shown = false
            try {
                val books = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { source ->
                        val context = currentCoroutineContext()
                        val stagedInput = object : InputStream() {
                            private val oneByte = ByteArray(1)
                            private var reachedEof = false

                            override fun read(): Int =
                                if (read(oneByte, 0, 1) < 0) -1 else oneByte[0].toInt() and 0xff

                            override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                                if (count == 0) return 0
                                context.ensureActive()
                                if (reachedEof) return -1
                                val read = source.read(buffer, offset, count)
                                if (read < 0) {
                                    reachedEof = true
                                    return -1
                                }
                                if (read == 0) throw IOException("Bookmark input made no progress")
                                context.ensureActive()
                                snapshot.write(buffer, offset, read)
                                return read
                            }

                            // The enclosing use owns the provider; the preview owns the snapshot.
                            override fun close() = Unit
                        }
                        val parsed = listBooks(stagedInput)
                        // The reader may read ahead or stop before the provider reaches EOF.
                        // Bytes delivered to it are already staged; drain only the unread source.
                        val rest = ByteArray(8192)
                        while (stagedInput.read(rest) != -1) {
                            // The staging stream copies each read before returning it.
                        }
                        parsed
                    } ?: throw FileNotFoundException("No content for selected bookmark file")
                }
                if (!ownsPreview(preview)) return@launch
                if (books.isEmpty()) {
                    showWarning("There is no any bookmarks")
                    return@launch
                }
                books.sort()
                showImportPreview(preview, books)
                shown = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (ownsPreview(preview)) showBookmarkOperationError("Couldn't parse book parameters", e)
            } finally {
                if (!shown) {
                    if (activePreview === preview) activePreview = null
                    runCatching { snapshot.close() }
                }
            }
        }
    }

    private fun showImportPreview(preview: ImportPreview, books: List<BookNameAndSize>) {
        val importCurrent = preview.request.code == IMPORT_CURRRENT
        val group = layoutInflater.inflate(R.layout.bookmark_book_list, null)
        val tree = group.findViewById<View>(R.id.book_list) as ListView
        val builder = createThemedAlertBuilder()
            .setTitle("Select source book").setCancelable(true).setView(group)
        builder.setPositiveButton("Import") { _, _ ->
            val expected = preview.request.origin
            if (!ownsPreview(preview) || expected == null) return@setPositiveButton
            val selected = getCheckedItems(tree)
            if (selected.isNotEmpty()) {
                val targetBook = if (importCurrent) expected.book ?: return@setPositiveButton else null
                doImport(preview.snapshot, selected, targetBook, expected)
            }
        }
        builder.setNegativeButton("Cancel") { dialog, _ -> dialog.dismiss() }
        val dialog = builder.create()
        preview.dialog = dialog
        dialog.setOnDismissListener {
            if (activePreview === preview) activePreview = null
            runCatching { preview.snapshot.close() }
        }

        tree.choiceMode = if (!importCurrent) ListView.CHOICE_MODE_MULTIPLE else ListView.CHOICE_MODE_SINGLE
        tree.onItemClickListener = AdapterView.OnItemClickListener { _, _, _, _ ->
            dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled = getCheckedItems(tree).isNotEmpty()
        }
        tree.adapter = object : ArrayAdapter<BookNameAndSize>(
            this, if (importCurrent) R.layout.select_book_item else R.layout.select_book_item_multi, R.id.title, books,
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                val book = getItem(position) ?: return view
                (view.findViewById<View>(R.id.page) as TextView).text = book.beautifySize()
                (view.findViewById<View>(R.id.title) as TextView).text = book.name
                return view
            }
        }
        tree.itemsCanFocus = false
        if (!importCurrent) {
            for (i in 0 until tree.adapter.count) tree.setItemChecked(i, true)
        }

        dialog.show()
        dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled = getCheckedItems(tree).isNotEmpty()
    }

    private fun exportBookmarks(bookId: Long, suffix: String) {
        val target = bookmarksExportFile(origin.path, suffix)
        log("Exporting bookmarks")

        val exporter = BookmarkExporter(orionApplication.getBookmarkAccessor(), target.absolutePath)
        val exported = try {
            exporter.export(bookId)
        } catch (e: IOException) {
            showBookmarkOperationError("Error", e)
            return
        }

        if (exported) {
            showLongMessage("Bookmarks exported to $target")
        } else {
            showLongMessage("There is nothing to export!")
        }
    }

    private fun doImport(snapshot: RandomAccessFile, books: Set<BookNameAndSize>, toBook: BookNameAndSize?, expected: BookOrigin) {
        if (origin !== expected) return
        val importer = BookmarkImporter(orionApplication.getBookmarkAccessor(), books, toBook)
        try {
            snapshot.seek(0)
            importer.doImport(snapshotInput(snapshot))
            refreshOrigin(expected)
            showFastMessage("Imported successfully")
        } catch (e: OrionException) {
            showAlert("Error", e.message!!)
        } catch (e: IOException) {
            showBookmarkOperationError("Couldn't open file", e)
        }
    }

    private fun snapshotInput(snapshot: RandomAccessFile): InputStream = object : InputStream() {
        override fun read(): Int = snapshot.read()
        override fun read(buffer: ByteArray, offset: Int, count: Int): Int = snapshot.read(buffer, offset, count)
        // The preview session owns the descriptor across both passes.
        override fun close() = Unit
    }

    private suspend fun listBooks(input: InputStream): MutableList<BookNameAndSize> {
        val bookNames = ArrayList<BookNameAndSize>()
        InputStreamReader(input).use { reader ->
            val xpp = XmlPullParserFactory.newInstance().newPullParser()
            xpp.setInput(reader)
            var eventType = xpp.eventType
            var wasBookmarks = false
            while (eventType != XmlPullParser.END_DOCUMENT) {
                currentCoroutineContext().ensureActive()
                if (eventType == XmlPullParser.START_TAG) {
                    when (xpp.name) {
                        "bookmarks" -> wasBookmarks = true
                        "book" -> if (wasBookmarks) {
                            val name = xpp.getAttributeValue(NAMESPACE, "fileName")
                                ?: throw IOException("Missing bookmark book name")
                            val size = java.lang.Long.valueOf(xpp.getAttributeValue(NAMESPACE, "fileSize"))
                            bookNames.add(BookNameAndSize(name, size))
                        }
                    }
                }
                eventType = xpp.next()
            }
        }
        return bookNames
    }

    private fun getCheckedItems(view: ListView): Set<BookNameAndSize> {
        val result = HashSet<BookNameAndSize>()
        val checked = view.checkedItemPositions
        for (i in 0 until checked.size()) {
            if (checked.valueAt(i)) {
                result.add(view.adapter.getItem(checked.keyAt(i)) as BookNameAndSize)
            }
        }
        return result
    }

    companion object {

        const val OPEN_PAGE = "open_page"

        const val OPENED_FILE = "opened_file"

        const val BOOK_ID = "book_id"
        const val BOOK_NAME = "bookmark_book_name"
        const val BOOK_SIZE = "bookmark_book_size"
        const val PAGE_OFFSET = "bookmark_page_offset"
        const val PAGES_PER_SHEET = "bookmark_pages_per_sheet"
        private const val PENDING_PICKER = "bookmark_pending_picker"
        private const val PICKER_IS_CURRENT = "bookmark_picker_is_current"

        const val NAMESPACE = ""

        const val IMPORT_CURRRENT = 1

        const val IMPORT_ALL = 2

        const val EXPORT_ALL_BOOKS = -1L
    }

}
