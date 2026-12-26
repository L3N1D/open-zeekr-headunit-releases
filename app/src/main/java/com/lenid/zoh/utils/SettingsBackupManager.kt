package com.lenid.zoh.utils

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Environment
import com.lenid.zoh.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SettingsBackupManager {
    const val FORMAT = "open-headunit-settings"
    // Backups exported before the rename used this format id and file name. Keep accepting
    // them so users do not lose access to existing backups after updating.
    const val LEGACY_FORMAT = "headunit-revived-settings"
    const val VERSION = 1
    const val MIME_TYPE = "application/json"
    val DOCUMENT_PICKER_MIME_TYPES = arrayOf(MIME_TYPE)
    val IMPORT_MIME_TYPES = arrayOf(MIME_TYPE, "text/json", "text/plain")

    private val backupFileNamePattern = Regex("""(?:open-headunit|headunit-revived)-settings-\d{8}-\d{6}\.json""")

    data class ImportData(
        val values: Map<String, Any>,
        val skippedKeys: Int
    )

    data class ImportResult(
        val importedKeys: Int,
        val skippedKeys: Int,
        val changedKeys: Set<String>
    )

    data class ResetResult(
        val resetKeys: Int,
        val changedKeys: Set<String>
    )

    internal enum class ValueType {
        BOOLEAN,
        INT,
        STRING,
        STRING_SET
    }

    internal val backupKeys get() = SettingsBackupSchema.keys

    fun defaultFileName(): String {
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return "$FORMAT-$timestamp.json"
    }

    fun exportFromContext(context: Context): String {
        val prefs = context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE)
        return exportToJson(prefs.all, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
    }

    fun exportToJson(preferences: Map<String, *>, appVersionName: String, appVersionCode: Int): String =
        SettingsBackupJson.exportToJson(preferences, appVersionName, appVersionCode)

    fun parseImportJson(json: String): ImportData = SettingsBackupJson.parseImportJson(json)

    fun importFromUri(context: Context, uri: Uri): ImportResult {
        val json = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8).use { reader ->
            reader?.readText()
        } ?: throw IllegalArgumentException("Unable to open settings backup")

        return importFromJson(context, json)
    }

    fun importFromFile(context: Context, file: File): ImportResult {
        return importFromJson(context, file.readText(Charsets.UTF_8))
    }

    fun importFromJson(context: Context, json: String): ImportResult {
        val prefs = context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE)
        val importData = parseImportJson(json)
        val changedKeys = importData.values.filter { (key, value) -> prefs.all[key] != value }.keys

        applyValues(prefs, importData.values)
        syncImportedSettings(context)

        return ImportResult(
            importedKeys = importData.values.size,
            skippedKeys = importData.skippedKeys,
            changedKeys = changedKeys
        )
    }

    fun resetFromContext(context: Context): ResetResult {
        val prefs = context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE)
        val result = resetPreferencesToDefaults(prefs)
        syncImportedSettings(context)
        return result
    }

    fun resetPreferencesToDefaults(prefs: SharedPreferences): ResetResult {
        val existingPreferences = prefs.all
        val changedKeys = backupKeys.keys
            .filter { key -> existingPreferences.containsKey(key) }
            .toCollection(linkedSetOf())

        if (changedKeys.isEmpty()) {
            return ResetResult(resetKeys = 0, changedKeys = emptySet())
        }

        val editor = prefs.edit()
        changedKeys.forEach { key -> editor.remove(key) }
        if (!editor.commit()) {
            throw IllegalStateException("Unable to reset settings")
        }

        return ResetResult(
            resetKeys = changedKeys.size,
            changedKeys = changedKeys
        )
    }

    fun exportToUri(context: Context, uri: Uri) {
        val json = exportFromContext(context)
        val output = context.contentResolver.openOutputStream(uri)
            ?: throw IllegalArgumentException("Unable to open export destination")

        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(json)
        }
    }

    fun exportToLegacyFile(context: Context): File {
        val directory = context.getExternalFilesDir(null) ?: context.cacheDir
        val file = File(directory, defaultFileName())
        return writeBackupFile(file, exportFromContext(context))
    }

    @Suppress("DEPRECATION")
    fun exportToDownloadsFile(context: Context): File {
        val directory = downloadsDirectory()
        val file = File(directory, defaultFileName())
        return writeBackupFile(file, exportFromContext(context))
    }

    @Suppress("DEPRECATION")
    fun downloadsDirectory(): File {
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    }

    fun canAccessDownloadsDirectory(sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        return sdkInt < Build.VERSION_CODES.Q
    }

    fun writeBackupFile(file: File, json: String): File {
        file.parentFile?.mkdirs()
        file.writeText(json, Charsets.UTF_8)
        return file
    }

    fun findBackupFiles(directories: List<File?>): List<File> {
        return directories
            .filterNotNull()
            .distinctBy { it.absolutePath }
            .flatMap { directory ->
                runCatching { directory.listFiles() }.getOrNull()?.filter { file ->
                    file.isFile && backupFileNamePattern.matches(file.name)
                } ?: emptyList()
            }
            .sortedWith(compareByDescending<File> { it.name }.thenByDescending { it.lastModified() })
    }

    fun backupSearchDirectories(appBackupDirectory: File?, cacheDirectory: File?, downloadsDirectory: File?): List<File?> {
        return listOf(appBackupDirectory, downloadsDirectory, cacheDirectory)
    }

    fun requiresProjectionRestart(changedKeys: Set<String>): Boolean {
        return changedKeys.any { it in SettingsBackupSchema.projectionRestartKeys }
    }

    private fun applyValues(prefs: SharedPreferences, values: Map<String, Any>) {
        val editor = prefs.edit()
        values.forEach { (key, value) ->
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.mapNotNull { it as? String }.toSet())
            }
        }
        if (!editor.commit()) {
            throw IllegalStateException("Unable to save imported settings")
        }
    }

    private fun syncImportedSettings(context: Context) {
        val settings = Settings(context)
        Settings.syncAutoStartOnBootToDeviceStorage(context, settings.autoStartOnBoot)
        Settings.syncAutoStartOnScreenOnToDeviceStorage(context, settings.autoStartOnScreenOn)
        Settings.syncAutoStartOnUsbToDeviceStorage(context, settings.autoStartOnUsb)
        Settings.syncAutoStartOnWifiToDeviceStorage(context, settings.autoStartOnWifi)
        Settings.syncAutoStartWifiSsidToDeviceStorage(context, settings.autoStartWifiSsid)
        Settings.syncListenForUsbDevicesToDeviceStorage(context, settings.listenForUsbDevices)
        Settings.syncAutoStartBtMacsToDeviceStorage(context, settings.autoStartBluetoothDeviceMacs)
        Settings.syncUsbBlacklistToDeviceStorage(context, settings.usbBlacklist)
        Settings.setUsbAttachedActivityEnabled(context, settings.listenForUsbDevices)
        AppThemeManager.reapply(context, settings)
    }
}
