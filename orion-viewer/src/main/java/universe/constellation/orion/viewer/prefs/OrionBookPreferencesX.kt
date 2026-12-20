package universe.constellation.orion.viewer.prefs

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.os.Bundle
import android.text.InputType
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.SeekBarPreference
import universe.constellation.orion.viewer.PageNumbering
import universe.constellation.orion.viewer.OrionBaseActivity
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.R.array.*
import universe.constellation.orion.viewer.R.string.*
import universe.constellation.orion.viewer.android.DSLPreferenceFragment
import universe.constellation.orion.viewer.prefs.BookPreferenceKeyX.*
import universe.constellation.orion.viewer.prefs.GlobalOptions.Companion.DEFAULT_DICTIONARY


class OrionBookPreferencesActivityX : OrionBaseActivity() {
    private val ownerToken by lazy { intent.getStringExtra(BOOK_OPTIONS_TOKEN) }

    internal fun resolveBookOptions(): BookOptionsOwner? {
        val token = ownerToken ?: return null
        return (applicationContext as OrionApplication).viewActivity?.resolveBookPreferences(token)
    }

    companion object {
        const val BOOK_OPTIONS_TOKEN = "book_options_token"
    }

    override fun onResume() {
        super.onResume()
        if (resolveBookOptions() == null) finish()
    }

    @SuppressLint("MissingSuperCall")
    override fun onCreate(savedInstanceState: Bundle?) {
        onOrionCreate(savedInstanceState, R.layout.activity_with_fragment, true, true)
        if (resolveBookOptions() == null) {
            finish()
            return
        }
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings_container, OrionBookPreferencesFragment())
                .commit()
        }
    }
}

class OrionBookPreferencesFragment : DSLPreferenceFragment() {

    private var globalPreferenceSource: SharedPreferences? = null
    private val onSharedPreferenceChangeListener: OnSharedPreferenceChangeListener =
        OnSharedPreferenceChangeListener { preference, key ->
            if (preference == null || preference !== globalPreferenceSource || key == null) {
                return@OnSharedPreferenceChangeListener
            }
            val context = context ?: return@OnSharedPreferenceChangeListener
            if (key !in BookPreferenceKeyX.key2Operation) return@OnSharedPreferenceChangeListener
            val value = preference.all[key]
            // Only a value matching a displayed global option can be forwarded to the current book.
            // A removed or wrongly typed setting is not a deliberate replacement for a book value.
            when (findPreference<Preference>(key)) {
                is SeekBarPreference, is IntListPreferenceWithIcons ->
                    createDataStore(context).putInt(key, value as? Int ?: return@OnSharedPreferenceChangeListener)
                is ListPreference ->
                    createDataStore(context).putString(key, value as? String ?: return@OnSharedPreferenceChangeListener)
                else -> Unit
            }
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val isGeneral = requireActivity() is OrionPreferenceActivityX

        if (!isGeneral) {
            val activity = requireActivity() as? OrionBookPreferencesActivityX
            preferenceManager.preferenceDataStore = createOwnedBookDataStore(requireContext()) { activity?.resolveBookOptions() }
        }

        rootScreen(requireContext(), isGeneral) {
            this.isIconSpaceReserved = false
            bookPreferences(this, isGeneral)
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        val next = if (requireActivity() is OrionPreferenceActivityX) preferenceManager.sharedPreferences else null
        if (globalPreferenceSource !== next) {
            globalPreferenceSource?.unregisterOnSharedPreferenceChangeListener(onSharedPreferenceChangeListener)
            globalPreferenceSource = next
            next?.registerOnSharedPreferenceChangeListener(onSharedPreferenceChangeListener)
        }
    }

    override fun onDestroyView() {
        val previous = globalPreferenceSource
        globalPreferenceSource = null
        previous?.unregisterOnSharedPreferenceChangeListener(onSharedPreferenceChangeListener)
        super.onDestroyView()
    }

    companion object {
        /**
         * The book stores [PageNumbering.offset], but the user is asked for the number printed on
         * the page being read: no arithmetic, and it stays right for scanned spreads.
         */
        private fun DSLPreferenceFragment.pageNumberingPreferences(group: PreferenceGroup) {
            val activity = requireActivity() as? OrionBookPreferencesActivityX ?: return
            val owner = activity.resolveBookOptions() ?: return
            val store = createOwnedBookDataStore(requireContext(), activity::resolveBookOptions)

            fun docPage() = if (owner.isCurrent()) owner.controller.currentPage else owner.info.pageNumber
            var editedPage = docPage()
            fun numbering(pagesPerSheet: Int = store.getInt(PAGES_PER_SHEET.prefKey, 1)) =
                PageNumbering(store.getInt(LOGICAL_PAGE_OFFSET.prefKey, 0), pagesPerSheet)
            fun plainNumber(docPage: Int, value: PageNumbering): Long =
                docPage.toLong() * (if (value.isSpread) 2L else 1L) + 1L
            val intRange = Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
            fun checkedOffset(candidate: Long, value: PageNumbering, pageCount: Int): Int? {
                if (pageCount <= 0 || candidate !in intRange) return null
                val lastPlain = plainNumber(pageCount - 1, value) + (if (value.isSpread) 1L else 0L)
                if (1L + candidate !in intRange || lastPlain + candidate !in intRange) return null
                // Roman labels derive from an unshifted Int even when their stored number is <= 0.
                if (minOf(lastPlain, -candidate) > Int.MAX_VALUE.toLong()) return null
                return candidate.toInt()
            }

            fun rejectNumbering(): Boolean {
                activity.showFastMessage(pref_book_page_numbering_out_of_range)
                return false
            }

            fun refreshNumberingSummary() {
                //setting the provider is the public way to make the preference re-read it
                findPreference<EditTextPreference>(LOGICAL_PAGE_OFFSET.prefKey)?.let { it.summaryProvider = it.summaryProvider }
            }

            with(group) {
                list {
                    key = PAGES_PER_SHEET.prefKey
                    title = pref_book_pages_per_sheet.stringRes
                    summary = pref_book_pages_per_sheet_desc.stringRes
                    dialogTitle = pref_book_pages_per_sheet.stringRes
                    setDefaultValue("1")

                    entries = arrayOf(pref_book_pages_per_sheet_one.stringRes, pref_book_pages_per_sheet_two.stringRes)
                    entryValues = arrayOf("1", "2")

                    setOnPreferenceChangeListener { _, newValue ->
                        if (!owner.isCurrent()) return@setOnPreferenceChangeListener false
                        val old = numbering()
                        val new = numbering((newValue as String).toInt())
                        if (old.isSpread != new.isSpread) {
                            val page = docPage()
                            val pageCount = owner.controller.pageCount
                            if (page !in 0 until pageCount) return@setOnPreferenceChangeListener rejectNumbering()
                            val candidate = if (old.offset == 0) {
                                0L
                            } else {
                                // Preserve the leading label without reusing a wrapped legacy value.
                                val printed = plainNumber(page, old) + old.offset.toLong()
                                if (printed !in intRange) return@setOnPreferenceChangeListener rejectNumbering()
                                printed - plainNumber(page, new)
                            }
                            val offset = checkedOffset(candidate, new, pageCount)
                                ?: return@setOnPreferenceChangeListener rejectNumbering()
                            if (old.offset != 0) store.putInt(LOGICAL_PAGE_OFFSET.prefKey, offset)
                        }
                        //the new value is stored after the listener
                        view?.post { if (owner.isCurrent()) refreshNumberingSummary() }
                        true
                    }
                }

                preference(EditTextPreference(context)) {
                    key = LOGICAL_PAGE_OFFSET.prefKey
                    //the field takes a printed page number, the offset behind it is stored by the listener
                    isPersistent = false
                    title = pref_book_page_numbering.stringRes
                    dialogTitle = pref_book_page_numbering.stringRes
                    dialogMessage = pref_book_page_numbering_message.stringRes
                    summaryProvider = Preference.SummaryProvider<EditTextPreference> {
                        getString(pref_book_page_numbering_desc, numbering().sheetLabel(docPage()), docPage() + 1)
                    }

                    setOnBindEditTextListener { editText ->
                        editedPage = docPage()
                        editText.inputType = InputType.TYPE_CLASS_NUMBER
                        editText.setText(numbering().firstOn(editedPage).takeIf { it >= 1 }?.toString() ?: "")
                        editText.selectAll()
                    }

                    setOnPreferenceChangeListener { _, newValue ->
                        if (!owner.isCurrent()) return@setOnPreferenceChangeListener false
                        val text = (newValue as String).trim()
                        val value = numbering()
                        val pageCount = owner.controller.pageCount
                        val candidate = if (text.isEmpty()) {
                            0L
                        } else {
                            val printed = text.toIntOrNull() ?: return@setOnPreferenceChangeListener rejectNumbering()
                            if (editedPage !in 0 until pageCount) return@setOnPreferenceChangeListener rejectNumbering()
                            printed.toLong() - plainNumber(editedPage, value)
                        }
                        val offset = checkedOffset(candidate, value, pageCount)
                            ?: return@setOnPreferenceChangeListener rejectNumbering()
                        store.putInt(LOGICAL_PAGE_OFFSET.prefKey, offset)
                        refreshNumberingSummary()
                        false
                    }
                }
            }
        }

        fun DSLPreferenceFragment.bookPreferences(preferenceScreen: PreferenceScreen, isGeneral: Boolean) {

            preferenceScreen.category {
                isIconSpaceReserved = false //TODO

                list {
                    key = DICTIONARY.prefKey
                    title = pref_dictionary.stringRes
                    summary = pref_dictionary_desc.stringRes
                    dialogTitle = pref_dictionary.stringRes

                    if (!isGeneral) {
                        setDefaultValue("DEFAULT")
                        entries = arrayOf("DEFAULT", *dictionaries_desc.stringArray)
                        entryValues = arrayOf("DEFAULT", *dictionaries.stringArray)
                    } else {
                        setDefaultValue(DEFAULT_DICTIONARY)
                        entries = dictionaries_desc.stringArray
                        entryValues = dictionaries.stringArray
                    }
                }

                //preference<OrionListPreference> {
                list {
                    key = SCREEN_ORIENTATION.prefKey
                    title = pref_screen_orientation.stringRes
                    summary = if (!isGeneral) pref_book_screen_orientation_desc.stringRes else pref_screen_orientation_desc.stringRes
                    dialogTitle = pref_screen_orientation.stringRes
                    setDefaultValue("DEFAULT")

                    screen_orientation_full_desc.stringArray.let {
                        if (!isGeneral) {
                            it[0] = orientation_default_rotation.stringRes
                        }
                        entries = it
                    }
                    entryValues = screen_orientation_full.stringArray
                }

                if (isGeneral) {
                    //preference<OrionListPreference> {
                    list {
                        key = ZOOM.prefKey
                        title = pref_bookDefaultZoom.stringRes
                        summary = pref_bookDefaultZoom_desc.stringRes
                        dialogTitle = pref_bookDefaultZoom.stringRes
                        setDefaultValue("0")

                        entries = default_zoom_option_desc.stringArray
                        entryValues = default_zoom_option.stringArray
                    }
                }

                intListWithIcons {
                    key = PAGE_LAYOUT.prefKey
                    title = pref_page_layout.stringRes
                    summary = pref_page_layout.stringRes
                    dialogTitle = pref_page_layout.stringRes
                    setDefaultValue("0")

                    entries = arrayOf("", "", "")
                    entryValues = arrayOf("0", "1", "2")
                    iconsRes = intArrayOf(R.drawable.navigation1, R.drawable.navigation2, R.drawable.navigation3)
                }

//                preference<OrionListPreference> {
                list {
                    key = WALK_ORDER.prefKey
                    title = pref_walk_order.stringRes
                    summary = pref_walk_order_desc.stringRes
                    dialogTitle = pref_walk_order.stringRes
                    setDefaultValue(ABCD.stringRes)
                    setDialogIcon(R.drawable.walk_order)

                    entries = walk_orders_desc.stringArray
                    entryValues = walk_orders.stringArray
                }

                list {
                    key = COLOR_MODE.prefKey
                    title = pref_color_mode.stringRes
                    summary = pref_color_mode_desc.stringRes
                    dialogTitle = pref_color_mode.stringRes
                    setDefaultValue("CM_NORMAL")

                    entries = color_mode_desc.stringArray
                    entryValues = color_mode.stringArray
                }

                list {
                    key = CONTRAST.prefKey
                    title = pref_book_contrast.stringRes
                    summary = pref_book_contrast_desc.stringRes

                    val values = Array(17) { index ->
                        when {
                            index <= 5 -> 10 + index * 15
                            index <= 12 -> 100 + (index - 6) * 50
                            else -> 500 + (index - 12) * 100
                        }.toString()
                    }

                    entries = values
                    entryValues = values
                    setDefaultValue("100")
                }

                if (!isGeneral) {
                    //preference<SeekBarPreference> {
                    seekBar {
                        //isCurrentBookOption = !isGeneral
                        key = THRESHOLD.prefKey
                        title = pref_book_threshold.stringRes
                        summary = pref_book_threshold_desc.stringRes
                        showSeekBarValue = true

                        min = 1
                        max = 255
                        setDefaultValue(255)
                    }
                }
            }

            if (isGeneral) {
                preferenceScreen.category {
                    title = pref_default_crop.stringRes
                    isIconSpaceReserved = false

                    listOf(
                        GlobalOptions.DEFAULT_CROP_LEFT to crop_left,
                        GlobalOptions.DEFAULT_CROP_RIGHT to crop_right,
                        GlobalOptions.DEFAULT_CROP_TOP to crop_top,
                        GlobalOptions.DEFAULT_CROP_BOTTOM to crop_bottom,
                    ).forEach { (cropKey, name) ->
                        seekBar {
                            key = cropKey
                            title = name.stringRes
                            showSeekBarValue = true
                            min = 0
                            max = GlobalOptions.DEFAULT_CROP_MAX
                            setDefaultValue(0)
                        }
                    }
                }
            }

            if (!isGeneral) {
                preferenceScreen.category {
                    title = pref_book_logical_pages.stringRes
                    isIconSpaceReserved = false

                    pageNumberingPreferences(this)
                }
            }
        }
    }
}


