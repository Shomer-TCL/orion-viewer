package universe.constellation.orion.viewer.bookmarks

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.io.File
import java.io.IOException

/** Private scratch for one exact preview; never contains live bookmark rows or writes to their DB. */
internal class BookmarkPreviewIndex private constructor(
    private val file: File,
    private val db: SQLiteDatabase,
    private val all: Boolean,
) : Closeable {
    internal data class Row(val ordinal: Long, val book: BookNameAndSize, val checked: Boolean)

    private var closed = false
    private var single: Long? = null
    private var excluded = 0L
    var size = 0L
        private set

    fun begin() = db.beginTransaction()

    fun add(book: BookNameAndSize, checkActive: () -> Unit = {}) {
        val next = size + 1
        val title = book.name
        val chunked = title.length > TITLE_CHUNK_CHARACTERS
        db.execSQL(
            "INSERT INTO books(ordinal, name, bytes, sort_key, chunked) VALUES (?, ?, ?, ?, ?)",
            arrayOf(next, title, book.size, title.toByteArray(Charsets.UTF_16BE), if (chunked) 1 else 0),
        )
        if (chunked) {
            var offset = 0
            var part = 0
            while (offset < title.length) {
                checkActive()
                var end = offset + minOf(title.length - offset, TITLE_CHUNK_CHARACTERS)
                if (end < title.length && title[end - 1] in '\uD800'..'\uDBFF' && title[end] in '\uDC00'..'\uDFFF') end--
                db.execSQL(
                    "INSERT INTO title_parts(book, part, chunk) VALUES (?, ?, ?)",
                    arrayOf<Any>(next, part++, title.substring(offset, end)),
                )
                offset = end
            }
        }
        size = next
    }

    /** Assign explicit dense positions in the same stable order as Java's String.compareTo. */
    fun finish(checkActive: () -> Unit) {
        val insert = db.compileStatement("INSERT INTO positions(position, ordinal) VALUES (?, ?)")
        try {
            db.rawQuery("SELECT ordinal FROM books ORDER BY sort_key, bytes, ordinal", null).use { cursor ->
                var position = 1L
                while (cursor.moveToNext()) {
                    checkActive()
                    insert.bindLong(1, position++)
                    insert.bindLong(2, cursor.getLong(0))
                    insert.executeInsert()
                }
            }
        } finally {
            insert.close()
        }
        db.setTransactionSuccessful()
    }

    fun end() = db.endTransaction()

    fun page(offset: Long, limit: Int): List<Row> {
        val rows = ArrayList<Row>(limit)
        db.rawQuery(
            "SELECT b.ordinal, CASE WHEN b.chunked = 0 THEN b.name END, " +
                "b.bytes, e.ordinal FROM positions p JOIN books b " +
                "ON p.ordinal = b.ordinal LEFT JOIN excluded e ON e.ordinal = b.ordinal " +
                "WHERE p.position > ? AND p.position <= ? ORDER BY p.position",
            arrayOf(offset.toString(), (offset + limit).toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val ordinal = cursor.getLong(0)
                val name = if (cursor.isNull(1)) readLongTitle(ordinal) else cursor.getString(1)
                rows.add(Row(ordinal, BookNameAndSize(name, cursor.getLong(2)),
                    if (all) cursor.isNull(3) else single == ordinal))
            }
        }
        return rows
    }

    /** A valid old backup may contain a title larger than an Android cursor row. */
    private fun readLongTitle(ordinal: Long): String {
        val name = StringBuilder()
        db.rawQuery("SELECT chunk FROM title_parts WHERE book = ? ORDER BY part", arrayOf(ordinal.toString())).use { cursor ->
            while (cursor.moveToNext()) name.append(cursor.getString(0))
        }
        if (name.isEmpty()) throw IOException("Bookmark preview title is unavailable")
        return name.toString()
    }

    fun setChecked(row: Row, checked: Boolean) {
        if (!all) {
            single = if (checked) row.ordinal else null
        } else if (checked) {
            excluded -= db.delete("excluded", "ordinal = ?", arrayOf(row.ordinal.toString()))
        } else {
            val value = ContentValues().apply { put("ordinal", row.ordinal) }
            if (db.insertWithOnConflict("excluded", null, value, SQLiteDatabase.CONFLICT_IGNORE) != -1L) excluded++
        }
    }

    fun hasSelection(): Boolean = if (all) excluded < size else single != null

    /** One checked physical row selects every XML occurrence of its existing (name,size) key. */
    fun containsSelected(book: BookNameAndSize): Boolean {
        val args = arrayListOf(book.name, book.size.toString())
        val selection = if (all) {
            "NOT EXISTS (SELECT 1 FROM excluded e WHERE e.ordinal = b.ordinal)"
        } else {
            args.add(single?.toString() ?: return false)
            "b.ordinal = ?"
        }
        return db.rawQuery(
            "SELECT 1 FROM books b WHERE b.name = ? AND b.bytes = ? AND $selection LIMIT 1",
            args.toTypedArray(),
        ).use { it.moveToFirst() }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            db.close()
        } finally {
            file.delete()
            File(file.path + "-journal").delete()
            File(file.path + "-wal").delete()
            File(file.path + "-shm").delete()
        }
    }

    companion object {
        private const val TITLE_CHUNK_CHARACTERS = 4096
        private var stalePruned = false

        @Synchronized
        fun open(cacheDir: File, all: Boolean): BookmarkPreviewIndex {
            val folder = File(cacheDir, "bookmark-preview-index")
            if (!folder.isDirectory && !folder.mkdir()) throw IOException("Bookmark preview storage is unavailable")
            if (!stalePruned) {
                // This private directory has only preview scratch; no live index exists yet in this process.
                folder.listFiles()?.forEach { entry ->
                    if (entry.isFile && entry.name.startsWith(".orion-bookmark-index-")) entry.delete()
                }
                stalePruned = true
            }
            val file = File.createTempFile(".orion-bookmark-index-", ".db", folder)
            var db: SQLiteDatabase? = null
            try {
                val opened = SQLiteDatabase.openOrCreateDatabase(file, null)
                db = opened
                opened.execSQL("CREATE TABLE books(ordinal INTEGER PRIMARY KEY, name TEXT NOT NULL, bytes INTEGER NOT NULL, sort_key BLOB NOT NULL, chunked INTEGER NOT NULL)")
                opened.execSQL("CREATE TABLE title_parts(book INTEGER NOT NULL, part INTEGER NOT NULL, chunk TEXT NOT NULL, PRIMARY KEY(book, part))")
                opened.execSQL("CREATE INDEX by_key ON books(name, bytes)")
                opened.execSQL("CREATE INDEX by_order ON books(sort_key, bytes, ordinal)")
                opened.execSQL("CREATE TABLE positions(position INTEGER PRIMARY KEY, ordinal INTEGER NOT NULL)")
                opened.execSQL("CREATE TABLE excluded(ordinal INTEGER PRIMARY KEY)")
                return BookmarkPreviewIndex(file, opened, all)
            } catch (failure: Throwable) {
                try {
                    db?.close()
                } finally {
                    file.delete()
                    File(file.path + "-journal").delete()
                    File(file.path + "-wal").delete()
                    File(file.path + "-shm").delete()
                }
                throw failure
            }
        }
    }
}
