package app.morphe.extension.shared.patches.toolkit.dedup

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import app.morphe.extension.shared.patches.toolkit.StorageScanner.AccountInfo
import app.morphe.extension.shared.patches.toolkit.StorageScanner.MediaItem
import app.morphe.extension.shared.patches.toolkit.ThumbnailLoader
import app.morphe.extension.shared.patches.toolkit.similarity.Hashed
import app.morphe.extension.shared.patches.toolkit.similarity.ImageSimilarityEngine
import app.morphe.extension.shared.patches.toolkit.similarity.SimilarityThreshold
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Groups visually similar images: hashes their thumbnails in parallel, then clusters the hashes.
 */
internal object SimilarityScan {
    /** How many of the found items are compared: only the first ones, to bound the work. */
    const val MAX_CANDIDATES = 100

    private const val HASH_TIMEOUT_SECONDS = 30L
    private const val MIN_WORKERS = 2
    private const val MAX_WORKERS = 4
    private const val MAX_CACHE_BYTES = 25L * 1024 * 1024
    private const val HEAP_SHARE = 8

    private val thumbnails =
        object :
            LruCache<String, Bitmap>(
                minOf(MAX_CACHE_BYTES, Runtime.getRuntime().maxMemory() / HEAP_SHARE).toInt()
            ) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }

    @JvmStatic fun clearCache() = thumbnails.evictAll()

    /** The groups of at least [threshold] alike items among the first compared ones. */
    @JvmStatic
    fun cluster(
        context: Context,
        account: AccountInfo,
        found: List<MediaItem>,
        threshold: SimilarityThreshold,
    ): List<List<MediaItem>> =
        ImageSimilarityEngine.clusterSimilarItems(
            hashAll(context, account, found.take(MAX_CANDIDATES)),
            threshold,
        )

    private fun hashAll(
        context: Context,
        account: AccountInfo,
        candidates: List<MediaItem>,
    ): List<Hashed> {
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(MIN_WORKERS, MAX_WORKERS)
        val pool = Executors.newFixedThreadPool(workers)
        return try {
            pool
                .invokeAll(
                    candidates.map { item -> Callable { hash(context, account, item) } },
                    HASH_TIMEOUT_SECONDS,
                    TimeUnit.SECONDS,
                )
                // A hash that timed out is cancelled, and get() then throws.
                .mapNotNull { future -> runCatching { future.get() }.getOrNull() }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun hash(context: Context, account: AccountInfo, item: MediaItem): Hashed? {
        val url = item.remoteUrl.takeIf { it.isNotEmpty() } ?: return null
        val bitmap =
            thumbnails.get(url)
                ?: ThumbnailLoader.fetch(context, url, account)?.also { thumbnails.put(url, it) }
        return ImageSimilarityEngine.calculateDifferenceHash(bitmap)?.let { Hashed(item, it) }
    }
}
