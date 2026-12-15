package dev.jason.gboardpatches.patches.gboard.features.emojibar

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import com.android.tools.smali.dexlib2.immutable.ImmutableAnnotation
import dev.jason.gboardpatches.patches.gboard.shared.isMethodReference
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeAbiCatalog
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeCallId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GboardEmojiFastAccessRowAllAppsPatchTest {
    private val extensionType = "Ljkw;"
    private val whitelistDescriptor = "Lobk;->w(Lrbd;Landroid/view/inputmethod/EditorInfo;)Z"
    private val privateFinal = AccessFlags.PRIVATE.value or AccessFlags.FINAL.value
    private val runtimeDescriptor = RuntimeAbiCatalog
        .abi(RuntimeCallId.EMOJI_FAST_ACCESS_ROW_RUNTIME_WHITELIST_OR_ALL_APPS)
        .reference

    @Test
    fun `stock whitelist verdict is widened by the runtime delegate`() {
        val method = buildStockActivationMethod()

        method.applyAllAppsActivation()

        val instructions = checkNotNull(method.implementation).instructions.toList()
        assertEquals(1, instructions.count { it.isMethodReference(runtimeDescriptor) })
        val delegateIndex = instructions.indexOfFirst { it.isMethodReference(runtimeDescriptor) }
        assertEquals(
            "Lhcp;->A()Landroid/content/Context;",
            (instructions[delegateIndex - 2] as ReferenceInstruction).reference.toString(),
        )
        assertEquals("MOVE_RESULT_OBJECT", instructions[delegateIndex - 1].normalizedOpcode())
        assertEquals(
            0,
            (instructions[delegateIndex - 1] as OneRegisterInstruction).registerA,
        )
        assertEquals("MOVE_RESULT", instructions[delegateIndex + 1].normalizedOpcode())
        assertEquals(
            2,
            (instructions[delegateIndex + 1] as OneRegisterInstruction).registerA,
        )
        assertEquals(1, instructions.count { it.isMethodReference(whitelistDescriptor) })
    }

    @Test
    fun `reapplying the transformation is idempotent`() {
        val method = buildStockActivationMethod()

        method.applyAllAppsActivation()
        val once = checkNotNull(method.implementation).instructions.toList()
        method.applyAllAppsActivation()
        val twice = checkNotNull(method.implementation).instructions.toList()

        assertEquals(once.size, twice.size)
        assertEquals(
            once.map { instruction -> instruction.opcode },
            twice.map { instruction -> instruction.opcode },
        )
        assertEquals(1, twice.count { it.isMethodReference(runtimeDescriptor) })
    }

    @Test
    fun `duplicate delegate is refused instead of patched`() {
        val method = buildStockActivationMethod()
        method.addInstructions(
            3,
            """
                invoke-static {p1, v0}, $runtimeDescriptor
                move-result p1
                invoke-static {p1, v0}, $runtimeDescriptor
                move-result p1
            """.trimIndent(),
        )

        assertThrows(IllegalStateException::class.java) { method.applyAllAppsActivation() }
    }

    @Test
    fun `missing whitelist check is refused`() {
        val method = ImmutableMethod(
            extensionType,
            "ai",
            activationParameters(),
            "Z",
            privateFinal,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(5),
        ).toMutable()
        method.addInstructions(
            0,
            """
                const/4 p1, 0x1
                return p1
            """.trimIndent(),
        )

        assertThrows(IllegalStateException::class.java) { method.applyAllAppsActivation() }
    }

    @Test
    fun `non-target method is refused`() {
        val method = ImmutableMethod(
            extensionType,
            "ah",
            emptyList(),
            "Z",
            privateFinal,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(4),
        ).toMutable()
        method.addInstructions(0, "const/4 p0, 0x0\nreturn p0")

        assertThrows(IllegalStateException::class.java) { method.applyAllAppsActivation() }
    }

    private fun activationParameters() = listOf(
        ImmutableMethodParameter("Lpev;", emptySet<ImmutableAnnotation>(), null),
        ImmutableMethodParameter("Lqch;", emptySet<ImmutableAnnotation>(), null),
        ImmutableMethodParameter(
            "Landroid/view/inputmethod/EditorInfo;",
            emptySet<ImmutableAnnotation>(),
            null,
        ),
    )

    private fun Instruction.normalizedOpcode(): String =
        opcode.name.uppercase().replace('-', '_')

    private fun buildStockActivationMethod(): MutableMethod {
        val method = ImmutableMethod(
            extensionType,
            "ai",
            activationParameters(),
            "Z",
            privateFinal,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(5),
        ).toMutable()
        method.addInstructions(
            0,
            """
                iget-object p1, p0, $extensionType->s:Lrbd;
                invoke-static {p1, p3}, $whitelistDescriptor
                move-result p1
                if-nez p1, :cond_63
                const/4 p0, 0x0
                return p0
                :cond_63
                const/4 p0, 0x1
                return p0
            """.trimIndent(),
        )
        return method
    }
}
