package com.limelight.preferences

import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import com.limelight.R
import java.util.IdentityHashMap
import java.util.Locale

// Keep search vocabulary separate from the setting labels and their navigation hierarchy.
private val searchAliasResources = mapOf(
    "background_source" to R.array.settings_search_alias_wallpaper,
    "checkbox_gamepad_motion_sensors" to R.array.settings_search_alias_motion,
    "checkbox_gamepad_motion_fallback" to R.array.settings_search_alias_motion,
    "checkbox_remote_ime_auto_show" to R.array.settings_search_alias_on_screen_keyboard,
    "checkbox_touch_keyboard_auto_invoke" to R.array.settings_search_alias_on_screen_keyboard,
    "checkbox_enable_keyboard_toggle_in_native_touch" to R.array.settings_search_alias_on_screen_keyboard,
    "list_native_mouse_mode_preset" to R.array.settings_search_alias_pointer,
    "seekbar_hardware_touchpad_pointer_speed" to R.array.settings_search_alias_pointer_speed,
    PreferenceConfiguration.DESKTOP_MOUSE_SPEED_PREF_STRING to R.array.settings_search_alias_pointer_speed,
    "pointer_velocity_factor" to R.array.settings_search_alias_pointer_speed,
    PreferenceConfiguration.BITRATE_PREF_STRING to R.array.settings_search_alias_bitrate,
    "checkbox_adaptive_bitrate" to R.array.settings_search_alias_bitrate,
    "list_abr_mode" to R.array.settings_search_alias_bitrate,
    "list_resolution" to R.array.settings_search_alias_resolution,
    "use_external_display" to R.array.settings_search_alias_external_display,
    "list_game_rumble_mode" to R.array.settings_search_alias_vibration,
    "seekbar_vibrate_fallback_strength" to R.array.settings_search_alias_vibration,
    "checkbox_audio_vibration" to R.array.settings_search_alias_vibration,
    "list_audio_vibration_mode" to R.array.settings_search_alias_vibration,
    "list_audio_vibration_scene" to R.array.settings_search_alias_vibration,
    "seekbar_audio_vibration_strength" to R.array.settings_search_alias_vibration,
    "checkbox_clipboard_sync_text" to R.array.settings_search_alias_clipboard,
    "checkbox_clipboard_sync_image" to R.array.settings_search_alias_clipboard,
    "list_audio_config" to R.array.settings_search_alias_speakers,
    "checkbox_framegen_enabled" to R.array.settings_search_alias_frame_generation,
    "checkbox_multi_controller" to R.array.settings_search_alias_multi_controller,
    "checkbox_enable_perf_overlay" to R.array.settings_search_alias_performance_overlay,
)

/** Coordinates runtime eligibility with temporary search filtering. */
internal class SettingsVisibilityController(
    private val screenProvider: () -> PreferenceScreen?,
    private val onCategoryEligibilityChanged: () -> Unit,
    private val onSearchResultClick: (PreferenceScreen, Preference, String) -> Unit,
) {
    private var filtering = false
    private val runtimeVisibility = IdentityHashMap<Preference, Boolean>()
    private val originalOrder = IdentityHashMap<Preference, Int>()
    private var activeQuery = ""
    private data class SearchResult(
        val parent: PreferenceCategory,
        val screen: PreferenceScreen,
        val target: Preference,
        val ancestors: List<PreferenceGroup>,
        val row: Preference,
    )
    private val searchResults = ArrayList<SearchResult>()

    fun isRuntimeVisible(preference: Preference): Boolean =
        runtimeVisibility[preference] ?: preference.isVisible

    /** 搜索中看过滤结果，否则看运行时资格。侧栏分类用这个。 */
    fun isListed(preference: Preference): Boolean =
        if (isSearching()) preference.isVisible else isRuntimeVisible(preference)

    fun isSearching(): Boolean = activeQuery.trim().isNotEmpty()

    fun refreshSearch() = applySearch(activeQuery)

    /** Find a matching setting when opening a screen that also matched directly. */
    fun matchingDescendant(screen: PreferenceScreen): Preference? {
        val query = activeQuery.trim().lowercase(Locale.ROOT)
        if (query.isEmpty()) return null
        return matchingDescendant(screen, query)
    }

    private fun matchingDescendant(group: PreferenceGroup, query: String): Preference? {
        for (index in 0 until group.preferenceCount) {
            val child = group.getPreference(index)
            if (!isRuntimeVisible(child)) continue
            if (child is PreferenceGroup) {
                if (containsQuery(child.title, query)) firstVisibleLeaf(child)?.let { return it }
                matchingDescendant(child, query)?.let { return it }
            } else if (matchesDirectly(child, query)) {
                return child
            }
        }
        return null
    }

    /** 标题没命中、但下拉文案命中时，返回用户能看到的选项名。 */
    fun matchedDropdownLabels(preference: Preference): List<String> {
        val query = activeQuery.trim().lowercase(Locale.ROOT)
        if (query.isEmpty() || containsQuery(preference.title, query)) return emptyList()
        return dropdownLabels(preference)
            .map { it.toString() }
            .filter { containsQuery(it, query) }
            .distinct()
    }

    fun setRuntimeVisible(preference: Preference?, visible: Boolean) {
        preference ?: return
        if (runtimeVisibility.containsKey(preference)) {
            runtimeVisibility[preference] = visible
            applySearch(activeQuery)
        } else {
            preference.isVisible = visible
            if (filtering) applySearch(activeQuery)
        }
        if (preference is PreferenceCategory) onCategoryEligibilityChanged()
    }

    /** Returns true when a new query puts the language row at the top of the list. */
    fun applySearch(query: String): Boolean {
        val screen = screenProvider() ?: return false
        val queryChanged = activeQuery != query
        activeQuery = query
        val normalizedQuery = query.trim().lowercase(Locale.ROOT)
        val isSearching = normalizedQuery.isNotEmpty()

        if (isSearching && !filtering) createSearchResults(screen)
        if (!isSearching && filtering) removeSearchResults()

        for (index in 0 until screen.preferenceCount) {
            val category = screen.getPreference(index) as? PreferenceCategory ?: continue
            if (isSearching && !filtering) {
                runtimeVisibility[category] = category.isVisible
                for (childIndex in 0 until category.preferenceCount) {
                    val child = category.getPreference(childIndex)
                    if (searchResults.any { it.row === child }) continue
                    runtimeVisibility[child] = child.isVisible
                }
            }

            if (!isSearching) {
                category.isVisible = runtimeVisibility[category] ?: category.isVisible
                for (childIndex in 0 until category.preferenceCount) {
                    val child = category.getPreference(childIndex)
                    child.isVisible = runtimeVisibility[child] ?: child.isVisible
                }
                continue
            }

            val categoryEligible = isRuntimeVisible(category)
            val categoryMatches = categoryEligible && matchesDirectly(category, normalizedQuery)
            var anyChildMatches = false
            for (childIndex in 0 until category.preferenceCount) {
                val child = category.getPreference(childIndex)
                val result = searchResults.firstOrNull { it.row === child }
                val childVisible = if (result != null) {
                    val labels = matchedDropdownLabels(result.target)
                    val breadcrumb = (listOf(result.screen) + result.ancestors)
                        .mapNotNull { it.title?.toString()?.takeIf { title -> title.isNotBlank() } }
                        .joinToString(" › ")
                    val summary = if (labels.isEmpty()) breadcrumb else {
                        val context = result.row.context
                        val separator = context.getString(com.limelight.R.string.settings_search_match_separator)
                        val note = context.getString(com.limelight.R.string.settings_search_contains, labels.joinToString(separator))
                        "$breadcrumb · $note"
                    }
                    if (result.row.summary?.toString() != summary) result.row.summary = summary
                    categoryEligible && isRuntimeVisible(result.screen) &&
                        result.ancestors.all(::isRuntimeVisible) && isRuntimeVisible(result.target) &&
                        (matchesDirectly(result.target, normalizedQuery) || result.ancestors.any {
                            containsQuery(it.title, normalizedQuery)
                        })
                } else {
                    categoryEligible && isRuntimeVisible(child) &&
                        (categoryMatches || matchesDirectly(child, normalizedQuery))
                }
                child.isVisible = childVisible
                anyChildMatches = anyChildMatches || childVisible
            }
            category.isVisible = categoryMatches || anyChildMatches
        }

        val language = if (isSearching) screen.findPreference<LanguagePreference>(PreferenceConfiguration.LANGUAGE_PREF_STRING) else null
        if (language != null && language.isVisible && language.parent?.isVisible == true &&
            language.matchesLanguageQuery(normalizedQuery, exact = true)) {
            // Keep the real, clickable row first, along with its category header.
            for (item in listOfNotNull(language.parent, language)) {
                originalOrder.getOrPut(item) { item.order }
                item.order = -1
            }
        } else {
            originalOrder.forEach { (item, order) -> item.order = order }
            originalOrder.clear()
        }

        if (!isSearching) {
            runtimeVisibility.clear()
        }
        filtering = isSearching
        onCategoryEligibilityChanged()
        return queryChanged && originalOrder.isNotEmpty()
    }

    private fun firstVisibleLeaf(group: PreferenceGroup): Preference? {
        for (index in 0 until group.preferenceCount) {
            val child = group.getPreference(index)
            if (!isRuntimeVisible(child)) continue
            if (child is PreferenceGroup) firstVisibleLeaf(child)?.let { return it }
            else return child
        }
        return null
    }

    private fun matchesDirectly(preference: Preference, query: String): Boolean =
        containsQuery(preference.title, query) ||
            containsQuery(preference.summary, query) ||
            preference.key?.lowercase(Locale.ROOT)?.contains(query) == true ||
            (preference is LanguagePreference && preference.matchesLanguageQuery(query, exact = false)) ||
            dropdownLabels(preference).any { containsQuery(it, query) } ||
            matchesAlias(preference, query)

    private fun matchesAlias(preference: Preference, query: String): Boolean {
        val key = preference.key ?: return false
        val aliases = searchAliasResources[key] ?: return false
        return preference.context.resources.getStringArray(aliases).any { containsQuery(it, query) }
    }

    /** Search rows are navigation-only proxies; the real preferences remain in their screen. */
    private fun createSearchResults(root: PreferenceScreen) {
        fun addChildren(category: PreferenceCategory, screen: PreferenceScreen,
                        group: PreferenceGroup, ancestors: List<PreferenceGroup>) {
            for (index in 0 until group.preferenceCount) {
                val child = group.getPreference(index)
                if (child is PreferenceGroup) {
                    addChildren(category, screen, child, ancestors + child)
                } else {
                    val screenKey = screen.key ?: continue
                    val childKey = child.key ?: continue
                    val row = Preference(category.context).apply {
                        key = "settings.search.result.$screenKey.$childKey"
                        title = child.title
                        summary = screen.title
                        isPersistent = false
                        isIconSpaceReserved = false
                        layoutResource = com.limelight.R.layout.preference_material_compact
                        widgetLayoutResource = com.limelight.R.layout.preference_widget_navigation
                        order = screen.order
                        isVisible = false
                        setOnPreferenceClickListener {
                            onSearchResultClick(screen, child, key)
                            true
                        }
                    }
                    searchResults.add(SearchResult(category, screen, child, ancestors, row))
                }
            }
        }
        for (index in 0 until root.preferenceCount) {
            val category = root.getPreference(index) as? PreferenceCategory ?: continue
            for (childIndex in 0 until category.preferenceCount) {
                val screen = category.getPreference(childIndex) as? PreferenceScreen ?: continue
                addChildren(category, screen, screen, emptyList())
            }
        }
        searchResults.forEach { it.parent.addPreference(it.row) }
    }

    private fun removeSearchResults() {
        searchResults.forEach { it.parent.removePreference(it.row) }
        searchResults.clear()
    }

    /** 只匹配用户在下拉里看到的文案，不匹配内部 entryValues。 */
    private fun dropdownLabels(preference: Preference): Array<out CharSequence> = when (preference) {
        is DisplayChoicePreference -> preference.searchLabels.toTypedArray()
        is ListPreference -> preference.entries
        is MultiSelectListPreference -> preference.entries
        else -> null
    } ?: emptyArray()

    private fun containsQuery(text: CharSequence?, query: String): Boolean =
        text?.toString()?.lowercase(Locale.ROOT)?.replace('×', 'x')
            ?.contains(query.replace('×', 'x')) == true
}
