package dev.jason.gboardpatches.patches.gboard.features.settingshomepage

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.immutable.ImmutableAnnotation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import dev.jason.gboardpatches.patches.gboard.shared.isMethodReference
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeAbiCatalog
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeCallId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GboardHelpFeedbackBytecodePatchTest {
    private val publicFinal = AccessFlags.PUBLIC.value or AccessFlags.FINAL.value
    private val runtimeDescriptor = RuntimeAbiCatalog
        .abi(RuntimeCallId.HELP_FEEDBACK_RUNTIME_OPEN_GITHUB_ISSUES)
        .reference

    @Test
    fun `stock help listener gets a cid seven redirect to GitHub issues`() {
        val method = buildStockListener()

        method.applyHelpFeedbackRedirect()

        val instructions = checkNotNull(method.implementation).instructions.toList()
        assertEquals(1, instructions.count { it.isMethodReference(runtimeDescriptor) })
        assertEquals("MOVE_OBJECT_FROM16", instructions[0].opcode.name.uppercase().replace('-', '_').replace('/', '_'))
        assertEquals(
            "Lfbx;->\$cid:I",
            (instructions[1] as ReferenceInstruction).reference.toString(),
        )
        assertTrue(instructions.any { it.opcode.name == "return" })
    }

    @Test
    fun `reapplying the transformation is idempotent`() {
        val method = buildStockListener()

        method.applyHelpFeedbackRedirect()
        val once = checkNotNull(method.implementation).instructions.toList()
        method.applyHelpFeedbackRedirect()
        val twice = checkNotNull(method.implementation).instructions.toList()

        assertEquals(once.size, twice.size)
        assertEquals(
            once.map { instruction -> instruction.opcode },
            twice.map { instruction -> instruction.opcode },
        )
        assertEquals(1, twice.count { it.isMethodReference(runtimeDescriptor) })
    }

    @Test
    fun `unexpected register count is refused`() {
        val method = buildStockListener(registerCount = 51)

        assertThrows(IllegalStateException::class.java) { method.applyHelpFeedbackRedirect() }
    }

    @Test
    fun `missing cid dispatch is refused`() {
        val method = ImmutableMethod(
            "Lfbx;",
            "b",
            listenerParameters(),
            "Z",
            publicFinal,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(52),
        ).toMutable()
        method.addInstructions(0, "const/4 v0, 0x0\nreturn v0")

        assertThrows(IllegalStateException::class.java) { method.applyHelpFeedbackRedirect() }
    }

    @Test
    fun `duplicate delegate is refused instead of patched`() {
        val method = buildStockListener()
        method.addInstructions(
            1,
            """
                invoke-static {v0}, $runtimeDescriptor
                invoke-static {v0}, $runtimeDescriptor
            """.trimIndent(),
        )

        assertThrows(IllegalStateException::class.java) { method.applyHelpFeedbackRedirect() }
    }

    @Test
    fun `non-target method is refused`() {
        val method = ImmutableMethod(
            "Lfbx;",
            "other",
            listenerParameters(),
            "Z",
            publicFinal,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(52),
        ).toMutable()
        method.addInstructions(0, "const/4 v0, 0x0\nreturn v0")

        assertThrows(IllegalStateException::class.java) { method.applyHelpFeedbackRedirect() }
    }

    private fun listenerParameters() = listOf(
        ImmutableMethodParameter(
            "Landroidx/preference/Preference;",
            emptySet<ImmutableAnnotation>(),
            null,
        ),
    )

    private fun buildStockListener(registerCount: Int = 52): MutableMethod {
        val method = ImmutableMethod(
            "Lfbx;",
            "b",
            listenerParameters(),
            "Z",
            publicFinal,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(registerCount),
        ).toMutable()
        method.addInstructions(
            0,
            """
                move-object/from16 v0, p0
                iget v1, v0, Lfbx;->${'$'}cid:I
                const/4 v0, 0x0
                return v0
            """.trimIndent(),
        )
        return method
    }
}
