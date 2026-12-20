package universe.constellation.orion.viewer.test.bookmarks

import android.os.Build
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import com.google.android.material.navigation.NavigationView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import universe.constellation.orion.viewer.OrionFileSelectorActivity
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.bookmarks.BookNameAndSize
import universe.constellation.orion.viewer.bookmarks.BookmarkAccessor
import universe.constellation.orion.viewer.bookmarks.BookmarkExporter
import universe.constellation.orion.viewer.bookmarks.BookmarkImporter
import universe.constellation.orion.viewer.bookmarks.BookmarkPreviewIndex
import universe.constellation.orion.viewer.prefs.OrionApplication
import universe.constellation.orion.viewer.test.framework.BaseTest
import universe.constellation.orion.viewer.test.framework.appContext
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@SdkSuppress(minSdkVersion = Build.VERSION_CODES.KITKAT)
class BookmarkImportTest : BaseTest() {

    private val accessor by lazy {
        (appContext.applicationContext as OrionApplication).getBookmarkAccessor()
    }

    /**
     * Import reads a stream, so a file authored outside of the app can be taken from any provider.
     */
    @Test
    fun importedBookmarksKeepPagesAndTexts() {
        val stamp = System.currentTimeMillis()
        val source = BookNameAndSize("import-source-$stamp.pdf", 111)
        val target = BookNameAndSize("import-target-$stamp.pdf", 222)

        val sourceId = accessor.insertOrUpdate(source.name, source.size)
        accessor.insertOrUpdateBookmark(sourceId, FIRST_PAGE, "first")
        accessor.insertOrUpdateBookmark(sourceId, LAST_PAGE, "last")

        val exported = File(appContext.cacheDir, "import-test-$stamp.xml")
        try {
            assertTrue(
                "Nothing was exported",
                BookmarkExporter(accessor, exported.absolutePath).export(sourceId)
            )

            BookmarkImporter(accessor, setOf(source), target).doImport(exported.inputStream())

            val targetId = accessor.selectBookId(target.name, target.size)
            val imported = accessor.selectBookmarks(targetId)
                .filter { it.page != GOTO_PAGE }
                .map { it.page to it.text }
            assertEquals(listOf(FIRST_PAGE to "first", LAST_PAGE to "last"), imported)
        } finally {
            exported.delete()
        }
    }

    /**
     * A bookmark file can live where the built in browser can't reach it, so the system picker
     * should stay available in the import selector.
     */
    @Test
    fun fileSelectorOffersSystemPicker() {
        ActivityScenario.launch(OrionFileSelectorActivity::class.java).use { scenario ->
            scenario.onActivity {
                val navView = it.findViewById<NavigationView>(R.id.nav_view)
                assertTrue(
                    "System file picker should be offered for bookmark import",
                    navView.menu.findItem(R.id.nav_system_select).isVisible
                )
            }
        }
    }

    @Test
    fun pagedPreviewPreservesUtf16OrderAndPhysicalDuplicateChoices() {
        val supplementary = BookNameAndSize("\uD800\uDC00", 7)
        val duplicate = BookNameAndSize("Reader's \"notes\"", 11)
        val bmp = BookNameAndSize("\uE000", 9)
        BookmarkPreviewIndex.open(appContext.cacheDir, true).use { indexed ->
            indexed.begin()
            try {
                listOf(bmp, duplicate, supplementary, duplicate).forEach { indexed.add(it) }
                indexed.finish { }
            } finally {
                indexed.end()
            }

            val firstPage = indexed.page(0, 2)
            val secondPage = indexed.page(2, 2)
            assertEquals(listOf(duplicate, duplicate), firstPage.map { it.book })
            assertEquals(listOf(supplementary, bmp), secondPage.map { it.book })
            assertTrue(firstPage[0].ordinal < firstPage[1].ordinal)
            indexed.setChecked(firstPage[0], false)
            assertFalse(indexed.page(0, 1).single().checked)
            assertTrue(indexed.page(1, 1).single().checked)
            assertTrue(indexed.containsSelected(duplicate))
            indexed.setChecked(firstPage[1], false)
            assertFalse(indexed.containsSelected(duplicate))
        }
    }

    @Test
    fun cancelledCommitRollsBackSingleBookmarkTransaction() {
        val stamp = System.currentTimeMillis()
        val source = BookNameAndSize("Reader's \"notes\" $stamp", 11)
        val target = BookNameAndSize("Existing target $stamp", 13)
        val sourceId = accessor.insertOrUpdate(source.name, source.size)
        val targetId = accessor.insertOrUpdate(target.name, target.size)
        accessor.insertOrUpdateBookmark(sourceId, FIRST_PAGE, "new text")
        accessor.insertOrUpdateBookmark(sourceId, LAST_PAGE, "new page")
        accessor.insertOrUpdateBookmark(targetId, FIRST_PAGE, "original")
        val exported = File(appContext.cacheDir, "import-rollback-$stamp.xml")
        try {
            assertTrue(BookmarkExporter(accessor, exported.absolutePath).export(sourceId))
            assertEquals(sourceId, accessor.selectBookId(source.name, source.size))
            var cancelled = false
            try {
                BookmarkImporter(accessor, setOf(source), target).doImport(
                    exported.inputStream(), object : BookmarkImporter.ImportControl {
                        override fun checkpoint() = Unit
                        override fun markSuccessful(db: SQLiteDatabase) {
                            throw CancellationException("abandon before commit")
                        }
                    },
                )
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            val pages = accessor.selectBookmarks(targetId).filter { it.page != GOTO_PAGE }
            assertEquals(listOf(FIRST_PAGE to "original"), pages.map { it.page to it.text })
        } finally {
            exported.delete()
        }
    }

    @Test
    fun busyBookmarkWriterDoesNotRunAnotherUiWrite() {
        val ownsWriter = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Thread {
            BookmarkAccessor.tryUiWrite {
                ownsWriter.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        worker.start()
        try {
            assertTrue(ownsWriter.await(5, TimeUnit.SECONDS))
            var ran = false
            var busy = false
            try {
                BookmarkAccessor.tryUiWrite { ran = true }
            } catch (_: BookmarkAccessor.ImportBusyException) {
                busy = true
            }
            assertTrue(busy)
            assertFalse(ran)
        } finally {
            release.countDown()
            worker.join(5_000)
        }
    }

    @Test
    fun pagedPreviewReadsLongTitleAcrossUnicodeChunks() {
        val title = "x".repeat(4_095) + "\uD800\uDC00" + "y".repeat(4_097) + "tail"
        BookmarkPreviewIndex.open(appContext.cacheDir, false).use { indexed ->
            indexed.begin()
            try {
                indexed.add(BookNameAndSize(title, 5))
                indexed.finish { }
            } finally {
                indexed.end()
            }
            assertEquals(title, indexed.page(0, 1).single().book.name)
        }
    }

    companion object {
        private const val GOTO_PAGE = -1

        private const val FIRST_PAGE = 0

        private const val LAST_PAGE = 41
    }
}
