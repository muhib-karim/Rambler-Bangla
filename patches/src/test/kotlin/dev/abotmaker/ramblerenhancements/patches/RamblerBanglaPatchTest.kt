package dev.abotmaker.ramblerenhancements.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RamblerBanglaPatchTest {
    private val stockHinglishRule =
        "\n3. Hinglish Override: For any combination of Indian languages (e.g., Hindi, Bengali, Marathi, Kannada, etc.) and English, override all native script defaults. Transcribe and edit exclusively in Romanized script (Hinglish/Banglish). Example: Use \"Aap kaise ho?\" instead of \"\u0906\u092a \u0915\u0948\u0938\u0947 \u0939\u0948\u0902?\".\n"

    private fun escapeSmali(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

    private fun buildSynthetic1854Builder(ruleLiteral: String = stockHinglishRule) =
        ImmutableMethod(
            "Lfja;",
            "d",
            listOf(
                ImmutableMethodParameter("Ljava/lang/String;", emptySet(), null),
                ImmutableMethodParameter("Ljava/lang/String;", emptySet(), null),
            ),
            "Ljava/lang/String;",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(6),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                move-object v0, p0
                move-object v1, p1
                const-string v2, "{HINGLISH_OVERRIDE_RULE}"
                const-string v3, "${escapeSmali(ruleLiteral)}"
                invoke-virtual {v0, v2, v3}, Ljava/lang/String;->replace(Ljava/lang/CharSequence;Ljava/lang/CharSequence;)Ljava/lang/String;
                move-result-object v0
                const-string v2, "{ENABLED_LANGUAGES}"
                invoke-virtual {v0, v2, v1}, Ljava/lang/String;->replace(Ljava/lang/CharSequence;Ljava/lang/CharSequence;)Ljava/lang/String;
                move-result-object v0
                return-object v0
                """.trimIndent(),
            )
        }

    @Test
    fun patchesGboard1854OrderAndRejectsDoublePatching() {
        val builder = buildSynthetic1854Builder()
        val targets = analyzeBanglaLiteBuilder(builder)
        assertEquals(3, targets.ruleRegister)
        assertEquals(1, targets.languagesRegister)
        assertEquals(0, targets.promptResultRegister)

        installBanglaLiteScriptHooks(targets)

        val refs = builder.implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertTrue(refs.any { it.contains("selectHinglishOverrideRule") })
        assertTrue(refs.any { it.contains("rewriteCleanupPromptScriptGate") })

        // Fail-closed on second patch attempt
        try {
            analyzeBanglaLiteBuilder(builder)
            fail("Expected double-patch attempt to fail closed")
        } catch (expected: PatchException) {
            assertTrue(expected.message.orEmpty().contains("already installed"))
        }
    }

    @Test
    fun failsClosedOnDriftedHinglishOverrideFingerprint() {
        val drifted = buildSynthetic1854Builder(stockHinglishRule + "!")
        try {
            analyzeBanglaLiteBuilder(drifted)
            fail("Expected drifted Hinglish rule fingerprint to fail closed")
        } catch (expected: PatchException) {
            assertTrue(expected.message.orEmpty().contains("FAIL-CLOSED"))
        }
    }

    @Test
    fun amoledDarkKeyboardPatchesPaletteConstructorAndIsIdempotent() {
        val ctor = ImmutableMethod(
            "Lrmt;",
            "<init>",
            listOf(
                ImmutableMethodParameter("Landroid/content/Context;", emptySet(), null),
                ImmutableMethodParameter("Z", emptySet(), null),
            ),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.CONSTRUCTOR.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(5),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                iput-boolean p2, p0, Lrmt;->a:Z
                const/4 v0, 0x1
                iput v0, p0, Lrmt;->P:I
                iput v0, p0, Lrmt;->Q:I
                iput v0, p0, Lrmt;->R:I
                iput v0, p0, Lrmt;->S:I
                const/4 p1, 0x0
                return-void
                """.trimIndent(),
            )
        }
        val fields = listOf("Lrmt;->P:I", "Lrmt;->Q:I", "Lrmt;->R:I", "Lrmt;->S:I")
        ctor.applyAmoledDarkPalette("Lrmt;->a:Z", fields)
        val countAfterFirst = ctor.implementation!!.instructions.size
        assertTrue(countAfterFirst > 10)
        assertTrue(
            ctor.implementation!!.instructions.any { insn ->
                ((insn as? com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction)
                    ?.reference?.toString().orEmpty()).contains("isAmoledDarkKeyboardEnabled()Z")
            },
        )
        // Second call must be idempotent
        ctor.applyAmoledDarkPalette("Lrmt;->a:Z", fields)
        assertEquals(countAfterFirst, ctor.implementation!!.instructions.size)
    }

    @Test
    fun clipboardDragReorderPatchesTouchCallbackAndIsIdempotent() {
        val rv = "Landroid/support/v7/widget/RecyclerView;"
        val vh = "Lkr;"
        val getMoveFlags = ImmutableMethod(
            "Lfqi;",
            "c",
            listOf(ImmutableMethodParameter(rv, emptySet(), null), ImmutableMethodParameter(vh, emptySet(), null)),
            "I",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(4),
        ).toMutable().apply {
            addInstructions(0, "const/16 v0, 0x3030\nreturn v0")
        }
        val onChildDraw = ImmutableMethod(
            "Lfqi;",
            "e",
            listOf(
                ImmutableMethodParameter("Landroid/graphics/Canvas;", emptySet(), null),
                ImmutableMethodParameter(rv, emptySet(), null),
                ImmutableMethodParameter(vh, emptySet(), null),
                ImmutableMethodParameter("F", emptySet(), null),
                ImmutableMethodParameter("F", emptySet(), null),
                ImmutableMethodParameter("I", emptySet(), null),
                ImmutableMethodParameter("Z", emptySet(), null),
            ),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(9),
        ).toMutable().apply {
            addInstructions(0, "return-void")
        }
        val isLongPress = ImmutableMethod(
            "Lfqi;",
            "i",
            emptyList(),
            "Z",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(2),
        ).toMutable().apply {
            addInstructions(0, "const/4 v0, 0x0\nreturn v0")
        }
        val onMove = ImmutableMethod(
            "Lfqi;",
            "j",
            listOf(
                ImmutableMethodParameter(rv, emptySet(), null),
                ImmutableMethodParameter(vh, emptySet(), null),
                ImmutableMethodParameter(vh, emptySet(), null),
            ),
            "Z",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(5),
        ).toMutable().apply {
            addInstructions(0, "const/4 v0, 0x0\nreturn v0")
        }
        val fakeCallback = com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
            "Lfqi;",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            "Lma;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            listOf(getMoveFlags, onChildDraw, isLongPress, onMove),
        ).let { app.morphe.patcher.util.proxy.mutableTypes.MutableClass(it) }

        val targets = ClipboardTouchCallbackTargets(
            callbackClass = fakeCallback,
            superClass = "Lma;",
            adapterFieldRef = "Lfqi;->c:Lfqn;",
            recyclerViewType = rv,
            viewHolderType = vh,
            getMovementFlagsMethod = fakeCallback.methods.single { it.name == "c" },
            onChildDrawMethod = fakeCallback.methods.single { it.name == "e" },
            isLongPressDragMethod = fakeCallback.methods.single { it.name == "i" },
            onMoveMethod = fakeCallback.methods.single { it.name == "j" },
            clearViewMethodName = "d",
            onSelectedChangedMethodName = "f",
        )
        applyClipboardDragReorder(targets)
        val methodNames = fakeCallback.methods.map { it.name }.toSet()
        assertTrue("ramblerStockMovementFlags" in methodNames)
        assertTrue("ramblerStockOnChildDraw" in methodNames)
        assertTrue("d" in methodNames)
        assertTrue("f" in methodNames)
        val countAfterFirst = fakeCallback.methods.size
        // Second call must be idempotent
        applyClipboardDragReorder(targets)
        assertEquals(countAfterFirst, fakeCallback.methods.size)
    }

    @Test
    fun atMentionLifecycleHooksPreserveCalculatorInstructionZeroAndAreIdempotent() {
        val onStart = ImmutableMethod(
            "Lphr;",
            "onStartInputView",
            listOf(
                ImmutableMethodParameter("Landroid/view/inputmethod/EditorInfo;", emptySet(), null),
                ImmutableMethodParameter("Z", emptySet(), null),
            ),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(5),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                invoke-static {p0, p1}, Ldev/jason/gboardpatches/extension/incognito/GboardManualIncognitoRuntime;->onInputViewStarting(Ljava/lang/Object;Landroid/view/inputmethod/EditorInfo;)V
                return-void
                """.trimIndent(),
            )
        }
        val onUpdate = ImmutableMethod(
            "Lphr;",
            "onUpdateSelection",
            listOf("I", "I", "I", "I", "I", "I").map { ImmutableMethodParameter(it, emptySet(), null) },
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(8),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                invoke-direct {p0, p3, p4}, Lphr;->gboardPatchesCalculatorSelection(II)V
                return-void
                """.trimIndent(),
            )
        }
        val onHidden = ImmutableMethod(
            "Lphr;",
            "onWindowHidden",
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(2),
        ).toMutable().apply {
            addInstructions(0, "return-void")
        }

        val imeClass = app.morphe.patcher.util.proxy.mutableTypes.MutableClass(
            com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
                "Lphr;",
                AccessFlags.PUBLIC.value,
                "Landroid/inputmethodservice/InputMethodService;",
                emptyList(),
                null,
                emptySet(),
                emptyList(),
                listOf(onStart, onUpdate, onHidden),
            ),
        )
        val fieldRef = "Lphr;->i:Lcom/google/android/libraries/inputmethod/inputview/InputView;"
        installAtMentionLifecycleHooksOnClass(imeClass, fieldRef)

        val updatedStart = imeClass.methods.single { it.name == "onStartInputView" }
        val startRefs = updatedStart.implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        // Must run AFTER Manual Incognito hook so incognito flag is already set
        assertTrue(startRefs[0].contains("GboardManualIncognitoRuntime"))
        assertTrue(startRefs[1].contains("RamblerAtMentionStripRuntime;->onInputViewStarted"))

        val updatedSel = imeClass.methods.single { it.name == "onUpdateSelection" }
        assertEquals(8, updatedSel.implementation!!.registerCount)
        val selRefs = updatedSel.implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        // Instruction 0 MUST stay gboardPatchesCalculatorSelection for conflict-free coexistence
        assertTrue(selRefs[0].contains("gboardPatchesCalculatorSelection"))
        assertTrue(selRefs[1].contains("ramblerBanglaAtMentionSelection"))

        // Idempotent second invocation
        val selCount = updatedSel.implementation!!.instructions.size
        installAtMentionLifecycleHooksOnClass(imeClass, fieldRef)
        assertEquals(selCount, updatedSel.implementation!!.instructions.size)
    }

    @Test
    fun atMentionLifecycleHooksHookOnFinishInputViewIdempotently() {
        val onStart = ImmutableMethod(
            "Lphr;",
            "onStartInputView",
            listOf(
                ImmutableMethodParameter("Landroid/view/inputmethod/EditorInfo;", emptySet(), null),
                ImmutableMethodParameter("Z", emptySet(), null),
            ),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(5),
        ).toMutable().apply { addInstructions(0, "return-void") }
        val onUpdate = ImmutableMethod(
            "Lphr;",
            "onUpdateSelection",
            listOf("I", "I", "I", "I", "I", "I").map { ImmutableMethodParameter(it, emptySet(), null) },
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(8),
        ).toMutable().apply { addInstructions(0, "return-void") }
        val onHidden = ImmutableMethod(
            "Lphr;",
            "onWindowHidden",
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(2),
        ).toMutable().apply { addInstructions(0, "return-void") }
        val onFinishView = ImmutableMethod(
            "Lphr;",
            "onFinishInputView",
            listOf(ImmutableMethodParameter("Z", emptySet(), null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(13),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                invoke-static {}, Ldev/jason/gboardpatches/extension/editingaccesspoints/GboardEditingAccessPointsRuntime;->end()V
                return-void
                """.trimIndent(),
            )
        }
        val imeClass = app.morphe.patcher.util.proxy.mutableTypes.MutableClass(
            com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
                "Lphr;",
                AccessFlags.PUBLIC.value,
                "Landroid/inputmethodservice/InputMethodService;",
                emptyList(),
                null,
                emptySet(),
                emptyList(),
                listOf(onStart, onUpdate, onHidden, onFinishView),
            ),
        )
        val fieldRef = "Lphr;->i:Lcom/google/android/libraries/inputmethod/inputview/InputView;"
        installAtMentionLifecycleHooksOnClass(imeClass, fieldRef)

        val updatedFinish = imeClass.methods.single { it.name == "onFinishInputView" }
        val finishRefs = updatedFinish.implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertTrue(finishRefs[0].contains("GboardEditingAccessPointsRuntime"))
        assertTrue(finishRefs[1].contains("RamblerAtMentionStripRuntime;->onInputViewFinished"))

        val finishSize = updatedFinish.implementation!!.instructions.size
        installAtMentionLifecycleHooksOnClass(imeClass, fieldRef)
        assertEquals(finishSize, updatedFinish.implementation!!.instructions.size)
    }

    @Test
    fun nativeSuggestionStripHooksAreInstalledCleanlyAndIdempotently() {
        val tcMethod = ImmutableMethod(
            "Lpbh;",
            "K",
            listOf(ImmutableMethodParameter("Z", emptySet(), null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(5),
        ).toMutable().apply { addInstructions(0, "return-void") }

        val reqMethod = ImmutableMethod(
            "Lpbo;",
            "aa",
            listOf(
                ImmutableMethodParameter("I", emptySet(), null),
                ImmutableMethodParameter("Z", emptySet(), null),
            ),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(5),
        ).toMutable().apply { addInstructions(0, "return-void") }

        val evMethod = ImmutableMethod(
            "Lphr;",
            "aw",
            listOf(ImmutableMethodParameter("Lohe;", emptySet(), null)),
            "Z",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(28),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                const/4 v0, 0x0
                return v0
                """.trimIndent(),
            )
        }

        installNativeTextCandidatesUpdatedHook(tcMethod)
        installNativeRequestCandidatesHook(reqMethod)
        installNativeHandleEventHook(evMethod)

        val tcSize = tcMethod.implementation!!.instructions.size
        val reqSize = reqMethod.implementation!!.instructions.size
        val evSize = evMethod.implementation!!.instructions.size

        assertTrue(
            tcMethod.implementation!!.instructions
                .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
                .any { it.contains("RamblerAtMentionStripRuntime;->onTextCandidatesUpdated") },
        )
        assertTrue(
            reqMethod.implementation!!.instructions
                .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
                .any { it.contains("RamblerAtMentionStripRuntime;->trySupplyNativeCandidatesFromDelegate") },
        )
        assertTrue(
            evMethod.implementation!!.instructions
                .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
                .any { it.contains("RamblerAtMentionStripRuntime;->tryHandleNativeCandidateEvent") },
        )

        // Idempotent second pass
        installNativeTextCandidatesUpdatedHook(tcMethod)
        installNativeRequestCandidatesHook(reqMethod)
        installNativeHandleEventHook(evMethod)
        assertEquals(tcSize, tcMethod.implementation!!.instructions.size)
        assertEquals(reqSize, reqMethod.implementation!!.instructions.size)
        assertEquals(evSize, evMethod.implementation!!.instructions.size)
    }

    @Test
    fun ramblerBanglaLauncherIconAssetsExistAndManifestUpdatesCleanly() {
        val loader = this::class.java.classLoader
        for (relPath in RAMBLER_BANGLA_ICON_ASSET_PATHS) {
            val stream = loader.getResourceAsStream("rambler-bangla/icon/$relPath")
            assertTrue("Missing bundled Rambler Bangla icon asset: $relPath", stream != null)
            stream!!.use { assertTrue(it.readBytes().isNotEmpty()) }
        }

        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = factory.newDocumentBuilder().parse(
            java.io.ByteArrayInputStream(
                """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.aidev2024.ramblerbangla">
                    <application android:icon="@mipmap/ic_app" android:roundIcon="@mipmap/ic_app_round" />
                </manifest>
                """.trimIndent().toByteArray(Charsets.UTF_8),
            ),
        )
        applyRamblerBanglaLauncherIconManifest(doc)
        registerSettingsActivity(doc)
        val app = doc.documentElement.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        assertEquals(RAMBLER_BANGLA_LAUNCHER_ICON_REF, app.getAttributeNS(ANDROID_NS, "icon"))
        assertEquals(RAMBLER_BANGLA_LAUNCHER_ICON_REF, app.getAttributeNS(ANDROID_NS, "roundIcon"))
        val perms = doc.documentElement.getElementsByTagName("uses-permission")
        var hasInstallPerm = false
        for (i in 0 until perms.length) {
            val el = perms.item(i) as org.w3c.dom.Element
            if (el.getAttributeNS(ANDROID_NS, "name") == "android.permission.REQUEST_INSTALL_PACKAGES") {
                hasInstallPerm = true
            }
        }
        assertTrue("Manifest must include REQUEST_INSTALL_PACKAGES for in-app updater", hasInstallPerm)
    }

    @Test
    fun banglaPhoneticOnlySelectionEnablesVoiceAndImeLifecycleGates() {
        val banglaOnly = setOf(RamblerFeature.BANGLA_PHONETIC)
        assertTrue(shouldInstallVoiceLifecycleHooks(banglaOnly))
        assertTrue(shouldInstallImeViewLifecycleHooks(banglaOnly))

        assertTrue(shouldInstallVoiceLifecycleHooks(setOf(RamblerFeature.PRODUCTIVITY_TOOLS)))
        assertFalse(shouldInstallImeViewLifecycleHooks(setOf(RamblerFeature.PRODUCTIVITY_TOOLS)))

        assertFalse(shouldInstallVoiceLifecycleHooks(setOf(RamblerFeature.AT_MENTION_SUGGESTIONS)))
        assertTrue(shouldInstallImeViewLifecycleHooks(setOf(RamblerFeature.AT_MENTION_SUGGESTIONS)))

        val unrelated = setOf(RamblerFeature.WAVEFORM, RamblerFeature.AMOLED_DARK_KEYBOARD)
        assertFalse(shouldInstallVoiceLifecycleHooks(unrelated))
        assertFalse(shouldInstallImeViewLifecycleHooks(unrelated))
    }

    @Test
    fun banglaPhoneticOnlyVoiceLifecycleWiresTextPipelineOnVoiceStartWithoutStats() {
        fun stubVoiceMethod(name: String, params: List<String>, regCount: Int) =
            ImmutableMethod(
                "Lfhv;",
                name,
                params.map { ImmutableMethodParameter(it, emptySet(), null) },
                "V",
                AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
                emptySet(),
                emptySet(),
                MutableMethodImplementation(regCount),
            ).toMutable().apply { addInstructions(0, "return-void") }

        val onStart = stubVoiceMethod("f", listOf("Lyvx;"), regCount = 22)
        val onStop = stubVoiceMethod("fH", emptyList(), regCount = 4)
        val targets = VoiceLifecycleTargets(onStart, onStop)

        installVoiceLifecycleStatsHooks(targets, includeProductivityStats = false)

        val startInsns = onStart.implementation!!.instructions.toList()
        assertEquals(2, startInsns.size)
        assertEquals(com.android.tools.smali.dexlib2.Opcode.INVOKE_STATIC_RANGE, startInsns[0].opcode)
        val startRef = (startInsns[0] as ReferenceInstruction).reference
            as com.android.tools.smali.dexlib2.iface.reference.MethodReference
        assertEquals(TEXT_PIPELINE_TYPE, startRef.definingClass)
        assertEquals("onVoiceStart", startRef.name)
        assertEquals(listOf("Ljava/lang/Object;"), startRef.parameterTypes.map { it.toString() })
        assertEquals("V", startRef.returnType)

        // onListeningStop stays untouched when PRODUCTIVITY_TOOLS is not selected
        assertEquals(1, onStop.implementation!!.instructions.size)

        // Idempotent second call
        installVoiceLifecycleStatsHooks(targets, includeProductivityStats = false)
        assertEquals(2, onStart.implementation!!.instructions.size)
        assertEquals(1, onStop.implementation!!.instructions.size)

        // Upgrading with PRODUCTIVITY_TOOLS adds stats hooks without duplicating RamblerTextPipeline.onVoiceStart
        installVoiceLifecycleStatsHooks(targets, includeProductivityStats = true)
        val upgradedStartRefs = onStart.implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(
            listOf(
                "$DICTATION_STATS_TYPE->onVoiceStart()V",
                "$TEXT_PIPELINE_TYPE->onVoiceStart(Ljava/lang/Object;)V",
            ),
            upgradedStartRefs,
        )
        val stopRefs = onStop.implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(listOf("$DICTATION_STATS_TYPE->onListeningStop()V"), stopRefs)
    }

    @Test
    fun banglaPhoneticOnlyImeViewLifecycleWiresStartFinishHiddenWithoutAtMentionSelection() {
        val onStart = ImmutableMethod(
            "Lphr;",
            "onStartInputView",
            listOf(
                ImmutableMethodParameter("Landroid/view/inputmethod/EditorInfo;", emptySet(), null),
                ImmutableMethodParameter("Z", emptySet(), null),
            ),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(20),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                invoke-static/range {p0 .. p1}, Ldev/jason/gboardpatches/extension/incognito/GboardManualIncognitoRuntime;->onInputViewStarting(Ljava/lang/Object;Landroid/view/inputmethod/EditorInfo;)V
                return-void
                """.trimIndent(),
            )
        }
        val onUpdate = ImmutableMethod(
            "Lphr;",
            "onUpdateSelection",
            listOf("I", "I", "I", "I", "I", "I").map { ImmutableMethodParameter(it, emptySet(), null) },
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(8),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                invoke-direct {p0, p3, p4}, Lphr;->gboardPatchesCalculatorSelection(II)V
                return-void
                """.trimIndent(),
            )
        }
        val onHidden = ImmutableMethod(
            "Lphr;",
            "onWindowHidden",
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(2),
        ).toMutable().apply { addInstructions(0, "return-void") }
        val onFinishView = ImmutableMethod(
            "Lphr;",
            "onFinishInputView",
            listOf(ImmutableMethodParameter("Z", emptySet(), null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(18),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                invoke-static {}, Ldev/jason/gboardpatches/extension/editingaccesspoints/GboardEditingAccessPointsRuntime;->end()V
                return-void
                """.trimIndent(),
            )
        }
        val imeClass = app.morphe.patcher.util.proxy.mutableTypes.MutableClass(
            com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
                "Lphr;",
                AccessFlags.PUBLIC.value,
                "Landroid/inputmethodservice/InputMethodService;",
                emptyList(),
                null,
                emptySet(),
                emptyList(),
                listOf(onStart, onUpdate, onHidden, onFinishView),
            ),
        )

        installImeViewLifecycleHooksOnClass(imeClass)

        val startRefs = imeClass.methods.single { it.name == "onStartInputView" }
            .implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(
            listOf(
                "Ldev/jason/gboardpatches/extension/incognito/GboardManualIncognitoRuntime;->onInputViewStarting(Ljava/lang/Object;Landroid/view/inputmethod/EditorInfo;)V",
                "$AT_MENTION_STRIP_RUNTIME_TYPE->onInputViewStarted(Ljava/lang/Object;Landroid/view/inputmethod/EditorInfo;)V",
            ),
            startRefs,
        )

        val hiddenRefs = imeClass.methods.single { it.name == "onWindowHidden" }
            .implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(
            listOf("$AT_MENTION_STRIP_RUNTIME_TYPE->onInputWindowHidden()V"),
            hiddenRefs,
        )

        val finishRefs = imeClass.methods.single { it.name == "onFinishInputView" }
            .implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(
            listOf(
                "Ldev/jason/gboardpatches/extension/editingaccesspoints/GboardEditingAccessPointsRuntime;->end()V",
                "$AT_MENTION_STRIP_RUNTIME_TYPE->onInputViewFinished(Ljava/lang/Object;)V",
            ),
            finishRefs,
        )

        // onUpdateSelection must remain untouched when AT_MENTION_SUGGESTIONS is not enabled
        val updateRefs = imeClass.methods.single { it.name == "onUpdateSelection" }
            .implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(listOf("Lphr;->gboardPatchesCalculatorSelection(II)V"), updateRefs)
        assertTrue(imeClass.methods.none { it.name == "ramblerBanglaAtMentionSelection" })

        // Idempotent second pass
        installImeViewLifecycleHooksOnClass(imeClass)
        assertEquals(
            2,
            imeClass.methods.single { it.name == "onFinishInputView" }.implementation!!.instructions
                .count { it is ReferenceInstruction },
        )

        // Verify valid DEX serialization (register/range encoding)
        val pool = com.android.tools.smali.dexlib2.writer.pool.DexPool(
            com.android.tools.smali.dexlib2.Opcodes.getDefault(),
        )
        pool.internClass(imeClass)
        val store = com.android.tools.smali.dexlib2.writer.io.MemoryDataStore()
        pool.writeTo(store)
        val dex = com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile(
            com.android.tools.smali.dexlib2.Opcodes.getDefault(),
            com.android.tools.smali.dexlib2.dexbacked.DexBuffer(store.data),
        )
        assertEquals("Lphr;", dex.classes.single().type)
    }

    @Test
    fun imeViewLifecycleHooksWireDestroyLowMemoryTrimMemoryIdempotentlyAndSerializeToDex() {
        fun stubMethod(
            name: String,
            params: List<String>,
            regCount: Int,
            body: String = "return-void",
        ) = ImmutableMethod(
            "Lphr;",
            name,
            params.map { ImmutableMethodParameter(it, emptySet(), null) },
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(regCount),
        ).toMutable().apply { addInstructions(0, body.trimIndent()) }

        val onStart = stubMethod(
            "onStartInputView",
            listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
            regCount = 6,
        )
        val onHidden = stubMethod("onWindowHidden", emptyList(), regCount = 2)
        val onFinishView = stubMethod("onFinishInputView", listOf("Z"), regCount = 4)
        val onDestroy = stubMethod(
            "onDestroy",
            emptyList(),
            regCount = 4,
            body = """
                invoke-static {}, Ldev/jason/gboardpatches/extension/editingaccesspoints/GboardEditingAccessPointsRuntime;->end()V
                invoke-super {p0}, Landroid/inputmethodservice/InputMethodService;->onDestroy()V
                return-void
            """,
        )
        val onLowMemory = stubMethod("onLowMemory", emptyList(), regCount = 2)
        val onTrimMemory = stubMethod(
            "onTrimMemory",
            listOf("I"),
            regCount = 24,
            body = """
                invoke-super/range {p0 .. p1}, Landroid/inputmethodservice/InputMethodService;->onTrimMemory(I)V
                return-void
            """,
        )

        val imeClass = app.morphe.patcher.util.proxy.mutableTypes.MutableClass(
            com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
                "Lphr;",
                AccessFlags.PUBLIC.value,
                "Landroid/inputmethodservice/InputMethodService;",
                emptyList(),
                null,
                emptySet(),
                emptyList(),
                listOf(onStart, onHidden, onFinishView, onDestroy, onLowMemory, onTrimMemory),
            ),
        )

        installImeViewLifecycleHooksOnClass(imeClass)

        val expectedLowMemRef = "$TEXT_PIPELINE_TYPE->onLowMemoryOrDestroy()V"

        val destroyRefs = imeClass.methods.single { it.name == "onDestroy" }
            .implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(
            listOf(
                "Ldev/jason/gboardpatches/extension/editingaccesspoints/GboardEditingAccessPointsRuntime;->end()V",
                expectedLowMemRef,
                "Landroid/inputmethodservice/InputMethodService;->onDestroy()V",
            ),
            destroyRefs,
        )

        val lowMemRefs = imeClass.methods.single { it.name == "onLowMemory" }
            .implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(listOf(expectedLowMemRef), lowMemRefs)

        val trimRefs = imeClass.methods.single { it.name == "onTrimMemory" }
            .implementation!!.instructions
            .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
        assertEquals(
            listOf(
                expectedLowMemRef,
                "Landroid/inputmethodservice/InputMethodService;->onTrimMemory(I)V",
            ),
            trimRefs,
        )

        // Idempotent second pass must not duplicate any hook
        val countsAfterFirst = imeClass.methods.associate { it.name to it.implementation!!.instructions.size }
        installImeViewLifecycleHooksOnClass(imeClass)
        val countsAfterSecond = imeClass.methods.associate { it.name to it.implementation!!.instructions.size }
        assertEquals(countsAfterFirst, countsAfterSecond)

        // DexPool round-trip verification (including high-register onTrimMemory)
        val pool = com.android.tools.smali.dexlib2.writer.pool.DexPool(
            com.android.tools.smali.dexlib2.Opcodes.getDefault(),
        )
        pool.internClass(imeClass)
        val store = com.android.tools.smali.dexlib2.writer.io.MemoryDataStore()
        pool.writeTo(store)
        val dex = com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile(
            com.android.tools.smali.dexlib2.Opcodes.getDefault(),
            com.android.tools.smali.dexlib2.dexbacked.DexBuffer(store.data),
        )
        val roundTripped = dex.classes.single()
        assertEquals("Lphr;", roundTripped.type)
        for (methodName in listOf("onDestroy", "onLowMemory", "onTrimMemory")) {
            val m = roundTripped.methods.single { it.name == methodName }
            val refs = m.implementation!!.instructions
                .mapNotNull { (it as? ReferenceInstruction)?.reference?.toString() }
            assertTrue(
                "Round-tripped $methodName must invoke $expectedLowMemRef",
                refs.contains(expectedLowMemRef),
            )
        }
    }

    @Test
    fun imeLifecycleHooksNeverSplitInvokeAndMoveResultPairs() {
        fun stubMethod(
            name: String,
            params: List<String>,
            regCount: Int,
            body: String,
        ) = ImmutableMethod(
            "Lphr;",
            name,
            params.map { ImmutableMethodParameter(it, emptySet(), null) },
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(regCount),
        ).toMutable().apply { addInstructions(0, body.trimIndent()) }

        val onStart = stubMethod(
            "onStartInputView",
            listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
            regCount = 6,
            body = """
                invoke-static {p0}, Lprior/Patch;->capture(Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v0
                return-void
            """,
        )
        val onHidden = stubMethod(
            "onWindowHidden",
            emptyList(),
            regCount = 4,
            body = """
                invoke-static {}, Lprior/Patch;->getTag()Ljava/lang/String;
                move-result-object v0
                return-void
            """,
        )
        val onFinishView = stubMethod(
            "onFinishInputView",
            listOf("Z"),
            regCount = 6,
            body = """
                invoke-static {}, Lprior/Patch;->timestamp()J
                move-result-wide v0
                return-void
            """,
        )
        val onDestroy = stubMethod(
            "onDestroy",
            emptyList(),
            regCount = 4,
            body = """
                invoke-static {}, Lprior/Patch;->isActive()Z
                move-result v0
                return-void
            """,
        )
        val onLowMemory = stubMethod(
            "onLowMemory",
            emptyList(),
            regCount = 20,
            body = """
                invoke-static/range {p0 .. p0}, Lprior/Patch;->inspect(Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v0
                return-void
            """,
        )
        val onTrimMemory = stubMethod(
            "onTrimMemory",
            listOf("I"),
            regCount = 5,
            body = """
                invoke-static {}, Lprior/Patch;->getObj()Ljava/lang/Object;
                move-result-object v0
                invoke-static {}, Lprior/Patch;->notifyTrim()V
                return-void
            """,
        )
        val onUpdate = stubMethod(
            "onUpdateSelection",
            listOf("I", "I", "I", "I", "I", "I"),
            regCount = 9,
            body = """
                invoke-direct {p0, p3, p4}, Lphr;->priorSelectionHelper(II)Ljava/lang/Object;
                move-result-object v0
                return-void
            """,
        )

        val imeClass = app.morphe.patcher.util.proxy.mutableTypes.MutableClass(
            com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
                "Lphr;",
                AccessFlags.PUBLIC.value,
                "Landroid/inputmethodservice/InputMethodService;",
                emptyList(),
                null,
                emptySet(),
                emptyList(),
                listOf(onStart, onHidden, onFinishView, onDestroy, onLowMemory, onTrimMemory, onUpdate),
            ),
        )

        val fieldRef = "Lphr;->i:Lcom/google/android/libraries/inputmethod/inputview/InputView;"
        installAtMentionLifecycleHooksOnClass(imeClass, fieldRef)

        val moveResultOpcodes = setOf(
            com.android.tools.smali.dexlib2.Opcode.MOVE_RESULT,
            com.android.tools.smali.dexlib2.Opcode.MOVE_RESULT_WIDE,
            com.android.tools.smali.dexlib2.Opcode.MOVE_RESULT_OBJECT,
        )

        fun assertMoveResultNotSplit(methodName: String, expectedPriorRef: String, expectedHookSubstr: String, expectedHookIndex: Int) {
            val insns = imeClass.methods.single { it.name == methodName }.implementation!!.instructions.toList()
            for (i in insns.indices) {
                if (insns[i].opcode in moveResultOpcodes) {
                    assertTrue("$methodName move-result at index $i must have preceding invoke", i > 0)
                    val prevRef = (insns[i - 1] as? ReferenceInstruction)?.reference?.toString()
                    assertEquals(
                        "$methodName split invoke/move-result pair!",
                        expectedPriorRef,
                        prevRef,
                    )
                }
            }
            val hookRef = (insns[expectedHookIndex] as? ReferenceInstruction)?.reference?.toString().orEmpty()
            assertTrue(
                "Expected $methodName hook at index $expectedHookIndex to contain $expectedHookSubstr, got $hookRef",
                hookRef.contains(expectedHookSubstr),
            )
        }

        assertMoveResultNotSplit(
            "onStartInputView",
            "Lprior/Patch;->capture(Ljava/lang/Object;)Ljava/lang/Object;",
            "RamblerAtMentionStripRuntime;->onInputViewStarted",
            expectedHookIndex = 2,
        )
        assertMoveResultNotSplit(
            "onWindowHidden",
            "Lprior/Patch;->getTag()Ljava/lang/String;",
            "RamblerAtMentionStripRuntime;->onInputWindowHidden",
            expectedHookIndex = 2,
        )
        assertMoveResultNotSplit(
            "onFinishInputView",
            "Lprior/Patch;->timestamp()J",
            "RamblerAtMentionStripRuntime;->onInputViewFinished",
            expectedHookIndex = 2,
        )
        assertMoveResultNotSplit(
            "onDestroy",
            "Lprior/Patch;->isActive()Z",
            "RamblerTextPipeline;->onLowMemoryOrDestroy",
            expectedHookIndex = 2,
        )
        assertMoveResultNotSplit(
            "onLowMemory",
            "Lprior/Patch;->inspect(Ljava/lang/Object;)Ljava/lang/Object;",
            "RamblerTextPipeline;->onLowMemoryOrDestroy",
            expectedHookIndex = 2,
        )
        assertMoveResultNotSplit(
            "onTrimMemory",
            "Lprior/Patch;->getObj()Ljava/lang/Object;",
            "RamblerTextPipeline;->onLowMemoryOrDestroy",
            expectedHookIndex = 3,
        )
        assertMoveResultNotSplit(
            "onUpdateSelection",
            "Lphr;->priorSelectionHelper(II)Ljava/lang/Object;",
            "ramblerBanglaAtMentionSelection",
            expectedHookIndex = 2,
        )

        // filled-new-array + move-result-object must never be split either
        val filledArrayMethod = stubMethod(
            "onLowMemory",
            emptyList(),
            regCount = 4,
            body = """
                const/4 v0, 0x1
                filled-new-array {v0}, [I
                move-result-object v1
                return-void
            """,
        )
        val filledInsns = filledArrayMethod.implementation!!.instructions.toList()
        assertEquals(3, advancePastMoveResult(filledInsns, 2))
        assertEquals(0, findSafeLeadingInsertIndex(filledInsns, setOf(com.android.tools.smali.dexlib2.Opcode.INVOKE_STATIC)))

        // DexPool round-trip succeeds without encoding/verification errors
        val pool = com.android.tools.smali.dexlib2.writer.pool.DexPool(
            com.android.tools.smali.dexlib2.Opcodes.getDefault(),
        )
        pool.internClass(imeClass)
        val store = com.android.tools.smali.dexlib2.writer.io.MemoryDataStore()
        pool.writeTo(store)
        val dex = com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile(
            com.android.tools.smali.dexlib2.Opcodes.getDefault(),
            com.android.tools.smali.dexlib2.dexbacked.DexBuffer(store.data),
        )
        assertEquals("Lphr;", dex.classes.single().type)
    }

    @Test
    fun resolveImeLifecycleClassDecouplesOnUpdateSelectionForBanglaPhoneticOnly() {
        val inputViewField = com.android.tools.smali.dexlib2.immutable.ImmutableField(
            "Lphr;",
            "i",
            "Lcom/google/android/libraries/inputmethod/inputview/InputView;",
            AccessFlags.PUBLIC.value,
            null,
            null,
            null,
        )
        val onStart = ImmutableMethod(
            "Lphr;",
            "onStartInputView",
            listOf(
                ImmutableMethodParameter("Landroid/view/inputmethod/EditorInfo;", emptySet(), null),
                ImmutableMethodParameter("Z", emptySet(), null),
            ),
            "V",
            AccessFlags.PUBLIC.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(4),
        ).toMutable().apply { addInstructions(0, "return-void") }
        val onHidden = ImmutableMethod(
            "Lphr;",
            "onWindowHidden",
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(2),
        ).toMutable().apply { addInstructions(0, "return-void") }
        val onUpdate = ImmutableMethod(
            "Lphr;",
            "onUpdateSelection",
            listOf("I", "I", "I", "I", "I", "I").map { ImmutableMethodParameter(it, emptySet(), null) },
            "V",
            AccessFlags.PUBLIC.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(8),
        ).toMutable().apply { addInstructions(0, "return-void") }

        val imeWithoutSelection = com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
            "Lphr;",
            AccessFlags.PUBLIC.value,
            "Landroid/inputmethodservice/InputMethodService;",
            emptyList(),
            null,
            emptySet(),
            listOf(inputViewField),
            listOf(onStart, onHidden),
        )
        val unrelatedClass = com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
            "Lother/Helper;",
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            emptyList(),
        )

        // BANGLA_PHONETIC-only resolution succeeds even without onUpdateSelection
        val banglaMatch = resolveImeLifecycleClassMatch(
            classes = listOf(unrelatedClass, imeWithoutSelection),
            requireSelectionHook = false,
        )
        assertEquals("Lphr;", banglaMatch.classType)
        assertEquals(
            "Lphr;->i:Lcom/google/android/libraries/inputmethod/inputview/InputView;",
            banglaMatch.inputViewFieldRef,
        )

        // AT_MENTION_SUGGESTIONS resolution still requires onUpdateSelection and fails closed when absent
        try {
            resolveImeLifecycleClassMatch(
                classes = listOf(unrelatedClass, imeWithoutSelection),
                requireSelectionHook = true,
            )
            fail("Expected AT_MENTION_SUGGESTIONS resolution without onUpdateSelection to fail closed")
        } catch (expected: PatchException) {
            assertTrue(expected.message.orEmpty().contains("FAIL-CLOSED"))
        }

        // Once onUpdateSelection is present, AT_MENTION_SUGGESTIONS resolution succeeds too
        val imeWithSelection = com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
            "Lphr;",
            AccessFlags.PUBLIC.value,
            "Landroid/inputmethodservice/InputMethodService;",
            emptyList(),
            null,
            emptySet(),
            listOf(inputViewField),
            listOf(onStart, onHidden, onUpdate),
        )
        val atMentionMatch = resolveImeLifecycleClassMatch(
            classes = listOf(unrelatedClass, imeWithSelection),
            requireSelectionHook = true,
        )
        assertEquals("Lphr;", atMentionMatch.classType)
        assertEquals(
            "Lphr;->i:Lcom/google/android/libraries/inputmethod/inputview/InputView;",
            atMentionMatch.inputViewFieldRef,
        )

        // Multiple matching IME classes still fail closed
        val dupStart = ImmutableMethod(
            "Lphs;",
            "onStartInputView",
            listOf(
                ImmutableMethodParameter("Landroid/view/inputmethod/EditorInfo;", emptySet(), null),
                ImmutableMethodParameter("Z", emptySet(), null),
            ),
            "V",
            AccessFlags.PUBLIC.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(4),
        ).toMutable().apply { addInstructions(0, "return-void") }
        val dupHidden = ImmutableMethod(
            "Lphs;",
            "onWindowHidden",
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value,
            emptySet(),
            emptySet(),
            MutableMethodImplementation(2),
        ).toMutable().apply { addInstructions(0, "return-void") }
        val duplicateIme = com.android.tools.smali.dexlib2.immutable.ImmutableClassDef(
            "Lphs;",
            AccessFlags.PUBLIC.value,
            "Landroid/inputmethodservice/InputMethodService;",
            emptyList(),
            null,
            emptySet(),
            listOf(
                com.android.tools.smali.dexlib2.immutable.ImmutableField(
                    "Lphs;",
                    "j",
                    "Lcom/google/android/libraries/inputmethod/inputview/InputView;",
                    AccessFlags.PUBLIC.value,
                    null,
                    null,
                    null,
                ),
            ),
            listOf(dupStart, dupHidden),
        )
        try {
            resolveImeLifecycleClassMatch(
                classes = listOf(imeWithoutSelection, duplicateIme),
                requireSelectionHook = false,
            )
            fail("Expected multiple matching IME classes to fail closed")
        } catch (expected: PatchException) {
            assertTrue(expected.message.orEmpty().contains("Multiple InputMethodService classes"))
        }
    }
}
