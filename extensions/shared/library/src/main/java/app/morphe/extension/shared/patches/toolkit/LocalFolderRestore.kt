package app.morphe.extension.shared.patches.toolkit

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import app.morphe.extension.shared.Logger
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** Pure decision for whether an exported copy should move back to its original local folder. */
internal object LocalFolderRestorePolicy {
    private const val EXPORT_RELATIVE_PATH = "Pictures/GooglePhotos_Export/"
    private val MEDIASTORE_ROOTS = listOf("DCIM/", "Pictures/", "Movies/", "Download/")

    sealed interface RestorePlan {
        /** No local copy existed before export, or the copy is already in place. */
        data object KeepInExportFolder : RestorePlan

        data class MoveToFolder(
            val sourcePath: String,
            val targetDirPath: String,
            val targetRelativePath: String?,
        ) : RestorePlan
    }

    /** Resolves a local file path or MediaStore relative path to a normalized directory path. */
    fun resolveLocalDir(
        location: String,
        relativePath: String?,
        dataPath: String?,
        externalStorageRoot: String,
    ): String? {
        val rawDir =
            if (!location.startsWith("content://")) {
                parentDir(location)
            } else {
                val fromRel =
                    relativePath
                        ?.trim()
                        ?.trim('/')
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { "${externalStorageRoot.trimEnd('/')}/$it" }
                fromRel ?: dataPath?.takeIf { it.isNotBlank() }?.let(::parentDir)
            }
        val normalized = rawDir?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
        return normalized.takeUnless { ItemPipelinePolicy.isExportOutputPath("$it/") }
    }

    fun plan(
        copyFile: CopyFile,
        originalLocalDir: String?,
        externalStorageRoot: String,
    ): RestorePlan {
        val sourcePath = (copyFile as? CopyFile.At)?.path?.trim().orEmpty()
        val targetDir = originalLocalDir?.trim()?.trimEnd('/').orEmpty()
        if (sourcePath.isEmpty() || targetDir.isEmpty()) {
            return RestorePlan.KeepInExportFolder
        }
        if (ItemPipelinePolicy.isExportOutputPath("$targetDir/")) {
            return RestorePlan.KeepInExportFolder
        }
        val sourceDir = parentDir(sourcePath)?.trimEnd('/').orEmpty()
        if (sourceDir == targetDir) {
            return RestorePlan.KeepInExportFolder
        }
        val rootPrefix = externalStorageRoot.trimEnd('/') + "/"
        val relative =
            if (targetDir.startsWith(rootPrefix)) {
                val rel = targetDir.removePrefix(rootPrefix).trim('/') + "/"
                rel.takeIf { candidate -> MEDIASTORE_ROOTS.any { candidate.startsWith(it) } }
            } else {
                null
            }
        return RestorePlan.MoveToFolder(sourcePath, targetDir, relative)
    }

    fun exportRelativePath(): String = EXPORT_RELATIVE_PATH

    private fun parentDir(path: String): String? {
        val slash = path.lastIndexOf('/')
        return if (slash > 0) path.substring(0, slash) else null
    }
}

/**
 * Resolves where a local file lived before export, and moves the re-uploaded copy back into that
 * folder right before Safe Offload trashes the original.
 */
internal object LocalFolderRestore {
    private const val MAX_NAME_ATTEMPTS = 1_000
    private const val COPY_BUFFER_BYTES = 64 * 1024

    fun resolveOriginalDir(context: Context, location: String): String? {
        val root = externalStorageRoot()
        if (!location.startsWith("content://")) {
            val file = File(location)
            if (!file.exists()) return null
            return LocalFolderRestorePolicy.resolveLocalDir(location, null, null, root)
        }
        val (relPath, dataPath) = queryContentLocation(context, Uri.parse(location))
        return LocalFolderRestorePolicy.resolveLocalDir(location, relPath, dataPath, root)
    }

    /**
     * Moves [copyFile] back into [originalLocalDir] when it existed locally before export. Returns
     * the new [File] if moved, or null if it stays in the export directory (or if moving failed).
     */
    fun moveIfNeeded(
        context: Context,
        copyFile: CopyFile,
        originalLocalDir: String?,
        isVideo: Boolean,
    ): File? {
        val plan =
            LocalFolderRestorePolicy.plan(copyFile, originalLocalDir, externalStorageRoot())
        if (plan !is LocalFolderRestorePolicy.RestorePlan.MoveToFolder) {
            return null
        }
        val source = File(plan.sourcePath)
        if (!source.isFile) {
            return null
        }
        val targetDir = File(plan.targetDirPath)
        if (!targetDir.isDirectory && !targetDir.mkdirs()) {
            Logger.printInfo { "Could not create local folder $targetDir; keeping $source" }
            return null
        }
        val dest = pickNonCollidingDest(targetDir, source.name) ?: return null

        val movedViaMediaStore =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && plan.targetRelativePath != null) {
                moveViaMediaStore(context, source, dest, plan.targetRelativePath, isVideo)
            } else {
                false
            }
        if (movedViaMediaStore) {
            Logger.printInfo { "Restored ${source.name} to ${dest.parent} via MediaStore" }
            return dest
        }

        if (moveViaFilesystem(source, dest)) {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(dest.absolutePath, source.absolutePath),
                null,
                null,
            )
            Logger.printInfo { "Restored ${source.name} to ${dest.parent} via filesystem" }
            return dest
        }
        Logger.printInfo { "Could not move $source to $dest; keeping copy in export folder" }
        return null
    }

    @Suppress("DEPRECATION")
    private fun queryContentLocation(context: Context, uri: Uri): Pair<String?, String?> {
        val cols =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATA)
            } else {
                arrayOf(MediaStore.MediaColumns.DATA)
            }
        return runCatching {
                context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return@use null to null
                    if (cols.size == 2) {
                        c.getString(0) to c.getString(1)
                    } else {
                        null to c.getString(0)
                    }
                } ?: (null to null)
            }
            .getOrDefault(null to null)
    }

    private fun moveViaMediaStore(
        context: Context,
        source: File,
        dest: File,
        targetRelativePath: String,
        isVideo: Boolean,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val resolver = context.contentResolver
        val collection =
            if (isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
        val selection =
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?)"
        val rel = LocalFolderRestorePolicy.exportRelativePath()
        val args = arrayOf(source.name, rel, rel.trimEnd('/'))
        val uri =
            runCatching {
                    resolver
                        .query(
                            collection,
                            arrayOf(MediaStore.MediaColumns._ID),
                            selection,
                            args,
                            null,
                        )
                        ?.use { c ->
                            if (c.moveToFirst()) {
                                ContentUris.withAppendedId(collection, c.getLong(0))
                            } else {
                                null
                            }
                        }
                }
                .getOrNull() ?: return false
        return runCatching {
                val values =
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, targetRelativePath)
                        put(MediaStore.MediaColumns.DISPLAY_NAME, dest.name)
                    }
                val updated = resolver.update(uri, values, null, null)
                updated == 1 && dest.isFile && dest.length() > 0L
            }
            .getOrDefault(false)
    }

    private fun moveViaFilesystem(source: File, dest: File): Boolean {
        val expectedLength = source.length()
        if (source.renameTo(dest) && dest.isFile && dest.length() == expectedLength) {
            return true
        }
        val tmp = File(dest.parentFile, ".${dest.name}.morphe_tmp")
        return runCatching {
                FileInputStream(source).use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(COPY_BUFFER_BYTES)
                        var read = input.read(buf)
                        while (read != -1) {
                            output.write(buf, 0, read)
                            read = input.read(buf)
                        }
                        output.fd.sync()
                    }
                }
                if (tmp.length() != expectedLength) {
                    tmp.delete()
                    return@runCatching false
                }
                tmp.setLastModified(source.lastModified())
                if (!tmp.renameTo(dest)) {
                    tmp.delete()
                    return@runCatching false
                }
                if (dest.isFile && dest.length() == expectedLength) {
                    source.delete()
                    true
                } else {
                    false
                }
            }
            .onFailure { tmp.delete() }
            .getOrDefault(false)
    }

    private fun pickNonCollidingDest(targetDir: File, fileName: String): File? {
        val first = File(targetDir, fileName)
        if (!first.exists()) return first
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        for (i in 1..MAX_NAME_ATTEMPTS) {
            val candidate = File(targetDir, "${base}_$i$ext")
            if (!candidate.exists()) return candidate
        }
        return null
    }

    private fun externalStorageRoot(): String =
        runCatching { Environment.getExternalStorageDirectory().canonicalPath }
            .getOrDefault(Environment.getExternalStorageDirectory().absolutePath)
}
