package app.morphe.extension.shared.patches.storyfonts

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.morphe.extension.shared.Logger
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Google Sans on the titles of the home carousel's memory cards. */
internal object MemoryCardFonts {
    // Titles drawn at least this large (px) get the bold cut even when not bold.
    private const val TITLE_TEXT_PX = 36f
    private val typefaces = ConcurrentHashMap<String, Typeface>()

    /** [holder] is the card's view, or a view holder whose fields hold its views. */
    fun applyFonts(holder: Any) {
        runCatching {
                if (holder is View) {
                    applyTo(holder)
                } else {
                    viewsIn(holder).forEach(::applyTo)
                }
            }
            .onFailure { Logger.printDebug { "applyMemoryCardFonts error: ${it.message}" } }
    }

    private fun viewsIn(holder: Any): List<View> =
        generateSequence<Class<*>>(holder.javaClass) { it.superclass }
            .takeWhile { it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .filter { View::class.java.isAssignableFrom(it.type) }
            .mapNotNull { field ->
                runCatching {
                        field.isAccessible = true
                        field.get(holder) as? View
                    }
                    .getOrNull()
            }
            .toList()

    private fun applyTo(view: View) {
        when (view) {
            is TextView -> applyToText(view)
            is ViewGroup -> applyToChildren(view)
            else -> Unit
        }
    }

    private fun applyToChildren(group: ViewGroup) {
        for (index in 0 until group.childCount) {
            applyTo(group.getChildAt(index))
        }
    }

    private fun applyToText(text: TextView) {
        val bold = text.typeface?.isBold == true || text.textSize >= TITLE_TEXT_PX
        val fileName = if (bold) FontCatalog.TEXT_BOLD else FontCatalog.TEXT_MEDIUM
        val typeface =
            typefaces[fileName] ?: load(text, fileName)?.also { typefaces[fileName] = it }
        typeface?.let(text::setTypeface)
    }

    private fun load(text: TextView, fileName: String): Typeface? {
        val dir = FontStore.dir(text.context)
        FontStore.extractBundledFonts(text.context, dir)
        val file = File(dir, fileName)
        return if (FontStore.isUsable(file)) {
            runCatching { Typeface.createFromFile(file) }.getOrNull()
        } else {
            null
        }
    }
}
