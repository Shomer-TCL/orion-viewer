package universe.constellation.orion.viewer.prefs

import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.CheckBoxPreference
import androidx.preference.ListPreference
import universe.constellation.orion.viewer.OrionBaseActivity
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.android.DSLPreferenceFragment
import universe.constellation.orion.viewer.device.EInkDevice

class OrionPreferenceActivityX : OrionBaseActivity() {
    @SuppressLint("MissingSuperCall")
    override fun onCreate(savedInstanceState: Bundle?) {
        onOrionCreate(savedInstanceState, R.layout.activity_with_fragment, true, true)
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings_container, OrionPreferenceFragmentX())
                .commit()
        }
    }
}

class OrionPreferenceFragmentX : DSLPreferenceFragment()
{

    private val settingsTransfer = SettingsTransferUi(this, this) { activity as? OrionBaseActivity }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.userpreferences, rootKey)

        val screen = preferenceScreen
        if (orionApplication.device !is EInkDevice) {
            screen.findPreference<androidx.preference.PreferenceCategory>("NOOK2_EINK")?.let {
                screen.removePreference(it)
            }
        }

        if (!settingsTransfer.isAvailable) {
            screen.findPreference<PreferenceCategory>("SETTINGS_TRANSFER")?.let { screen.removePreference(it) }
        } else {
            screen.findPreference<Preference>("EXPORT_SETTINGS")?.setOnPreferenceClickListener {
                settingsTransfer.export()
                true
            }
            screen.findPreference<Preference>("IMPORT_SETTINGS")?.setOnPreferenceClickListener {
                settingsTransfer.import()
                true
            }
        }
    }

    private val orionApplication: OrionApplication
        get() = requireContext().applicationContext as OrionApplication
}

class BehaviourPreferenceFragment : SwitchHeaderPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.user_pref_controls, rootKey)
        if (!requireContext().packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)) {
            hideTouchOnly()
        }
    }

    /** On a keypad-only phone, touch settings do nothing: hide them (values are kept) and any category left empty. */
    private fun hideTouchOnly() {
        val touchOnly = listOf(
            "LONG_TAP_ACTION", "DOUBLE_TAP_ACTION", "OPEN_LINKS_BY_TAP", "TAP_ZONES",
            "ENABLE_TOUCH_MOVE", "ENABLE_MOVE_ON_PINCH_ZOOM",
        )
        touchOnly.forEach { findPreference<Preference>(it)?.isVisible = false }
        val screen = preferenceScreen
        for (i in 0 until screen.preferenceCount) {
            val group = screen.getPreference(i) as? PreferenceCategory ?: continue
            if ((0 until group.preferenceCount).none { group.getPreference(it).isVisible }) group.isVisible = false
        }
    }
}

class AppearancePreferenceFragment : SwitchHeaderPreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
         setPreferencesFromResource(R.xml.user_pref_appearance, rootKey)
         findPreference<ListPreference>(GlobalOptions.APPLICATION_THEME)?.apply {
             if (value == "ANDROID_DARK" || value == "ANDROID_LIGHT") {
                 val legacy = value
                 isPersistent = false
                 try { value = if (legacy == "ANDROID_DARK") "DARK" else "LIGHT" } finally { isPersistent = true }
             }
             setOnPreferenceChangeListener { _, _ ->
                 view?.post { activity?.recreate() }
                 true
             }
         }
    }
}

/** A wrong-typed saved Boolean is displayed with its XML default, without changing storage. */
class StoredBooleanCheckBoxPreference(context: Context, attrs: AttributeSet) : CheckBoxPreference(context, attrs) {
    private val xmlDefault = attrs.getAttributeBooleanValue(
        "http://schemas.android.com/apk/res/android", "defaultValue", false,
    )

    override fun onSetInitialValue(defaultValue: Any?) {
        val store = sharedPreferences
        val name = key
        if (!isPersistent || store == null || name == null || !store.contains(name)) {
            super.onSetInitialValue(defaultValue)
            return
        }

        val checked = try {
            store.getBoolean(name, xmlDefault)
        } catch (_: ClassCastException) {
            xmlDefault
        }
        // TwoStatePreference.setChecked normally persists during the first initialization.
        isPersistent = false
        try {
            isChecked = checked
        } finally {
            isPersistent = true
        }
    }

    override fun getPersistedBoolean(defaultReturnValue: Boolean): Boolean = try {
        super.getPersistedBoolean(defaultReturnValue)
    } catch (_: ClassCastException) {
        // persistBoolean passes !newValue. Returning that fallback lets the user replace the bad value.
        defaultReturnValue
    }
}

/** Mirrors the explicit Android XML String default, including resource-valued labels. */
internal fun Context.preferenceXmlStringDefault(attrs: AttributeSet?): String? {
    if (attrs == null) return null
    val values = obtainStyledAttributes(attrs, intArrayOf(android.R.attr.defaultValue))
    return try {
        values.getString(0)
    } finally {
        values.recycle()
    }
}

internal fun Preference.showExistingStringWithoutWriting(default: String?, display: (String?) -> Unit): Boolean {
    val store = sharedPreferences ?: return false
    val name = key ?: return false
    if (!isPersistent || !store.contains(name)) return false
    val stored = try {
        store.getString(name, default)
    } catch (_: ClassCastException) {
        default
    }
    isPersistent = false
    try {
        display(stored)
    } finally {
        isPersistent = true
    }
    return true
}

class StoredStringListPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ListPreference(context, attrs) {
    private var configuredDefault = context.preferenceXmlStringDefault(attrs)

    override fun setDefaultValue(defaultValue: Any?) {
        super.setDefaultValue(defaultValue)
        configuredDefault = defaultValue as? String
    }

    override fun onSetInitialValue(defaultValue: Any?) {
        if (!showExistingStringWithoutWriting(configuredDefault) { value = it }) {
            super.onSetInitialValue(defaultValue)
        }
    }

    override fun getPersistedString(defaultReturnValue: String?): String? = try {
        super.getPersistedString(defaultReturnValue)
    } catch (failure: ClassCastException) {
        if (preferenceDataStore != null) throw failure
        // The framework passes null while comparing a deliberately selected value to storage.
        defaultReturnValue
    }
}

abstract class SwitchHeaderPreferenceFragment : PreferenceFragmentCompat() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Apply the actual compact layout before PreferenceGroupAdapter measures/binds it.
        // SeekBarPreference owns its special value/slider layout: do not replace it.
        fun compact(group: androidx.preference.PreferenceGroup) {
            for (index in 0 until group.preferenceCount) {
                val pref = group.getPreference(index)
                when (pref) {
                    is androidx.preference.PreferenceCategory -> pref.layoutResource = R.layout.shomer_preference_category
                    is androidx.preference.SeekBarPreference -> Unit
                    else -> pref.layoutResource = R.layout.shomer_preference
                }
                pref.isIconSpaceReserved = false
                if (pref.summaryProvider == null && pref.title?.toString() == pref.summary?.toString()) pref.summary = null
                if (pref is androidx.preference.PreferenceGroup) compact(pref)
            }
        }
        preferenceScreen?.let(::compact)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val title = preferenceScreen.title
        (requireActivity() as AppCompatActivity).supportActionBar?.title = title
        (requireActivity() as AppCompatActivity).supportActionBar?.subtitle = null
    }
}