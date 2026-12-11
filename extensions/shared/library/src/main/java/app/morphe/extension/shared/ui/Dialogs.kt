package app.morphe.extension.shared.ui

import android.app.AlertDialog
import android.content.Context
import app.morphe.extension.shared.settings.MorpheUiPrimitives

/**
 * Builders for Morphe's dialogs. A plain AlertDialog.Builder(activity) mixes Photos' theme text
 * colours with the framework's dialog background (white text on white in dark mode), so every
 * dialog takes the device's own dialog theme for the current mode instead.
 */
object Dialogs {
    @JvmStatic
    fun builder(context: Context): AlertDialog.Builder =
        AlertDialog.Builder(context, theme(context))

    /** The device's dialog theme for the current mode, for pickers built outside [builder]. */
    @JvmStatic
    fun theme(context: Context): Int =
        if (MorpheUiPrimitives.isDarkTheme(context)) {
            android.R.style.Theme_DeviceDefault_Dialog_Alert
        } else {
            android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        }
}
