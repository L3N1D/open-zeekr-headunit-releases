package com.lenid.zoh.utils

import com.lenid.zoh.utils.SettingsBackupManager.ValueType
import com.lenid.zoh.utils.SettingsBackupManager.ImportData
import com.lenid.zoh.utils.SettingsBackupManager.FORMAT
import com.lenid.zoh.utils.SettingsBackupManager.LEGACY_FORMAT
import com.lenid.zoh.utils.SettingsBackupManager.VERSION
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

internal object SettingsBackupJson {
    private val SUPPORTED_FORMATS = setOf(FORMAT, LEGACY_FORMAT)

    fun exportToJson(
        preferences: Map<String, *>,
        appVersionName: String,
        appVersionCode: Int
    ): String {
        val settingsJson = JSONObject()
        SettingsBackupSchema.keys.forEach { (key, type) ->
            val value = preferences[key] ?: return@forEach
            putExportValue(settingsJson, key, type, value)
        }

        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put(
                "app",
                JSONObject()
                    .put("versionName", appVersionName)
                    .put("versionCode", appVersionCode)
            )
            .put("settings", settingsJson)
            .toString(2)
    }

    fun parseImportJson(json: String): ImportData {
        val root = JSONObject(json)
        if (root.optString("format") !in SUPPORTED_FORMATS) {
            throw IllegalArgumentException("Unsupported settings backup format")
        }
        if (root.optInt("version", VERSION) > VERSION) {
            throw IllegalArgumentException("Unsupported settings backup version")
        }

        val settings = root.optJSONObject("settings")
            ?: throw IllegalArgumentException("Settings backup is missing settings")
        val parsedValues = linkedMapOf<String, Any>()
        var skippedKeys = 0
        val keys = settings.keys()

        while (keys.hasNext()) {
            val key = keys.next()
            val type = SettingsBackupSchema.keys[key]
            if (type == null) {
                skippedKeys++
                continue
            }

            val value = parseImportValue(settings.get(key), type)
            if (value == null) {
                skippedKeys++
            } else {
                parsedValues[key] = value
            }
        }

        return ImportData(parsedValues, skippedKeys)
    }

    private fun putExportValue(settingsJson: JSONObject, key: String, type: ValueType, value: Any) {
        when (type) {
            ValueType.BOOLEAN -> if (value is Boolean) settingsJson.put(key, value)
            ValueType.INT -> if (value is Int) settingsJson.put(key, value)
            ValueType.STRING -> if (value is String) settingsJson.put(key, value)
            ValueType.STRING_SET -> {
                val set = value as? Set<*> ?: return
                val strings = set.mapNotNull { it as? String }
                if (strings.size == set.size) {
                    settingsJson.put(key, JSONArray(strings.sorted()))
                }
            }
        }
    }

    private fun parseImportValue(value: Any, type: ValueType): Any? {
        return when (type) {
            ValueType.BOOLEAN -> value as? Boolean
            ValueType.INT -> parseInt(value)
            ValueType.STRING -> value as? String
            ValueType.STRING_SET -> parseStringSet(value)
        }
    }

    private fun parseInt(value: Any): Int? {
        val longValue = when (value) {
            is Int -> return value
            is Long -> value
            is Short -> value.toLong()
            is Byte -> value.toLong()
            is BigInteger -> if (value.bitLength() <= Int.SIZE_BITS - 1) value.toLong() else return null
            is BigDecimal -> runCatching { value.longValueExact() }.getOrNull() ?: return null
            is Double -> {
                if (value.isNaN() || value.isInfinite() || value % 1.0 != 0.0) return null
                value.toLong()
            }
            is Float -> {
                if (value.isNaN() || value.isInfinite() || value % 1.0f != 0.0f) return null
                value.toLong()
            }
            else -> return null
        }
        return if (longValue in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) longValue.toInt() else null
    }

    private fun parseStringSet(value: Any): Set<String>? {
        val array = value as? JSONArray ?: return null
        val result = sortedSetOf<String>()
        for (index in 0 until array.length()) {
            val item = array.opt(index)
            if (item !is String) return null
            result.add(item)
        }
        return result
    }
}
