@file:Suppress("MagicNumber") // layout: dp and text sizes

package app.morphe.extension.shared.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import app.morphe.extension.shared.patches.PhenotypeFlagManager
import app.morphe.extension.shared.settings.MorpheUiPrimitives.Theme

/** A list row and the view showing its summary, which changes when the value it shows does. */
data class ListRow(val view: LinearLayout, val summary: TextView)

/** The plain list Morphe's pages are made of: section headers and title-and-summary rows. */
class ListRows(private val context: Context, private val theme: Theme) {
    private val density = context.resources.displayMetrics.density
    private val side = dip(16)

    fun header(title: String): TextView =
        TextView(context).apply {
            text = title
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(theme.primary)
            setPadding(side, dip(24), side, dip(8))
        }

    /** A page's top bar: Photos' back arrow, the title, and an optional line under it. */
    fun topBar(title: String, subtitle: String?, onBack: () -> Unit): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dip(64)
            setPadding(dip(4), dip(4), side, dip(4))
            addView(
                ImageButton(context).apply {
                    setImageDrawable(
                        PhenotypeFlagManager.getStockDrawable(context, BACK_ICON, theme.textPrimary)
                    )
                    background = themeDrawable(android.R.attr.selectableItemBackgroundBorderless)
                    contentDescription = "Navigate up"
                    setOnClickListener { onBack() }
                },
                LinearLayout.LayoutParams(dip(48), dip(48)),
            )
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dip(12), 0, 0, 0)
                    addView(
                        TextView(context).apply {
                            text = title
                            textSize = 22f
                            setTextColor(theme.textPrimary)
                        }
                    )
                    if (!subtitle.isNullOrEmpty()) {
                        addView(
                            TextView(context).apply {
                                text = subtitle
                                textSize = 14f
                                setTextColor(theme.textSecondary)
                            }
                        )
                    }
                }
            )
        }

    /** A row that runs [onClick] when tapped, or a plain text row when [onClick] is null. */
    fun row(title: String, summary: String, onClick: (() -> Unit)?): ListRow =
        row(title, summary, null, onClick)

    /** A row with [trailing] (a checkbox, say) at its end. */
    fun row(title: String, summary: String, trailing: View?, onClick: (() -> Unit)?): ListRow {
        val summaryView =
            TextView(context).apply {
                text = summary
                textSize = 14f
                setTextColor(theme.textSecondary)
                visibility = if (summary.isEmpty()) View.GONE else View.VISIBLE
            }
        val texts =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = title
                        textSize = 16f
                        setTextColor(theme.textPrimary)
                    }
                )
                addView(summaryView)
            }
        val row =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dip(64)
                setPadding(side, dip(12), side, dip(12))
                addView(
                    texts,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                trailing?.let(::addView)
                if (onClick != null) {
                    background = themeDrawable(android.R.attr.selectableItemBackground)
                    setOnClickListener { onClick() }
                }
            }
        return ListRow(row, summaryView)
    }

    /** Shows [text] under a row's title, hiding the line when it is empty. */
    fun setSummary(row: ListRow, text: String) {
        row.summary.text = text
        row.summary.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    fun themeDrawable(attr: Int): Drawable? =
        TypedValue()
            .takeIf { context.theme.resolveAttribute(attr, it, true) }
            ?.let { context.getDrawable(it.resourceId) }

    fun dip(value: Int): Int = (value * density).toInt()
}

private const val BACK_ICON = "quantum_gm_ic_arrow_back_vd_theme_24"
