package app.morphe.extension.shared.patches.toolkit

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import app.morphe.extension.shared.patches.toolkit.StorageScanner.AccountInfo
import app.morphe.extension.shared.patches.toolkit.StorageScanner.MediaItem
import app.morphe.extension.shared.patches.toolkit.source.Purpose
import app.morphe.extension.shared.patches.toolkit.source.Source
import app.morphe.extension.shared.patches.toolkit.source.SourceLabels
import app.morphe.extension.shared.patches.toolkit.source.SourcePicker
import app.morphe.extension.shared.patches.toolkit.source.Sources
import app.morphe.extension.shared.settings.MorpheUiPrimitives.Theme
import app.morphe.extension.shared.ui.ListPage
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** What the page knows of its source's items. */
private sealed interface Found {
    data object Reading : Found

    data class Items(val items: List<MediaItem>) : Found
}

/**
 * The Free up storage page: which photos, what they add up to, and what to do with them. Picking a
 * source rereads it; a newer read makes an older one's result stale.
 */
internal class ToolkitScreen(
    private val activity: Activity,
    private val io: Executor,
    private val account: AccountInfo,
) {
    private val theme = Theme.get(activity)
    private val page = ListPage(activity, theme)
    private val rows = page.rows
    private val main = Handler(Looper.getMainLooper())
    private val launcher = ExportLauncher(activity, theme, account, io)
    private val picker = SourcePicker(activity, io, account, LABELS)
    private val reads = AtomicInteger()
    private var source: Source = Source.Everything
    private var found: Found = Found.Reading
    private val sourceRow = rows.row("Photos", LABELS.describe(source), ::pickSource)
    private val resultRow = rows.row("Selected", READING, null)
    private val queueRow = rows.row("Queue", NOTHING_QUEUED, ::openQueue)
    private val actions = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val progress =
        (NativeWidgets.linearProgress(activity)
                ?: ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal))
            .apply { isIndeterminate = true }

    fun show() {
        page.add(rows.header("Which photos"))
        page.add(sourceRow.view)
        page.add(
            progress,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        page.add(resultRow.view)
        page.add(rows.header("What to do"))
        page.add(actions)
        page.add(rows.header("Keep on the copy"))
        carryRows().forEach(page::add)
        page.add(rows.header("Progress"))
        page.add(queueRow.view)
        page.show(TITLE, account.accountName) { reads.incrementAndGet() }
        showActions()
        showQueue()
        read()
    }

    private fun carryRows(): List<View> {
        val prefs = OffloadPrefs(activity)
        return CarryPart.entries.map { part ->
            val box = CheckBox(activity).apply { isChecked = part in prefs.carried() }
            val flip = {
                val now = prefs.carried()
                val next = if (part in now) now - part else now + part
                prefs.setCarried(next)
                box.isChecked = part in next
            }
            box.setOnClickListener { flip() }
            rows.row(part.title, part.summary, box) { flip() }.view
        }
    }

    private fun pickSource() {
        picker.pick("Which photos", source) { picked ->
            source = picked
            rows.setSummary(sourceRow, LABELS.describe(picked))
            showActions()
            read()
        }
    }

    private fun showActions() {
        actions.removeAllViews()
        OffloadAction.forSource(source).forEach { action ->
            actions.addView(rows.row(action.title, action.summary(source)) { run(action) }.view)
        }
    }

    private fun run(action: OffloadAction) {
        val items = (found as? Found.Items)?.items
        val current = source
        when {
            // The folder's files are hashed one by one; the library's view of them may lag.
            current is Source.Folder ->
                launcher.offloadFolder(current.folder) { rows.setSummary(queueRow, it) }
            items == null -> toast("Still reading your photos")
            items.isEmpty() -> toast("Nothing here uses storage")
            else ->
                when (action) {
                    OffloadAction.FREE_UP -> launcher.confirmSafeOffload(items)
                    OffloadAction.SAVE_COPIES -> launcher.export(items, ExportMode.COPY)
                }
        }
    }

    private fun read() {
        val seq = reads.incrementAndGet()
        val reading = source
        found = Found.Reading
        rows.setSummary(resultRow, READING)
        progress.visibility = View.VISIBLE
        io.execute {
            val items = Sources.itemsFor(account, reading, Purpose.OFFLOAD)
            main.post {
                if (seq == reads.get()) {
                    found = Found.Items(items)
                    progress.visibility = View.GONE
                    rows.setSummary(resultRow, OffloadAction.found(items))
                }
            }
        }
    }

    private fun showQueue() {
        // The export ledger can be large: read it off the main thread.
        io.execute {
            val snap = MediaExportEngine.getInstance(activity).snapshot
            val line =
                ExportBannerText.lineFor(
                    snap.state,
                    snap.pendingCount + snap.activeCount,
                    snap.downloadedBytes,
                    snap.totalEstimatedBytes,
                )
            main.post { rows.setSummary(queueRow, line?.text ?: NOTHING_QUEUED) }
        }
    }

    private fun openQueue() {
        ExportQueueDialog.show(activity)
    }

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val TITLE = "Free up Google storage"
        private const val READING = "Reading…"
        private const val NOTHING_QUEUED = "Nothing in progress"
        private val LABELS =
            SourceLabels(
                everything = "Everything that uses storage",
                album = "One album…",
                folder = "Files in a phone folder…",
            )
    }
}
