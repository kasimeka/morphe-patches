package app.morphe.patches.googlephotos.misc.backup

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patches.googlephotos.misc.flags.settingsPatch
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.util.findMutableMethodOf
import app.morphe.util.setExtensionIsPatchIncluded
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

@Suppress("unused")
val timelineFilterPatch = bytecodePatch(
    name = "Timeline folder filter",
    description = "Adds per-folder allowlist / blocklist filtering in Morphe Settings to customize " +
        "which local device folders appear in the main Photos timeline.",
    default = false,
) {
    compatibleWith(AppCompatibilities.GOOGLE_PHOTOS)
    dependsOn(settingsPatch)

    execute {
        // Intercept compiled timeline SQL queries (tiles, date headers, counts) right before return.
        val timelineQueryMethod = TimelineQueryBuilderFingerprint.methodOrNull
        if (timelineQueryMethod != null) {
            val queryClassDef = mutableClassDefBy(timelineQueryMethod.definingClass)
            val mutableQueryMethod = queryClassDef.findMutableMethodOf(timelineQueryMethod)
            val liveInstructions = mutableQueryMethod.implementation?.instructions?.toList() ?: emptyList()
            val returnIdx = liveInstructions.indexOfLast { it.opcode == Opcode.RETURN_OBJECT }
            if (returnIdx != -1) {
                val returnReg = (liveInstructions[returnIdx] as OneRegisterInstruction).registerA
                mutableQueryMethod.addInstructions(
                    returnIdx,
                    """
                    invoke-static { v$returnReg }, Lapp/morphe/extension/shared/patches/PhotosTimelineFilter;->filterTimelineSqlQuery(Ljava/lang/String;)Ljava/lang/String;
                    move-result-object v$returnReg
                    """.trimIndent(),
                )
            }
        }

        setExtensionIsPatchIncluded("Lapp/morphe/extension/shared/patches/PhotosTimelineFilter;")
    }
}
