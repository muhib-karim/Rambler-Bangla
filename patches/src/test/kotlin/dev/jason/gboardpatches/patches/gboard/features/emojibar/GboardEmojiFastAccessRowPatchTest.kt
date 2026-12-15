package dev.jason.gboardpatches.patches.gboard.features.emojibar

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import dev.jason.gboardpatches.patches.gboard.shared.isMethodReference
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeAbiCatalog
import dev.jason.gboardpatches.patches.gboard.shared.runtimeabi.RuntimeCallId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GboardEmojiFastAccessRowPatchTest {
    private val peerType = "Ljlh;"
    private val controllerType = "Ljlc;"
    private val keyboardViewType =
        "Lcom/google/android/libraries/inputmethod/widgets/SoftKeyboardView;"
    private val publicFinal = AccessFlags.PUBLIC.value or AccessFlags.FINAL.value
    private val runtimeDescriptor = RuntimeAbiCatalog
        .abi(RuntimeCallId.EMOJI_FAST_ACCESS_ROW_RUNTIME_CLOSE_UNLESS_KEYBOARD_VISIBLE)
        .reference

    @Test
    fun `stock close is replaced by the guarded runtime collapse`() {
        val method = buildStockCloseMethod()

        method.applyStableRowClose()

        val instructions = checkNotNull(method.implementation).instructions.toList()
        assertEquals(1, instructions.count { it.isMethodReference(runtimeDescriptor) })
        assertTrue(
            instructions.none {
                (it as? ReferenceInstruction)?.reference?.toString() ==
                    "$controllerType->close()V"
            },
        )
        val delegateIndex = instructions.indexOfFirst { it.isMethodReference(runtimeDescriptor) }
        assertEquals(
            "$peerType->r:$keyboardViewType",
            instructions[delegateIndex - 1].let { instruction ->
                (instruction as? ReferenceInstruction)?.reference?.toString()
            },
        )
        assertEquals(
            "CONST_4 v1",
            instructions[delegateIndex + 1].let { instruction ->
                instruction.opcode.name.replace('-', '_').replace('/', '_').uppercase() +
                    " v1"
            },
        )
        assertEquals(3, checkNotNull(method.implementation).registerCount)
    }

    @Test
    fun `stock field reset and pending loader teardown survive the patch`() {
        val method = buildStockCloseMethod()

        method.applyStableRowClose()

        val instructions = checkNotNull(method.implementation).instructions.toList()
        assertTrue(
            "row controller field reset was dropped",
            instructions.any { instruction ->
                (instruction as? ReferenceInstruction)?.reference?.toString() ==
                    "$peerType->i:$controllerType" &&
                    instruction.opcode.name.startsWith("iput")
            },
        )
        assertTrue(
            "pending loader cancel was dropped",
            instructions.any { instruction ->
                (instruction as? ReferenceInstruction)?.reference?.toString() ==
                    "$peerType->v:Loot;"
            },
        )
        assertEquals("RETURN_VOID", instructions.last().opcode.name.uppercase().replace('-', '_'))
        assertEquals(11, instructions.size)
    }

    @Test
    fun `reapplying the transformation is idempotent`() {
        val method = buildStockCloseMethod()

        method.applyStableRowClose()
        val once = checkNotNull(method.implementation).instructions.toList()
        method.applyStableRowClose()
        val twice = checkNotNull(method.implementation).instructions.toList()

        assertEquals(once.size, twice.size)
        assertEquals(
            once.map { instruction -> instruction.opcode },
            twice.map { instruction -> instruction.opcode },
        )
        assertEquals(1, twice.count { it.isMethodReference(runtimeDescriptor) })
    }

    @Test
    fun `double stock close is refused instead of patched`() {
        val method = buildStockCloseMethod()
        method.addInstructions(
            2,
            """
                invoke-virtual {v0}, $controllerType->close()V
            """.trimIndent(),
        )

        assertThrows(IllegalStateException::class.java) { method.applyStableRowClose() }
    }

    @Test
    fun `unexpected register count is refused`() {
        val method = buildStockCloseMethod(registerCount = 4)

        assertThrows(IllegalStateException::class.java) { method.applyStableRowClose() }
    }

    @Test
    fun `non-target method is refused`() {
        val method = ImmutableMethod(
            peerType,
            "e",
            emptyList(),
            "V",
            publicFinal,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(3),
        ).toMutable()
        method.addInstructions(0, "return-void")

        assertThrows(IllegalStateException::class.java) { method.applyStableRowClose() }
    }

    private fun buildStockCloseMethod(registerCount: Int = 3): MutableMethod {
        val method = ImmutableMethod(
            peerType,
            "h",
            emptyList(),
            "V",
            publicFinal,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(registerCount),
        ).toMutable()
        method.addInstructions(
            0,
            """
                const/4 v1, 0x0
                iget-object v0, p0, $peerType->i:$controllerType
                if-eqz v0, :cond_d
                invoke-virtual {v0}, $controllerType->close()V
                iput-object v1, p0, $peerType->i:$controllerType
                :cond_d
                iget-object v0, p0, $peerType->v:Loot;
                invoke-static {v0}, Lopg;->f(Ljava/util/concurrent/Future;)V
                iput-object v1, p0, $peerType->v:Loot;
                return-void
            """.trimIndent(),
        )
        return method
    }
}
