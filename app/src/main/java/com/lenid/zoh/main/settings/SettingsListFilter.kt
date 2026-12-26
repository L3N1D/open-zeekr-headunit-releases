package com.lenid.zoh.main.settings

import com.lenid.zoh.R

internal class SettingsListFilter(
    private val showWifi: Boolean,
    private val showUsb: Boolean,
    private val getString: (Int) -> String
) {
    fun visibleCategories(items: List<SettingItem>): List<SettingItem.CategoryHeader> {
        val headers = mutableListOf<SettingItem.CategoryHeader>()
        var header: SettingItem.CategoryHeader? = null
        for (item in items) {
            if (item is SettingItem.CategoryHeader) {
                header = item
            } else if (header != null && headers.lastOrNull() !== header && isVisible(item, header.stableId)) {
                headers.add(header)
            }
        }
        return headers
    }

    /** Keep callbacks on the original rows. Emit a header only once its first matching row survives. */
    fun rows(items: List<SettingItem>, section: String?, query: String): List<SettingItem> = buildList {
        var header: SettingItem.CategoryHeader? = null
        var pendingHeader: SettingItem.CategoryHeader? = null
        var headerMatches = false
        var save: SettingItem.ActionButton? = null
        for (item in items) {
            if (item is SettingItem.CategoryHeader) {
                header = item
                pendingHeader = item
                headerMatches = query.isNotEmpty() && getString(item.titleResId).contains(query, ignoreCase = true)
                continue
            }
            if (item is SettingItem.ActionButton && item.stableId == "bottomSaveButton") {
                save = item
                continue
            }
            if (section != null && header?.stableId != section) continue
            if (!isVisible(item, header?.stableId)) continue
            if (query.isNotEmpty() && !headerMatches && !searchableText(item).contains(query, ignoreCase = true)) continue
            pendingHeader?.let { add(it); pendingHeader = null }
            add(item)
        }
        save?.let { add(it) }
    }

    private fun isVisible(item: SettingItem, section: String?): Boolean = when {
        item is SettingItem.ActionButton && item.stableId == "bottomSaveButton" -> true
        section == "wirelessConnection" -> showWifi
        item.stableId == "useLibusb" -> showUsb
        else -> true
    }

    private fun searchableText(item: SettingItem): String = when (item) {
        is SettingItem.SettingEntry ->
            "${item.nameOverride ?: getString(item.nameResId)} ${item.value} ${item.searchKeywords ?: ""}"
        is SettingItem.ToggleSettingEntry ->
            "${item.nameOverride ?: getString(item.nameResId)} ${item.descriptionResId?.let(getString).orEmpty()} ${item.searchKeywords ?: ""}"
        is SettingItem.StreamSettingEntry ->
            "${getString(item.nameResId)} ${item.value} ${item.descriptionResId?.let(getString).orEmpty()} ${item.searchKeywords ?: ""}"
        is SettingItem.SliderSettingEntry ->
            "${getString(item.nameResId)} ${item.value}"
        is SettingItem.SegmentedButtonSettingEntry ->
            "${getString(item.nameResId)} ${item.options.joinToString(" ")}"
        is SettingItem.InfoBanner -> item.text ?: getString(item.textResId)
        is SettingItem.ActionButton -> getString(item.textResId)
        is SettingItem.UpdatePanelEntry -> "${getString(R.string.version)} ${getString(R.string.check_for_updates)} ${getString(R.string.update_send_reports)}"
        is SettingItem.CategoryHeader -> getString(item.titleResId)
    }
}
