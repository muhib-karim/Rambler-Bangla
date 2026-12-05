/*
 * Unit tests for Rambler Neural Bangla engine, sentinel masking, timeout cancellation,
 * lifecycle hooks, pipeline integration, and resumable GGUF model verification.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package com.akshaykadam.pixelboard.extension.rambler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.ContextWrapper;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;

import com.akshaykadam.pixelboard.extension.ramblerlite.GboardRamblerLiteScriptRuntime;
import com.akshaykadam.pixelboard.extension.ramblerlite.GboardRamblerLiteScriptRuntime.ActiveKeyboardMode;

import dev.abotmaker.ramblerenhancements.RamblerDynamicConfig;
import dev.abotmaker.ramblerenhancements.RamblerTextPipeline;

import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class RamblerNeuralBanglaEngineTest {

    @After
    public void tearDown() {
        RamblerTextPipeline.onExtensionActivate(null, null);
        RamblerNeuralBanglaEngine.resetForTesting();
        RamblerNeuralModelManager.resetForTesting();
        RamblerNeuralLibraryLoader.resetForTesting();
        GboardRamblerScriptFixSettings.setBanglaDigitsOverrideForTesting(null);
        GboardRamblerScriptFixSettings.setNeuralEnabledOverrideForTesting(null);
        GboardRamblerScriptFix.jvmLayoutKind = 0;
        GboardRamblerScriptFix.setActiveGboardKeyboard(null, null);
        GboardRamblerLiteScriptRuntime.resetActiveKeyboardModeForTesting();
        RamblerDynamicConfig.FEATURE_BANGLA_PHONETIC = false;
        RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS = false;
    }

    @Test
    public void adaptiveThreadCountClampsBetweenTwoAndThreeForBigLittle() {
        assertEquals(2, RamblerNeuralBanglaEngine.computeThreadCount(1));
        assertEquals(2, RamblerNeuralBanglaEngine.computeThreadCount(2));
        assertEquals(2, RamblerNeuralBanglaEngine.computeThreadCount(4));
        assertEquals(3, RamblerNeuralBanglaEngine.computeThreadCount(6));
        assertEquals(3, RamblerNeuralBanglaEngine.computeThreadCount(8));
        assertEquals(3, RamblerNeuralBanglaEngine.computeThreadCount(12));
        assertEquals(3, RamblerNeuralBanglaEngine.computeThreadCount(16));
    }

    @Test
    public void threeModeRoutingAndEnglishOrUnsetBypass() {
        final List<Integer> seenModes = Collections.synchronizedList(new ArrayList<Integer>());
        final List<String> seenInputs = Collections.synchronizedList(new ArrayList<String>());

        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/rambler-gemma3-270m.gguf");
        RamblerNeuralBanglaEngine.setBackendForTesting(new RecordingBackend(seenModes, seenInputs, (mode, input) -> {
            if (mode == 0) {
                return "আমি ১০০% রেডি।";
            }
            if (mode == 1) {
                return "আমি 100% ready।";
            }
            return "আমি 100% রেডি।";
        }));

        // Mode 0: ALL_BANGLA + Bengali digits ON
        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);
        GboardRamblerScriptFixSettings.setBanglaDigitsOverrideForTesting(Boolean.TRUE);
        assertEquals(0, RamblerNeuralBanglaEngine.resolveMode(null));
        assertEquals("আমি ১০০% রেডি।", RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami 100% ready"));

        // Mode 1: MIXED_BN_EN (regardless of bnDigits toggle)
        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.MIXED_BN_EN);
        GboardRamblerScriptFixSettings.setBanglaDigitsOverrideForTesting(Boolean.TRUE);
        assertEquals(1, RamblerNeuralBanglaEngine.resolveMode(null));
        assertEquals("আমি 100% ready।", RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami 100% ready"));

        // Mode 2: ALL_BANGLA + ASCII digits (bnDigits OFF)
        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);
        GboardRamblerScriptFixSettings.setBanglaDigitsOverrideForTesting(Boolean.FALSE);
        assertEquals(2, RamblerNeuralBanglaEngine.resolveMode(null));
        assertEquals("আমি 100% রেডি।", RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami 100% ready"));

        assertEquals(Arrays.asList(0, 1, 2), seenModes);

        // ENGLISH_LATIN -> bypass completely
        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ENGLISH_LATIN);
        assertEquals(RamblerNeuralBanglaEngine.MODE_BYPASS, RamblerNeuralBanglaEngine.resolveMode(null));
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));

        // UNSET -> bypass completely
        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.UNSET);
        assertEquals(RamblerNeuralBanglaEngine.MODE_BYPASS, RamblerNeuralBanglaEngine.resolveMode(null));
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));

        // Neural disabled -> bypass completely
        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);
        GboardRamblerScriptFixSettings.setNeuralEnabledOverrideForTesting(Boolean.FALSE);
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));

        assertEquals(3, seenModes.size());
    }

    @Test
    public void sentinelMaskingAndRoundtripPreserveAllProtectedSpansAndWhitespace() {
        final List<String> seenInputs = Collections.synchronizedList(new ArrayList<String>());
        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setBackendForTesting(new RecordingBackend(
                Collections.synchronizedList(new ArrayList<Integer>()),
                seenInputs,
                (mode, input) -> input
                        .replace("check", "চেক")
                        .replace("koro", "করো")
                        .replace("ar", "আর")
                        .replace("message", "মেসেজ")
                        .replace("dao", "দাও")));

        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);
        GboardRamblerScriptFixSettings.setBanglaDigitsOverrideForTesting(Boolean.TRUE);

        // URL (with $1 regex metachar + trailing period outside URL), handle, and ZWJ emoji
        String input1 = " check https://example.com/a?x=$1&y=2. @muhib_k আর 👨‍👩‍👧‍👦 ";
        String out1 = RamblerNeuralBanglaEngine.tryProcessVoice(null, input1);
        assertEquals(" চেক https://example.com/a?x=$1&y=2. @muhib_k আর 👨‍👩‍👧‍👦 ", out1);
        assertEquals("check __P0__. __P1__ আর __P2__", seenInputs.get(0));

        // Email, hashtag, inline backticks
        String input2 = "message dao user.name+1@example.com #Rambler_Bangla `git status`";
        String out2 = RamblerNeuralBanglaEngine.tryProcessVoice(null, input2);
        assertEquals("মেসেজ দাও user.name+1@example.com #Rambler_Bangla `git status`", out2);
        assertEquals("message dao __P0__ __P1__ __P2__", seenInputs.get(1));

        // Regional flag emoji + Bengali ZWJ word ("র‍্যাব") must NOT treat Bengali ZWJ as emoji!
        String bnZwj = "\u09B0\u200D\u09CD\u09AF\u09BE\u09AC"; // র‍্যাব
        String input3 = bnZwj + " check 🇧🇩";
        String out3 = RamblerNeuralBanglaEngine.tryProcessVoice(null, input3);
        assertEquals(bnZwj + " চেক 🇧🇩", out3);
        assertEquals(bnZwj + " check __P0__", seenInputs.get(2));

        // Multi-clause (>3 spans spread cleanly across 2 sentences) succeeds
        String input4 = "check https://a.com ar #one. message user@b.com ar @two";
        String out4 = RamblerNeuralBanglaEngine.tryProcessVoice(null, input4);
        assertEquals("চেক https://a.com আর #one. মেসেজ user@b.com আর @two", out4);
    }

    @Test
    public void sentinelFailClosedRejectsOverflowMissingDuplicatedUnknownAndLeakedTokens() {
        final AtomicInteger inferCalls = new AtomicInteger();
        final AtomicReference<String> forcedOutput = new AtomicReference<String>();

        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setBackendForTesting(new RamblerNeuralBanglaEngine.InferenceBackend() {
            @Override
            public boolean ensureLibraryLoaded(Context context) {
                return true;
            }

            @Override
            public long init(String modelPath, int nThreads) {
                return 42L;
            }

            @Override
            public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
                inferCalls.incrementAndGet();
                String out = forcedOutput.get();
                return out == null ? null : out.getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public void cancel(long handle) {
            }

            @Override
            public void free(long handle) {
            }
        });

        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.MIXED_BN_EN);

        // >3 protected spans in a single clause -> fail closed BEFORE calling backend
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(
                null, "check https://a.com https://b.com #tag @user"));
        assertEquals(0, inferCalls.get());

        // Raw input literally containing __P -> fail closed BEFORE calling backend
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "test __P0__ literal"));
        assertEquals(0, inferCalls.get());

        // Missing sentinel (__P1__ dropped) -> reject
        forcedOutput.set("দেখো __P0__ মাত্র");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "dekho https://a.com #tag"));

        // Duplicated sentinel (__P0__ emitted twice) -> reject
        forcedOutput.set("__P0__ এবং __P0__");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "dekho https://a.com"));

        // Unknown sentinel index (__P2__ when only 1 span) -> reject
        forcedOutput.set("__P0__ এবং __P2__");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "dekho https://a.com"));

        // Stray malformed __P residue -> reject
        forcedOutput.set("__P0__ এবং __P0");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "dekho https://a.com"));

        // Leaked sentinel when 0 spans were masked -> reject
        forcedOutput.set("আমি __P0__ ভালো আছি");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));

        // Leaked Gemma chat control token -> reject
        forcedOutput.set("আমি ভালো আছি<end_of_turn>");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));

        // Zero-padded sentinel (__P00__) -> reject
        forcedOutput.set("দেখো __P00__ ভালো");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "dekho https://a.com bhalo"));

        // Swapped sentinels (__P1__ before __P0__) -> reject
        forcedOutput.set("দেখো __P1__ এবং __P0__");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "dekho https://a.com ar #tag"));

        // Echoed prompt / control tags ([BN0], [BN1], [BN2], <start_of_turn>, <bos>, <eos>) -> reject
        for (String tag : new String[] {
                "[BN0]", "[BN1]", "[BN2]", "<start_of_turn>", "<end_of_turn>", "<bos>", "<eos>" }) {
            forcedOutput.set(tag + " আমি ভালো আছি");
            assertNull("Must reject echoed tag " + tag,
                    RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));
        }

        // Severe truncation (<35% of masked input when >=12 non-whitespace chars) -> reject
        forcedOutput.set("আমি");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(
                null, "ami ajke office e jabo ar meeting korbo"));

        // Empty / blank output -> reject
        forcedOutput.set("   ");
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));

        assertTrue(inferCalls.get() >= 16);
    }

    @Test
    public void utf8ByteArrayEmojiRoundtripAndControlArtifactStripping() {
        final AtomicReference<byte[]> capturedInputBytes = new AtomicReference<byte[]>();
        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setBackendForTesting(new RamblerNeuralBanglaEngine.InferenceBackend() {
            @Override
            public boolean ensureLibraryLoaded(Context context) {
                return true;
            }

            @Override
            public long init(String modelPath, int nThreads) {
                return 88L;
            }

            @Override
            public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
                capturedInputBytes.set(inputUtf8);
                String in = new String(inputUtf8, StandardCharsets.UTF_8);
                // Emit raw UTF-8 bytes including 4-byte emoji + Bengali ZWJ + stray NUL/C0 + invalid 0xFF byte
                byte[] clean = in.replace("bhalo", "ভালো").getBytes(StandardCharsets.UTF_8);
                byte[] withArtifacts = new byte[clean.length + 3];
                withArtifacts[0] = 0x00; // NUL
                withArtifacts[1] = 0x07; // BEL
                System.arraycopy(clean, 0, withArtifacts, 2, clean.length);
                withArtifacts[withArtifacts.length - 1] = (byte) 0xFF; // invalid UTF-8 -> U+FFFD
                return withArtifacts;
            }

            @Override
            public void cancel(long handle) {
            }

            @Override
            public void free(long handle) {
            }
        });

        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);
        String bnZwj = "\u09B0\u200D\u09CD\u09AF\u09BE\u09AC"; // র‍্যাব
        String input = bnZwj + " bhalo 👨‍👩‍👧‍👦 🇧🇩 🔥";
        String out = RamblerNeuralBanglaEngine.tryProcessVoice(null, input);
        assertEquals(bnZwj + " ভালো 👨‍👩‍👧‍👦 🇧🇩 🔥", out);
        assertNotNull(capturedInputBytes.get());
        // Direct decodeNativeUtf8 check: 4-byte UTF-8 emojis survive intact, U+FFFD & C0 stripped
        byte[] emojiBytes = "হ্যালো 👨‍👩‍👧‍👦 🇧🇩\u0000\u0007".getBytes(StandardCharsets.UTF_8);
        assertEquals("হ্যালো 👨‍👩‍👧‍👦 🇧🇩", RamblerNeuralBanglaEngine.decodeNativeUtf8(emojiBytes));
    }

    @Test
    public void inferBusyRecoversCleanlyWhenQueuedTaskCancelledBeforeExecution() throws Exception {
        final CountDownLatch initStarted = new CountDownLatch(1);
        final CountDownLatch releaseInit = new CountDownLatch(1);
        final AtomicInteger inferCalls = new AtomicInteger();

        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setBackendForTesting(new RamblerNeuralBanglaEngine.InferenceBackend() {
            @Override
            public boolean ensureLibraryLoaded(Context context) {
                return true;
            }

            @Override
            public long init(String modelPath, int nThreads) {
                initStarted.countDown();
                try {
                    releaseInit.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return 555L;
            }

            @Override
            public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
                inferCalls.incrementAndGet();
                return "আমি ভালো আছি।".getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public void cancel(long handle) {
            }

            @Override
            public void free(long handle) {
            }
        });

        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);

        // 1. Occupy the single-threaded inferExecutor with a blocked preload task.
        RamblerNeuralBanglaEngine.onVoiceStart(null);
        assertTrue("Preload must occupy worker thread", initStarted.await(2, TimeUnit.SECONDS));

        // 2. Submit tryProcessVoice with short timeout: it queues behind preload, times out,
        //    and gets cancelled BEFORE its lambda ever starts running!
        RamblerNeuralBanglaEngine.setTimeoutMsForTesting(60);
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));
        assertFalse("INFER_BUSY must NEVER remain stuck true after cancel-while-queued",
                RamblerNeuralBanglaEngine.isInferBusyForTesting());

        // 3. Release preload and confirm subsequent inference works immediately (no permanent lockout).
        releaseInit.countDown();
        RamblerNeuralBanglaEngine.setTimeoutMsForTesting(1000);
        assertEquals("আমি ভালো আছি।",
                RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));
        assertEquals(1, inferCalls.get());
        assertFalse(RamblerNeuralBanglaEngine.isInferBusyForTesting());
    }

    @Test
    public void transientInitFailureUsesCooldownInsteadOfPermanentLockout() throws Exception {
        final AtomicInteger initAttempts = new AtomicInteger();
        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/transient-oom.gguf");
        RamblerNeuralBanglaEngine.setInitRetryCooldownMsForTesting(30L);
        RamblerNeuralBanglaEngine.setBackendForTesting(new RamblerNeuralBanglaEngine.InferenceBackend() {
            @Override
            public boolean ensureLibraryLoaded(Context context) {
                return true;
            }

            @Override
            public long init(String modelPath, int nThreads) {
                // Fail first attempt (simulating transient OOM), succeed on second attempt.
                return initAttempts.incrementAndGet() == 1 ? 0L : 909L;
            }

            @Override
            public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
                return "আমি ভালো আছি।".getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public void cancel(long handle) {
            }

            @Override
            public void free(long handle) {
            }
        });

        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));
        assertEquals(1, initAttempts.get());

        // Immediate retry within cooldown is skipped without re-invoking nativeInit.
        assertNull(RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));
        assertEquals(1, initAttempts.get());

        // After cooldown elapses, retry succeeds cleanly!
        Thread.sleep(50L);
        assertEquals("আমি ভালো আছি।",
                RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));
        assertEquals(2, initAttempts.get());
    }

    @Test
    public void bareDomainTighteningAndClauseSplittingPreserveSeparatorsVerbatim() {
        // Missing-space sentence breaks ending in common English words must NOT be masked as domains.
        String commonWords = "done.to go.in ask.us for.me do.it he.is say.no be.so can.do "
                + "let.go look.at pass.by will.be i.am same.as see.if out.of turn.on or.or wake.up";
        assertTrue("Common two-letter English words after '.' must not match bare domains",
                RamblerNeuralBanglaEngine.findProtectedSpans(commonWords).isEmpty());

        // Prefixed http(s):// and www. URLs with those TLDs MUST still be masked, plus tech TLDs.
        String realUrls = "check https://youtu.be/x www.gov.in example.com.bd report.pdf api.dev";
        List<RamblerNeuralBanglaEngine.SpanInterval> spans =
                RamblerNeuralBanglaEngine.findProtectedSpans(realUrls);
        assertEquals(5, spans.size());
        assertEquals("https://youtu.be/x", realUrls.substring(spans.get(0).start, spans.get(0).end));
        assertEquals("www.gov.in", realUrls.substring(spans.get(1).start, spans.get(1).end));
        assertEquals("example.com.bd", realUrls.substring(spans.get(2).start, spans.get(2).end));
        assertEquals("report.pdf", realUrls.substring(spans.get(3).start, spans.get(3).end));
        assertEquals("api.dev", realUrls.substring(spans.get(4).start, spans.get(4).end));

        // Clause splitting with multiple whitespace/newline and punctuation separators preserves verbatim.
        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setBackendForTesting(new RecordingBackend(
                Collections.synchronizedList(new ArrayList<Integer>()),
                Collections.synchronizedList(new ArrayList<String>()),
                (mode, input) -> input.replace("check", "চেক").replace("message", "মেসেজ")));
        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);

        String multiSep = "check https://a.com #one. \n\n  message user@b.com @two";
        assertEquals("চেক https://a.com #one. \n\n  মেসেজ user@b.com @two",
                RamblerNeuralBanglaEngine.tryProcessVoice(null, multiSep));

        String punctSep = "check https://a.com #one. ... \nmessage user@b.com @two";
        assertEquals("চেক https://a.com #one. ... \nমেসেজ user@b.com @two",
                RamblerNeuralBanglaEngine.tryProcessVoice(null, punctSep));
    }

    @Test
    public void timeoutTriggersNativeCancelAndFallsBackPromptly() throws Exception {
        final CountDownLatch cancelLatch = new CountDownLatch(1);
        final CountDownLatch inferStarted = new CountDownLatch(1);
        final AtomicLong cancelledHandle = new AtomicLong(0L);

        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setTimeoutMsForTesting(120);
        RamblerNeuralBanglaEngine.setBackendForTesting(new RamblerNeuralBanglaEngine.InferenceBackend() {
            @Override
            public boolean ensureLibraryLoaded(Context context) {
                return true;
            }

            @Override
            public long init(String modelPath, int nThreads) {
                return 777L;
            }

            @Override
            public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
                inferStarted.countDown();
                try {
                    // Wait for cooperative cancel (simulating llama_process checking abort_callback)
                    cancelLatch.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                return null;
            }

            @Override
            public void cancel(long handle) {
                cancelledHandle.set(handle);
                cancelLatch.countDown();
            }

            @Override
            public void free(long handle) {
            }
        });

        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);
        long t0 = System.nanoTime();
        String result = RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi");
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertNull(result);
        assertTrue("Worker should have started inference", inferStarted.await(1, TimeUnit.SECONDS));
        assertTrue("nativeCancel should be triggered on timeout", cancelLatch.await(1, TimeUnit.SECONDS));
        assertEquals(777L, cancelledHandle.get());
        assertTrue("Timeout fallback should return promptly, took " + elapsedMs + "ms", elapsedMs < 800L);
    }

    @Test
    public void lifecyclePreloadDebouncedIdleUnloadAndImmediateDestroy() throws Exception {
        final AtomicInteger initCount = new AtomicInteger();
        final AtomicInteger freeCount = new AtomicInteger();
        final CountDownLatch initLatch = new CountDownLatch(1);
        final CountDownLatch freeLatch = new CountDownLatch(1);
        final CountDownLatch secondFreeLatch = new CountDownLatch(1);

        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setIdleUnloadDelayMsForTesting(80L);
        RamblerNeuralBanglaEngine.setBackendForTesting(new RamblerNeuralBanglaEngine.InferenceBackend() {
            @Override
            public boolean ensureLibraryLoaded(Context context) {
                return true;
            }

            @Override
            public long init(String modelPath, int nThreads) {
                int n = initCount.incrementAndGet();
                initLatch.countDown();
                return 100L + n;
            }

            @Override
            public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
                return "আমি ভালো আছি।".getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public void cancel(long handle) {
            }

            @Override
            public void free(long handle) {
                int c = freeCount.incrementAndGet();
                if (c == 1) {
                    freeLatch.countDown();
                } else if (c == 2) {
                    secondFreeLatch.countDown();
                }
            }
        });

        GboardRamblerLiteScriptRuntime.setActiveKeyboardMode(ActiveKeyboardMode.ALL_BANGLA);

        // 1. Lazy async preload on onVoiceStart
        RamblerNeuralBanglaEngine.onVoiceStart(null);
        assertTrue("Preload should initialize handle", initLatch.await(2, TimeUnit.SECONDS));
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (!RamblerNeuralBanglaEngine.isModelLoaded() && System.nanoTime() < waitDeadline) {
            Thread.sleep(5L);
        }
        assertTrue(RamblerNeuralBanglaEngine.isModelLoaded());
        assertEquals(1, initCount.get());

        // 2. Subsequent inference reuses warm handle
        assertEquals("আমি ভালো আছি।", RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));
        assertEquals(1, initCount.get());

        // 3. onInputViewFinished -> debounced unload after idle delay
        RamblerNeuralBanglaEngine.onInputViewFinished();
        assertTrue("Idle unload should free handle", freeLatch.await(2, TimeUnit.SECONDS));
        assertFalse(RamblerNeuralBanglaEngine.isModelLoaded());
        assertEquals(1, freeCount.get());

        // 4. Reload, then verify onLowMemoryOrDestroy unloads immediately
        assertEquals("আমি ভালো আছি।", RamblerNeuralBanglaEngine.tryProcessVoice(null, "ami bhalo achi"));
        assertEquals(2, initCount.get());
        assertTrue(RamblerNeuralBanglaEngine.isModelLoaded());

        RamblerNeuralBanglaEngine.onLowMemoryOrDestroy();
        assertTrue("Immediate destroy should free handle", secondFreeLatch.await(2, TimeUnit.SECONDS));
        assertFalse(RamblerNeuralBanglaEngine.isModelLoaded());
        assertEquals(2, freeCount.get());
    }

    @Test
    public void pipelineUsesNeuralOutputAndFallsBackCleanlyToHeuristic() {
        RamblerDynamicConfig.FEATURE_BANGLA_PHONETIC = true;
        GboardRamblerScriptFix.setActiveGboardKeyboard("bn-BD", "ime_bengali_bangladesh");

        // 1. When neural returns validated output, pipeline returns it directly (skipping heuristic)
        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setBackendForTesting(new RecordingBackend(
                Collections.synchronizedList(new ArrayList<Integer>()),
                Collections.synchronizedList(new ArrayList<String>()),
                (mode, input) -> "নিউরাল আউটপুট সফল।"));

        String neuralCommitted = RamblerTextPipeline.processCommitText(null, "ami ajke bhalo achi");
        assertEquals("নিউরাল আউটপুট সফল।", neuralCommitted);

        // 2. When neural returns null (fail-closed), pipeline seamlessly falls back to processVoice
        RamblerNeuralBanglaEngine.setBackendForTesting(new RecordingBackend(
                Collections.synchronizedList(new ArrayList<Integer>()),
                Collections.synchronizedList(new ArrayList<String>()),
                (mode, input) -> null));

        String fallbackCommitted = RamblerTextPipeline.processCommitText(null, "ami ajke bhalo achi");
        assertNotNull(fallbackCommitted);
        assertTrue("Expected Bengali fallback output, got: " + fallbackCommitted,
                containsBengali(fallbackCommitted));

        // 3. Sensitive/password & incognito checks stay intact
        EditorInfo pwd = new EditorInfo();
        pwd.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        assertTrue(RamblerTextPipeline.isSensitiveOrIncognitoField(pwd));
    }

    @Test
    public void sensitiveFieldsBypassNeuralPreloadOnActivateAndVoiceStart() throws Exception {
        final AtomicInteger initCalls = new AtomicInteger();
        final CountDownLatch normalInitLatch = new CountDownLatch(1);

        RamblerDynamicConfig.FEATURE_BANGLA_PHONETIC = true;
        GboardRamblerScriptFix.setActiveGboardKeyboard("bn-BD", "ime_bengali_bangladesh");
        RamblerNeuralBanglaEngine.setModelPathOverrideForTesting("/mock/model.gguf");
        RamblerNeuralBanglaEngine.setBackendForTesting(new RamblerNeuralBanglaEngine.InferenceBackend() {
            @Override
            public boolean ensureLibraryLoaded(Context context) {
                return true;
            }

            @Override
            public long init(String modelPath, int nThreads) {
                initCalls.incrementAndGet();
                normalInitLatch.countDown();
                return 321L;
            }

            @Override
            public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
                return "আমি ভালো আছি।".getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public void cancel(long handle) {
            }

            @Override
            public void free(long handle) {
            }
        });

        // Password, PIN, and Incognito fields must NEVER trigger neural preload on activate/voiceStart.
        EditorInfo password = new EditorInfo();
        password.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        EditorInfo pin = new EditorInfo();
        pin.inputType = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        EditorInfo incognito = new EditorInfo();
        incognito.inputType = InputType.TYPE_CLASS_TEXT;
        incognito.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;

        for (EditorInfo sensitive : new EditorInfo[] { password, pin, incognito }) {
            assertTrue(RamblerTextPipeline.isSensitiveOrIncognitoField(sensitive));
            RamblerTextPipeline.onExtensionActivate(null, sensitive);
            RamblerTextPipeline.onVoiceStart(null);
        }
        Thread.sleep(50L);
        assertEquals("Sensitive fields must never trigger neural preload", 0, initCalls.get());
        assertFalse(RamblerNeuralBanglaEngine.isModelLoaded());

        // Switching to a normal text field allows neural preload cleanly.
        EditorInfo normal = new EditorInfo();
        normal.inputType = InputType.TYPE_CLASS_TEXT;
        assertFalse(RamblerTextPipeline.isSensitiveOrIncognitoField(normal));
        RamblerTextPipeline.onExtensionActivate(null, normal);
        RamblerTextPipeline.onVoiceStart(null);
        assertTrue("Normal field should preload neural engine",
                normalInitLatch.await(2, TimeUnit.SECONDS));
        assertEquals(1, initCalls.get());
    }

    @Test
    public void modelManagerEnforcesUrlAllowlistPlaceholderSafetyMagicAndSha256() throws Exception {
        // 1. Strict HTTPS allowlist
        assertTrue(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://github.com/muhib-karim/Rambler-Bangla/releases/download/neural-v1/rambler-gemma3-270m.gguf"));
        assertTrue(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-2e65be/12345/model.gguf"));
        assertTrue(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/12345/model.gguf"));
        // Signed CDN query strings (including '..' or '%2F' inside query params) must be accepted.
        assertTrue(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-2e65be/12345/model.gguf?X-Amz-Signature=abc..def&sig=foo%2Fbar"));
        assertTrue(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://release-assets.githubusercontent.com/asset/12345/model.gguf?sv=2020-08-04&sig=x..y%2Fz"));

        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "http://github.com/muhib-karim/Rambler-Bangla/releases/download/neural-v1/model.gguf"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://github.com/other-user/Rambler-Bangla/releases/download/neural-v1/model.gguf"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://github.com.evil.com/muhib-karim/Rambler-Bangla/releases/download/neural-v1/model.gguf"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://user@github.com/muhib-karim/Rambler-Bangla/releases/download/neural-v1/model.gguf"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://github.com:8443/muhib-karim/Rambler-Bangla/releases/download/neural-v1/model.gguf"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://github.com/muhib-karim/Rambler-Bangla/releases/download/../evil/model.gguf"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://github.com/muhib-karim/Rambler-Bangla/releases/download/neural-v1/%2e%2e/%2e%2e/other/evil"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://github.com/muhib-karim/Rambler-Bangla/releases/download/%252e%252e/evil"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://github.com/muhib-karim/Rambler-Bangla/releases/download/v1%2f..%2fevil/model.gguf"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://objects.githubusercontent.com/%2e%2e/secret"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(
                "https://example.com/rambler-gemma3-270m.gguf"));
        assertFalse(RamblerNeuralModelManager.isAllowedModelUrl(null));

        // 2. Stamped SHA-256 marks release published; placeholder override safely fails closed
        assertTrue(RamblerNeuralLibraryLoader.isValidSha256Hex(
                RamblerNeuralModelManager.MODEL_EXPECTED_SHA256));
        assertTrue(RamblerNeuralModelManager.isModelPublished());

        RamblerNeuralModelManager.setReleaseConfigForTesting(
                RamblerNeuralModelManager.MODEL_RELEASE_URL, "PENDING_RELEASE_SHA256");
        assertFalse(RamblerNeuralModelManager.isModelPublished());
        assertNull(RamblerNeuralModelManager.getVerifiedModelFile(null));
        assertEquals("Fallback active", RamblerNeuralModelManager.getStatusText(null));
        RamblerNeuralModelManager.ensureAutoDownloadAsync(null); // no-op, never throws
        RamblerNeuralModelManager.setReleaseConfigForTesting(
                RamblerNeuralModelManager.MODEL_RELEASE_URL,
                RamblerNeuralModelManager.MODEL_EXPECTED_SHA256);

        // 3. Content-Range parser
        RamblerNeuralModelManager.ContentRange cr =
                RamblerNeuralModelManager.parseContentRange("bytes 1024-2047/4096");
        assertNotNull(cr);
        assertEquals(1024L, cr.start);
        assertEquals(2047L, cr.end);
        assertEquals(4096L, cr.total);

        RamblerNeuralModelManager.ContentRange unknownTotal =
                RamblerNeuralModelManager.parseContentRange("bytes 0-99/*");
        assertNotNull(unknownTotal);
        assertEquals(-1L, unknownTotal.total);

        assertNull(RamblerNeuralModelManager.parseContentRange("bytes 500-400/1000"));
        assertNull(RamblerNeuralModelManager.parseContentRange("bytes 0-1000/1000"));
        assertNull(RamblerNeuralModelManager.parseContentRange("items 0-10/20"));

        // 4. GGUF magic & SHA-256 atomic finalize verification
        File tempDir = Files.createTempDirectory("rambler-neural-test").toFile();
        try {
            File part = new File(tempDir, "rambler-gemma3-270m.gguf.part");
            File target = new File(tempDir, "rambler-gemma3-270m.gguf");
            File stamp = new File(tempDir, "rambler-gemma3-270m.gguf.sha256");
            File meta = new File(tempDir, "rambler-gemma3-270m.gguf.meta");

            // Valid 32-byte GGUF header (magic "GGUF" + version 3 LE + zero counts)
            byte[] validGguf = new byte[32];
            validGguf[0] = 'G';
            validGguf[1] = 'G';
            validGguf[2] = 'U';
            validGguf[3] = 'F';
            validGguf[4] = 3;
            writeBytes(part, validGguf);
            writeBytes(meta, "url=test\n".getBytes(StandardCharsets.UTF_8));

            assertTrue(RamblerNeuralModelManager.hasValidGgufMagic(validGguf));
            assertTrue(RamblerNeuralModelManager.hasValidGgufMagic(part));

            String goodSha = RamblerNeuralLibraryLoader.sha256(part);
            assertTrue(RamblerNeuralLibraryLoader.isValidSha256Hex(goodSha));

            // Mismatched SHA-256 fails closed and deletes .part
            String wrongSha = "0000000000000000000000000000000000000000000000000000000000000000";
            assertFalse(RamblerNeuralModelManager.verifyAndFinalizePartFile(
                    part, target, stamp, meta, wrongSha));
            assertFalse(part.exists());
            assertFalse(target.exists());

            // Wrong magic bytes fail closed even with matching SHA-256
            byte[] badMagic = new byte[32];
            badMagic[0] = 'X';
            badMagic[1] = 'X';
            badMagic[2] = 'X';
            badMagic[3] = 'X';
            writeBytes(part, badMagic);
            String badMagicSha = RamblerNeuralLibraryLoader.sha256(part);
            assertFalse(RamblerNeuralModelManager.hasValidGgufMagic(part));
            assertFalse(RamblerNeuralModelManager.verifyAndFinalizePartFile(
                    part, target, stamp, meta, badMagicSha));
            assertFalse(part.exists());
            assertFalse(target.exists());

            // Truncated <24-byte file fails magic check
            writeBytes(part, new byte[] { 'G', 'G', 'U', 'F' });
            assertFalse(RamblerNeuralModelManager.hasValidGgufMagic(part));

            // Matching SHA-256 + valid GGUF magic promotes atomically and verifies
            writeBytes(part, validGguf);
            writeBytes(meta, "url=test\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(RamblerNeuralModelManager.verifyAndFinalizePartFile(
                    part, target, stamp, meta, goodSha));
            assertFalse(part.exists());
            assertFalse(meta.exists());
            assertTrue(target.isFile());
            assertTrue(stamp.isFile());
            assertTrue(RamblerNeuralModelManager.hasValidStampFast(target, stamp, goodSha));
            assertTrue(RamblerNeuralModelManager.verifyInstalledModel(target, stamp, goodSha));
            assertFalse(RamblerNeuralModelManager.hasValidStampFast(target, stamp, wrongSha));
            assertFalse(RamblerNeuralModelManager.verifyInstalledModel(target, stamp, wrongSha));

            // Missing stamp fails fast O(1) check without deleting target
            assertTrue(stamp.delete());
            assertFalse(RamblerNeuralModelManager.hasValidStampFast(target, stamp, goodSha));
            assertTrue(target.isFile());
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void directBootLockedDoesNotTriggerPermanentFailureOrBackoff() {
        RamblerNeuralLibraryLoader.setSupportedAbiOverrideForTesting(Boolean.TRUE);
        RamblerNeuralLibraryLoader.setUserUnlockedOverrideForTesting(Boolean.FALSE);

        // Loader fails closed cleanly WITHOUT setting permanentFailure = true
        assertFalse(RamblerNeuralLibraryLoader.ensureLoaded(null));
        assertFalse("Direct Boot lock must never set permanentFailure",
                RamblerNeuralLibraryLoader.isPermanentFailureForTesting());

        // Model manager fails closed cleanly WITHOUT setting lastAutoFailureMs backoff
        // and NEVER touches CE getFilesDir() while locked!
        Context lockedCtx = new ContextWrapper(null) {
            @Override
            public Context getApplicationContext() {
                return this;
            }

            @Override
            public File getFilesDir() {
                throw new AssertionError("CE getFilesDir() must never be called during Direct Boot");
            }
        };
        assertNull(RamblerNeuralModelManager.getModelDirectory(lockedCtx));

        RamblerNeuralModelManager.setPayloadPackagedOverrideForTesting(Boolean.TRUE);
        RamblerNeuralModelManager.setUnmeteredNetworkOverrideForTesting(Boolean.TRUE);
        String fakeSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        RamblerNeuralModelManager.setReleaseConfigForTesting(
                RamblerNeuralModelManager.MODEL_RELEASE_URL, fakeSha);

        final AtomicInteger oneShotCalls = new AtomicInteger();
        assertFalse(RamblerNeuralModelManager.startDownloadAsync(
                lockedCtx, false, (status, pct) -> oneShotCalls.incrementAndGet()));
        assertEquals(1, oneShotCalls.get());
        assertEquals("One-shot listener must never leak into LISTENERS",
                0, RamblerNeuralModelManager.listenerCountForTesting());
        assertEquals("Direct Boot lock must never record auto-failure backoff",
                0L, RamblerNeuralModelManager.getLastAutoFailureMsForTesting());
    }

    @Test
    public void getVerifiedModelFileNeverHashesSynchronouslyAndRepairsStampAsynchronously()
            throws Exception {
        final File tempFilesDir = Files.createTempDirectory("rambler-neural-stamp-test").toFile();
        try {
            File modelDir = new File(tempFilesDir, RamblerNeuralModelManager.MODEL_DIR_NAME);
            assertTrue(modelDir.mkdirs());
            File target = new File(modelDir, RamblerNeuralModelManager.MODEL_FILENAME);
            File stamp = new File(modelDir, RamblerNeuralModelManager.MODEL_FILENAME + ".sha256");

            byte[] validGguf = new byte[32];
            validGguf[0] = 'G';
            validGguf[1] = 'G';
            validGguf[2] = 'U';
            validGguf[3] = 'F';
            validGguf[4] = 3;
            writeBytes(target, validGguf);
            String goodSha = RamblerNeuralLibraryLoader.sha256(target);

            RamblerNeuralModelManager.setReleaseConfigForTesting(
                    RamblerNeuralModelManager.MODEL_RELEASE_URL, goodSha);
            RamblerNeuralModelManager.setPayloadPackagedOverrideForTesting(Boolean.TRUE);
            RamblerNeuralLibraryLoader.setSupportedAbiOverrideForTesting(Boolean.TRUE);
            RamblerNeuralLibraryLoader.setUserUnlockedOverrideForTesting(Boolean.TRUE);

            Context fakeCtx = new ContextWrapper(null) {
                @Override
                public Context getApplicationContext() {
                    return this;
                }

                @Override
                public File getFilesDir() {
                    return tempFilesDir;
                }
            };

            final CountDownLatch repairedLatch = new CountDownLatch(1);
            RamblerNeuralModelManager.StatusListener listener = (status, pct) -> {
                if (stamp.isFile()) {
                    repairedLatch.countDown();
                }
            };
            RamblerNeuralModelManager.addStatusListener(listener);
            try {
                // Without .sha256 stamp: returns null immediately (never blocks UI thread hashing!)
                // and preserves the candidate file while triggering background repair.
                assertNull(RamblerNeuralModelManager.getVerifiedModelFile(fakeCtx));
                assertTrue(target.isFile());

                // Background verifier computes SHA-256, writes stamp, and notifies listener.
                assertTrue("Async stamp repair should complete",
                        repairedLatch.await(2, TimeUnit.SECONDS));
                assertTrue(stamp.isFile());

                // Subsequent O(1) lookup returns verified File immediately.
                File verified = RamblerNeuralModelManager.getVerifiedModelFile(fakeCtx);
                assertNotNull(verified);
                assertEquals(target.getAbsolutePath(), verified.getAbsolutePath());

                // clearModel removes files cleanly without blocking
                assertTrue(RamblerNeuralModelManager.clearModel(fakeCtx));
                assertFalse(target.exists());
                assertFalse(stamp.exists());
            } finally {
                RamblerNeuralModelManager.removeStatusListener(listener);
            }
        } finally {
            deleteRecursively(tempFilesDir);
        }
    }

    @Test
    public void cleanTcpTruncationPreservesPartAndMetaForRangeResume() throws Exception {
        File tempDir = Files.createTempDirectory("rambler-neural-trunc-test").toFile();
        try {
            File part = new File(tempDir, "rambler-gemma3-270m.gguf.part");
            File meta = new File(tempDir, "rambler-gemma3-270m.gguf.meta");
            writeBytes(meta, "url=https://github.com/muhib-karim/Rambler-Bangla/releases/download/neural-v1/rambler-gemma3-270m.gguf\n"
                    .getBytes(StandardCharsets.UTF_8));

            byte[] partialPayload = new byte[16];
            partialPayload[0] = 'G';
            partialPayload[1] = 'G';
            partialPayload[2] = 'U';
            partialPayload[3] = 'F';

            boolean threwTruncated = false;
            try {
                RamblerNeuralModelManager.transferToPartFile(
                        new ByteArrayInputStream(partialPayload),
                        part,
                        false,
                        0L,
                        64L,
                        RamblerNeuralModelManager.getClearGenerationForTesting(),
                        null);
            } catch (IOException expected) {
                threwTruncated = expected.getMessage() != null
                        && expected.getMessage().contains("Truncated download");
            }

            assertTrue("Clean TCP EOF with written < expectedTotal must throw Truncated download",
                    threwTruncated);
            assertTrue(".part file must be preserved for HTTP Range resumption", part.isFile());
            assertEquals(16L, part.length());
            assertTrue(".meta file must be preserved for HTTP Range resumption", meta.isFile());

            // Verify unique temp filenames in LibraryLoader do not collide and stale .tmp cleans up
            String t1 = RamblerNeuralLibraryLoader.buildUniqueTempName("librambler_neural_jni.so");
            String t2 = RamblerNeuralLibraryLoader.buildUniqueTempName("librambler_neural_jni.so");
            assertTrue(t1.startsWith("librambler_neural_jni.so.") && t1.endsWith(".tmp"));
            assertTrue(t2.startsWith("librambler_neural_jni.so.") && t2.endsWith(".tmp"));
            File legacyTmp = new File(tempDir, "librambler_neural_jni.so.tmp");
            writeBytes(legacyTmp, new byte[] { 1, 2, 3 });
            RamblerNeuralLibraryLoader.cleanupStaleTempFiles(tempDir, "librambler_neural_jni.so");
            assertFalse(legacyTmp.exists());
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private interface InferFn {
        String apply(int mode, String input);
    }

    private static final class RecordingBackend implements RamblerNeuralBanglaEngine.InferenceBackend {
        private final List<Integer> modes;
        private final List<String> inputs;
        private final InferFn fn;

        RecordingBackend(List<Integer> modes, List<String> inputs, InferFn fn) {
            this.modes = modes;
            this.inputs = inputs;
            this.fn = fn;
        }

        @Override
        public boolean ensureLibraryLoaded(Context context) {
            return true;
        }

        @Override
        public long init(String modelPath, int nThreads) {
            return 1L;
        }

        @Override
        public byte[] infer(long handle, int mode, byte[] inputUtf8, int timeoutMs) {
            String input = new String(inputUtf8, StandardCharsets.UTF_8);
            modes.add(mode);
            inputs.add(input);
            String out = fn.apply(mode, input);
            return out == null ? null : out.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public void cancel(long handle) {
        }

        @Override
        public void free(long handle) {
        }
    }

    private static boolean containsBengali(String s) {
        if (s == null) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') {
                return true;
            }
        }
        return false;
    }

    private static void writeBytes(File file, byte[] bytes) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            out.write(bytes);
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
