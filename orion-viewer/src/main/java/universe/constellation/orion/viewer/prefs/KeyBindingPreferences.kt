package universe.constellation.orion.viewer.prefs

import android.content.SharedPreferences

class KeyBindingPreferences(pref: SharedPreferences) : PreferenceWrapper(pref) {
    override fun getInt(key: String, defaultValue: Int): Int = prefs.readActionSlot(key, defaultValue)
}