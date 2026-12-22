package com.apexcore.os.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Provides real file system read/write/list/delete capabilities on device storage
 * when All Files Access (MANAGE_EXTERNAL_STORAGE) or storage permission is granted.
 */
object FileWorkspaceManager {

    fun hasStorageAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun buildManageStorageIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun listFiles(path: String): Result<List<String>> = runCatching {
        val dir = File(path)
        if (!dir.exists()) error("Directory does not exist: $path")
        if (!dir.isDirectory) error("Not a directory: $path")
        val children = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name })) ?: emptyList()
        children.take(60).map { file ->
            if (file.isDirectory) "[DIR] ${file.name}/" else "[FILE] ${file.name} (${file.length()} B)"
        }
    }

    fun readFile(path: String, maxChars: Int = 12000): Result<String> = runCatching {
        val file = File(path)
        if (!file.exists() || !file.isFile) error("File not found: $path")
        file.readText().take(maxChars)
    }

    fun writeFile(path: String, content: String): Result<String> = runCatching {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeText(content)
        "Saved ${content.length} chars to $path"
    }

    fun deleteFile(path: String): Result<String> = runCatching {
        val file = File(path)
        if (!file.exists()) error("Path not found: $path")
        val ok = file.deleteRecursively()
        if (!ok) error("Failed to delete: $path")
        "Deleted $path"
    }
}
