package universe.constellation.orion.viewer.prefs

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import androidx.preference.SeekBarPreference

class IntListPreferenceWithIcons @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ListPreferenceWithIcons(context, attrs) {
    private var configuredDefault = context.preferenceXmlStringDefault(attrs)

    override fun setDefaultValue(defaultValue: Any?) {
        super.setDefaultValue(defaultValue)
        configuredDefault = defaultValue as? String
    }

    override fun onSetInitialValue(defaultValue: Any?) {
        if (!showExistingIntWithoutWriting(configuredDefault?.toInt() ?: 0) { value = it.toString() }) {
            super.onSetInitialValue(defaultValue)
        }
    }

    override fun getPersistedInt(defaultReturnValue: Int): Int = try {
        super.getPersistedInt(defaultReturnValue)
    } catch (failure: ClassCastException) {
        if (preferenceDataStore != null) throw failure
        defaultReturnValue
    }

    override fun persistString(value: String): Boolean {
        return super.persistInt(value.toInt())
    }

    override fun getPersistedString(defaultReturnValue: String?): String {
        return getPersistedInt(defaultReturnValue?.toInt() ?: 0).toString()
    }
}

internal fun Preference.showExistingIntWithoutWriting(defaultValue: Int, display: (Int) -> Unit): Boolean {
    val store = sharedPreferences ?: return false
    val name = key ?: return false
    if (!isPersistent || !store.contains(name)) return false
    val stored = try {
        store.getInt(name, defaultValue)
    } catch (_: ClassCastException) {
        defaultValue
    }
    isPersistent = false
    try {
        display(stored)
    } finally {
        isPersistent = true
    }
    return true
}

class StoredIntSeekBarPreference(context: Context) : SeekBarPreference(context) {
    private var configuredDefault = 0

    override fun setDefaultValue(defaultValue: Any?) {
        super.setDefaultValue(defaultValue)
        configuredDefault = defaultValue as? Int ?: 0
    }

    override fun onSetInitialValue(defaultValue: Any?) {
        if (!showExistingIntWithoutWriting(configuredDefault) { value = it }) {
            super.onSetInitialValue(defaultValue)
        }
    }

    override fun getPersistedInt(defaultReturnValue: Int): Int = try {
        super.getPersistedInt(defaultReturnValue)
    } catch (failure: ClassCastException) {
        if (preferenceDataStore != null) throw failure
        defaultReturnValue
    }
}