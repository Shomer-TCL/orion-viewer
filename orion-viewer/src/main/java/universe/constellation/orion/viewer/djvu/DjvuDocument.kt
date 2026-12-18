package universe.constellation.orion.viewer.djvu

import universe.constellation.orion.viewer.Bitmap
import universe.constellation.orion.viewer.PageSize
import universe.constellation.orion.viewer.document.AbstractDocument
import universe.constellation.orion.viewer.document.OutlineItem
import universe.constellation.orion.viewer.document.AbstractPage
import universe.constellation.orion.viewer.document.LinkTarget
import universe.constellation.orion.viewer.document.NonFatalErrorReporter
import universe.constellation.orion.viewer.document.PageLink
import universe.constellation.orion.viewer.document.PageText
import universe.constellation.orion.viewer.document.PageTextBuilder
import universe.constellation.orion.viewer.errorInDebug
import universe.constellation.orion.viewer.errorInDebugOr
import universe.constellation.orion.viewer.geometry.RectF
import universe.constellation.orion.viewer.log
import universe.constellation.orion.viewer.describeFileHeader
import universe.constellation.orion.viewer.pdf.DocInfo
import universe.constellation.orion.viewer.traceTiming
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class DjvuDocument(
    filePath: String,
    override val cacheLimit: Long = DEFAULT_CACHE_LIMIT,
    errorReporter: NonFatalErrorReporter = NonFatalErrorReporter.NONE
) : AbstractDocument(filePath, errorReporter) {

    inner class DjvuPage(pageNum: Int) : AbstractPage(pageNum) {
        @Volatile
        private var pagePointer: Long = 0

        @Volatile
        private var pageTextBuilder: PageTextBuilder? = null

        override fun readPageSize(): PageSize? {
            if (docPointer == 0L) return errorInDebugOr("Document for $pageNum is null") { null }
            if (destroyed) return errorInDebugOr("Page $pageNum already destroyed") { null }
            return getPageDimension(contextPointer, docPointer, pageNum, PageSize())
        }

        override fun readPageDataForRendering() {
            if (destroyed) return errorInDebug("Page $pageNum already destroyed")
            if (pagePointer == 0L && docPointer != 0L) {
                traceTiming({ "Page extraction: $pageNum" }) {
                    pagePointer = getPageInternal(contextPointer, docPointer, pageNum)
                }
            }
        }

        override fun renderPage(
            bitmap: Bitmap,
            zoom: Double,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            leftOffset: Int,
            topOffset: Int
        ) {
            if (destroyed) return
            readPageDataForRendering()
            if (docPointer == 0L || pagePointer == 0L) return

            traceTiming({
                "Page rendering: $pageNum ($pagePointer) $zoom, ${leftOffset + left}, ${
                    topOffset + top
                }, ${leftOffset + right}, ${topOffset + bottom}"
            }) {
                drawPage(
                    contextPointer,
                    docPointer,
                    pagePointer,
                    bitmap,
                    zoom.toFloat(),
                    bitmap.width,
                    bitmap.height,
                    leftOffset + left,
                    topOffset + top,
                    right - left,
                    bottom - top,
                    left,
                    top
                )
            }
        }

        override fun searchText(text: String): Array<RectF>? {
            return searchPage(this.pageNum, text)
        }

        /* Null means "not available yet" and isn't remembered; a page without text gives an
         * empty builder, which is. The native call isn't under the class lock, so a document
         * being closed is fenced off with [lifecycle], the same way as in trimCache: never wait
         * for it, during a close there is nothing left to select. */
        override fun getPageText(): PageText? {
            if (destroyed) return null
            pageTextBuilder?.let { return it }
            if (!lifecycle.tryLock()) return null
            try {
                if (docPointer == 0L) return null
                return Companion.getText(contextPointer, docPointer, pageNum, PageTextBuilder())?.also { pageTextBuilder = it }
            } finally {
                lifecycle.unlock()
            }
        }

        override fun readLinks(): List<PageLink> {
            if (docPointer == 0L) return emptyList()
            val urls = ArrayList<String>()
            val rects = ArrayList<RectF>()
            getPageLinks(contextPointer, docPointer, pageNum, urls, rects)
            return urls.indices.mapNotNull { resolveLink(urls[it], rects[it], pageNum) }
        }

        override fun destroyInternal() {
            destroyed = true
            releasePage(pagePointer)
            pagePointer = 0
        }

        override fun destroy() {
            destroyPage(this)
        }
    }

    @Volatile
    private var docPointer = 0L
    private var contextPointer = 0L
    private val docInfo = DocInfo()

    override val outline: Array<OutlineItem>?
        get() = getOutline(docPointer)

    init {
        contextPointer = initContext(cacheLimit)
        if (contextPointer == 0L) throw RuntimeException("Can't create djvu contextPointer")
        try {
            docInfo.fileName = filePath
            docPointer = openFile(filePath, contextPointer, docInfo, cacheLimit > 0)
            if (docPointer == 0L) throw RuntimeException("Can't open file $filePath")
        } catch (failure: Throwable) {
            // Construction has not handed off native ownership; lifecycle is not initialized yet.
            runCatching { destroy(contextPointer, docPointer) }
            contextPointer = 0L
            docPointer = 0L
            throw failure
        }
    }

    override val pageCount: Int
        get() = docInfo.pageCount

    override fun createPage(pageNum: Int): AbstractPage {
        return DjvuPage(pageNum)
    }

    /* Guards the native context against a concurrent close: destroy() runs in the background
     * after the controller is gone, trimCache() comes from a memory trim on its own thread. */
    private val lifecycle = ReentrantLock()

    override fun destroy() = lifecycle.withLock {
        destroyPages()
        destroy(contextPointer, docPointer)
        docPointer = 0
        contextPointer = 0
    }

    /* A trim never waits: if the document is being closed, there is nothing left worth trimming. */
    override fun trimCache(keepPercent: Int) {
        if (!lifecycle.tryLock()) return
        try {
            if (contextPointer != 0L) trimCache(contextPointer, keepPercent)
        } finally {
            lifecycle.unlock()
        }
    }

    override val title: String?
        get() = null

    /**
     * The signature tells a real DjVu from another format named .djvu; the IFF form type tells a
     * bundled book (DJVM) from a single page (DJVU) or shared data only (DJVI).
     */
    override fun describeStructure(): String = describeFileHeader(filePath)

    external override fun setContrast(contrast: Int)
    external override fun setThreshold(threshold: Int)

    override fun needPassword() = false

    override fun authenticate(password: String) = true

    private fun searchPage(pageNum: Int, text: String): Array<RectF>? {
        val textToSearch = text.lowercase(Locale.getDefault())
        val strings = ArrayList<String>(500)
        val positions = ArrayList<RectF>(500)

        getPageText(contextPointer, docPointer, pageNum, strings, positions)

        val tokenEnds = IntArray(positions.size)
        val builder = StringBuilder()
        for (i in positions.indices) {
            val string = strings[i]
            builder.append(string.lowercase(Locale.getDefault()))
            tokenEnds[i] = builder.length
        }

        // Nonoverlapping matches ask for token positions in ascending UTF-16 order.
        var token = 0
        fun tokenAt(offset: Int): Int {
            if (offset !in 0 until builder.length) throw IndexOutOfBoundsException()
            while (tokenEnds[token] <= offset) token++
            return token
        }

        val searchFrom = 0
        val result = ArrayList<RectF>()
        val textLength = textToSearch.length
        var i = builder.indexOf(textToSearch, searchFrom)
        while (i != -1) {
            val start = tokenAt(i)
            val end = tokenAt(i + textLength - 1)

            val rectF = RectF(getSafeRectInPosition(positions, start))
            rectF.union(getSafeRectInPosition(positions, end))
            result.add(rectF)
            i += textLength
            i = builder.indexOf(textToSearch, i)
        }

        return result.toTypedArray()
    }

    /* maparea urls: "#<page ref>" is internal (see [resolvePageRef]), anything else is external. */
    private fun resolveLink(url: String, rect: RectF, currentPage: Int): PageLink? {
        val target = if (url.startsWith("#")) {
            val page = resolvePageRef(url.substring(1), currentPage) ?: return null
            LinkTarget.Internal(page)
        } else {
            LinkTarget.External(url)
        }
        return PageLink(rect.left, rect.top, rect.right, rect.bottom, target)
    }

    /*
     * The same rules and order as djview4's QDjView::pageNumber: "+n"/"-n" are relative to the
     * current page, "n" and the obsolete "$n" are 1-based page numbers, all three clamped to the
     * document instead of dropped; anything else is a component id, name or title looked up by
     * libdjvu, retried without spaces for files written by careless tools.
     */
    private fun resolvePageRef(ref: String, currentPage: Int): Int? {
        if (ref.isEmpty()) return null
        val last = pageCount - 1
        fun clampPage(page: Long): Int = page.coerceIn(0L, last.toLong()).toInt()
        val sign = ref[0]
        if (sign == '+' || sign == '-') {
            val n = ref.substring(1).toIntOrNull() ?: return null
            return clampPage(if (sign == '+') currentPage.toLong() + n else currentPage.toLong() - n)
        }
        (if (sign == '$') ref.substring(1) else ref).toIntOrNull()?.let { return clampPage(it.toLong() - 1) }
        val page = resolvePageByName(docPointer, ref).takeIf { it >= 0 }
            ?: ref.replace(" ", "").takeIf { it != ref }?.let { resolvePageByName(docPointer, it) }
        log("DjVu internal link resolved to page $page")
        return page?.takeIf { it in 0..last }
    }

    private fun getSafeRectInPosition(rects: List<RectF>, position: Int): RectF {
        //TODO
        return rects[position]
    }

    companion object {

        /** For documents opened outside the app (tests); the app sizes it from the device memory. */
        const val DEFAULT_CACHE_LIMIT = 24L shl 20

        init {
            System.loadLibrary("djvu")
            initNative()
        }

        /** Creates a decoding context; a positive [cacheLimit] sizes its cache of decoded files in bytes. */
        @JvmStatic @Synchronized
        external fun initContext(cacheLimit: Long): Long

        /**
         * Evicts cached files down to [keepPercent] of the cache limit, 0 empties the cache.
         * Not under the class lock on purpose: libdjvu guards the cache itself, and the class lock
         * is held for a whole page decode, which the caller (a memory trim on the main thread)
         * must not wait for.
         */
        @JvmStatic
        external fun trimCache(context: Long, keepPercent: Int)

        @JvmStatic @Synchronized
        external fun initNative()

        @JvmStatic
        private fun decodeDocumentUtf8(bytes: ByteArray): String = String(bytes, Charsets.UTF_8)

        @JvmStatic
        fun openFile(filename: String, context: Long, info: DocInfo, useCache: Boolean): Long {
            require('\u0000' !in filename) { "Invalid DjVu filename" }
            return openFileUtf8(toUtf8CString(filename), context, info, useCache)
        }

        // JNI's GetStringUTFChars uses modified UTF-8; DjVuLibre expects standard UTF-8.
        private fun toUtf8CString(value: String): ByteArray {
            val encoded = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(value))
            return ByteArray(encoded.remaining() + 1).also { encoded.get(it, 0, it.size - 1) }
        }

        @JvmStatic @Synchronized
        private external fun openFileUtf8(filename: ByteArray, context: Long, info: DocInfo, useCache: Boolean): Long

        @JvmStatic @Synchronized
        external fun getPageInternal(context: Long, doc: Long, pageNum: Int): Long

        @JvmStatic @Synchronized
        external fun getPageDimension(context: Long, doc: Long, pageNum: Int, info: PageSize): PageSize?

        @JvmStatic
        external fun drawPage(context: Long, doc: Long, page: Long, bitmap: Bitmap, zoom: Float, bitmapWidth: Int, bitmapHeight: Int,
                              patchX: Int, patchY: Int,
                              patchW: Int, patchH: Int,
                              originX: Int, originY: Int): Boolean

        @JvmStatic @Synchronized
        external fun destroy(context: Long, doc: Long)

        @JvmStatic @Synchronized
        external fun getPageText(context: Long, doc: Long, pageNumber: Int, stringBuilder: ArrayList<*>, positions: ArrayList<*>): Boolean

        @JvmStatic @Synchronized
        external fun getOutline(doc: Long): Array<OutlineItem>?

        /**
         * Not under the class lock on purpose: the lock is held for a whole page decode in
         * [getPageInternal], and text selection asks for this on the UI thread. The native side
         * doesn't wait for the decoder, it reads the text chunk that is already there, or returns
         * null when it isn't, and libdjvu guards its own structures.
         */
        @JvmStatic
        external fun getText(context: Long, doc: Long, pageNumber: Int, pageTextBuilder: PageTextBuilder): PageTextBuilder?

        @JvmStatic @Synchronized
        external fun releasePage(page: Long)

        /** Fills [urls] and [rects] (page coordinates, top-left origin) from the page maparea annotations. */
        @JvmStatic @Synchronized
        external fun getPageLinks(context: Long, doc: Long, pageNumber: Int, urls: ArrayList<*>, rects: ArrayList<*>): Boolean

        /** Zero based page for a page number, component id or title, or -1. */
        @JvmStatic
        fun resolvePageByName(doc: Long, name: String): Int {
            if ('\u0000' in name) return -1
            val encoded = try {
                toUtf8CString(name)
            } catch (_: CharacterCodingException) {
                return -1
            }
            return resolvePageByNameUtf8(doc, encoded)
        }

        @JvmStatic @Synchronized
        private external fun resolvePageByNameUtf8(doc: Long, name: ByteArray): Int
    }
}
