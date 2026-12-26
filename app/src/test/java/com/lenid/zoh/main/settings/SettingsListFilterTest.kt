package com.lenid.zoh.main.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SettingsListFilterTest {
    private val general = SettingItem.CategoryHeader("general", 1)
    private val wireless = SettingItem.CategoryHeader("wirelessConnection", 2)
    private val usb = SettingItem.SettingEntry("useLibusb", 3, "включён") {}
    private val network = SettingItem.SettingEntry("network", 4, "подключено", searchKeywords = "hotspot") {}
    private val save = SettingItem.ActionButton("bottomSaveButton", 5) {}
    private val items = listOf(general, usb, wireless, network, save)
    private fun filter(wifi: Boolean, usb: Boolean) = SettingsListFilter(wifi, usb) { id ->
        listOf("", "Общие", "Беспроводное подключение", "USB", "Сеть", "Сохранить")[id]
    }

    @Test fun sectionPreservesOriginalRowsAndSaveAction() {
        val rows = filter(wifi = true, usb = true).rows(items, "general", "")
        assertEquals(listOf(general, usb, save), rows)
        assertSame(usb, rows[1])
        assertSame(save, rows.last())
    }

    @Test fun searchMatchesLocalizedSectionAndAdditionalKeywords() {
        val filter = filter(wifi = true, usb = true)
        val expected = listOf(wireless, network, save)
        assertEquals(expected, filter.rows(items, null, "БЕСПРОВОДНОЕ"))
        assertEquals(expected, filter.rows(items, null, "HOTSPOT"))
    }

    @Test fun connectionFilterAlsoAppliesDuringSearchAndKeepsSaveLast() {
        val usbOnly = filter(wifi = false, usb = true)
        assertEquals(listOf(save), usbOnly.rows(items, null, "Сеть"))
        assertEquals(listOf(general), usbOnly.visibleCategories(items.dropLast(1)))
        assertEquals(listOf(wireless), filter(wifi = true, usb = false).visibleCategories(items))
    }
}
