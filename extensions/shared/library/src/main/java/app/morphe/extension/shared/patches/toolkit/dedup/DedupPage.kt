package app.morphe.extension.shared.patches.toolkit.dedup

import android.app.Activity
import android.widget.Toast
import app.morphe.extension.shared.Logger
import app.morphe.extension.shared.patches.toolkit.StorageScanner
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Opens the Find duplicates page, and clears the thumbnails it compared. */
internal object DedupPage {
    private const val WORKERS = 2
    private val threads = AtomicInteger()

    private val workers: ExecutorService =
        Executors.newFixedThreadPool(WORKERS) { task ->
            Thread(task, "DedupWorker-${threads.incrementAndGet()}").apply {
                priority = Thread.NORM_PRIORITY - 1
            }
        }

    // Opening the page touches Photos' database and views; any failure is reported, not thrown.
    @Suppress("TooGenericExceptionCaught")
    @JvmStatic
    fun show(activity: Activity?) {
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return
        }
        activity.runOnUiThread {
            try {
                val account = StorageScanner.getActiveAccount(activity)
                if (account == null) {
                    Toast.makeText(activity, "No Google account found", Toast.LENGTH_SHORT).show()
                } else {
                    DedupScreen(activity, workers, account).show()
                }
            } catch (t: Throwable) {
                Logger.printException({ "Error showing ${DedupScreen.TITLE}" }, t)
                Toast.makeText(activity, "Could not open: ${t.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    @JvmStatic
    fun clearCache() {
        SimilarityScan.clearCache()
    }
}
