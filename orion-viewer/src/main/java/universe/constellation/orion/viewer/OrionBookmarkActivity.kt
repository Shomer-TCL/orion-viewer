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
import android.app.ProgressDialog
import android.database.sqlite.SQLiteDatabase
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import universe.constellation.orion.viewer.bookmarks.BookmarkAccessor
import universe.constellation.orion.viewer.bookmarks.BookmarkExporter
import universe.constellation.orion.viewer.bookmarks.BookmarkImporter
import universe.constellation.orion.viewer.bookmarks.BookmarkPreviewIndex
import universe.constellation.orion.viewer.bookmarks.bookmarksExportFile
import java.io.*
import java.util.*

class OrionBookmarkActivity : OrionBaseActivity() {

    private class BookOrigin(
        val resultBookId: Long, val book: BookNameAndSize?, val path: String?, val numbering: PageNumbering,
    )

    private class ImportPicker(val code: Int, val origin: BookOrigin?)
    private class ImportPreview(val request: ImportPicker) {
        var snapshot: RandomAccessFile? = null
        var job: Job? = null
        var dialog: AlertDialog? = null
        var index: BookmarkPreviewIndex? = null
        var handedOff = false

        fun takeSnapshot(): RandomAccessFile? = snapshot.also { snapshot = null }
    }

    private class ConfirmedImport(
        val origin: BookOrigin,
        val snapshot: RandomAccessFile,
        val index: BookmarkPreviewIndex,
        val progress: ProgressDialog,
    ) : BookmarkImporter.ImportControl {
        var job: Job? = null
        private var cancelled = false
        private var commitMarked = false
        private var workerJob: Job? = null

        @Synchronized
        fun attachWorker(job: Job?) {
            workerJob = job
        }

        @Synchronized
        fun abandon() {
            if (!commitMarked) cancelled = true
        }

        @Synchronized
        override fun checkpoint() {
            if (cancelled) throw CancellationException("Bookmark import no longer owns the request")
            workerJob?.ensureActive()
        }

        @Synchronized
        override fun markSuccessful(db: SQLiteDatabase) {
            checkpoint()
            db.setTransactionSuccessful()
            commitMarked = true
        }
    }

    private var origin = BookOrigin(-1L, null, null, PageNumbering())
    private var bookId: Long = -1L
    private var pendingPicker: ImportPicker? = null
    private var activePreview: ImportPreview? = null
    private var activeApply: ConfirmedImport? = null
    private var destroyed = false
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
        abandonApply()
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
        destroyed = true
        abandonApply()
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
                fun ownsRow(): Boolean = !isFinishing && !destroyed && origin === expectedOrigin &&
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

                        builder.setPositiveButton("Save", null)
                        builder.setNegativeButton("Cancel") { dialog, _ -> dialog.dismiss() }
                        builder.setNeutralButton("Delete", null)

                        val dialog = builder.create()
                        bookmarkEditor = dialog
                        dialog.setOnDismissListener {
                            if (bookmarkEditor === dialog) bookmarkEditor = null
                        }
                        dialog.show()
                        dialog.getButton(Dialog.BUTTON_POSITIVE).setOnClickListener save@{
                            if (bookmarkEditor !== dialog || !ownsRow()) return@save
                            if (editText.text.isEmpty()) {
                                this@OrionBookmarkActivity.showAlert("Warning", "Coudn't save empty bookmark")
                                dialog.dismiss()
                                return@save
                            }
                            try {
                                val text = editText.text.toString()
                                val saved = BookmarkAccessor.tryUiWrite {
                                    orionApplication.getBookmarkAccessor().insertOrUpdateBookmark(bookId, item.page, text)
                                }
                                if (saved == -1L) {
                                    showWarning(getString(R.string.ex_msg_operation_failed))
                                    return@save
                                }
                                item.text = text
                                notifyDataSetChanged()
                                dialog.dismiss()
                            } catch (_: BookmarkAccessor.ImportBusyException) {
                                showWarning(getString(R.string.bookmark_import_write_busy))
                            }
                        }
                        dialog.getButton(Dialog.BUTTON_NEUTRAL).setOnClickListener delete@{
                            if (bookmarkEditor !== dialog || !ownsRow()) return@delete
                            try {
                                BookmarkAccessor.tryUiWrite {
                                    orionApplication.getBookmarkAccessor().deleteBookmark(item.id.toLong())
                                    updateView(bookId)
                                }
                            } catch (_: BookmarkAccessor.ImportBusyException) {
                                showWarning(getString(R.string.bookmark_import_write_busy))
                            }
                        }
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
        if (pendingPicker != null || activeApply != null) return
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
        activePreview === preview && preview.request.origin === origin && !isFinishing && !destroyed

    private fun closePreview() {
        val previous = activePreview ?: return
        activePreview = null
        previous.job?.cancel()
        previous.dialog?.dismiss()
        runCatching { previous.index?.close() }
        runCatching { previous.takeSnapshot()?.close() }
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
        val preview = ImportPreview(request)
        activePreview = preview
        preview.job = lifecycleScope.launch {
            var shown = false
            var snapshotOpened = false
            var unclaimedSnapshot: RandomAccessFile? = null
            var openedIndex: BookmarkPreviewIndex? = null
            try {
                val indexed = withContext(Dispatchers.IO) {
                    val snapshot = openPrivateSnapshot()
                    unclaimedSnapshot = snapshot
                    snapshotOpened = true
                    currentCoroutineContext().ensureActive()
                    val index = BookmarkPreviewIndex.open(cacheDir, request.code == IMPORT_ALL)
                    openedIndex = index
                    index.begin()
                    try {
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

                                // The enclosing use owns the provider; this worker still owns the snapshot.
                                override fun close() = Unit
                            }
                            indexBooks(stagedInput, index)
                            // The reader may read ahead or stop before the provider reaches EOF.
                            // Bytes delivered to it are already staged; drain only the unread source.
                            val rest = ByteArray(8192)
                            while (stagedInput.read(rest) != -1) {
                                // The staging stream copies each read before returning it.
                            }
                        } ?: throw FileNotFoundException("No content for selected bookmark file")
                        val work = currentCoroutineContext()
                        index.finish { work.ensureActive() }
                    } finally {
                        index.end()
                    }
                    index
                }
                if (!ownsPreview(preview)) return@launch
                if (indexed.size == 0L) {
                    showWarning("There is no any bookmarks")
                    return@launch
                }
                preview.index = indexed
                preview.snapshot = checkNotNull(unclaimedSnapshot)
                unclaimedSnapshot = null
                showImportPreview(preview, indexed)
                shown = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (ownsPreview(preview)) {
                    val message = if (snapshotOpened) "Couldn't parse book parameters" else "Couldn't open file"
                    showBookmarkOperationError(message, e)
                }
            } finally {
                if (!shown) {
                    if (activePreview === preview) activePreview = null
                    runCatching { openedIndex?.close() }
                    val abandonedSnapshot = preview.takeSnapshot() ?: unclaimedSnapshot
                    if (abandonedSnapshot != null) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            runCatching { abandonedSnapshot.close() }
                        }
                    }
                }
            }
        }
    }

    private fun showImportPreview(preview: ImportPreview, index: BookmarkPreviewIndex) {
        val importCurrent = preview.request.code == IMPORT_CURRRENT
        val group = layoutInflater.inflate(R.layout.bookmark_book_list, null)
        val tree = group.findViewById<View>(R.id.book_list) as ListView
        val previous = group.findViewById<View>(R.id.bookmark_preview_previous) as Button
        val next = group.findViewById<View>(R.id.bookmark_preview_next) as Button
        val builder = createThemedAlertBuilder()
            .setTitle("Select source book").setCancelable(true).setView(group)
        builder.setPositiveButton("Import") { _, _ ->
            val expected = preview.request.origin
            if (!ownsPreview(preview) || expected == null || !index.hasSelection()) return@setPositiveButton
            val targetBook = if (importCurrent) expected.book ?: return@setPositiveButton else null
            startImport(preview, index, targetBook, expected)
        }
        builder.setNegativeButton("Cancel") { dialog, _ -> dialog.dismiss() }
        val dialog = builder.create()
        preview.dialog = dialog
        dialog.setOnDismissListener {
            if (activePreview === preview) activePreview = null
            if (!preview.handedOff) {
                runCatching { index.close() }
                runCatching { preview.takeSnapshot()?.close() }
            }
        }

        var offset = 0L
        var rows = emptyList<BookmarkPreviewIndex.Row>()
        tree.choiceMode = if (importCurrent) ListView.CHOICE_MODE_SINGLE else ListView.CHOICE_MODE_MULTIPLE
        tree.itemsCanFocus = false

        fun loadPage(at: Long) {
            val page = index.page(at, BOOKMARK_PREVIEW_PAGE_SIZE)
            tree.clearChoices()
            tree.adapter = object : ArrayAdapter<BookmarkPreviewIndex.Row>(
                this, if (importCurrent) R.layout.select_book_item else R.layout.select_book_item_multi, R.id.title, page,
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = super.getView(position, convertView, parent)
                    val row = getItem(position) ?: return view
                    view.tag = row
                    val book = row.book
                    (view.findViewById<View>(R.id.page) as TextView).text = book.beautifySize()
                    (view.findViewById<View>(R.id.title) as TextView).text = book.name
                    return view
                }
            }
            for ((position, row) in page.withIndex()) {
                if (row.checked) tree.setItemChecked(position, true)
            }
            rows = page
            offset = at
            previous.isEnabled = offset > 0
            next.isEnabled = offset + page.size < index.size
        }

        fun navigate(at: Long) {
            if (!ownsPreview(preview) || at < 0 || at >= index.size) return
            try {
                loadPage(at)
            } catch (e: Exception) {
                dialog.dismiss()
                showBookmarkOperationError("Couldn't open file", e)
            }
        }

        previous.setOnClickListener { navigate(offset - BOOKMARK_PREVIEW_PAGE_SIZE) }
        next.setOnClickListener { navigate(offset + BOOKMARK_PREVIEW_PAGE_SIZE) }
        tree.onItemClickListener = AdapterView.OnItemClickListener { _, rowView, position, _ ->
            if (!ownsPreview(preview)) return@OnItemClickListener
            val row = rows.getOrNull(position) ?: return@OnItemClickListener
            if (rowView?.tag !== row) return@OnItemClickListener
            try {
                index.setChecked(row, tree.isItemChecked(position))
                dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled = index.hasSelection()
            } catch (e: Exception) {
                dialog.dismiss()
                showBookmarkOperationError("Couldn't open file", e)
            }
        }
        loadPage(0)
        dialog.show()
        dialog.getButton(Dialog.BUTTON_POSITIVE).isEnabled = index.hasSelection()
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

    private fun ownsApply(apply: ConfirmedImport): Boolean =
        activeApply === apply && origin === apply.origin && !isFinishing && !destroyed

    private fun abandonApply() {
        val apply = activeApply ?: return
        activeApply = null
        apply.abandon()
        apply.job?.cancel()
        runCatching { apply.progress.dismiss() }
    }

    private fun startImport(preview: ImportPreview, index: BookmarkPreviewIndex, toBook: BookNameAndSize?, expected: BookOrigin) {
        if (!ownsPreview(preview) || activeApply != null) return
        val snapshot = preview.snapshot ?: return
        val progress = ProgressDialog(this).apply {
            setMessage(getString(R.string.bookmark_import_in_progress))
            isIndeterminate = true
            setCancelable(false)
        }
        try {
            progress.show()
        } catch (e: RuntimeException) {
            runCatching { progress.dismiss() }
            showBookmarkOperationError("Couldn't open file", e)
            return
        }

        val apply = ConfirmedImport(expected, snapshot, index, progress)
        // The button auto-dismisses the preview when it returns; its resources now belong to apply.
        preview.takeSnapshot()
        preview.handedOff = true
        activePreview = null
        activeApply = apply
        apply.job = lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(bookmarkImportDispatcher) {
                    apply.attachWorker(currentCoroutineContext()[Job])
                    apply.checkpoint()
                    apply.snapshot.seek(0)
                    // Independent helper: viewer destruction can still close its own shared helper.
                    val accessor = BookmarkAccessor(applicationContext)
                    try {
                        val books = BookmarkImporter.Selection(apply.index::containsSelected)
                        BookmarkImporter(accessor, books, toBook).doImport(snapshotInput(apply.snapshot), apply)
                    } finally {
                        runCatching { accessor.close() }.onFailure { log(it.safeDocumentDiagnostic()) }
                    }
                }
                if (ownsApply(apply)) {
                    try {
                        refreshOrigin(expected)
                        showFastMessage("Imported successfully")
                    } catch (e: Exception) {
                        showBookmarkOperationError(getString(R.string.bookmark_import_refresh_failed), e)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OrionException) {
                if (ownsApply(apply)) showAlert("Error", e.message!!)
            } catch (e: IOException) {
                if (ownsApply(apply)) showBookmarkOperationError("Couldn't open file", e)
            } catch (e: Exception) {
                if (ownsApply(apply)) showBookmarkOperationError("Couldn't import bookmarks", e)
            } finally {
                if (activeApply === apply) activeApply = null
                runCatching { apply.progress.dismiss() }
                runCatching { apply.index.close() }
                runCatching { apply.snapshot.close() }
            }
        }
    }

    private fun snapshotInput(snapshot: RandomAccessFile): InputStream = object : InputStream() {
        override fun read(): Int = snapshot.read()
        override fun read(buffer: ByteArray, offset: Int, count: Int): Int = snapshot.read(buffer, offset, count)
        // The import lease owns the descriptor; closing the parser does not release it.
        override fun close() = Unit
    }

    private suspend fun indexBooks(input: InputStream, index: BookmarkPreviewIndex) {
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
                            val work = currentCoroutineContext()
                            index.add(BookNameAndSize(name, size)) { work.ensureActive() }
                        }
                    }
                }
                eventType = xpp.next()
            }
        }
    }

    companion object {

        const val OPEN_PAGE = "open_page"

        const val OPENED_FILE = "opened_file"

        const val BOOK_ID = "book_id"
        const val BOOK_NAME = "bookmark_book_name"
        const val BOOK_SIZE = "bookmark_book_size"
        const val PAGE_OFFSET = "bookmark_page_offset"
        const val PAGES_PER_SHEET = "bookmark_pages_per_sheet"
        @OptIn(ExperimentalCoroutinesApi::class)
        private val bookmarkImportDispatcher = Dispatchers.IO.limitedParallelism(1)
        private const val BOOKMARK_PREVIEW_PAGE_SIZE = 48
        private const val PENDING_PICKER = "bookmark_pending_picker"
        private const val PICKER_IS_CURRENT = "bookmark_picker_is_current"

        const val NAMESPACE = ""

        const val IMPORT_CURRRENT = 1

        const val IMPORT_ALL = 2

        const val EXPORT_ALL_BOOKS = -1L
    }

}
