package universe.constellation.orion.viewer.prefs

import android.net.Uri
import android.widget.Toast
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import universe.constellation.orion.viewer.OrionBaseActivity
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.android.isAtLeastKitkat
import universe.constellation.orion.viewer.log
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * The export and import of settings for a screen ([SettingsTransfer]): the settings screen and the
 * file manager's menu. Create it as a field, the system file picker is registered on creation;
 * [activity] gives the screen's activity when it's needed, for the confirmation dialog.
 */
class SettingsTransferUi(
    caller: ActivityResultCaller,
    private val owner: LifecycleOwner,
    private val activity: () -> OrionBaseActivity?,
) {

    private companion object {
        // Both the file manager and Settings write the same app-wide preferences.
        private var latestImport: Any? = null // Main-only
        private val importJob = AtomicReference<Job?>()
    }

    /* The system file picker, Android 4.4+: older devices don't get the transfer items. */
    private val exportLauncher = if (isAtLeastKitkat()) caller.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> uri?.let(::exportTo) } else null

    private val importLauncher = if (isAtLeastKitkat()) caller.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(::confirmImportFrom) } else null

    val isAvailable: Boolean
        get() = exportLauncher != null && importLauncher != null

    fun export() {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        exportLauncher?.launch("orion_viewer_settings_$date.json")
    }

    fun import() {
        //some providers report json as text or as unknown binary
        importLauncher?.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
    }

    private val app: OrionApplication?
        get() = activity()?.applicationContext as? OrionApplication

    private fun exportTo(uri: Uri) {
        val app = app ?: return
        val json = SettingsTransfer.export(app.options.prefs, app.keyBindingPrefs.prefs)
        transfer(app, R.string.settings_exported) {
            app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                ?: throw IOException("No stream for $uri")
        }
    }

    private fun confirmImportFrom(uri: Uri) {
        (activity() ?: return).createThemedAlertBuilder()
            .setMessage(R.string.settings_import_confirm)
            .setPositiveButton(R.string.pref_import_settings) { _, _ -> importFrom(uri) }
            .setNegativeButton(R.string.string_cancel, null)
            .show()
    }

    private fun importFrom(uri: Uri) {
        val app = app ?: return
        val request = Any()
        latestImport = request
        importJob.getAndSet(null)?.cancel()
        val job = transfer(app, R.string.settings_imported, shouldReport = { latestImport === request }) {
            val json = app.contentResolver.openInputStream(uri)?.use { SettingsTransfer.readImportJson(it) }
                ?: throw IOException("No stream for $uri")
            val prepared = SettingsTransfer.prepareImport(json)
            // Listeners still update the open app on Main, only after both sections are valid.
            withContext(Dispatchers.Main) {
                if (latestImport === request) {
                    SettingsTransfer.applyPrepared(prepared, app.options.prefs, app.keyBindingPrefs.prefs)
                }
            }
        }
        importJob.set(job)
        job.invokeOnCompletion { importJob.compareAndSet(job, null) }
    }

    /** Runs the file work off the main thread and tells how it went. */
    private fun transfer(
        app: OrionApplication,
        doneMessage: Int,
        shouldReport: () -> Boolean = { true },
        work: suspend () -> Unit,
    ): Job = owner.lifecycleScope.launch {
        val message = try {
            withContext(Dispatchers.IO) { work() }
            app.getString(doneMessage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            if (!shouldReport()) return@launch
            log("Settings import rejected: " + e.javaClass.simpleName)
            app.getString(R.string.settings_import_failed)
        } catch (e: Exception) {
            if (!shouldReport()) return@launch
            log("Settings transfer failed: " + e.javaClass.simpleName)
            app.getString(R.string.settings_transfer_failed, e.message ?: e.javaClass.simpleName)
        }
        if (shouldReport()) Toast.makeText(app, message, Toast.LENGTH_LONG).show()
    }
}
