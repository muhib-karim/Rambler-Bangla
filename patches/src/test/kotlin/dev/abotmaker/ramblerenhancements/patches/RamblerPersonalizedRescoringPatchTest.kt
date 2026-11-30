package dev.abotmaker.ramblerenhancements.patches

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Contract tests for the opt-in "Personalized Neural ASR Rescoring" patch.
 *
 * These are source/BytecodePatch-level contracts only: they prove the patch is registered as
 * opt-in, that it targets exactly the two Gboard 18.5.4 experiment flags, and that the injected
 * override bridge and its startup hook are exact and fail-closed. They do NOT prove on-device
 * behaviour.
 */
class RamblerPersonalizedRescoringPatchTest {
    @Test
    fun patchIsRegisteredOptInAndNamesThePersonalizationItEnables() {
        val patch = gboardPersonalizedNeuralRescoringPatch

        assertEquals("Personalized Neural ASR Rescoring", patch.name)
        assertFalse("Patch must be opt-in", patch.default)
        assertTrue(
            "Patch must be registered so it appears in the patch list",
            PatchCatalog.morpheRegistrations.contains(patch),
        )
        assertEquals(
            listOf(ramblerSharedExtensionPatch),
            patch.dependencies.toList(),
        )

        val description = patch.description.orEmpty()
        assertTrue(
            "Description must mention personalization: $description",
            description.contains("personaliz", ignoreCase = true),
        )
        assertTrue(
            "Description must say the rescoring runs on-device: $description",
            description.contains("on-device", ignoreCase = true),
        )
        assertTrue(
            "Description must carry the verified 18.5.4 target note: $description",
            description.contains("18.5.4"),
        )
        PERSONALIZED_NEURAL_RESCORING_FLAGS.forEach { flagName ->
            assertTrue(
                "Description must name the flag it forces ($flagName): $description",
                description.contains(flagName),
            )
        }
        assertTrue(
            "Description must state the opt-in/off-by-default behaviour: $description",
            description.contains("Off by default", ignoreCase = true),
        )

        val compatibility = patch.compatibility
        assertEquals(1, compatibility?.size)
        assertEquals(GBOARD_PACKAGE, compatibility!!.single().packageName)
        assertEquals(
            listOf(VERIFIED_GBOARD_VERSION, EXPERIMENTAL_GBOARD_VERSION),
            compatibility.single().targets.map { target -> target.version },
        )
    }

    @Test
    fun forcesExactlyTheTwoConfirmedGboard1854ExperimentFlags() {
        assertEquals(
            listOf(
                "enable_personalized_neural_rescoring_model",
                "enable_personalized_neural_rescoring_model_loader",
            ),
            PERSONALIZED_NEURAL_RESCORING_FLAGS,
        )
    }

    @Test
    fun helperBridgeForcesBothFlagsThroughTheNativeOverrideStore() {
        val body = personalizedRescoringHelperBody()

        PERSONALIZED_NEURAL_RESCORING_FLAGS.forEach { flagName ->
            assertTrue(
                "Helper must const-string $flagName: $body",
                body.contains("const-string v0, \"$flagName\""),
            )
        }
        assertEquals(
            "Helper must call applyOverride exactly once per flag",
            2,
            Regex(
                Regex.escape(
                    "$HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE->$HIDDEN_FLAG_OVERRIDE_APPLY_METHOD" +
                        "(Ljava/lang/String;Z)Z",
                ),
            ).findAll(body).count(),
        )
        assertTrue(
            "Helper must stay state-free: no field reads",
            !body.contains("sget"),
        )
        assertTrue(
            "Helper must stay state-free: no field writes",
            !body.contains("sput"),
        )
        assertTrue("Helper must end with return-void", body.trimEnd().endsWith("return-void"))
    }

    @Test
    fun helperIsAddedOnceWithControlledRegisters() {
        val runtimeClass = overrideRuntimeClass()
        addPersonalizedRescoringHelper(runtimeClass)
        addPersonalizedRescoringHelper(runtimeClass)

        val helpers = runtimeClass.methods.filter { it.name == PERSONALIZED_RESCORING_HELPER }
        assertEquals("Helper must be added exactly once", 1, helpers.size)
        val helper = helpers.single()
        assertEquals("()V", "(${helper.parameterTypes.joinToString("")})${helper.returnType}")
        assertTrue("Bridge must be callable without a receiver", AccessFlags.STATIC.isSet(helper.accessFlags))
        assertEquals(
            "Bridge must own its registers so the Gboard hook needs none",
            2,
            helper.implementation!!.registerCount,
        )
        assertTrue(
            "Bridge must not declare new fields on the extension class",
            runtimeClass.fields.isEmpty(),
        )
    }

    @Test
    fun helperIsFailClosedWhenTheOverrideEntryPointIsMissingOrNotStatic() {
        val missing = MutableClass(
            ImmutableClassDef(
                HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE,
                AccessFlags.PUBLIC.value,
                "Ljava/lang/Object;",
                emptyList(),
                null,
                emptySet(),
                emptyList(),
                emptyList(),
            ),
        )
        assertFailClosed { addPersonalizedRescoringHelper(missing) }

        val nonStatic = MutableClass(
            ImmutableClassDef(
                HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE,
                AccessFlags.PUBLIC.value,
                "Ljava/lang/Object;",
                emptyList(),
                null,
                emptySet(),
                emptyList(),
                listOf(applyOverrideMethod(static = false)),
            ),
        )
        assertFailClosed { addPersonalizedRescoringHelper(nonStatic) }
    }

    @Test
    fun startupHookIsAnArgumentLessStaticCallInsertedAfterLeadingHooks() {
        val method = startInputViewMethod(
            listOf(
                invokeStatic("Lcom/example/Other;->onStartInputViewStarted()V"),
                returnVoid(),
            ),
        )

        installPersonalizedRescoringStartupHook(method)
        installPersonalizedRescoringStartupHook(method)

        val instructions = method.implementation!!.instructions.toList()
        assertEquals("Hook must be inserted exactly once", 3, instructions.size)
        val hook = instructions[1] as ReferenceInstruction
        assertEquals(Opcode.INVOKE_STATIC, hook.opcode)
        val reference = hook.reference as MethodReference
        assertEquals(HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE, reference.definingClass)
        assertEquals(PERSONALIZED_RESCORING_HELPER, reference.name)
        assertTrue("Hook must pass no registers", reference.parameterTypes.isEmpty())
        assertEquals("V", reference.returnType)
        assertEquals(
            "Stock first hook must stay first",
            "onStartInputViewStarted",
            ((instructions[0] as ReferenceInstruction).reference as MethodReference).name,
        )
    }

    @Test
    fun startupHookIsFailClosedOnABodylessMethod() {
        val bodyless = MutableMethod(
            ImmutableMethod(
                "Lcom/example/Ime;",
                "onStartInputView",
                inputMethodParameters(),
                "V",
                AccessFlags.PUBLIC.value,
                emptySet(),
                emptySet(),
                null,
            ),
        )
        assertFailClosed { installPersonalizedRescoringStartupHook(bodyless) }
    }

    @Test
    fun imeCandidateSelectionIsFailClosed() {
        assertEquals(
            "Lcom/example/Ime;",
            selectPersonalizedRescoringImeClass(listOf("Lcom/example/Ime;")),
        )
        assertFailClosed { selectPersonalizedRescoringImeClass(emptyList()) }
        assertFailClosed {
            selectPersonalizedRescoringImeClass(
                listOf("Lcom/example/Ime;", "Lcom/example/OtherIme;"),
            )
        }
    }

    @Test
    fun bothStartupAnchorsAreHookedWhenTheImeDeclaresBoth() {
        val imeClass = syntheticImeClass(
            voidMethod("onCreate", emptyList()),
            voidMethod(
                "onStartInputView",
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
            ),
        )

        assertEquals(
            listOf("onCreate", "onStartInputView"),
            selectPersonalizedRescoringHookMethods(imeClass).map { it.name },
        )
        val withoutCreate = syntheticImeClass(
            voidMethod(
                "onStartInputView",
                listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
            ),
        )
        assertEquals(
            listOf("onStartInputView"),
            selectPersonalizedRescoringHookMethods(withoutCreate).map { it.name },
        )
    }

    @Test
    fun hookMethodSelectionIsFailClosed() {
        assertFailClosed {
            selectPersonalizedRescoringHookMethods(syntheticImeClass(voidMethod("onCreate", emptyList())))
        }
        assertFailClosed {
            selectPersonalizedRescoringHookMethods(
                syntheticImeClass(
                    voidMethod("onCreate", emptyList()),
                    voidMethod("onCreate", emptyList()),
                    voidMethod(
                        "onStartInputView",
                        listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
                    ),
                ),
            )
        }
    }

    private fun overrideRuntimeClass(): MutableClass = MutableClass(
        ImmutableClassDef(
            HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE,
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            listOf(applyOverrideMethod(static = true)),
        ),
    )

    private fun applyOverrideMethod(static: Boolean): ImmutableMethod = ImmutableMethod(
        HIDDEN_FLAG_OVERRIDE_RUNTIME_TYPE,
        HIDDEN_FLAG_OVERRIDE_APPLY_METHOD,
        listOf(
            ImmutableMethodParameter("Ljava/lang/String;", emptySet(), null),
            ImmutableMethodParameter("Z", emptySet(), null),
        ),
        "Z",
        AccessFlags.PUBLIC.value or (if (static) AccessFlags.STATIC.value else 0),
        emptySet(),
        emptySet(),
        null,
    )

    private fun startInputViewMethod(
        body: List<Instruction>,
    ): MutableMethod = MutableMethod(
        ImmutableMethod(
            "Lcom/example/Ime;",
            "onStartInputView",
            inputMethodParameters(),
            "V",
            AccessFlags.PUBLIC.value,
            emptySet(),
            emptySet(),
            ImmutableMethodImplementation(3, body, emptyList(), emptyList()),
        ),
    )

    private fun inputMethodParameters(): List<ImmutableMethodParameter> = listOf(
        ImmutableMethodParameter(
            "Landroid/view/inputmethod/EditorInfo;",
            emptySet(),
            null,
        ),
        ImmutableMethodParameter("Z", emptySet(), null),
    )

    private fun syntheticImeClass(vararg methods: ImmutableMethod): MutableClass = MutableClass(
        ImmutableClassDef(
            "Lcom/example/Ime;",
            AccessFlags.PUBLIC.value,
            "Landroid/inputmethodservice/InputMethodService;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            methods.toList(),
        ),
    )

    private fun voidMethod(name: String, parameterTypes: List<String>): ImmutableMethod =
        ImmutableMethod(
            "Lcom/example/Ime;",
            name,
            parameterTypes.map { parameterType ->
                ImmutableMethodParameter(parameterType, emptySet(), null)
            },
            "V",
            AccessFlags.PUBLIC.value,
            emptySet(),
            emptySet(),
            ImmutableMethodImplementation(3, listOf(returnVoid()), emptyList(), emptyList()),
        )

    private fun invokeStatic(reference: String): ImmutableInstruction35c {
        val owner = reference.substringBefore("->")
        val name = reference.substringAfter("->").substringBefore("(")
        return ImmutableInstruction35c(
            Opcode.INVOKE_STATIC,
            0,
            0,
            0,
            0,
            0,
            0,
            ImmutableMethodReference(owner, name, emptyList(), "V"),
        )
    }

    private fun returnVoid(): ImmutableInstruction10x = ImmutableInstruction10x(Opcode.RETURN_VOID)

    private fun assertFailClosed(block: () -> Unit) {
        try {
            block()
            fail("Expected PatchException")
        } catch (expected: PatchException) {
            assertTrue(
                "Fail-closed message must say what could not be resolved: ${expected.message}",
                expected.message.orEmpty().contains("FAIL-CLOSED"),
            )
        }
    }
}
