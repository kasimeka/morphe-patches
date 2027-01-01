package app.morphe.patches.busuu.premium

import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

/** The one instance of a state without data, as `Lclass;->field:Lclass;`. */
@JvmInline
internal value class StateInstance(val smali: String)

/** What the course screen calls its states in the app being patched: these names change with every release. */
internal class CourseStates(
    val lessonType: String,
    val lockedLesson: String,
    val languageLockedLesson: String,
    val openLesson: StateInstance,
    val bannerType: String,
    val hiddenBanner: StateInstance,
)

internal fun BytecodePatchContext.findCourseStates(): CourseStates {
    val lessonType = superclassOfPrinted("ExistingProgress(progress=")
    val bannerType = superclassOfPrinted("Available(total=", ", max=")
    val courseClass = single("the course screen's logic") { CourseFinder.findsBanner(it, bannerType) }
    val lessonState = courseClass.methods.singleOrNull { it.returnType == lessonType }
        ?: throw PatchException("Busuu: no single method that gives a lesson its state")

    val lockedLesson = lessonState.references<FieldReference>(Opcode.SGET_OBJECT)
        .map { it.type }.lastOrNull { it.startsWith(nestedIn(lessonType)) }
        ?: throw PatchException("Busuu: no locked lesson")
    val languageLockedLesson = lessonState.references<TypeReference>(Opcode.NEW_INSTANCE)
        .map { it.type }.singleOrNull { it.startsWith(nestedIn(lessonType)) }
        ?: throw PatchException("Busuu: no lesson that is locked for a language")

    val instances = mutableMapOf<String, StateInstance>()
    val pairedWithLocked = mutableSetOf<String>()
    classDefForEach { classDef ->
        if (classDef.superclass == lessonType) classDef.instance()?.let { instances[classDef.type] = it }
        classDef.methods.forEach { method ->
            val named = method.statesNamed(lessonType)
            if (method.returnType != lessonType && named.size == 2 && lockedLesson in named) {
                pairedWithLocked += named - lockedLesson
            }
        }
    }
    // Code that looks at only two states and has the locked one compares it with the open one.
    val openLesson = pairedWithLocked.mapNotNull(instances::get).singleOrNull()
        ?: throw PatchException("Busuu: no single open lesson among $pairedWithLocked")
    val hiddenBanner = single("a banner state without data") { it.superclass == bannerType && it.instance() != null }

    return CourseStates(
        lessonType = lessonType,
        lockedLesson = lockedLesson,
        languageLockedLesson = languageLockedLesson,
        openLesson = openLesson,
        bannerType = bannerType,
        hiddenBanner = hiddenBanner.instance()!!,
    )
}

internal object CourseFinder {
    fun isBanner(method: Method, bannerType: String): Boolean =
        method.returnType == bannerType && method.parameterTypes.drop(1).map { it.toString() } == listOf("Z", "I", "I")

    fun findsBanner(classDef: ClassDef, bannerType: String): Boolean =
        classDef.methods.any { isBanner(it, bannerType) }
}

private fun BytecodePatchContext.superclassOfPrinted(vararg texts: String): String =
    single("a state printed as ${texts.first()}") { classDef ->
        classDef.methods.any { method ->
            method.name == "toString" &&
                method.references<StringReference>(Opcode.CONST_STRING).map { it.string }.toList()
                    .containsAll(texts.toList())
        }
    }.superclass!!

private fun BytecodePatchContext.single(what: String, matches: (ClassDef) -> Boolean): ClassDef {
    val found = mutableListOf<ClassDef>()
    classDefForEach { if (matches(it)) found += it }
    return found.singleOrNull() ?: throw PatchException("Busuu: ${found.size} classes for $what: ${found.map { it.type }}")
}

private fun nestedIn(type: String): String = type.dropLast(1) + "$"

private fun ClassDef.instance(): StateInstance? =
    fields.singleOrNull { AccessFlags.STATIC.isSet(it.accessFlags) && it.type == type }
        ?.let { StateInstance("$type->${it.name}:$type") }

private fun Method.statesNamed(lessonType: String): Set<String> {
    val prefix = nestedIn(lessonType)
    val read = references<FieldReference>(Opcode.SGET_OBJECT).map { it.type }
    val checked = references<TypeReference>(Opcode.INSTANCE_OF).map { it.type }
    return (read + checked).filter { it.startsWith(prefix) }.toSet()
}

private inline fun <reified T> Method.references(opcode: Opcode): Sequence<T> =
    implementation?.instructions?.asSequence().orEmpty()
        .filter { it.opcode == opcode }
        .mapNotNull { (it as? ReferenceInstruction)?.reference as? T }
