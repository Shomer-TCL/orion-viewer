package universe.constellation.orion.viewer

import universe.constellation.orion.viewer.dpad.OkHold
import universe.constellation.orion.viewer.dpad.boundAction
import universe.constellation.orion.viewer.dpad.isMenuKey
import universe.constellation.orion.viewer.dpad.isOk
import universe.constellation.orion.viewer.dpad.isTyping
import universe.constellation.orion.viewer.dpad.repeatsWhenHeld
import universe.constellation.orion.viewer.dpad.showKeyMenu
import universe.constellation.orion.viewer.dpad.showKeysHelp
import universe.constellation.orion.viewer.dialog.initOptionDialogPanel
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialog
import androidx.core.internal.view.SupportMenuItem
import androidx.core.math.MathUtils
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.*
import universe.constellation.orion.viewer.formats.OpenProblem
import universe.constellation.orion.viewer.FallbackDialogs.Companion.saveFileByUri
import universe.constellation.orion.viewer.FileUtil.beautifyFileSize
import universe.constellation.orion.viewer.Permissions.ASK_READ_PERMISSION_FOR_BOOK_OPEN
import universe.constellation.orion.viewer.Permissions.ReadAccessChannel
import universe.constellation.orion.viewer.Permissions.checkAndRequestStorageAccess
import universe.constellation.orion.viewer.Permissions.hasReadStoragePermission
import universe.constellation.orion.viewer.analytics.PERMISSION_ASKED
import universe.constellation.orion.viewer.bookmarks.BookmarkAccessor
import universe.constellation.orion.viewer.analytics.PERMISSION_FROM_BOOK
import universe.constellation.orion.viewer.analytics.PERMISSION_RESULT
import universe.constellation.orion.viewer.analytics.PERMISSION_SHOWN
import universe.constellation.orion.viewer.analytics.ProcessMemory
import universe.constellation.orion.viewer.analytics.SHOW_ERROR_PANEL_DIALOG
import universe.constellation.orion.viewer.android.describeEmptyFile
import universe.constellation.orion.viewer.android.getFileInfo
import universe.constellation.orion.viewer.android.isRestrictedAccessPath
import universe.constellation.orion.viewer.device.Device
import universe.constellation.orion.viewer.dialog.SearchDialog
import universe.constellation.orion.viewer.dialog.create
import universe.constellation.orion.viewer.document.Document
import universe.constellation.orion.viewer.layout.SimpleLayoutStrategy
import universe.constellation.orion.viewer.prefs.GlobalOptions
import universe.constellation.orion.viewer.prefs.BookOptionsOwner
import universe.constellation.orion.viewer.prefs.OrionApplication
import universe.constellation.orion.viewer.prefs.OrionBookPreferencesActivityX
import universe.constellation.orion.viewer.prefs.initalizer
import universe.constellation.orion.viewer.selection.NewTouchProcessor
import universe.constellation.orion.viewer.selection.NewTouchProcessorWithScale
import universe.constellation.orion.viewer.selection.SelectionAutomata
import universe.constellation.orion.viewer.test.resetSettingInTest
import universe.constellation.orion.viewer.test.updateGlobalOptionsFromIntent
import universe.constellation.orion.viewer.view.FullScene
import universe.constellation.orion.viewer.view.OrionDrawScene
import universe.constellation.orion.viewer.view.StatusBar
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

enum class MyState {
    PROCESSING_INTENT,
    WAITING_ACTION,
    FINISHED
}

class OrionViewerActivity : OrionBaseActivity(viewerType = Device.VIEWER_ACTIVITY) {

    internal val subscriptionManager = SubscriptionManager()

    var lastPageInfo: LastPageInfo? = null
        private set

    var controller: Controller? = null
        private set

    private var myState: MyState = MyState.PROCESSING_INTENT

    /** The provider lookup for the intent being opened; a newer intent cancels it. */
    private var intentResolution: Job? = null
    private var openGeneration = 0L
    private var activeOpenRequest: Intent? = null
    private var temporaryCopyOwner: TemporaryCopyOwner? = null
    private var controllerOpenRequest: Intent? = null
    private var layoutReadyController: Controller? = null
    private var bookOptionsOwner: BookOptionsOwner? = null

    internal fun ownsOpenRequest(request: Intent): Boolean =
        activeOpenRequest === request && !isFinishing && !hasOrionActivityDestroyed()

    internal class TemporaryCopyOwner(val request: Intent, val generation: Long) {
        private val pendingPublication = java.util.concurrent.atomic.AtomicBoolean(true)

        fun claimPublication(): Boolean = pendingPublication.compareAndSet(true, false)
        fun invalidatePublication() { pendingPublication.set(false) }
    }

    internal fun beginTemporaryCopy(request: Intent): TemporaryCopyOwner {
        retireTemporaryCopy()
        return TemporaryCopyOwner(request, openGeneration).also { temporaryCopyOwner = it }
    }

    internal fun ownsTemporaryCopy(owner: TemporaryCopyOwner): Boolean =
        temporaryCopyOwner === owner && openGeneration == owner.generation && ownsOpenRequest(owner.request)

    internal fun finishTemporaryCopy(owner: TemporaryCopyOwner) {
        owner.invalidatePublication()
        if (temporaryCopyOwner === owner) temporaryCopyOwner = null
    }

    private fun retireTemporaryCopy() {
        temporaryCopyOwner?.let(::finishTemporaryCopy)
    }

    @JvmField
    var _isResumed: Boolean = false

    private val selectionAutomataDelegate = lazy { SelectionAutomata(this) }
    val selectionAutomata: SelectionAutomata by selectionAutomataDelegate

    private var newTouchProcessor: NewTouchProcessor? = null

    lateinit var fullScene: FullScene
        private set

    val view: OrionDrawScene
        get() = fullScene.drawView

    private val statusBarHelper: StatusBar
        get() = fullScene.statusBarHelper

    private var openAsTempTestBook = false

    internal lateinit var mainMenu: MainMenu

    var isNewUI: Boolean = false
        private set

    val bookId: Long
        get() {
            log("Selecting book id...")
            val info = lastPageInfo!!
            var bookId: Long? = orionApplication.tempOptions!!.bookId
            if (bookId == null || bookId == -1L) {
                bookId = orionApplication.getBookmarkAccessor().selectBookId(info.simpleFileName, info.fileSize)
                orionApplication.tempOptions!!.bookId = bookId
            }
            log("Selected book identifier")
            return bookId
        }

    @SuppressLint("MissingSuperCall")
    public override fun onCreate(savedInstanceState: Bundle?) {
        log("Creating OrionViewerActivity...")
        openAsTempTestBook = updateGlobalOptionsFromIntent(intent)
        isNewUI = globalOptions.isNewUI
        orionApplication.viewActivity = this
        globalOptions.PAGE_GAP.observe(this) { gap ->
            controller?.changePageGap(gap)
        }
        globalOptions.FULL_SCREEN.observe(this) { flag ->
            OptionActions.FULL_SCREEN.doAction(this, flag)
        }
        onOrionCreate(savedInstanceState, R.layout.main_view, !isNewUI)
        restorePickerRequests(savedInstanceState)

        val mainMenuLayout = findViewById<LinearLayout>(R.id.main_menu)

        if (!isNewUI) {
            globalOptions.SHOW_ACTION_BAR.observe(this) { flag ->
                OptionActions.SHOW_ACTION_BAR.doAction(this, flag)
            }
            mainMenuLayout?.visibility = View.GONE
        } else {
            findViewById<View>(R.id.toolbar)?.visibility = View.GONE
        }

        val view = findViewById<OrionDrawScene>(R.id.view)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (old !== new) viewerPress = null
        }

        fullScene = FullScene(findViewById<View>(R.id.orion_full_scene) as ViewGroup, view, findViewById<View>(R.id.orion_status_bar) as ViewGroup, this)
        fullScene.setDrawOffPage(globalOptions.isDrawOffPage)

        newTouchProcessor = NewTouchProcessorWithScale(view, this)
        view.setOnTouchListener{ _, event ->
            newTouchProcessor!!.onTouch(event)
        }
        processIntentAndCheckPermission(intent, true)

        mainMenu = MainMenu(mainMenuLayout!!, this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (ASK_READ_PERMISSION_FOR_BOOK_OPEN == requestCode) {
            finishBookStorageAccess(ReadAccessChannel.RUNTIME)
        }
    }

    internal fun onNewIntentInternal(intent: Intent) {
        onNewIntent(intent)
    }

    // Keep the published path pinned while the asynchronous resolver takes its own native lease.
    internal fun openReservedCopy(request: Intent, reservation: java.io.Closeable) {
        onNewIntentInternal(request)
        val resolution = intentResolution
        if (activeOpenRequest === request && resolution != null) {
            resolution.invokeOnCompletion { reservation.close() }
        } else {
            reservation.close()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processIntentAndCheckPermission(intent, intent.getBooleanExtra(USER_INTENT, true))
    }

    private fun askReadPermissionOrOpenExisting(fileInfo: FileInfo, intent: Intent) {
        log("Checking permissions for document")
        myState = MyState.WAITING_ACTION
        showFallbackWindow(intent) {
            if (fileInfo.isRestrictedAccessPath() || hasReadStoragePermission(this)) {
                FallbackDialogs().createPrivateResourceFallbackDialog(this, fileInfo, intent)
            } else {
                reportPermission(PERMISSION_SHOWN)
                FallbackDialogs().createGrantReadPermissionsDialog(this, fileInfo, intent)
            }
        }
    }

    /** A step of asking for the storage access to open a book, see [universe.constellation.orion.viewer.analytics.Analytics.permissionEvent]. */
    internal fun reportPermission(step: String) {
        analytics.permissionEvent(
            javaClass.name, hasReadStoragePermission(this), isNewUI, step, PERMISSION_FROM_BOOK, false,
            Permissions.storageAccess(this), Permissions.allFilesAccessScreen(this)
        )
    }

    internal fun processIntentAndCheckPermission(intent: Intent, isUserIntent: Boolean = false) {
        retireTemporaryCopy()
        log("Trying to open document; source=${intent.data.documentSourceKind()}")
        analytics.onNewIntent(contentResolver, intent, isUserIntent, isNewUI)
        showErrorPanel(false)

        if (!openAsTempTestBook) {
            //UGLY hack: otherwise Espresso can't recognize that it's test activity
            setIntent(intent)
        }
        myState = MyState.PROCESSING_INTENT

        openGeneration++
        activeOpenRequest = intent
        bookOptionsOwner = null
        closeFallbackWindow()
        retirePasswordPrompt()
        if (bookmarkRequest?.page != null && bookmarkRequest?.generation != openGeneration) bookmarkRequest = null
        intentResolution?.cancel()
        val uri = intent.data
        if (uri != null) {
            log("Resolving document; source=${uri.documentSourceKind()}")
            val idlingRes = orionApplication.idlingRes
            idlingRes.busy()
            intentResolution = lifecycleScope.launch {
                try {
                    /* Providers are asked off the main thread: the thread's StrictMode policy
                       travels with a binder call, so a provider over a network share (Material
                       Files on SMB, say) resolving its server in query() would die with
                       NetworkOnMainThreadException on our behalf; a slow one would stall the UI. */
                    val fileInfo = withContext(Dispatchers.IO) { getFileInfo(this@OrionViewerActivity, uri, analytics) }
                    openResolvedFile(intent, fileInfo)
                } catch (e: Exception) {
                    /* Rethrows only a real cancellation of this job: a newer intent took over, or
                       the activity is gone. Any other exception, a stray CancellationException
                       too, is an error to show rather than a silently dropped intent. */
                    ensureActive()
                    showErrorAndErrorPanel(
                        R.string.crash_on_intent_opening_title,
                        R.string.crash_on_intent_opening_title,
                        intent, e
                    )
                } finally {
                    idlingRes.free()
                }
            }
        } else {
            // The exported activity can be started explicitly without a document.
            val error = RuntimeException("Document open request did not contain a source")
            log(error)
            analytics.error(error)
        }
    }

    /** The UI half of [processIntentAndCheckPermission], once the provider has been asked about the file. */
    private fun openResolvedFile(intent: Intent, fileInfo: FileInfo?) {
        val filePath = fileInfo?.path

        val readError = fileInfo?.readError
        if (readError != null) {
            //the provider refuses the uri: no way to read the data from it in any form
            showFallbackWindow(intent) { FallbackDialogs().createUnreadableSourceFallbackDialog(this, intent, readError) }
            destroyController()
            return
        }

        if (fileInfo == null || filePath.isNullOrBlank()) {
            showFallbackWindow(intent) { FallbackDialogs().createBadIntentFallbackDialog(this, null, intent) }
            destroyController()
            return
        }

        if (controller != null && lastPageInfo != null) {
            lastPageInfo?.apply {
                if (openingFileName == filePath) {
                    log("Fast processing")
                    controller!!.restorePosition(this)
                    controllerOpenRequest = intent
                    return
                }
            }
        }
        destroyController()

        val cacheLease: java.io.Closeable?
        val fileToOpen = if (!fileInfo.file.isReadable()) {
            val cacheFileIfExists =
                acquireValidTmpCopy(fileInfo)

            if (cacheFileIfExists == null) {
                askReadPermissionOrOpenExisting(fileInfo, intent)
                log("Waiting for document read permission")
                return
            } else {
                cacheLease = cacheFileIfExists.second
                cacheFileIfExists.first
            }
        } else {
            cacheLease = pinContentCopy(fileInfo.file)
            fileInfo.file
        }


        if (fileToOpen.length() == 0L) {
            cacheLease?.close()
            showOpenProblem(OpenProblem.Empty(fileInfo.describeEmptyFile(fileToOpen)), intent)
            return
        }

        openFile(fileToOpen, intent, cacheLease)
        myState = MyState.FINISHED
    }

    /**
     * Whether the book can be read by its path. canRead() alone isn't enough: since Android 11 a
     * PDF or DjVu another app put in Download can't be opened without the all-files access, and
     * a revoked permission gives the same, while canRead() may still say yes. The engine then got
     * "Permission denied" instead of the user getting the permission dialog.
     */
    private fun File.isReadable(): Boolean {
        if (!canRead()) return false
        return try {
            FileInputStream(this).use { it.read() }
            true
        } catch (e: IOException) {
            analytics.error(
                e.safeDocumentDiagnostic(),
                "Warning: no read access, sdk=" + Build.VERSION.SDK_INT +
                    ", storage=" + Permissions.storageAccess(this@OrionViewerActivity)
            )
            false
        }
    }

    @Throws(Exception::class)
    private fun openFile(file: File, requestIntent: Intent, cacheLease: java.io.Closeable?) {
        val generation = openGeneration
        fun stillOwnsOpen() = generation == openGeneration && ownsOpenRequest(requestIntent)
        orionApplication.idlingRes.busy()

        GlobalScope.launch(Dispatchers.Main) {
            var executor: ExecutorCoroutineDispatcher? = null

            var openedDocument: Document? = null
            /* Set once the controller exists: from then on it owns the document and the executor. */
            var newController: Controller? = null
            /* The document and the executor of a book that won't be shown, on any way out. */
            fun abandon() {
                when (val created = newController) {
                    null -> {
                        val discarded = openedDocument
                        openedDocument = null
                        discarded?.destroy()
                    }
                    controller -> destroyController()
                    else -> created.destroy()
                }
            }

            fun fail(problem: OpenProblem) {
                abandon()
                analytics.errorDuringInitialFileOpen()
                if (stillOwnsOpen()) showOpenProblem(problem, requestIntent)
            }

            try {
                if (!stillOwnsOpen()) return@launch
                logMemoryState()
                log("openFileAndDestroyOldController")
                log("Trying to open local document")
                val rootJob = Job()
                val readerExecutor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
                executor = readerExecutor
                val memoryBeforeOpen = ProcessMemory.snapshot()
                analytics.bookOpening(file, memoryBeforeOpen)
                val newDocument = withContext(readerExecutor + rootJob) {
                    FileUtil.openFile(file, analytics)
                }.also { openedDocument = it }

                if (!stillOwnsOpen()) {
                    abandon()
                    return@launch
                }
                val passwordAccepted = askPassword(newDocument, readerExecutor, ::stillOwnsOpen)
                if (!stillOwnsOpen()) {
                    abandon()
                    return@launch
                }
                if (!passwordAccepted) {
                    abandon()
                    showErrorOnFallbackPanel(
                        getString(R.string.crash_on_book_opening_encrypted),
                        requestIntent
                    )
                    return@launch
                }

                if (newDocument.pageCount == 0) {
                    val content = withContext(Dispatchers.IO) { detectFileContent(file.path) }
                    fail(OpenProblem.NoPages(content, file, newDocument.describeStructure(), requestIntent.data?.host))
                    return@launch
                }

                val layoutStrategy = SimpleLayoutStrategy.create()
                val controller1 = Controller(
                    this@OrionViewerActivity, newDocument, layoutStrategy, rootJob,
                    context = readerExecutor, contentCopyLease = cacheLease,
                )
                newController = controller1


                val lastPageInfo1 = loadBookParameters(rootJob, file)
                if (!stillOwnsOpen()) {
                    abandon()
                    return@launch
                }
                log("Read LastPageInfo for page ${lastPageInfo1.pageNumber}")
                lastPageInfo = lastPageInfo1
                orionApplication.currentBookParameters = lastPageInfo1

                controller = controller1
                controllerOpenRequest = requestIntent
                bind(view, controller1)
                controller1.changeOrinatation(lastPageInfo1.screenOrientation)

                updateViewOnNewBook((newDocument.title?.takeIf { it.isNotBlank() } ?: file.name.substringBeforeLast(".")))

                val drawView = fullScene.drawView
                controller1.init(lastPageInfo1, drawView.sceneWidth, drawView.sceneHeight)
                if (lastPageInfo1.fileData == null && stillOwnsOpen()) {
                    showLongMessage(getString(R.string.book_state_newer_version))
                }

                subscriptionManager.sendDocOpenedNotification(controller1)

                globalOptions.addRecentEntry(GlobalOptions.RecentEntry(file.absolutePath))

                lastPageInfo1.totalPages = newDocument.pageCount
                orionApplication.onNewBook()
                invalidateOrHideMenu()
                doOnLayout(lastPageInfo1)
                val memory = ProcessMemory.snapshot()
                analytics.fileOpenedSuccessfully(
                    file,
                    newDocument.javaClass.simpleName,
                    newDocument.cacheLimit shr 20,
                    memory.vmSizeMb - memoryBeforeOpen.vmSizeMb,
                    memory
                )
            } catch (e: Exception) {
                /* Cancelled, not failed: the password dialog's coroutine, or the book's job by the
                   controller destroyed for another book. Nothing to tell or report. */
                if (e is CancellationException) {
                    abandon()
                    throw e
                }
                fail(
                    if (openedDocument == null) {
                        withContext(Dispatchers.IO) { OpenProblem.ofOpenError(file, e) }
                    } else {
                        OpenProblem.Failed(e)
                    }
                )
            } finally {
                try {
                    if (newController == null) {
                        try {
                            openedDocument?.destroy()
                        } finally {
                            try {
                                executor?.close()
                            } finally {
                                cacheLease?.close()
                            }
                        }
                    }
                } finally {
                    orionApplication.idlingRes.free()
                }
            }
        }
    }

    private fun logMemoryState() {
        log("Runtime.getRuntime().totalMemory(): ${Runtime.getRuntime().totalMemory().beautifyFileSize()}")
        log("Debug.getNativeHeapSize(): ${Debug.getNativeHeapSize().beautifyFileSize()}")
        log("TotalMemory: ${OrionApplication.getTotalMemory(orionApplication)?.beautifyFileSize()}")
    }

    private fun invalidateOrHideMenu() {
        if (isNewUI) {
            mainMenu.hideMenu()
        } else {
            invalidateOptionsMenu()
        }
    }

    private suspend fun loadBookParameters(
        rootJob: CompletableJob,
        bookFile: File
    ): LastPageInfo {
        if (openAsTempTestBook) {
            return loadBookParameters(
                this@OrionViewerActivity,
                "temp-test-bookx",
                initalizer(globalOptions)
            )
        }

        return withContext(Dispatchers.Default + rootJob) {
            loadBookParameters(
                this@OrionViewerActivity,
                bookFile.absolutePath,
                initalizer(globalOptions)
            )
        }
    }

    private fun bind(view: OrionDrawScene, controller: Controller) {
        this.controller = controller
        view.setDimensionAware(controller)
    }

    private fun updateViewOnNewBook(title: String?) {
        fullScene.onNewBook(title, controller!!.pageCount)
        supportActionBar?.title = title
    }

    public override fun onPause() {
        log("Orion: onPause")
        newTouchProcessor?.invalidateTouchOwnership()
        viewerPress = null
        pendingBookOption = null
        _isResumed = false
        super.onPause()
        controller?.let {
            it.onPause()
            saveBookPositionAndRecentFiles()
        }
        statusBarHelper.onPause(this)
//        logNativeMemoryAfterGc("onPause")
    }

    private fun AppCompatDialog.initGoToPageScreen() {
        val pageSeeker = findMyViewById(R.id.page_picker_seeker) as SeekBar
        val pageNumberText = findMyViewById(R.id.page_picker_message) as TextView
        val plus = findMyViewById(R.id.page_picker_plus) as ImageButton
        val minus = findMyViewById(R.id.page_picker_minus) as ImageButton
        val pageOwner = controller
        initPageNavControls(this@OrionViewerActivity, pageSeeker, minus, plus, pageNumberText,
            navigationOwner = { pageOwner?.takeIf { ownsBookOption(this, it) } })
        initPageNavigationValues(pageOwner, pageSeeker, pageNumberText)
        pageOwner?.let { pageNumberText.text = it.pageNumbering.label(it.currentPageNumbers().first) }

        val goToTypedPage: () -> Unit = {
            val controller = pageOwner
            if (pageNumberText.text.isNotEmpty() && controller != null && ownsBookOption(this, controller)) {
                try {
                    //the number is the one printed in the book, see the book page numbering options
                    val numbering = controller.pageNumbering
                    val bookPage = numbering.parse(pageNumberText.text.toString())
                        ?: throw NumberFormatException("Not a page number")
                    if (bookPage !in controller.currentPageNumbers()) {
                        controller.goToBookPage(bookPage)
                        pageSeeker.progress = numbering.docPageOf(bookPage, controller.pageCount)
                    }
                    dismiss()
                } catch (ex: NumberFormatException) {
                    showAndLogError(this@OrionViewerActivity, "Couldn't parse " + pageNumberText.text, ex)
                }
            }
        }
        initOptionDialogPanel(apply = goToTypedPage)
        //Shomer copy: OK in the page box goes to the page (on release); digits are typed as usual
        val pageKeys = OkHold()
        pageKeys.bindTo(pageNumberText)
        pageNumberText.setOnKeyListener { _, keyCode, event ->
            if (isOk(keyCode)) {
                pageKeys.onKey(event) {
                    val text = pageNumberText.text.toString()
                    OkHold.Target(
                        stillOwns = {
                            pageNumberText.hasFocus() && pageNumberText.hasWindowFocus() &&
                                pageOwner != null && ownsBookOption(this, pageOwner) &&
                                pageNumberText.text.toString() == text
                        },
                        click = goToTypedPage,
                        hold = null,
                        release = {},
                    )
                }
            } else {
                pageKeys.clear()
                false
            }
        }
        pageNumberText.requestFocus()
    }

    private fun AppCompatDialog.initZoomScreen(owner: Controller) {
        //zoom screen
        val spinner = findMyViewById(R.id.zoom_spinner) as Spinner
        val zoomValueAsText = findMyViewById(R.id.zoom_picker_message) as EditText
        val zoomSeek = findMyViewById(R.id.zoom_picker_seeker) as SeekBar
        zoomSeek.max = 300
        zoomSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                zoomValueAsText.setText("$progress")
                if (spinner.selectedItemPosition != 0) {
                    spinner.setSelection(0)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}

            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })

        val zoomPlus = findMyViewById(R.id.zoom_picker_plus) as ImageButton
        zoomPlus.setOnClickListener { zoomSeek.incrementProgressBy(1) }

        val zoomMinus = findMyViewById(R.id.zoom_picker_minus) as ImageButton
        zoomMinus.setOnClickListener {
            if (zoomSeek.progress != 0) {
                zoomSeek.incrementProgressBy(-1)
            }
        }

        //what the dialog opened with, for the revert button
        val initialZoom = owner.zoom10000Factor
        fun preview(): Boolean {
            if (!ownsBookOption(this, owner)) return false
            val index = spinner.selectedItemPosition
            if (index < 0) return false
            val zoom = if (index == 0) {
                val scaled = zoomValueAsText.text.toString().trim().toFloatOrNull()?.times(100f)
                // Zero and negatives are reserved for fit modes; don't saturate an overflowing input.
                if (scaled == null || !scaled.isFinite() || scaled < 1f || scaled >= Int.MAX_VALUE.toFloat()) {
                    zoomValueAsText.error = getString(R.string.msg_invalid_zoom_percentage)
                    zoomValueAsText.requestFocus()
                    return false
                }
                scaled.toInt()
            } else {
                -(index - 1)
            }
            zoomValueAsText.error = null
            owner.changeZoom(zoom)
            return true
        }
        initOptionDialogPanel(
            apply = {
                if (preview()) dismiss()
            },
            preview = { preview() },
            revert = {
                if (ownsBookOption(this, owner)) {
                    owner.changeZoom(initialZoom)
                    actualizeZoomOptions(owner)
                }
            }
        )

        spinner.adapter = MyArrayAdapter(context)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View, position: Int, id: Long) {
                zoomValueAsText.error = null
                val disableChangeButtons = position != 0

                if (disableChangeButtons) {
                    zoomValueAsText.setText(parent.adapter.getItem(position) as String)
                } else {
                    zoomValueAsText.setText("${zoomSeek.progress}")
                }

                zoomMinus.visibility = if (disableChangeButtons) View.GONE else View.VISIBLE
                zoomPlus.visibility = if (disableChangeButtons) View.GONE else View.VISIBLE

                zoomValueAsText.isFocusable = !disableChangeButtons
                zoomValueAsText.isFocusableInTouchMode = !disableChangeButtons

                val parent1 = zoomValueAsText.parent as LinearLayout

                parent1.post { parent1.requestLayout() }
            }

            override fun onNothingSelected(parent: AdapterView<*>) {
            }
        }

        //by width
        spinner.setSelection(1)
        actualizeZoomOptions(owner)
    }

    private fun AppCompatDialog.actualizeZoomOptions(owner: Controller) {
        val zoomSeek = findMyViewById(R.id.zoom_picker_seeker) as SeekBar
        val textView = findMyViewById(R.id.zoom_picker_message) as TextView
        val spinner = findMyViewById(R.id.zoom_spinner) as Spinner

        var zoom = owner.zoom10000Factor
        val spinnerIndex: Int
        if (zoom in -2..0) {
            spinnerIndex = -zoom + 1
            zoom = (10000 * owner.currentPageZoom).toInt()
        } else {
            spinnerIndex = 0
            textView.text = (zoom / 100f).toString()
        }
        zoomSeek.progress = zoom / 100
        spinner.setSelection(spinnerIndex)
    }

    private fun AppCompatDialog.initAddBookmarkScreen(owner: Controller, openedPage: Int, bookInfo: LastPageInfo?) {
        initOptionDialogPanel(apply = {
            if (!ownsBookOption(this, owner) || bookInfo == null || lastPageInfo !== bookInfo) return@initOptionDialogPanel
            val text = findMyViewById(R.id.add_bookmark_text) as EditText
            try {
                val saved = BookmarkAccessor.tryUiWrite { insertBookmark(openedPage, text.text.toString()) }
                if (saved) dismiss() else showWarning(R.string.ex_msg_operation_failed)
            } catch (_: BookmarkAccessor.ImportBusyException) {
                showWarning(R.string.bookmark_import_write_busy)
            } catch (e: Exception) {
                val diagnostic = e.safeDocumentDiagnostic()
                log(diagnostic)
                analytics.error(diagnostic, "Bookmark save failed")

                //TODO show common error dialog
                val buider = createThemedAlertBuilder()
                buider.setTitle(resources.getString(R.string.ex_msg_operation_failed))
                val input = EditText(this@OrionViewerActivity)
                input.setText(e.message)
                buider.setView(input)
                buider.setNeutralButton("OK") { dialog, _ -> dialog.dismiss() }
                buider.create().show()
            }
        })
    }

    override fun centerKeyLabel(): String = when (val action = boundAction(orionApplication.keyBindingPrefs, KeyEvent.KEYCODE_DPAD_CENTER)) {
        Action.NEXT -> getString(R.string.dpad_soft_next)
        Action.KEY_MENU -> getString(R.string.dpad_soft_menu)
        Action.NONE -> ""
        else -> action.getActionName(this)
    }

    //Shomer copy: the bar shows what the soft keys are bound to in the key map
    override fun softKeyLabels(): Pair<String, String> {
        val keys = orionApplication.keyBindingPrefs
        fun name(keyCode: Int, unbound: Int): String = when (val action = boundAction(keys, keyCode)) {
            Action.NONE -> getString(unbound)
            Action.KEY_MENU, Action.OPTIONS -> getString(R.string.dpad_soft_menu)
            Action.OPEN_BOOK -> getString(R.string.dpad_soft_files)
            else -> action.getActionName(this)
        }
        return name(KeyEvent.KEYCODE_SOFT_LEFT, R.string.dpad_soft_menu) to name(KeyEvent.KEYCODE_SOFT_RIGHT, R.string.dpad_soft_next)
    }

    override fun onResume() {
        _isResumed = true
        super.onResume()
        updateBrightness()
        log("onResume")

        if (controller != null) {
            analytics.action("onResumeOpenedBook")
            controller!!.processPendingEvents()
        }
        statusBarHelper.onResume(this)
    }

    override fun onDestroy() {
        retireTemporaryCopy()
        markOrionActivityDestroyed()
        openGeneration++
        activeOpenRequest = null
        closeFallbackWindow()
        retirePasswordPrompt()
        super.onDestroy()
        log("onDestroy")
        destroyController()
        orionApplication.destroyMainActivity()
        if (openAsTempTestBook) {
            resetSettingInTest(intent)
        }
    }

    private fun saveBookPositionAndRecentFiles() {
        try {
            lastPageInfo?.let {
                if (!openAsTempTestBook) {
                    controller?.serializeAndSave(it, this)
                }
            }
        } catch (ex: Exception) {
            log(ex.safeDocumentDiagnostic())
        }
        globalOptions.saveRecentFiles()
    }

    private enum class KeySurface { BOOK, OVERLAY, MENU_SHORTCUT }

    private class ViewerPress(
        event: KeyEvent, val owner: Controller?, val focus: View?, val surface: KeySurface,
        val shortBinding: Int, val longBinding: Int,
    ) {
        private val code = event.keyCode
        private val device = event.deviceId
        private val downTime = event.downTime
        var longAttempted = false
        var suppressShort = false

        fun matches(event: KeyEvent): Boolean = !event.isCanceled &&
            code == event.keyCode && device == event.deviceId && downTime == event.downTime
    }

    private var viewerPress: ViewerPress? = null

    private fun keySurface(keyCode: Int): KeySurface? = when {
        isTyping(currentFocus) -> null
        isMainMenuVisible() -> if (keyCode == KeyEvent.KEYCODE_BACK || isMenuKey(keyCode)) KeySurface.OVERLAY else null
        keyCode == KeyEvent.KEYCODE_MENU -> KeySurface.MENU_SHORTCUT
        else -> KeySurface.BOOK
    }

    private fun liveViewerPress(press: ViewerPress, event: KeyEvent): Boolean {
        val keys = orionApplication.keyBindingPrefs
        return press.matches(event) && !isFinishing && press.owner === controller &&
            press.focus === currentFocus && press.surface == keySurface(event.keyCode) &&
            press.shortBinding == keys.getInt(getPrefKey(event.keyCode, false), -1) &&
            press.longBinding == keys.getInt(getPrefKey(event.keyCode, true), -1)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) viewerPress = null
        super.onWindowFocusChanged(hasFocus)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val press = viewerPress
        viewerPress = null
        if (press == null || !liveViewerPress(press, event)) {
            val surface = keySurface(keyCode)
            return if (surface == KeySurface.OVERLAY || surface == KeySurface.MENU_SHORTCUT) true
                else super.onKeyUp(keyCode, event)
        }
        return when (press.surface) {
            KeySurface.OVERLAY -> {
                mainMenu.hideMenu()
                true
            }
            KeySurface.MENU_SHORTCUT -> {
                showKeyMenu(this)
                true
            }
            KeySurface.BOOK ->
                press.suppressShort || processKey(keyCode, event, false) || super.onKeyUp(keyCode, event)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val surface = keySurface(keyCode)
        if (surface == null) {
            viewerPress = null
            return super.onKeyDown(keyCode, event)
        }
        val keys = orionApplication.keyBindingPrefs
        val tracked = surface != KeySurface.BOOK || doKeyTrack(keyCode, keys)
        if (event.isCanceled) {
            viewerPress = null
            return tracked || super.onKeyDown(keyCode, event)
        }
        if (event.repeatCount == 0) {
            viewerPress = ViewerPress(
                event, controller, currentFocus, surface,
                keys.getInt(getPrefKey(keyCode, false), -1), keys.getInt(getPrefKey(keyCode, true), -1),
            )
            if (surface == KeySurface.BOOK && tracked) event.startTracking()
        } else {
            val press = viewerPress
            if (press == null || !liveViewerPress(press, event)) {
                viewerPress = null
            } else if (surface == KeySurface.BOOK && repeatsOnHold(keyCode)) {
                press.suppressShort = true
                doAction(boundAction(keys, keyCode))
                return true
            }
        }
        return tracked || super.onKeyDown(keyCode, event)
    }

    private fun isMainMenuVisible(): Boolean = isNewUI && mainMenu.isVisible

    private fun repeatsOnHold(keyCode: Int): Boolean {
        val keys = orionApplication.keyBindingPrefs
        return boundAction(keys, keyCode).repeatsWhenHeld && keys.getInt(getPrefKey(keyCode, true), -1) == -1
    }

    private fun processKey(keyCode: Int, event: KeyEvent, isLong: Boolean): Boolean {
        log("key = $keyCode isLong = $isLong")

        val actionCode = orionApplication.keyBindingPrefs.getInt(getPrefKey(keyCode, isLong), -1)
        if (actionCode != -1) {
            when (val action = Action.getAction(actionCode)) {
                Action.PREV, Action.NEXT -> {
                    changePage(if (action === Action.PREV) Device.PREV else Device.NEXT)
                    return true
                }
                Action.NONE -> {
                }
                else -> {
                    doAction(action)
                    return true
                }
            }
        }

        val resultHolder = OperationHolder()
        if (device!!.onKeyUp(keyCode, event.isLongPress, resultHolder)) {
            changePage(resultHolder.value)
            return true
        }
        //Shomer copy: an unbound left soft key still opens the menu
        if (keyCode == KeyEvent.KEYCODE_SOFT_LEFT && !isLong) {
            showKeyMenu(this)
            return true
        }
        return false
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        val press = viewerPress ?: return false
        if (press.surface != KeySurface.BOOK || !liveViewerPress(press, event)) return false
        if (press.longAttempted) return press.suppressShort
        press.longAttempted = true
        // Held scrolling repeats only for its own accepted press.
        press.suppressShort = repeatsOnHold(keyCode) || processKey(keyCode, event, true)
        return press.suppressShort
    }

    private fun changePage(operation: Int) {
        val swapKeys = globalOptions.isSwapKeys
        val width = view.sceneWidth
        val height = view.sceneHeight
        val controller1 = controller
        if (controller1 != null) {
            val landscape = width > height || controller1.rotation != 0 /*second condition for nook and alex*/
            if (operation == Device.NEXT && (!landscape || !swapKeys) || swapKeys && operation == Device.PREV && landscape) {
                controller1.drawNext()
            } else {
                controller1.drawPrev()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (!isNewUI) {
            val disable = controller == null
            if (!disable) {
                menuInflater.inflate(R.menu.menu, menu)
            } else {
                menuInflater.inflate(R.menu.menu_disabled, menu)
            }
            if (!globalOptions.isActionBarVisible) {
                for (i in 0 until menu.size()) {
                    val item = menu.getItem(i)
                    item.setShowAsAction(SupportMenuItem.SHOW_AS_ACTION_NEVER)
                }
            }
        }
        return !isNewUI
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (doMenuAction(item.itemId)) {
            return true
        }

        return super.onOptionsItemSelected(item)
    }

    internal fun doMenuAction(id: Int): Boolean {
        val action = when (id) {
            R.id.exit_menu_item ->  Action.CLOSE_ACTION
            R.id.search_menu_item ->  Action.SEARCH
            R.id.crop_menu_item ->  Action.CROP
            R.id.zoom_menu_item ->  Action.ZOOM
            R.id.add_bookmark_menu_item ->  Action.ADD_BOOKMARK
            R.id.goto_menu_item ->  Action.GOTO
            R.id.select_text_menu_item ->  Action.SELECT_TEXT
            R.id.options_menu_item ->  Action.OPTIONS
            R.id.book_options_menu_item ->  Action.BOOK_OPTIONS
            R.id.outline_menu_item ->  Action.SHOW_OUTLINE
            R.id.open_menu_item ->  Action.OPEN_BOOK
            R.id.open_dictionary_menu_item ->  Action.DICTIONARY

            R.id.bookmarks_menu_item ->  Action.OPEN_BOOKMARKS
            R.id.share_menu_item -> Action.SHARE_FILE
            R.id.help_menu_item, R.id.about_menu_item -> {
                openHelpActivity(id)
                return true
            }
            else -> return false
        }
        doAction(action)
        return true
    }

    internal class BookOptionRequest(val owner: Controller, val requiresForeground: Boolean)

    private var pendingBookOption: BookOptionRequest? = null
    private var activeBookOption: AppCompatDialog? = null

    private fun liveBookOptionOwner(owner: Controller): Boolean =
        controller === owner && owner.rootJob.isActive &&
            !isFinishing && !hasOrionActivityDestroyed()

    internal fun beginBookOption(owner: Controller, requiresForeground: Boolean = false): BookOptionRequest? {
        if (!liveBookOptionOwner(owner) || (requiresForeground && !_isResumed)) return null
        return BookOptionRequest(owner, requiresForeground).also { pendingBookOption = it }
    }

    internal fun ownsBookOptionRequest(request: BookOptionRequest): Boolean =
        pendingBookOption === request && liveBookOptionOwner(request.owner) &&
            (!request.requiresForeground || _isResumed)

    internal fun clearBookOptionRequest(request: BookOptionRequest) {
        if (pendingBookOption === request) pendingBookOption = null
    }

    internal fun publishBookOption(request: BookOptionRequest, dialog: AppCompatDialog): Boolean {
        if (!ownsBookOptionRequest(request)) return false
        closeBookOption()
        activeBookOption = dialog
        dialog.setOnDismissListener {
            if (activeBookOption === dialog) activeBookOption = null
        }
        dialog.show()
        dialog.window?.apply {
            setGravity(android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL)
            val edge = dpToPixels(8f)
            setLayout((resources.displayMetrics.widthPixels - edge).coerceAtLeast(1), WindowManager.LayoutParams.WRAP_CONTENT)
        }
        return true
    }

    internal fun ownsBookOption(dialog: AppCompatDialog, owner: Controller): Boolean =
        _isResumed && activeBookOption === dialog && dialog.isShowing && liveBookOptionOwner(owner)

    private fun closeBookOption() {
        val previous = activeBookOption
        pendingBookOption = null
        activeBookOption = null
        previous?.dismiss()
    }

    private fun createOptionDialog(screenId: Int, owner: Controller, page: Int, bookInfo: LastPageInfo?): AppCompatDialog? {
        val dialog = if (CROP_SCREEN == screenId) {
            create(this, owner)
        } else {
            val dialog = AppCompatDialog(this)
            dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setCanceledOnTouchOutside(true)

            when (screenId) {
                PAGE_SCREEN -> {
                    dialog.setContentView(R.layout.goto_dialog)
                    dialog.initGoToPageScreen()
                }

                ZOOM_SCREEN -> {
                    dialog.setContentView(R.layout.zoom_dialog)
                    dialog.initZoomScreen(owner)
                }

                ADD_BOOKMARK_SCREEN -> {
                    dialog.setContentView(R.layout.add_bookmark_dialog)
                    dialog.initAddBookmarkScreen(owner, page, bookInfo)
                }

                else -> errorInDebugOr("Unknown id = $screenId") { return dialog }
            }

            val displayWidth = resources.displayMetrics.widthPixels
            val limitWidth = dpToPixels(750f)
            val width = if (displayWidth > limitWidth) {
                dpToPixels(700f)
            } else {
                WindowManager.LayoutParams.MATCH_PARENT
            }

            dialog.window?.setLayout(
                width,
                WindowManager.LayoutParams.WRAP_CONTENT
            )
            dialog
        }

        return dialog
    }

    fun doAction(actionCode: Int) {
        val action = Action.getAction(actionCode)
        doAction(action)
        log("Code action $actionCode")
    }


    internal fun doAction(action: Action) {
        if (action.needsBook && controller == null) {
            log("Action $action skipped: no book is open")
            return
        }
        action.doAction(controller, this, null)
    }

    fun AppCompatDialog.findMyViewById(id: Int): View {
        return findViewById<View>(id) as View
    }

    private fun updateBrightness() {
        val params = window.attributes
        val oldBrightness = params.screenBrightness
        if (globalOptions.isCustomBrightness) {
            params.screenBrightness = globalOptions.brightness.toFloat() / 100
            window.attributes = params
        } else {
            if (oldBrightness >= 0) {
                params.screenBrightness = -1f
                window.attributes = params
            }
        }
    }

    private fun insertOrGetBookId(): Long {
        val info = lastPageInfo!!
        var bookId: Long? = orionApplication.tempOptions!!.bookId
        if (bookId == null || bookId == -1L) {
            bookId = orionApplication.getBookmarkAccessor()
                .insertOrUpdate(info.simpleFileName, info.fileSize)
            orionApplication.tempOptions!!.bookId = bookId
        }
        return bookId.toInt().toLong()
    }

    private fun insertBookmark(page: Int, text: String): Boolean {
        val id = insertOrGetBookId()
        if (id != -1L) {
            val bokmarkId =
                orionApplication.getBookmarkAccessor().insertOrUpdateBookmark(id, page, text)
            return bokmarkId != -1L
        }
        return false
    }

    private var fallbackWindow: Dialog? = null

    private fun showFallbackWindow(source: Intent, create: () -> Dialog) {
        if (!ownsOpenRequest(source)) return
        closeFallbackWindow()
        val dialog = create()
        fallbackWindow = dialog
        dialog.show()
    }

    internal fun ownsFallbackWindow(source: Intent, dialog: DialogInterface): Boolean {
        val window = fallbackWindow ?: return false
        return window === dialog && window.isShowing && ownsOpenRequest(source)
    }

    internal fun fallbackWindowDismissed(dialog: DialogInterface) {
        if (fallbackWindow === dialog) fallbackWindow = null
    }

    private fun closeFallbackWindow() {
        val previous = fallbackWindow
        fallbackWindow = null
        previous?.dismiss()
    }

    private class StorageAccessRequest(val generation: Long, val uri: Uri, val channel: ReadAccessChannel)

    private var storageAccessRequest: StorageAccessRequest? = null

    internal fun requestBookStorageAccess(source: Intent) {
        val uri = source.data ?: return
        if (storageAccessRequest != null || !ownsOpenRequest(source)) return
        val generation = openGeneration
        reportPermission(PERMISSION_ASKED)
        val granted = try {
            checkAndRequestStorageAccess(ASK_READ_PERMISSION_FOR_BOOK_OPEN, doRequest = true) { channel ->
                storageAccessRequest = StorageAccessRequest(generation, uri, channel)
            }
        } catch (e: RuntimeException) {
            if (storageAccessRequest?.generation == generation) storageAccessRequest = null
            throw e
        }
        // The app might already have gained access since the fallback was shown.
        if (granted && pickerSource(generation, uri) === source) processIntentAndCheckPermission(source)
    }

    private fun finishBookStorageAccess(channel: ReadAccessChannel) {
        val request = storageAccessRequest ?: return
        if (request.channel != channel) return
        storageAccessRequest = null
        val source = pickerSource(request.generation, request.uri) ?: return
        reportPermission(PERMISSION_RESULT)
        processIntentAndCheckPermission(source)
    }

    private class SaveAsRequest(val generation: Long, val uri: Uri)
    private class BookmarkRequest(
        val generation: Long, val uri: Uri, val path: String, val size: Long, val bookId: Long,
        val owner: Controller?, var page: Int? = null,
    )

    private var saveAsRequest: SaveAsRequest? = null
    private var bookmarkRequest: BookmarkRequest? = null

    private fun pickerSource(generation: Long, uri: Uri): Intent? =
        activeOpenRequest?.takeIf { generation == openGeneration && it.data == uri && ownsOpenRequest(it) }

    internal fun launchSaveAs(source: Intent, picker: Intent) {
        val uri = source.data ?: return
        if (saveAsRequest != null || !ownsOpenRequest(source)) return
        saveAsRequest = SaveAsRequest(openGeneration, uri)
        try {
            startActivityForResult(picker, SAVE_FILE_RESULT)
        } catch (e: RuntimeException) {
            saveAsRequest = null
            throw e
        }
    }

    internal fun openBookPreferences() {
        val owner = controller ?: return
        val info = lastPageInfo ?: return
        val source = activeOpenRequest ?: return
        val generation = openGeneration
        if (controllerOpenRequest !== source || !ownsOpenRequest(source) || !owner.rootJob.isActive ||
            orionApplication.viewActivity !== this || orionApplication.currentBookParameters !== info) return
        val session = BookOptionsOwner(UUID.randomUUID().toString(), owner, info) { candidate ->
            bookOptionsOwner === candidate && controller === owner && lastPageInfo === info &&
                ownsOpenRequest(source) && openGeneration == generation && owner.rootJob.isActive &&
                orionApplication.viewActivity === this && orionApplication.currentBookParameters === info
        }
        bookOptionsOwner = session
        try {
            startActivity(Intent(this, OrionBookPreferencesActivityX::class.java)
                .putExtra(OrionBookPreferencesActivityX.BOOK_OPTIONS_TOKEN, session.token))
        } catch (e: RuntimeException) {
            if (bookOptionsOwner === session) bookOptionsOwner = null
            throw e
        }
    }

    internal fun resolveBookPreferences(token: String): BookOptionsOwner? =
        bookOptionsOwner?.takeIf { it.token == token && it.isCurrent() }

    internal fun openBookmarkPicker(owner: Controller) {
        val source = activeOpenRequest ?: return
        val uri = source.data ?: return
        val info = lastPageInfo ?: return
        if (bookmarkRequest != null || controller !== owner || controllerOpenRequest !== source ||
            !ownsOpenRequest(source) || !owner.rootJob.isActive) return
        val id = bookId
        bookmarkRequest = BookmarkRequest(openGeneration, uri, owner.document.filePath, info.fileSize, id, owner)
        val picker = Intent(applicationContext, OrionBookmarkActivity::class.java)
            .putExtra(OrionBookmarkActivity.BOOK_ID, id)
            .putExtra(OrionBookmarkActivity.BOOK_NAME, info.simpleFileName)
            .putExtra(OrionBookmarkActivity.BOOK_SIZE, info.fileSize)
            .putExtra(OrionBookmarkActivity.OPENED_FILE, info.openingFileName)
            .putExtra(OrionBookmarkActivity.PAGE_OFFSET, owner.pageNumbering.offset)
            .putExtra(OrionBookmarkActivity.PAGES_PER_SHEET, owner.pageNumbering.pagesPerSheet)
        try {
            startActivityForResult(picker, OPEN_BOOKMARK_ACTIVITY_RESULT)
        } catch (e: RuntimeException) {
            bookmarkRequest = null
            throw e
        }
    }

    private fun applyBookmarkPage() {
        val request = bookmarkRequest ?: return
        val page = request.page ?: return
        val source = pickerSource(request.generation, request.uri)
        if (source == null) {
            bookmarkRequest = null
            return
        }
        val owner = controller ?: return // Re-creation can deliver a picker result before the reader is ready.
        if (layoutReadyController !== owner) return
        val info = lastPageInfo ?: return
        bookmarkRequest = null
        if (controllerOpenRequest !== source || !owner.rootJob.isActive ||
            (request.owner != null && request.owner !== owner) ||
            owner.document.filePath != request.path || info.fileSize != request.size) return
        if (page != -1) owner.goToPage(page) else doAction(Action.GOTO)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        storageAccessRequest?.let { request ->
            outState.putBundle("orion.storageAccessRequest", Bundle().apply {
                putString("uri", request.uri.toString())
                putString("channel", request.channel.name)
                putBoolean("live", pickerSource(request.generation, request.uri) != null)
            })
        }
        saveAsRequest?.let { request ->
            outState.putBundle("orion.saveAsRequest", Bundle().apply {
                putString("uri", request.uri.toString())
                putBoolean("live", pickerSource(request.generation, request.uri) != null)
            })
        }
        bookmarkRequest?.let { request ->
            outState.putBundle("orion.bookmarkRequest", Bundle().apply {
                putString("uri", request.uri.toString())
                putString("path", request.path)
                putLong("size", request.size)
                putLong("bookId", request.bookId)
                putBoolean("live", pickerSource(request.generation, request.uri) != null &&
                    (request.owner == null || controller === request.owner))
                request.page?.let { putInt("page", it) }
            })
        }
    }

    private fun restorePickerRequests(state: Bundle?) {
        fun restoredGeneration(saved: Bundle, uri: Uri): Long =
            if (saved.getBoolean("live") && intent.data == uri) openGeneration + 1 else -1L

        state?.getBundle("orion.storageAccessRequest")?.let { saved ->
            val uri = saved.getString("uri")?.let(Uri::parse) ?: return@let
            val channel = ReadAccessChannel.values().firstOrNull { it.name == saved.getString("channel") }
                ?: return@let
            storageAccessRequest = StorageAccessRequest(restoredGeneration(saved, uri), uri, channel)
        }
        state?.getBundle("orion.saveAsRequest")?.let { saved ->
            saved.getString("uri")?.let(Uri::parse)?.let { uri ->
                saveAsRequest = SaveAsRequest(restoredGeneration(saved, uri), uri)
            }
        }
        state?.getBundle("orion.bookmarkRequest")?.let { saved ->
            val uri = saved.getString("uri")?.let(Uri::parse) ?: return@let
            val path = saved.getString("path") ?: return@let
            val generation = restoredGeneration(saved, uri)
            val page = if (saved.containsKey("page")) saved.getInt("page") else null
            if (generation >= 0 || page == null) {
                bookmarkRequest = BookmarkRequest(
                    generation, uri, path, saved.getLong("size"), saved.getLong("bookId"), null, page,
                )
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        log("On activity result requestCode=$requestCode resultCode=$resultCode")
        when (requestCode) {
            OPEN_BOOKMARK_ACTIVITY_RESULT -> {
                val request = bookmarkRequest ?: return
                if (resultCode != Activity.RESULT_OK || data == null ||
                    !data.hasExtra(OrionBookmarkActivity.OPEN_PAGE) || !data.hasExtra(OrionBookmarkActivity.BOOK_ID) ||
                    data.getLongExtra(OrionBookmarkActivity.BOOK_ID, -1L) != request.bookId ||
                    pickerSource(request.generation, request.uri) == null) {
                    bookmarkRequest = null
                    return
                }
                request.page = data.getIntExtra(OrionBookmarkActivity.OPEN_PAGE, -1)
                applyBookmarkPage()
            }

            SAVE_FILE_RESULT -> {
                val request = saveAsRequest ?: return
                saveAsRequest = null
                val source = pickerSource(request.generation, request.uri) ?: return
                val target = data?.data
                if (resultCode == Activity.RESULT_OK && data != null && target != null) {
                    analytics.action("saveAs")
                    saveFileByUri(source, request.uri, target,
                        CoroutineExceptionHandler { _, exception ->
                            // The provider may withdraw the source before the copy starts.
                            val title = if (exception is SourceUnavailableException) R.string.fileopen_source_unavailable else R.string.error_on_file_saving_title
                            showErrorAndErrorPanel(title, title, source, exception)
                        },
                        shouldDeliver = { pickerSource(request.generation, request.uri) === source }) {
                        onNewIntent(data)
                    }
                } else {
                    processIntentAndCheckPermission(source)
                }
            }

            PERMISSION_READ_RESULT -> {
                finishBookStorageAccess(ReadAccessChannel.SETTINGS)
            }
        }
    }

    fun showOrionDialog(screenId: Int, action: Action?, parameter: Any?) {
        // Every option dialog belongs to the book that supplied its initial values.
        val owner = controller ?: run {
            log("Option dialog $screenId requested without a book")
            return
        }
        if (screenId != -1) {
            val request = beginBookOption(owner) ?: return
            val page = owner.currentPage
            val bookInfo = lastPageInfo
            val dialog = createOptionDialog(screenId, owner, page, bookInfo) ?: run {
                clearBookOptionRequest(request)
                return
            }

            if (action === Action.ADD_BOOKMARK) {
                val parameterText = parameter as String?

                val newText = orionApplication.getBookmarkAccessor()
                    .selectExistingBookmark(bookId, page, parameterText)

                val notOverride = parameterText == null || parameterText == newText
                dialog.findMyViewById(R.id.warn_text_override).visibility =
                    if (notOverride) View.GONE else View.VISIBLE

                (dialog.findMyViewById(R.id.add_bookmark_text) as EditText).setText(if (notOverride) newText else parameterText)
            }

            publishBookOption(request, dialog)
        }
    }


    fun textSelectionMode(isSingleSelection: Boolean, translate: Boolean) {
        selectionAutomata.startTextSelection(isSingleSelection, translate)
    }

    /** Asks before leaving the app: the link text is the only hint of where a tap leads. */
    fun openExternalLink(uri: String) {
        val builder = createThemedAlertBuilder()
        builder.setTitle(R.string.link_open_title)
        builder.setMessage(uri)
        builder.setPositiveButton(R.string.link_open) { dialog, _ ->
            dialog.dismiss()
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
            } catch (e: ActivityNotFoundException) {
                log("No document link handler", e.safeDocumentDiagnostic())
                showWarning(R.string.link_no_handler)
            } catch (e: RuntimeException) {
                /* The system refuses some links outright: a file:// one (FileUriExposedException),
                   e.g. a document exported with links to files on the author's computer. */
                log("Document link could not be opened", e.safeDocumentDiagnostic())
                analytics.error(e.safeDocumentDiagnostic(), "External document link failed; source=${Uri.parse(uri).documentSourceKind()}")
                showWarning(R.string.link_no_handler)
            }
        }
        builder.setNeutralButton(R.string.link_copy) { dialog, _ ->
            dialog.dismiss()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("link", uri))
            showFastMessage(R.string.link_copied)
        }
        builder.setNegativeButton(android.R.string.cancel) { dialog, _ -> dialog.dismiss() }
        builder.show()
    }

    private class MyArrayAdapter(context: Context) :
        ArrayAdapter<CharSequence>(
            context,
            R.layout.support_simple_spinner_dropdown_item,
            context.resources.getTextArray(R.array.fits)
        ), SpinnerAdapter {

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            convertView ?: TextView(parent.context).apply {
                text = " % "
            }
    }

    private class PasswordPrompt(
        val dialog: AlertDialog,
        val input: TextInputEditText,
        val completed: CompletableDeferred<Boolean>,
    )

    private var pendingPasswordPrompt: PasswordPrompt? = null

    private fun dismissPasswordPrompt(prompt: PasswordPrompt) {
        if (pendingPasswordPrompt !== prompt) return
        pendingPasswordPrompt = null
        prompt.dialog.setOnCancelListener(null)
        prompt.dialog.setOnDismissListener(null)
        prompt.dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener(null)
        prompt.input.text?.clear()
        prompt.dialog.dismiss()
    }

    private fun retirePasswordPrompt() {
        val prompt = pendingPasswordPrompt ?: return
        prompt.completed.complete(false)
        dismissPasswordPrompt(prompt)
    }

    private suspend fun askPassword(
        document: Document,
        readerExecutor: CoroutineDispatcher,
        ownsOpen: () -> Boolean,
    ): Boolean = coroutineScope {
        if (!ownsOpen()) return@coroutineScope false
        val needsPassword = withContext(readerExecutor) { document.needPassword() }
        if (!ownsOpen()) return@coroutineScope false
        if (!needsPassword) return@coroutineScope true

        val view = layoutInflater.inflate(R.layout.password, null)
        val input = view.findViewById<TextInputEditText>(R.id.password)
        input.isSaveEnabled = false
        val dialog = createThemedAlertBuilder()
            .setView(view)
            .setNegativeButton(R.string.string_cancel) { buttonDialog, _ -> buttonDialog.cancel() }
            .setPositiveButton(R.string.string_apply) { _, _ -> }
            .create()
        dialog.setCanceledOnTouchOutside(false)
        val prompt = PasswordPrompt(dialog, input, CompletableDeferred())
        retirePasswordPrompt()
        pendingPasswordPrompt = prompt

        fun isLive() = pendingPasswordPrompt === prompt && prompt.completed.isActive && ownsOpen()
        dialog.setOnCancelListener { if (isLive()) prompt.completed.complete(false) }
        dialog.setOnDismissListener { if (isLive()) prompt.completed.complete(false) }
        var attempt: Job? = null

        try {
            dialog.show()
            val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            submit.setOnClickListener {
                if (!isLive() || !dialog.isShowing || attempt?.isActive == true) return@setOnClickListener
                submit.isEnabled = false
                val entered = input.text?.toString().orEmpty()
                attempt = launch {
                    val accepted = try {
                        withContext(readerExecutor) { document.authenticate(entered) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Keep credential material and native exception details out of reports.
                        if (isLive()) prompt.completed.completeExceptionally(
                            IllegalStateException("Document authentication failed")
                        )
                        return@launch
                    }
                    if (!isLive()) return@launch
                    if (accepted) {
                        prompt.completed.complete(true)
                    } else {
                        input.error = getString(R.string.string_wrong_password)
                        submit.isEnabled = true
                    }
                }
            }
            prompt.completed.await()
        } finally {
            attempt?.cancel()
            prompt.completed.cancel()
            dismissPasswordPrompt(prompt)
            // coroutineScope waits for in-flight native work before the opener may destroy the document.
        }
    }

    private fun doOnLayout(lastPageInfo1: LastPageInfo) {
        val owner = controller ?: return
        (view as View).doOnLayout {
            if (controller !== owner || lastPageInfo !== lastPageInfo1 || isFinishing || hasOrionActivityDestroyed()) return@doOnLayout
            if (globalOptions.isShowTapHelp) {
                // The Shomer build is keypad-first even on devices reporting a touchscreen.
                // The original touch-zone diagram remains available from Keys when applicable.
                showKeysHelp(this)
                globalOptions.saveBooleanProperty(GlobalOptions.SHOW_TAP_HELP, false)
            }
            owner.restorePosition(lastPageInfo1)
            owner.pageLayoutManager.updateCacheAndRender()
            layoutReadyController = owner
            applyBookmarkPage()
        }
    }

    fun startSearch() {
        if (controller != null && !supportFragmentManager.isStateSaved &&
            supportFragmentManager.findFragmentByTag("search") == null) {
            SearchDialog.newInstance().show(supportFragmentManager, "search")
        }
    }

    private fun destroyController() {
        bookOptionsOwner = null
        newTouchProcessor?.invalidateTouchOwnership()
        if (selectionAutomataDelegate.isInitialized()) selectionAutomata.closeSelection()
        viewerPress = null
        closeBookOption()
        log("Controller: destroy")
        (supportFragmentManager.findFragmentByTag("search") as? SearchDialog)?.let {
            it.onControllerClosing()
        }
        view.setDimensionAware(null)
        controller?.destroy()
        controller = null
        controllerOpenRequest = null
        layoutReadyController = null
        orionApplication.currentBookParameters = null
    }

    fun showMenu() {
        viewerPress = null
        if (isNewUI) {
            mainMenu.showMenu()
        } else {
            toolbar.showOverflowMenu()
        }
    }

    fun hideMenu() {
        viewerPress = null
        if (isNewUI) {
            mainMenu.hideMenu()
        }
    }

    internal fun showErrorAndErrorPanel(
        dialogTitle: Int,
        messageTitle: Int,
        intent: Intent,
        exception: Throwable? = null
    ) {
        showErrorAndErrorPanel(
            resources.getString(dialogTitle),
            resources.getString(messageTitle),
            intent,
            exception
        )
    }

    private fun showOpenProblem(problem: OpenProblem, intent: Intent) {
        showErrorAndErrorPanel(
            getString(R.string.crash_on_book_opening_title), problem.describe(resources), intent,
            problem.error, sendException = problem.error ?: problem.report,
            diagnosticKind = problem.javaClass.simpleName
        )
    }

    private fun showErrorAndErrorPanel(
        dialogTitle: String,
        message: String,
        intent: Intent,
        exception: Throwable? = null,
        sendException: Throwable? = exception,
        diagnosticKind: String = "OpenError",
    ) {
        val diagnostic = "Document open failed; kind=$diagnosticKind, source=${intent.data.documentSourceKind()}"
        if (sendException != null) {
            val safeError = sendException.safeDocumentDiagnostic()
            log(safeError)
            analytics.error(safeError, diagnostic)
        } else {
            logError(diagnostic)
            analytics.logWarning(diagnostic)
        }
        showErrorOnFallbackPanel(message, intent, null, exception = exception)

        if (!isFinishing) {
            val dialog = createThemedAlertBuilder()
                .setPositiveButton(R.string.string_close) { dialog, _ ->
                    dialog.dismiss()
                }
                .setOnDismissListener {
                    analytics.dialog(SHOW_ERROR_PANEL_DIALOG, false)
                }
                .setTitle(dialogTitle)
                .setMessage(message + if (exception != null) "\n\n" + exception.message else "")
                .create()
            dialog.show()
        } else {
            analytics.logWarning("showErrorAndErrorPanel in finishing activity")
        }
    }

    fun showErrorOnFallbackPanel(
        message: String,
        intent: Intent,
        info: String? = null,
        cause: String? = null,
        exception: Throwable? = null
    ) {
        val problemView = findViewById<View>(R.id.problem_view)
        problemView.findViewById<TextView>(R.id.crash_message_header).text = message
        problemView.findViewById<TextView>(R.id.crash_intent_message).text = intent.toString()
        problemView.findViewById<TextView>(R.id.crash_cause_message).text =
            cause ?: prepareFullErrorMessage(
                intent,
                info,
                exception,
                false,
                false
            ).takeIf { it.isNotBlank() } ?: "<Absent>"

        problemView.findViewById<TextView>(R.id.crash_exception_message).text =
            exception?.stackTraceToString() ?: "<Absent>"

        showErrorPanel(true)

        problemView.findViewById<ImageView>(R.id.crash_close).setOnClickListener {
            Action.CLOSE_ACTION.doAction(this)
        }
        problemView.findViewById<ImageView>(R.id.crash_open_book).setOnClickListener {
            Action.OPEN_BOOK.doAction(this)
        }
    }

    private fun showErrorPanel(show: Boolean) {
        invalidateOptionsMenu()
        findViewById<View>(R.id.orion_full_scene)!!.visibility =
            if (!show) View.VISIBLE else View.INVISIBLE
        findViewById<View>(R.id.problem_view)!!.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            view.pageLayoutManager = null
        }
    }

    companion object {

        val BOOK_MENU_ITEMS = setOf(
            R.id.search_menu_item,
            R.id.crop_menu_item,
            R.id.zoom_menu_item,
            R.id.add_bookmark_menu_item,
            R.id.goto_menu_item,
            R.id.select_text_menu_item,
            R.id.book_options_menu_item,
            R.id.outline_menu_item,
            R.id.bookmarks_menu_item,
            R.id.open_dictionary_menu_item
        )

        const val OPEN_BOOKMARK_ACTIVITY_RESULT = 1

        const val SAVE_FILE_RESULT = 2

        const val PERMISSION_READ_RESULT = Permissions.ASK_READ_PERMISSION_FOR_BOOK_OPEN

        const val PAGE_SCREEN = 0

        const val ZOOM_SCREEN = 1

        const val CROP_SCREEN = 2

        const val ADD_BOOKMARK_SCREEN = 3

        const val CROP_RESTRICTION_MIN = -10

        const val CROP_RESTRICTION_MAX = 40

        const val USER_INTENT = "USER_INTENT"
    }
}
