package app.morphe.extension.shared.patches.toolkit.dedup

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import app.morphe.extension.shared.Logger
import app.morphe.extension.shared.patches.toolkit.ExportText
import app.morphe.extension.shared.patches.toolkit.NativeWidgets
import app.morphe.extension.shared.patches.toolkit.PhotosTasks
import app.morphe.extension.shared.patches.toolkit.StorageScanner
import app.morphe.extension.shared.patches.toolkit.StorageScanner.AccountInfo
import app.morphe.extension.shared.patches.toolkit.ToolkitWidgets
import app.morphe.extension.shared.patches.toolkit.similarity.SimilarityThreshold
import app.morphe.extension.shared.patches.toolkit.source.Purpose
import app.morphe.extension.shared.patches.toolkit.source.Source
import app.morphe.extension.shared.patches.toolkit.source.SourceLabels
import app.morphe.extension.shared.patches.toolkit.source.SourcePicker
import app.morphe.extension.shared.patches.toolkit.source.Sources
import app.morphe.extension.shared.settings.MorpheUiPrimitives.Theme
import app.morphe.extension.shared.ui.Dialogs
import app.morphe.extension.shared.ui.ListPage
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Where the page is with its source: comparing photos, or holding what the comparison found. */
private sealed interface Scan {
    data object Comparing : Scan

    data class Found(val plan: DedupPlan) : Scan
}

/**
 * The Find duplicates page: which photos to compare, the groups of alike ones, and one action that
 * trashes every group's duplicates and keeps the copy the Keep rule picks.
 */
internal class DedupScreen(
    private val activity: Activity,
    private val io: Executor,
    private val account: AccountInfo,
) {
    private val theme = Theme.get(activity)
    private val page = ListPage(activity, theme)
    private val rows = page.rows
    private val main = Handler(Looper.getMainLooper())
    private val picker = SourcePicker(activity, io, account, LABELS)
    private val scans = AtomicInteger()
    private val trashing = AtomicBoolean()
    private var source: Source = Source.Everything
    private var scan: Scan = Scan.Comparing
    private val prefs = DedupPrefs(activity)
    private var settings = prefs.load()
    private val sourceRow = rows.row("Photos", LABELS.describe(source), ::pickSource)
    private val thresholdRow = rows.row("Threshold", settings.threshold.toString(), ::editThreshold)
    private val keepRow = rows.row("Keep", settings.keep.description, ::pickKeep)
    private val trashRow =
        rows.row(
            "Trash duplicates",
            "Keep one copy of each group, as Keep says, and move the rest to the Photos trash",
            ::confirmTrash,
        )
    private val resultRow = rows.row("Found", COMPARING, null)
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
        page.add(rows.header("Similarity"))
        page.add(thresholdRow.view)
        page.add(rows.header("What to do"))
        page.add(keepRow.view)
        page.add(trashRow.view)
        page.show(TITLE, account.accountName) {
            scans.incrementAndGet()
            SimilarityScan.clearCache()
        }
        compare()
    }

    private fun pickSource() {
        picker.pick("Which photos", source) { picked ->
            source = picked
            rows.setSummary(sourceRow, LABELS.describe(picked))
            compare()
        }
    }

    private fun editThreshold() {
        val density = activity.resources.displayMetrics.density
        val field = ToolkitWidgets.field(activity, density, theme, "0.95")
        field.input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        field.input.setText(settings.threshold.toString())
        val pad = (DIALOG_PAD_DP * density).toInt()
        val content =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
                addView(field.view)
            }
        Dialogs.builder(activity)
            .setTitle("Threshold")
            .setMessage("From 0 to 1: how alike two photos must be to count as duplicates.")
            .setView(content)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                change(
                    settings.copy(
                        threshold = SimilarityThreshold.parse(field.input.text?.toString())
                    )
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickKeep() {
        val choices = KeepRule.values()
        Dialogs.builder(activity)
            .setTitle("Keep")
            .setSingleChoiceItems(
                choices.map { it.description }.toTypedArray(),
                settings.keep.ordinal,
            ) { dialog, which ->
                dialog.dismiss()
                change(settings.copy(keep = choices[which]))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun change(changed: DedupSettings) {
        settings = changed
        prefs.save(changed)
        rows.setSummary(thresholdRow, changed.threshold.toString())
        rows.setSummary(keepRow, changed.keep.description)
        compare()
    }

    private fun compare() {
        val seq = scans.incrementAndGet()
        val comparing = source
        val using = settings
        scan = Scan.Comparing
        rows.setSummary(resultRow, COMPARING)
        progress.visibility = View.VISIBLE
        io.execute {
            val plan =
                runCatching {
                        val photos = Sources.itemsFor(account, comparing, Purpose.DEDUP)
                        DedupPlan.from(
                            SimilarityScan.cluster(activity, account, photos, using.threshold),
                            using.keep,
                        )
                    }
                    .onFailure { Logger.printException({ "Duplicate scan failed" }, it) }
                    .getOrDefault(DedupPlan(emptyList()))
            main.post {
                if (seq == scans.get()) {
                    scan = Scan.Found(plan)
                    progress.visibility = View.GONE
                    rows.setSummary(resultRow, DedupText.found(plan))
                }
            }
        }
    }

    private fun confirmTrash() {
        val plan = (scan as? Scan.Found)?.plan
        when {
            plan == null -> toast("Still comparing your photos")
            plan.groups.isEmpty() -> toast("No duplicates to trash")
            trashing.get() -> toast("Still moving the last duplicates to the trash")
            else ->
                Dialogs.builder(activity)
                    .setTitle("Trash ${plan.duplicates.size} duplicates?")
                    .setMessage(
                        "Each of the ${plan.groups.size} groups keeps one copy. " +
                            "${settings.keep.description}.\n\nYou can " +
                            "restore the others from the Photos trash until it is emptied."
                    )
                    .setPositiveButton("Move to trash") { _, _ -> trash(plan) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
        }
    }

    private fun trash(plan: DedupPlan) {
        if (!trashing.compareAndSet(false, true)) {
            return
        }
        io.execute {
            val message =
                runCatching { trashPresent(plan) }
                    .onFailure { Logger.printException({ "Trashing duplicates failed" }, it) }
                    .getOrElse { "Could not trash duplicates: ${it.message}" }
            main.post {
                trashing.set(false)
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                    compare()
                }
            }
        }
    }

    // The library is read again right before trashing: a kept copy trashed or removed since the
    // scan leaves its group untouched.
    private fun trashPresent(plan: DedupPlan): String {
        val keys =
            plan.groups.flatMap { group -> group.duplicates + group.kept }.map { it.dedupKey }
        val doomed = plan.toTrash(Sources.present(account, keys))
        if (doomed.isEmpty()) {
            return "Nothing trashed: the photos changed since the scan"
        }
        val trashed = StorageScanner.trashOriginals(activity, account.accountId, doomed)
        StorageScanner.triggerOnlineSync(activity, account.accountId)
        PhotosTasks.notifyUiChanges(activity, account.accountId)
        return DedupText.trashed(trashed.size, doomed.size)
    }

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val TITLE = "Find duplicates"
        private const val COMPARING = "Comparing…"
        private const val DIALOG_PAD_DP = 20

        private val LABELS =
            SourceLabels(
                everything = "All photos",
                album = "One album…",
                folder = "Backed-up photos from a phone folder…",
            )
    }
}

/** The words the Find duplicates page sums its results up in. */
internal object DedupText {
    @JvmStatic
    fun found(plan: DedupPlan): String =
        if (plan.groups.isEmpty()) {
            "No duplicates among the ${SimilarityScan.MAX_CANDIDATES} largest photos"
        } else {
            "${plan.duplicates.size} duplicates in ${plan.groups.size} groups, " +
                "${ExportText.formatBytes(plan.reclaimableBytes)} of storage " +
                "(the ${SimilarityScan.MAX_CANDIDATES} largest photos compared)"
        }

    @JvmStatic
    fun trashed(accepted: Int, requested: Int): String =
        if (accepted == requested) {
            "Moved $accepted duplicates to the Photos trash"
        } else {
            "Moved $accepted of $requested duplicates to the Photos trash; try again for the rest"
        }
}
