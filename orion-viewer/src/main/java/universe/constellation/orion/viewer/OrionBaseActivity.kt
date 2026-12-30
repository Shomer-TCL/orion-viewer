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

import android.annotation.SuppressLint
import universe.constellation.orion.viewer.dpad.applyShomerToolbar
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat
import com.google.android.material.color.MaterialColors
import universe.constellation.orion.viewer.device.AndroidDevice
import universe.constellation.orion.viewer.dpad.installSoftKeyBar
import universe.constellation.orion.viewer.dpad.OkHold
import universe.constellation.orion.viewer.dpad.isMenuKey
import universe.constellation.orion.viewer.dpad.setSoftKeyLabels
import universe.constellation.orion.viewer.dpad.markPreferenceRows
import universe.constellation.orion.viewer.dpad.menuItemsOf
import universe.constellation.orion.viewer.dpad.showMenuList
import universe.constellation.orion.viewer.device.Device
import universe.constellation.orion.viewer.filemanager.OrionFileManagerActivityBase
import universe.constellation.orion.viewer.prefs.GlobalOptions
import universe.constellation.orion.viewer.prefs.KeyBindingPreferences
import universe.constellation.orion.viewer.prefs.OrionApplication

abstract class OrionBaseActivity(val viewerType: Int = Device.DEFAULT_ACTIVITY) : AppCompatActivity() {

    val device: AndroidDevice? = if (viewerType == Device.VIEWER_ACTIVITY) OrionApplication.createDevice() else null

    lateinit var toolbar: Toolbar
        private set

    val orionApplication: OrionApplication
        get() = applicationContext as OrionApplication

    val applicationDefaultOrientation: String
        get() = orionApplication.options.getStringProperty(GlobalOptions.SCREEN_ORIENTATION, "DEFAULT")

    val analytics
        get() = orionApplication.analytics

    val globalOptions
        get() = orionApplication.options

    private var appliedThemeId = 0

    @SuppressLint("MissingSuperCall")
    override fun onCreate(savedInstanceState: Bundle?) {
        onOrionCreate(savedInstanceState, -1)
    }

    @JvmOverloads
    protected fun onOrionCreate(savedInstanceState: Bundle?, layoutId: Int, addToolbar: Boolean = true, displayHomeAsUpEnabled: Boolean = false) {
        orionApplication.applyTheme(this)
        appliedThemeId = orionApplication.themeId
        orionApplication.updateLanguage(resources)

        if (this is OrionViewerActivity || this is OrionFileManagerActivityBase) {
            val screenOrientation = getScreenOrientation(applicationDefaultOrientation)
            changeOrientation(screenOrientation)
        }

        super.onCreate(savedInstanceState)
        //Shomer copy: a visible mark on the focused settings row
        markPreferenceRows()

        device?.onCreate(this)

        if (layoutId != -1) {
            setContentView(layoutId)
            if (addToolbar) {
                toolbar = findViewById<View>(R.id.toolbar) as Toolbar
                toolbar.applyShomerToolbar()
                setSupportActionBar(toolbar)
                if (displayHomeAsUpEnabled) {
                    supportActionBar?.setDisplayHomeAsUpEnabled(true)
                }
                val tintColor = MaterialColors.getColor(toolbar, R.attr.navIconTint)
                toolbar.getOverflowIcon()?.apply {
                    DrawableCompat.setTint(this, tintColor)
                }
                toolbar.navigationIcon?.apply {
                    DrawableCompat.setTint(this, tintColor)
                }
            }
        }
    }

    // Left/MENU opens the screen's menu; right is Back outside the viewer.
    private val screenShortcuts = OkHold()
    private var shortcutView: View? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val right = event.keyCode == KeyEvent.KEYCODE_SOFT_RIGHT &&
            showsSoftKeyBar() && this !is OrionViewerActivity
        val menu = isMenuKey(event.keyCode) && hasAppMenu()
        if (!right && !menu) {
            screenShortcuts.clear()
            return super.dispatchKeyEvent(event)
        }
        val decor = window.decorView
        if (shortcutView !== decor) {
            screenShortcuts.clear()
            shortcutView = decor
            screenShortcuts.bindTo(decor)
        }
        screenShortcuts.onKey(event) {
            val focus = currentFocus
            OkHold.Target(
                stillOwns = {
                    !isFinishing && window.decorView === decor && currentFocus === focus &&
                        (if (right) showsSoftKeyBar() else hasAppMenu())
                },
                click = { if (right) onBackPressedDispatcher.onBackPressed() else openAppMenu() },
                hold = null,
                release = {},
            )
        }
        return true
    }

    /** Shomer copy: whether this screen gets the soft-key label bar (the key binder captures every key, so not there). */
    protected open fun showsSoftKeyBar(): Boolean = true

    /** The soft-key labels: left = menu when there is one, right = back. */
    protected open fun softKeyLabels(): Pair<String, String> =
        (if (hasAppMenu()) getString(R.string.dpad_soft_menu) else "") to getString(R.string.dpad_key_back)

    protected open fun centerKeyLabel(): String = getString(R.string.dpad_soft_select)

    /** Updates the bar's labels after the menu or the key bindings changed. */
    fun refreshSoftKeys() {
        if (!showsSoftKeyBar()) return
        val (left, right) = softKeyLabels()
        setSoftKeyLabels(this, left, right, centerKeyLabel())
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (showsSoftKeyBar()) {
            installSoftKeyBar(this)
            window.decorView.post { refreshSoftKeys() }
        }
    }

    override fun onResume() {
        super.onResume()
        if (appliedThemeId != orionApplication.themeId && !isFinishing) {
            recreate()
            return
        }
        window.decorView.post { refreshSoftKeys() }
    }

    override fun onPrepareOptionsMenu(menu: android.view.Menu): Boolean {
        val result = super.onPrepareOptionsMenu(menu)
        window.decorView.post { refreshSoftKeys() }
        return result
    }

    /** Whether the menu keys open [openAppMenu] here; the viewer maps them through its key bindings. */
    protected open fun hasAppMenu(): Boolean =
        this !is OrionViewerActivity && ::toolbar.isInitialized && menuItemsOf(toolbar.menu).isNotEmpty()

    /** Opens this screen's menu: by default the toolbar menu as a key friendly list. */
    protected open fun openAppMenu() {
        showMenuList(this, title, toolbar.menu) { onOptionsItemSelected(it) }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    @Volatile
    private var orionActivityDestroyed = false

    // Activity.isDestroyed() is API 17; this owner flag is safe on all supported versions.
    fun hasOrionActivityDestroyed(): Boolean = orionActivityDestroyed

    protected fun markOrionActivityDestroyed() {
        orionActivityDestroyed = true
    }

    override fun onDestroy() {
        markOrionActivityDestroyed()
        super.onDestroy()
        device?.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) screenShortcuts.clear()
        if (hasFocus) {
            device?.onWindowGainFocus()
        }
    }

    override fun onPause() {
        screenShortcuts.clear()
        super.onPause()
        device?.onPause()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        device?.onUserInteraction()
    }

    fun showWarning(warning: String) {
        Toast.makeText(this, warning, Toast.LENGTH_SHORT).show()
    }

    fun showWarning(stringId: Int) {
        showWarning(resources.getString(stringId))
    }

    fun showFastMessage(stringId: Int) {
        showWarning(resources.getString(stringId))
    }

    fun showLongMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    fun showFastMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    fun changeOrientation(orientationId: Int) {
        log("Display orientation: lastRequested=" + requestedOrientation + " screenOrientation=" + window.attributes.screenOrientation + " newOrientation=$orientationId")
        if (requestedOrientation != orientationId) {
            requestedOrientation = orientationId
        }
    }

    fun getScreenOrientation(id: String): Int {
        return when (id) {
            "LANDSCAPE" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "PORTRAIT" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "LANDSCAPE_INVERSE" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            "PORTRAIT_INVERSE" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    fun getScreenOrientationItemPos(id: String): Int {
        return when (id) {
            "LANDSCAPE" -> 2
            "PORTRAIT" -> 1
            "LANDSCAPE_INVERSE" -> 4
            "PORTRAIT_INVERSE" -> 3
            else -> 0
        }
    }

    fun showAlert(title: String, message: String) {
        val builder = createThemedAlertBuilder()
        builder.setTitle(title)
        builder.setMessage(message)

        builder.setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }

        builder.create().show()
    }

    fun showAlert(titleId: Int, messageId: Int) {
        val builder = createThemedAlertBuilder()
        builder.setTitle(titleId)
        builder.setMessage(messageId)

        builder.setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }

        builder.create().show()
    }

    fun createThemedAlertBuilder(): AlertDialog.Builder {
        return AlertDialog.Builder(this)
    }

    @JvmOverloads
    protected fun doKeyTrack(keyCode: Int, keyBindingPrefs: KeyBindingPreferences? = null): Boolean {
        return when(keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BACK -> false
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE  -> {
                if (keyBindingPrefs == null) return true

                return keyBindingPrefs.getInt(getPrefKey(keyCode, false), -1) != -1 ||
                        keyBindingPrefs.getInt(getPrefKey(keyCode, true), -1) != -1
            }
            else -> true
        }
    }

    protected fun checkPermissionGranted(grantResults: IntArray, permissions: Array<String>, checkPermission: String): Boolean {
        return grantResults.zip(permissions).any { (grantResult, permission) ->
            checkPermission == permission && grantResult == PackageManager.PERMISSION_GRANTED
        }
    }

    internal fun openHelpActivity(itemId: Int) {
        val intent = Intent()
        intent.setClass(this, OrionHelpActivity::class.java)
        intent.putExtra(OrionHelpActivity.OPEN_ABOUT_TAB, itemId == R.id.about_menu_item)
        startActivity(intent)
    }
}

fun Activity.getVectorDrawable(id: Int, color: Int = 0): Drawable {
    val drawable = VectorDrawableCompat.create(resources, id, this.theme)
        ?: ColorDrawable(ContextCompat.getColor(this, R.color.orion_orange))
//    if (color != 0) {
//        DrawableCompat.setTint(drawable, resources.getColor(R.color.orion_orange))
//        DrawableCompat.setTintMode(drawable, PorterDuff.Mode.SRC_IN);
//    }
    return drawable
}

fun Context.dpToPixels(value: Float): Int {
    return TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        resources.displayMetrics
    ).toInt()
}