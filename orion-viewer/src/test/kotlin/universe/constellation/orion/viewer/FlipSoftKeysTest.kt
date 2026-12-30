package universe.constellation.orion.viewer

import android.Manifest
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import universe.constellation.orion.viewer.filemanager.OrionFileManagerActivity
import universe.constellation.orion.viewer.prefs.OrionKeyBinderActivity
import universe.constellation.orion.viewer.prefs.OrionPreferenceActivityX
import java.io.File

/**
 * TCL Flip 2 (240x320, Android 11): every screen shows the soft-key label bar and the right soft key
 * goes back (in the viewer it runs its key binding, Next page by default).
 * Writes a picture of each screen to the folder in system property shots.dir (if set).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w240dp-h320dp-mdpi")
class FlipSoftKeysTest {

    @Before fun permissions() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE
        )
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    private fun shot(a: Activity, name: String, rightLabel: String = "Back") {
        idle()
        val dir = System.getProperty("shots.dir")
        if (dir != null) {
            val view = a.window.decorView
            view.measure(
                View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
            )
            view.layout(0, 0, 240, 320)
            val bmp = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            File(dir).mkdirs()
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // AFTER-ONLY
        val bar = a.findViewById<View>(R.id.dpad_softkey_bar)
        assertEquals("$name: soft-key bar", View.VISIBLE, bar?.visibility)
        assertEquals("$name: right label", rightLabel, a.findViewById<TextView>(R.id.dpad_softkey_right).text.toString())
        // END AFTER-ONLY
    }

    private fun <T : Activity> open(c: Class<T>): T = Robolectric.buildActivity(c).setup().get()

    @Test fun fileManager() = shot(open(OrionFileManagerActivity::class.java), "files")
    @Test fun help() = shot(open(OrionHelpActivity::class.java), "help")
    @Test fun settings() = shot(open(OrionPreferenceActivityX::class.java), "settings")
    @Test fun keyBinder() {
        val a = open(OrionKeyBinderActivity::class.java)
        idle()
        // AFTER-ONLY
        assertEquals("the key binder captures every key, no bar", null, a.findViewById<View>(R.id.dpad_softkey_bar))
        // END AFTER-ONLY
    }

    // AFTER-ONLY
    private fun key(a: Activity, action: Int, code: Int, downTime: Long) {
        a.window.callback.dispatchKeyEvent(KeyEvent(downTime, SystemClock.uptimeMillis(), action, code, 0))
    }

    @Test fun menuLabelWhereLeftKeyOpensMenu() {
        val a = open(OrionFileManagerActivity::class.java)
        idle()
        assertEquals("Menu", a.findViewById<TextView>(R.id.dpad_softkey_left).text.toString())
    }

    @Test fun rightSoftKeyGoesBack() {
        val a = open(OrionPreferenceActivityX::class.java)
        val downTime = SystemClock.uptimeMillis()
        key(a, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SOFT_RIGHT, downTime)
        assertFalse("orphan release does not go back", a.isFinishing)
        key(a, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SOFT_RIGHT, downTime)
        assertFalse("not on key down", a.isFinishing)
        key(a, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SOFT_RIGHT, downTime)
        assertTrue("finished on key up", a.isFinishing)
    }

    @Test fun barAddedOncePerScreen() {
        val controller = Robolectric.buildActivity(OrionHelpActivity::class.java).setup()
        controller.pause().resume()
        controller.pause().resume()
        idle()
        var bars = 0
        fun count(v: View) {
            if (v.id == R.id.dpad_softkey_bar) bars++
            if (v is ViewGroup) for (i in 0 until v.childCount) count(v.getChildAt(i))
        }
        count(controller.get().window.decorView)
        assertEquals(1, bars)
    }

    @Test fun explicitShomerThemesAndLegacyCompatibility() {
        val app = RuntimeEnvironment.getApplication() as universe.constellation.orion.viewer.prefs.OrionApplication
        for ((name, expected) in listOf(
            "LIGHT" to 0xffe2ecf7.toInt(), "DARK" to 0xff0b0e13.toInt(),
            "ANDROID_LIGHT" to 0xffe2ecf7.toInt(), "ANDROID_DARK" to 0xff0b0e13.toInt(),
        )) {
            app.options.saveStringProperty(universe.constellation.orion.viewer.prefs.GlobalOptions.APPLICATION_THEME, name)
            val c = Robolectric.buildActivity(OrionHelpActivity::class.java).setup()
            val a = c.get()
            assertEquals(expected, com.google.android.material.color.MaterialColors.getColor(a, R.attr.shomerPage, 0))
            assertEquals("Select", a.findViewById<TextView>(R.id.dpad_softkey_center).text.toString())
            c.pause().stop().destroy()
        }
    }

    @Test fun newDefaultKeyMapHasDirectPageAndFilesActions() {
        val app = RuntimeEnvironment.getApplication() as universe.constellation.orion.viewer.prefs.OrionApplication
        val keys = app.keyBindingPrefs
        universe.constellation.orion.viewer.dpad.resetFlipKeys(keys)
        assertEquals(Action.NEXT, universe.constellation.orion.viewer.dpad.boundAction(keys, KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(Action.OPEN_BOOK, universe.constellation.orion.viewer.dpad.boundAction(keys, KeyEvent.KEYCODE_SOFT_RIGHT))
        assertEquals(Action.KEY_MENU, universe.constellation.orion.viewer.dpad.boundAction(keys, KeyEvent.KEYCODE_SOFT_LEFT))
    }

    @Test fun upgradeOnlyMigratesCompleteUntouchedV1KeyMap() {
        val app = RuntimeEnvironment.getApplication() as universe.constellation.orion.viewer.prefs.OrionApplication
        val keys = app.keyBindingPrefs
        fun oldMap() {
            universe.constellation.orion.viewer.dpad.resetFlipKeys(keys)
            keys.prefs.edit().putInt(getPrefKey(KeyEvent.KEYCODE_DPAD_CENTER, false), Action.KEY_MENU.code)
                .remove(getPrefKey(KeyEvent.KEYCODE_SOFT_RIGHT, false)).apply()
            app.options.saveBooleanProperty("SHOMER_FLIP_KEYS_V1", true)
            app.options.saveBooleanProperty("SHOMER_FLIP_KEYS_V2", false)
        }
        oldMap()
        universe.constellation.orion.viewer.dpad.seedFlipKeys(app.options, keys)
        assertEquals(Action.NEXT, universe.constellation.orion.viewer.dpad.boundAction(keys, KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(Action.OPEN_BOOK, universe.constellation.orion.viewer.dpad.boundAction(keys, KeyEvent.KEYCODE_SOFT_RIGHT))

        oldMap()
        keys.prefs.edit().putInt(getPrefKey(KeyEvent.KEYCODE_1, false), Action.GOTO.code).apply()
        val custom = keys.allProperties.toMap()
        universe.constellation.orion.viewer.dpad.seedFlipKeys(app.options, keys)
        assertEquals(custom, keys.allProperties)
        assertEquals(Action.KEY_MENU, universe.constellation.orion.viewer.dpad.boundAction(keys, KeyEvent.KEYCODE_DPAD_CENTER))
    }

    @Test fun releasedShomerGeometryMatchesPhoneAndContacts() {
        val a = open(OrionFileManagerActivity::class.java)
        idle()
        val density = a.resources.displayMetrics.density
        fun dp(id: Int) = (a.resources.getDimension(id) / density).toInt()
        assertEquals(32, dp(R.dimen.shomer_toolbar_height))
        assertEquals(32, dp(R.dimen.shomer_footer_height))
        assertEquals(32, dp(R.dimen.shomer_tab_height))
        assertEquals(44, dp(R.dimen.shomer_row_height))
        assertEquals(4, dp(R.dimen.shomer_row_edge))
        assertEquals(2, dp(R.dimen.shomer_row_gap))
        assertEquals(6, dp(R.dimen.shomer_card_radius))
        assertEquals(8, dp(R.dimen.shomer_menu_radius))
        val row = a.layoutInflater.inflate(R.layout.file_entry, android.widget.ListView(a), false)
        assertEquals(44, row.minimumHeight)
        assertEquals(32, row.findViewById<View>(R.id.fileImage).layoutParams.width)
        assertEquals(15f, row.findViewById<TextView>(R.id.fileName).textSize, .1f)
        assertEquals(13f, row.findViewById<TextView>(R.id.fileMeta).textSize, .1f)
        val toolbar = a.findViewById<View>(R.id.toolbar)
        assertEquals(32, toolbar.layoutParams.height)
        val tabs = a.findViewById<com.google.android.material.tabs.TabLayout>(R.id.sliding_tabs)
        assertEquals(2, tabs.tabCount)
        assertEquals(32, tabs.layoutParams.height)
        assertEquals("Files", (tabs.getTabAt(0)?.customView as TextView).text.toString())
        assertEquals("Recent", (tabs.getTabAt(1)?.customView as TextView).text.toString())
        val footer = a.findViewById<View>(R.id.dpad_softkey_bar)
        assertEquals(32, footer.minimumHeight)
        assertEquals(14f, a.findViewById<TextView>(R.id.dpad_softkey_right).textSize, .1f)
        val card = androidx.core.content.ContextCompat.getDrawable(a, R.drawable.shomer_card) as android.graphics.drawable.GradientDrawable
        assertEquals(6f, card.cornerRadius, .1f)
    }

    @Test fun actualSettingsPreferenceLayoutIsCompactAndDoesNotRepeatTitle() {
        val a = open(OrionPreferenceActivityX::class.java)
        idle()
        val fragment = a.supportFragmentManager.findFragmentById(R.id.settings_container) as androidx.preference.PreferenceFragmentCompat
        val appearance = fragment.findPreference<androidx.preference.Preference>("APPEARANCE")!!
        assertEquals(R.layout.shomer_preference, appearance.layoutResource)
        assertEquals(null, appearance.summary)
        val row = a.layoutInflater.inflate(R.layout.shomer_preference, android.widget.ListView(a), false)
        assertEquals(44, row.minimumHeight)
        assertEquals(15f, row.findViewById<TextView>(android.R.id.title).textSize, .1f)
        assertEquals(13f, row.findViewById<TextView>(android.R.id.summary).textSize, .1f)
    }

    @Test fun appIsCalledPdfReader() {
        assertEquals("PDF Reader", RuntimeEnvironment.getApplication().getString(R.string.app_name))
    }
    // END AFTER-ONLY
}
