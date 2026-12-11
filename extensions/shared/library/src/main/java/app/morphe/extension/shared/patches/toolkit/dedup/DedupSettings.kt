package app.morphe.extension.shared.patches.toolkit.dedup

import app.morphe.extension.shared.patches.toolkit.StorageScanner.MediaItem
import app.morphe.extension.shared.patches.toolkit.similarity.SimilarityThreshold

private val BEST_FIRST: Comparator<MediaItem> =
    compareByDescending<MediaItem> { it.isFavorite }
        .thenByDescending { it.width.toLong() * it.height }
        .thenByDescending { if (it.sizeBytes > 0L) it.sizeBytes else it.quotaBytes }

// Taken time is `capture_timestamp`, the time Photos shows and sorts by; the upload time would rank
// a re-upload of an old photo as new. Items without one come last.
private val UNDATED_LAST: Comparator<MediaItem> = compareBy { it.captureTimestamp <= 0L }
private val OLDEST_FIRST = UNDATED_LAST.thenBy { it.captureTimestamp }
private val NEWEST_FIRST = UNDATED_LAST.thenByDescending { it.captureTimestamp }

private val TIE_BREAK: Comparator<MediaItem> =
    compareBy<MediaItem, String?>(nullsLast()) { it.mediaKey }.thenBy { it.dedupKey }

/** Which copy of a group stays. */
internal enum class KeepRule(val label: String, val explanation: String) {
    BEST("Keep best", "favourites first, then the highest resolution, then the largest file"),
    OLDEST("Oldest copy", "the one taken earliest"),
    NEWEST("Newest copy", "the one taken latest");

    /** What the rule keeps, as the Keep row and the trash confirmation say it. */
    val description: String
        get() = "$label: $explanation"

    /** First is kept; full ties go by media key, then dedup key. */
    val order: Comparator<MediaItem>
        get() =
            when (this) {
                BEST -> BEST_FIRST
                OLDEST -> OLDEST_FIRST
                NEWEST -> NEWEST_FIRST
            }.then(TIE_BREAK)

    companion object {
        /** The rule saved as [name]; [BEST] when none is saved or the name is unknown. */
        @JvmStatic
        fun saved(name: String?): KeepRule = values().firstOrNull { it.name == name } ?: BEST
    }
}

/** What the Find duplicates page compares with and keeps. */
internal data class DedupSettings(val threshold: SimilarityThreshold, val keep: KeepRule)
