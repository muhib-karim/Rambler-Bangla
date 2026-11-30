/*
 * Rambler Bangla - opt-in on-device personalized neural ASR rescoring for Gboard 18.5.4.
 *
 * Gboard 18.5.4 ships its own personalized neural rescoring model for ASR, gated behind two
 * experiment flags that are off in stock builds:
 *   enable_personalized_neural_rescoring_model
 *   enable_personalized_neural_rescoring_model_loader
 *
 * This patch forces both flags through Gboard's own native OVERRIDE flag layer - the same
 * mechanism the "Hidden Flags Override" patch already uses through
 * RamblerHiddenFlagOverrideRuntime.applyOverride(String, boolean). The Gboard flag getters keep
 * running; their OVERRIDE layer simply reads `true` for these two names.
 *
 * Fail-closed by construction:
 *  - the InputMethodService class that hosts the startup hook must resolve to exactly one match,
 *    else PatchException;
 *  - the runtime override entry point must exist with the exact (String, boolean) Z shape, else
 *    PatchException;
 *  - nothing is guessed: no flag name is derived, no class is picked from a list of candidates.
 */
package dev.abotmaker.ramblerenhancements.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

/** The two Gboard 18.5.4 experiment flags confirmed in the APK string table. */
internal val PERSONALIZED_NEURAL_RESCORING_FLAGS = listOf(
    "enable_personalized_neural_rescoring_model",
    "enable_personalized_neural_rescoring_model_loader",
)

internal const val HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE =
    "Ldev/abotmaker/ramblerenhancements/RamblerHiddenFlagOverrideRuntime;"
internal const val HIDDEN_FLAG_OVERRIDE_APPLY_METHOD = "applyOverride"
internal const val PERSONALIZED_RESCORING_HELPER = "applyPersonalizedNeuralRescoringOverride"

private const val EDITOR_INFO_TYPE = "Landroid/view/inputmethod/EditorInfo;"
private const val INPUT_VIEW_TYPE = "Lcom/google/android/libraries/inputmethod/inputview/InputView;"

@Suppress("unused")
val gboardPersonalizedNeuralRescoringPatch = bytecodePatch(
    name = "Personalized Neural ASR Rescoring",
    description = "Opt-in on-device personalization for voice typing: forces Gboard's own " +
        "personalized neural rescoring model and its loader " +
        "(enable_personalized_neural_rescoring_model, " +
        "enable_personalized_neural_rescoring_model_loader) on through Gboard's native OVERRIDE " +
        "flag layer, so recognition output can be rescored against your own corrections. This " +
        "patch only flips those two experiment flags; it adds no network path of its own. " +
        "Off by default. Verified on Gboard 18.5.4; unverified on newer builds.",
    default = false,
) {
    compatibleWith(COMPATIBILITY_GBOARD)
    dependsOn(
        ramblerSharedExtensionPatch,
    )

    execute { }

    finalize {
        installPersonalizedNeuralRescoringOverrides(this)
    }
}

internal fun installPersonalizedNeuralRescoringOverrides(context: BytecodePatchContext) {
    val imeClassType = resolvePersonalizedRescoringImeClass(context)
    val runtimeClass = runCatching {
        context.mutableClassDefBy(HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE)
    }.getOrNull() ?: throw PatchException(
        "FAIL-CLOSED: Personalized neural rescoring needs the Rambler Enhancements extension " +
            "class $HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE, which is missing from the patched APK.",
    )
    addPersonalizedRescoringHelper(runtimeClass)
    selectPersonalizedRescoringHookMethods(context.mutableClassDefBy(imeClassType))
        .forEach(::installPersonalizedRescoringStartupHook)
}

/**
 * Hooks the bridge into IME service creation and on every keyboard show, so a flag store that is
 * not ready during early startup cannot silently swallow the patch: the next show re-applies it.
 */
internal fun selectPersonalizedRescoringHookMethods(imeClass: MutableClass): List<MutableMethod> {
    val onCreate = imeClass.methods.filter { method ->
        method.name == "onCreate" &&
            method.parameterTypes.isEmpty() &&
            method.returnType == "V" &&
            method.implementation != null
    }
    if (onCreate.size > 1) {
        throw PatchException(
            "FAIL-CLOSED: ${imeClass.type} declares ${onCreate.size} onCreate()V bodies; " +
                "refusing to guess which one starts Gboard's input method service.",
        )
    }
    val onStartInputView = imeClass.methods.filter { method ->
        method.name == "onStartInputView" &&
            method.parameterTypes.map { parameterType -> parameterType.toString() } ==
            listOf(EDITOR_INFO_TYPE, "Z") &&
            method.returnType == "V" &&
            method.implementation != null
    }
    if (onStartInputView.size != 1) {
        throw PatchException(
            "FAIL-CLOSED: ${imeClass.type} must declare exactly one " +
                "onStartInputView($EDITOR_INFO_TYPE Z)V body, found ${onStartInputView.size}.",
        )
    }
    return listOfNotNull(onCreate.firstOrNull(), onStartInputView.single())
}

internal fun selectPersonalizedRescoringImeClass(candidates: List<String>): String {
    if (candidates.size == 1) {
        return candidates.single()
    }
    throw PatchException(
        "FAIL-CLOSED: Expected exactly 1 Gboard InputMethodService class owning an InputView " +
            "field plus onStartInputView/onUpdateSelection/onWindowHidden, found " +
            "${candidates.size}: ${candidates.sorted()}",
    )
}

internal fun resolvePersonalizedRescoringImeClass(context: BytecodePatchContext): String {
    val candidates = mutableListOf<String>()
    context.classDefForEach { classDef ->
        if (!classDef.hasStartInputView()) return@classDefForEach
        if (!classDef.hasUpdateSelection()) return@classDefForEach
        if (!classDef.hasWindowHidden()) return@classDefForEach
        if (classDef.instanceFields.none { field -> field.type == INPUT_VIEW_TYPE }) {
            return@classDefForEach
        }
        candidates += classDef.type
    }
    return selectPersonalizedRescoringImeClass(candidates)
}

private fun ClassDef.hasStartInputView(): Boolean = methods.any { method ->
    method.name == "onStartInputView" &&
        method.parameterTypes.map { parameterType -> parameterType.toString() } ==
        listOf(EDITOR_INFO_TYPE, "Z") &&
        method.returnType == "V"
}

private fun ClassDef.hasUpdateSelection(): Boolean = methods.any { method ->
    method.name == "onUpdateSelection" &&
        method.parameterTypes.map { parameterType -> parameterType.toString() } ==
        List(6) { "I" } &&
        method.returnType == "V"
}

private fun ClassDef.hasWindowHidden(): Boolean = methods.any { method ->
    method.name == "onWindowHidden" && method.parameterTypes.isEmpty() && method.returnType == "V"
}

/**
 * Adds (once) the zero-argument bridge that writes both experiment flags into Gboard's native
 * OVERRIDE layer. It lives on the Rambler extension class so the smali registers are ours and the
 * Gboard startup hook only needs an argument-less `invoke-static`. Re-writing the same override is
 * harmless, so the bridge is simply re-run on every hook - no state to get lost.
 */
internal fun addPersonalizedRescoringHelper(runtimeClass: MutableClass) {
    val applyOverride = runtimeClass.methods.filter { method ->
        method.name == HIDDEN_FLAG_OVERRIDE_APPLY_METHOD &&
            method.parameterTypes.map { parameterType -> parameterType.toString() } ==
            listOf("Ljava/lang/String;", "Z") &&
            method.returnType == "Z"
    }
    if (applyOverride.size != 1) {
        throw PatchException(
            "FAIL-CLOSED: ${runtimeClass.type} must declare exactly one " +
                "$HIDDEN_FLAG_OVERRIDE_APPLY_METHOD(Ljava/lang/String;Z)Z override entry " +
                "point, found ${applyOverride.size}.",
        )
    }
    if (!AccessFlags.STATIC.isSet(applyOverride.single().accessFlags)) {
        throw PatchException(
            "FAIL-CLOSED: ${runtimeClass.type}->$HIDDEN_FLAG_OVERRIDE_APPLY_METHOD must be " +
                "static; the personalized rescoring bridge calls it without a receiver.",
        )
    }
    runtimeClass.addHelperMethodIfMissing(
        name = PERSONALIZED_RESCORING_HELPER,
        parameterTypes = emptyList(),
        returnType = "V",
        accessFlags = AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        registerCount = 2,
        body = personalizedRescoringHelperBody(),
    )
}

internal fun personalizedRescoringHelperBody(): String {
    val owner = HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE
    val apply = "$owner->$HIDDEN_FLAG_OVERRIDE_APPLY_METHOD(Ljava/lang/String;Z)Z"
    return """
        const/4 v1, 0x1
        const-string v0, "${PERSONALIZED_NEURAL_RESCORING_FLAGS[0]}"
        invoke-static {v0, v1}, $apply
        const-string v0, "${PERSONALIZED_NEURAL_RESCORING_FLAGS[1]}"
        invoke-static {v0, v1}, $apply
        return-void
    """.trimIndent()
}

/**
 * Hooks the bridge into an input method service lifecycle method (service creation, then every
 * keyboard show) so the flag write lands after Gboard's own flag plumbing exists and well before
 * any dictation. Idempotent: re-running the patch never stacks the call.
 */
internal fun installPersonalizedRescoringStartupHook(hookTarget: MutableMethod) {
    val instructions = hookTarget.implementation?.instructions?.toList()
        ?: throw PatchException(
            "FAIL-CLOSED: ${hookTarget.definingClass}->${hookTarget.name} has no body to hook.",
        )
    val alreadyHooked = instructions.any { instruction ->
        val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
            ?: return@any false
        reference.definingClass == HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE &&
            reference.name == PERSONALIZED_RESCORING_HELPER &&
            reference.parameterTypes.isEmpty() &&
            reference.returnType == "V"
    }
    if (alreadyHooked) return

    var insertAt = 0
    while (
        insertAt < instructions.size &&
        (instructions[insertAt].opcode == Opcode.INVOKE_STATIC ||
            instructions[insertAt].opcode == Opcode.INVOKE_STATIC_RANGE)
    ) {
        insertAt++
    }
    hookTarget.addInstructions(
        insertAt,
        "invoke-static {}, $HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE->$PERSONALIZED_RESCORING_HELPER()V",
    )
}
