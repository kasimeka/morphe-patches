package app.morphe.extension.shared.patches.toolkit

/**
 * The decisions `processEntry` makes about where an item comes from and whether its copy is good
 * enough.
 */
internal object ItemPipelinePolicy {
    private const val FILE_SCHEME = "file://"
    private const val MIN_COPY_PERCENT = 90L
    private const val PERCENT = 100L

    /** The on-device path a remote URL points at, or null when it is not a local file reference. */
    @JvmStatic
    fun localPath(remoteUrl: String?): String? =
        when {
            remoteUrl == null -> null
            remoteUrl.startsWith(FILE_SCHEME) -> remoteUrl.removePrefix(FILE_SCHEME)
            remoteUrl.startsWith("/") -> remoteUrl
            else -> null
        }

    /**
     * A thumbnail stands in only for a quota-free photo outside Safe Offload, never for a real
     * copy.
     */
    @JvmStatic
    fun mayUseThumbnail(isVideo: Boolean, quotaBytes: Long, safeOffload: Boolean): Boolean =
        !isVideo && quotaBytes <= 0L && !safeOffload

    /**
     * Only quota-charging items need a tag to break cloud dedup; the rest count as already
     * distinct.
     */
    @JvmStatic fun needsDedupTag(quotaBytes: Long): Boolean = quotaBytes > 0L

    /**
     * A copy within 10% of the original's size (or of unknown original size) is complete enough to
     * re-upload.
     */
    @JvmStatic
    fun copyIsComplete(committedBytes: Long, originalBytes: Long): Boolean =
        committedBytes > 0L &&
            (originalBytes <= 0L || committedBytes * PERCENT >= originalBytes * MIN_COPY_PERCENT)

    @JvmStatic
    fun missingSourceMessage(previousError: String?): String =
        previousError?.takeIf { it.isNotEmpty() } ?: "Source media not found or inaccessible"
}
