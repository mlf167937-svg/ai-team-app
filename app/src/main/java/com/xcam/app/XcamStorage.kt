package com.xcam.app

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File

/** Scoped-storage aware XCAM root. A user-selected SAF tree is persisted; private fallback is retained. */
object XcamStorage {
    const val PREF_TREE_URI = "xcam_storage_tree_uri"
    const val CONFIG_VERSION = 1

    fun onTreeSelected(context: Context, uri: Uri, flags: Int) {
        val selected = DocumentFile.fromTreeUri(context, uri) ?: error("Folder SAF tidak dapat dibuka")
        require(selected.canWrite()) { "Folder yang dipilih tidak memiliki izin tulis" }
        val root = if (selected.name.equals("XCAM", ignoreCase = true)) selected
            else selected.findFile("XCAM") ?: selected.createDirectory("XCAM") ?: error("Tidak dapat membuat folder XCAM di lokasi yang dipilih")
        require(root.isDirectory && root.canWrite()) { "XCAM yang dipilih bukan folder yang dapat ditulis" }
        listOf("photos", "videos", "shaders", "config").forEach { name ->
            val existing = root.findFile(name)
            if (existing == null) check(root.createDirectory(name) != null) { "Tidak dapat membuat folder $name" }
            else require(existing.isDirectory) { "Nama $name sudah dipakai oleh file, bukan folder" }
        }
        val permissionFlags = flags and (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        context.contentResolver.takePersistableUriPermission(uri, permissionFlags)
        context.getSharedPreferences("xcam", Context.MODE_PRIVATE).edit()
            .putString(PREF_TREE_URI, uri.toString()).apply()
    }

    fun selectedRoot(context: Context): DocumentFile? {
        val raw = context.getSharedPreferences("xcam", Context.MODE_PRIVATE).getString(PREF_TREE_URI, null) ?: return null
        return try {
            val selected = DocumentFile.fromTreeUri(context, Uri.parse(raw))?.takeIf { it.canWrite() } ?: return null
            if (selected.name.equals("XCAM", ignoreCase = true)) selected else selected.findFile("XCAM")?.takeIf { it.canWrite() }
        } catch (_: Exception) { null }
    }

    fun folderStatus(context: Context): String {
        val root = selectedRoot(context) ?: return "Folder tambahan XCAM belum dihubungkan. Foto/video tetap disimpan melalui MediaStore di XCAM/photos dan XCAM/videos; shader/config memakai penyimpanan privat sampai folder bersama diizinkan."
        return "Folder XCAM terhubung: ${root.name ?: "XCAM"}\nShader/config dapat dicerminkan ke folder ini. Foto/video tetap memakai MediaStore: /storage/emulated/0/XCAM/photos dan /storage/emulated/0/XCAM/videos."
    }

    /** Internal config is atomically saved first, then mirrored to the SAF tree when available. */
    @Synchronized
    fun writeConfig(context: Context, settings: JSONObject) {
        val document = JSONObject().apply {
            put("configVersion", CONFIG_VERSION)
            put("appVersion", "2.1")
            put("updatedAtEpochMs", System.currentTimeMillis())
            put("settings", settings)
        }
        val local = File(context.filesDir, "XCAM/config/config.json")
        local.parentFile?.mkdirs()
        val atomic = AtomicFile(local)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(document.toString(2).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            if (stream != null) atomic.failWrite(stream)
        }
        try {
            val configDir = selectedRoot(context)?.findFile("config") ?: return
            val existing = configDir.findFile("config.json")
            val temp = configDir.findFile("config.json.tmp") ?: configDir.createFile("application/json", "config.json.tmp")
            if (temp != null) {
                context.contentResolver.openOutputStream(temp.uri, "wt")?.use { it.write(document.toString(2).toByteArray(Charsets.UTF_8)) }
                val backup = configDir.findFile("config.json.bak")
                backup?.delete()
                val movedOld = existing?.renameTo("config.json.bak") == true
                if (temp.renameTo("config.json")) {
                    configDir.findFile("config.json.bak")?.delete()
                } else if (movedOld) {
                    configDir.findFile("config.json.bak")?.renameTo("config.json")
                }
            }
        } catch (_: Exception) {
            // The internal atomic config remains authoritative when SAF is temporarily unavailable.
        }
    }

    fun mirrorShader(context: Context, bundle: ShaderBundle): Boolean {
        return try {
            val root = selectedRoot(context) ?: return false
            val shaders = root.findFile("shaders") ?: root.createDirectory("shaders") ?: return false
            val finalName = "${bundle.manifest.id}.xshader"
            val temporary = shaders.createFile("application/zip", ".${bundle.manifest.id}.tmp") ?: return false
            ShaderImporter.export(context, bundle, temporary.uri)
            val existing = shaders.findFile(finalName)
            val backupName = ".${bundle.manifest.id}.bak.xshader"
            val backup = shaders.findFile(backupName)
            backup?.delete()
            val movedOld = existing?.renameTo(backupName) == true
            val movedNew = temporary.renameTo(finalName)
            if (movedNew) {
                shaders.findFile(backupName)?.delete()
            } else {
                temporary.delete()
                if (movedOld) shaders.findFile(backupName)?.renameTo(finalName)
            }
            movedNew
        } catch (_: Exception) {
            // Private repository remains available even when the removable/shared folder is unavailable.
            false
        }
    }
}
