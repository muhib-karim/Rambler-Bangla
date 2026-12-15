package dev.jason.gboardpatches.patches.gboard.features.emojibar

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.removeInstructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import dev.jason.gboardpatches.patches.gboard.shared.VerifiedTransformationPlan
import dev.jason.gboardpatches.patches.gboard.shared.VerifiedTransformationState
import dev.jason.gboardpatches.patches.gboard.shared.applyVerified
import dev.jason.gboardpatches.patches.gboard.shared.gboardPatchesExtensionCarrierPatch
import dev.jason.gboardpatches.patches.gboard.shared.isMethodReference
import dev.jason.gboardpatches.patches.gboard.shared.isMethodReferenceInClass
import dev.jason.gboardpatches.patches.gboard.shared.isOpcode
import dev.jason.gboardpatches.patches.gboard.shared.mutableClass
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeAbiCatalog
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeCallEmitter
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeCallId
import dev.jason.gboardpatches.patches.shared.Constants.COMPATIBILITY_GBOARD

private const val FAST_ACCESS_ROW_PEER_CLASS = "Ljlh;"
private const val FAST_ACCESS_ROW_CONTROLLER_CLASS = "Ljlc;"
private const val KEYBOARD_VIEW_CLASS =
    "Lcom/google/android/libraries/inputmethod/widgets/SoftKeyboardView;"
private const val TARGET_METHOD_NAME = "h"
private const val TARGET_DESCRIPTOR = "$FAST_ACCESS_ROW_PEER_CLASS->h()V"
private const val STOCK_REGISTER_COUNT = 3
private const val KEYBOARD_VIEW_FIELD =
    "$FAST_ACCESS_ROW_PEER_CLASS->r:$KEYBOARD_VIEW_CLASS"
private const val ROW_CONTROLLER_FIELD =
    "$FAST_ACCESS_ROW_PEER_CLASS->i:$FAST_ACCESS_ROW_CONTROLLER_CLASS"
private const val PENDING_LOAD_FIELD = "$FAST_ACCESS_ROW_PEER_CLASS->v:Loot;"
private const val STOCK_ROW_CLOSE_DESCRIPTOR = "$FAST_ACCESS_ROW_CONTROLLER_CLASS->close()V"
private val ROW_CLOSE_RUNTIME_CALL =
    RuntimeCallId.EMOJI_FAST_ACCESS_ROW_RUNTIME_CLOSE_UNLESS_KEYBOARD_VISIBLE
private val ROW_CLOSE_RUNTIME_DESCRIPTOR = RuntimeAbiCatalog.abi(ROW_CLOSE_RUNTIME_CALL).reference
internal val REPLACEMENT_ROW_CLOSE = buildString {
    append("iget-object v1, p0, ").append(KEYBOARD_VIEW_FIELD).append('\n')
    append(RuntimeCallEmitter.invoke(ROW_CLOSE_RUNTIME_CALL, "v0, v1")).append('\n')
    // The keyboard view read clobbers v1, which the stock field reset stores into the
    // Ljlc-typed controller field. Restore the null literal the stock body would have stored.
    append("const/4 v1, 0x0")
}

internal val gboardEmojiFastAccessRowBytecodePatch = bytecodePatch(
    description = "在快速表情列關閉時保留仍顯示中的鍵盤列，避免切換語言時整列重繪閃爍。",
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    dependsOn(gboardPatchesExtensionCarrierPatch)

    execute {
        mutableClass(FAST_ACCESS_ROW_PEER_CLASS).methods
            .single { method ->
                method.definingClass == FAST_ACCESS_ROW_PEER_CLASS &&
                    method.name == TARGET_METHOD_NAME &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == "V"
            }
            .applyStableRowClose()
    }
}

internal fun MutableMethod.applyStableRowClose(): MutableMethod {
    requireExactTarget()
    return applyVerified(
        VerifiedTransformationPlan(
            targetName = TARGET_DESCRIPTOR,
            classify = MutableMethod::classifyStableRowClose,
            mutate = { method ->
                // Swap exactly one stock instruction: the unconditional row collapse. The stock
                // field reset (`iput-object v1, p0, i`), the pending-loader cancel and the
                // recycler listener teardown that follow it must stay untouched.
                val index = method.rowCloseInstructionIndex()
                method.removeInstructions(index, 1)
                method.addInstructions(index, REPLACEMENT_ROW_CLOSE)
                method
            },
        ),
    )
}

private fun MutableMethod.classifyStableRowClose(): VerifiedTransformationState {
    val instructions = implementation?.instructions
        ?: error("No instructions available in $TARGET_DESCRIPTOR")
    return when (instructions.count { it.isMethodReference(ROW_CLOSE_RUNTIME_DESCRIPTOR) }) {
        0 -> {
            validateStockBody(instructions)
            VerifiedTransformationState.STOCK
        }
        1 -> {
            validateCompletedPatch(instructions)
            VerifiedTransformationState.PATCHED
        }
        else -> VerifiedTransformationState.MALFORMED
    }
}

private fun MutableMethod.requireExactTarget() {
    check(
        definingClass == FAST_ACCESS_ROW_PEER_CLASS &&
            name == TARGET_METHOD_NAME &&
            parameterTypes.isEmpty() &&
            returnType == "V",
    ) {
        "Refusing non-target fast-access row method " + definingClass + "->" + name
    }
}

private fun MutableMethod.validateStockBody(instructions: List<Instruction>) {
    val implementation = implementation ?: error("No instructions available in $TARGET_DESCRIPTOR")
    check(implementation.registerCount == STOCK_REGISTER_COUNT) {
        "Unexpected register count in $TARGET_DESCRIPTOR: " + implementation.registerCount
    }
    check(implementation.tryBlocks.isEmpty()) {
        "Unexpected try blocks in exact $TARGET_DESCRIPTOR"
    }
    check(instructions.count { it.isMethodReferenceInClass(FAST_ACCESS_ROW_CONTROLLER_CLASS) } == 1) {
        "$TARGET_DESCRIPTOR must call exactly one row controller method"
    }
    val index = rowCloseInstructionIndex()
    check(instructions[index].isMethodReference(STOCK_ROW_CLOSE_DESCRIPTOR)) {
        "$TARGET_DESCRIPTOR row controller call is not the expected collapse"
    }
    check(instructions.drop(index).any { it.isFieldWriteOf(ROW_CONTROLLER_FIELD) }) {
        "$TARGET_DESCRIPTOR is missing the stock row controller field reset"
    }
    check(instructions.drop(index).any { it.isFieldReadOf(PENDING_LOAD_FIELD) }) {
        "$TARGET_DESCRIPTOR is missing the stock pending-loader cancel"
    }
    check(instructions.lastOrNull()?.isOpcode("RETURN_VOID") == true) {
        "$TARGET_DESCRIPTOR does not end with return-void"
    }
}

private fun MutableMethod.validateCompletedPatch(instructions: List<Instruction>) {
    requireExactTarget()
    val index = rowCloseInstructionIndex()
    check(index + 3 < instructions.size) {
        "$TARGET_DESCRIPTOR patched close sequence is truncated"
    }
    check(instructions[index].isFieldReadOf(KEYBOARD_VIEW_FIELD)) {
        "$TARGET_DESCRIPTOR patched keyboard view read is missing or malformed"
    }
    check(instructions[index + 1].isMethodReference(ROW_CLOSE_RUNTIME_DESCRIPTOR)) {
        "$TARGET_DESCRIPTOR patched runtime delegate is missing or malformed"
    }
    check(instructions[index + 2].isZeroLiteralToRegister(1)) {
        "$TARGET_DESCRIPTOR patched null restore for v1 is missing or malformed"
    }
    check(
        instructions[index + 3].isFieldWriteOf(ROW_CONTROLLER_FIELD) &&
            (instructions[index + 3] as OneRegisterInstruction).registerA == 1,
    ) {
        "$TARGET_DESCRIPTOR lost the stock row controller field reset"
    }
    check(instructions.none { it.isMethodReference(STOCK_ROW_CLOSE_DESCRIPTOR) }) {
        "$TARGET_DESCRIPTOR still contains the stock row collapse"
    }
    check(instructions.drop(index).any { it.isFieldReadOf(PENDING_LOAD_FIELD) }) {
        "$TARGET_DESCRIPTOR lost the stock pending-loader cancel"
    }
    check(instructions.lastOrNull()?.isOpcode("RETURN_VOID") == true) {
        "$TARGET_DESCRIPTOR does not end with return-void"
    }
}

private fun MutableMethod.rowCloseInstructionIndex(): Int {
    val instructions = implementation?.instructions
        ?: error("No instructions available in $TARGET_DESCRIPTOR")
    val indices = instructions.indices.filter { index ->
        val instruction = instructions[index]
        instruction.isMethodReference(STOCK_ROW_CLOSE_DESCRIPTOR) ||
            instruction.isMethodReference(ROW_CLOSE_RUNTIME_DESCRIPTOR)
    }
    check(indices.size == 1) {
        "$TARGET_DESCRIPTOR must contain exactly one row controller close sequence"
    }
    val index = indices.single()
    if (instructions[index].isMethodReference(ROW_CLOSE_RUNTIME_DESCRIPTOR)) {
        check(index > 0 && instructions[index - 1].isFieldReadOf(KEYBOARD_VIEW_FIELD)) {
            "$TARGET_DESCRIPTOR patched close sequence is missing its keyboard view read"
        }
        return index - 1
    }
    return index
}

private fun Instruction.isFieldReadOf(descriptor: String): Boolean =
    opcode.name.startsWith("iget") &&
        ((this as? ReferenceInstruction)?.reference as? FieldReference)?.toString() == descriptor

private fun Instruction.isFieldWriteOf(descriptor: String): Boolean =
    opcode.name.startsWith("iput") &&
        ((this as? ReferenceInstruction)?.reference as? FieldReference)?.toString() == descriptor

private fun Instruction.isZeroLiteralToRegister(register: Int): Boolean =
    opcode.name.replace('-', '_').replace('/', '_').uppercase() == "CONST_4" &&
        (this as? OneRegisterInstruction)?.registerA == register
