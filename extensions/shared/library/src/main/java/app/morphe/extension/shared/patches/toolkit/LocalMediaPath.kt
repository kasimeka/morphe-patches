package app.morphe.extension.shared.patches.toolkit

import android.database.sqlite.SQLiteDatabase
import app.morphe.extension.shared.patches.toolkit.StorageScanner.AccountInfo
import java.io.File

/** Where an item's original lives on this device, by its dedup key. */
internal object LocalMediaPath {
    // Photos builds name the path column differently; the first one present is used.
    private val PATH_COLUMNS = listOf("content_uri", "filepath", "_data", "file_path")

    fun resolve(account: AccountInfo?, dedupKey: String?): String? {
        val file = account?.let { File(it.dbPath) }?.takeIf { it.exists() }
        if (file == null || dedupKey.isNullOrEmpty()) {
            return null
        }
        return runCatching { PhotosDb.read(file) { db -> inDb(db, dedupKey) } }.getOrNull()
    }

    /** The path, or content URI, of [dedupKey]'s local file as [db] records it. */
    fun inDb(db: SQLiteDatabase, dedupKey: String): String? =
        fromLocalMedia(db, dedupKey) ?: fromSyncedFolders(db, dedupKey)

    private fun fromLocalMedia(db: SQLiteDatabase, dedupKey: String): String? {
        if (!PhotosDb.hasTable(db, LOCAL_MEDIA)) {
            return null
        }
        val column =
            PATH_COLUMNS.firstOrNull { PhotosDb.hasColumn(db, LOCAL_MEDIA, it) } ?: return null
        return PhotosDb.firstString(
                db,
                "SELECT $column FROM local_media WHERE dedup_key = ? LIMIT 1",
                dedupKey,
            )
            ?.takeIf { it.isNotEmpty() }
    }

    private fun fromSyncedFolders(db: SQLiteDatabase, dedupKey: String): String? =
        if (PhotosDb.hasTable(db, "synced_folder_media_metadata")) {
            PhotosDb.firstString(
                    db,
                    "SELECT file_path FROM synced_folder_media_metadata WHERE dedup_key = ? LIMIT 1",
                    dedupKey,
                )
                ?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
}
