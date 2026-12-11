package app.morphe.extension.shared.patches.toolkit

import android.content.Context
import app.morphe.extension.shared.Logger

/**
 * Starts and withdraws uploads the way Photos' own "Back up now" does (StartBackgroundUpload and
 * CancelBackgroundUpload in 8.3), which works with account backup off and for folders that are not
 * backed up. The names are Photos 8.3's obfuscated ones.
 */
internal object ManualBackup {
    private const val SCHEDULER = "tzw"
    private const val OPTIONS = "tzx"
    private const val PRIORITY = "uds"
    private const val DEDUP_KEY = "alql"
    private const val CANCELLATION = "udx"
    private const val MANUAL_BACKUP = "MANUAL_BACKUP"
    private const val CANCELLED_BY_USER = "CANCELLED_BY_USER"
    private const val BATCH = 100

    // The options' six "field set" bits, inverted, with priority (1) and locked folder (2) set.
    private const val UNSET_OPTION_BITS = (1 or 2).inv() and 0x3f

    @JvmStatic
    fun start(context: Context, accountId: Int, dedupKeys: Collection<String>) {
        if (dedupKeys.isEmpty()) {
            return
        }
        runCatching {
                val schedulerClass = Class.forName(SCHEDULER)
                val scheduler = StorageScanner.getServiceLocator(context, schedulerClass)
                if (scheduler == null) {
                    Logger.printInfo { "Photos upload scheduler not found" }
                } else {
                    schedule(scheduler, schedulerClass, accountId, dedupKeys)
                }
            }
            .onFailure { Logger.printException({ "Could not start manual backup" }, it) }
    }

    @JvmStatic
    fun cancel(context: Context, accountId: Int, dedupKeys: Collection<String>) {
        if (dedupKeys.isEmpty()) {
            return
        }
        runCatching {
                val schedulerClass = Class.forName(SCHEDULER)
                val scheduler = StorageScanner.getServiceLocator(context, schedulerClass)
                if (scheduler != null) {
                    val cancellation = Class.forName(CANCELLATION)
                    schedulerClass
                        .getMethod(
                            "h",
                            Int::class.javaPrimitiveType,
                            Collection::class.java,
                            Boolean::class.javaPrimitiveType,
                            cancellation,
                        )
                        .invoke(
                            scheduler,
                            accountId,
                            ArrayList(dedupKeys),
                            false,
                            enumConstant(cancellation, CANCELLED_BY_USER),
                        )
                    Logger.printInfo { "Withdrew ${dedupKeys.size} upload requests" }
                }
            }
            .onFailure { Logger.printException({ "Could not withdraw upload requests" }, it) }
    }

    private fun schedule(
        scheduler: Any,
        schedulerClass: Class<*>,
        accountId: Int,
        dedupKeys: Collection<String>,
    ) {
        val schedule =
            schedulerClass.getMethod(
                "a",
                Int::class.javaPrimitiveType,
                Collection::class.java,
                Class.forName(OPTIONS),
            )
        val options = manualOptions()
        val toKey =
            Class.forName(DEDUP_KEY).getDeclaredMethod("a", String::class.java).apply {
                isAccessible = true
            }
        dedupKeys.chunked(BATCH).forEach { batch ->
            schedule.invoke(scheduler, accountId, batch.map { toKey.invoke(null, it) }, options)
        }
        Logger.printInfo { "Started manual backup of ${dedupKeys.size} items" }
    }

    private fun manualOptions(): Any {
        // R8 inlined the options builder, so build the value with the arguments it passes for
        // StartBackgroundUpload: manual priority, not locked folder, those two bits marked set.
        val priority = Class.forName(PRIORITY)
        val bool = Boolean::class.javaPrimitiveType
        val int = Int::class.javaPrimitiveType
        val constructor =
            Class.forName(OPTIONS)
                .getDeclaredConstructor(priority, bool, bool, int, bool, bool, int)
                .apply {
                    isAccessible = true
                }
        return constructor.newInstance(
            enumConstant(priority, MANUAL_BACKUP),
            false,
            false,
            0,
            false,
            false,
            UNSET_OPTION_BITS,
        )
    }

    private fun enumConstant(type: Class<*>, name: String): Any =
        type.enumConstants.first { (it as Enum<*>).name == name }
}
