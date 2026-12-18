package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.RectF;
import android.inputmethodservice.InputMethodService;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerScriptFixSettings;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Comprehensive Robolectric verification covering PR3 Offline UX improvements,
 * Anomaly Hex formatting/cleanup/mic-capture ports, Voice Translate ({@code Laary.d},
 * undo feedback notice, length-ratio guard), Spacebar/Orb/Backup fixes, and the
 * 15-tap Developer Options unlock gate.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
public final class RamblerOfflineUxAndHexFormattingTest {
    private Application app;
    private Locale savedDefaultLocale;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        savedDefaultLocale = Locale.getDefault();
        clearAllTestState();
    }

    @After
    public void tearDown() {
        Locale.setDefault(savedDefaultLocale != null ? savedDefaultLocale : Locale.US);
        clearAllTestState();
    }

    private void clearAllTestState() {
        try { RamblerOfflineVoiceController.resetForTesting(); } catch (Throwable ignored) {}
        try { RamblerSpacebarTrigger.resetForTesting(); } catch (Throwable ignored) {}
        try { RamblerVoiceOrbRuntime.resetForTesting(); } catch (Throwable ignored) {}
        try { RamblerWaveformRuntime.clearForTesting(); } catch (Throwable ignored) {}
        try { HexInlineMenuView.dismiss(); } catch (Throwable ignored) {}
        try { RamblerVoiceTranslateSheet.dismiss(); } catch (Throwable ignored) {}
        try { RamblerVoiceTranslateStripOverlay.onInputViewFinished(); } catch (Throwable ignored) {}
        try { RamblerVoiceTranslateRuntime.clearPendingUndo(); } catch (Throwable ignored) {}
        try { RamblerVoiceTranslateEngine.setOfflineBackend(null); } catch (Throwable ignored) {}
        try { RamblerVoiceTranslateEngine.setHttpTransportForTesting(null); } catch (Throwable ignored) {}
        try { RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(null); } catch (Throwable ignored) {}
        try { RamblerEnhancementsSettings.setDeveloperOptionsEnabledForTesting(null); } catch (Throwable ignored) {}
        try {
            if (RamblerEnhancementsSettings.preferencesOrNull(app) != null) {
                RamblerEnhancementsSettings.preferencesOrNull(app).edit().clear().commit();
            }
            if (RamblerEnhancementsSettings.defaultPreferencesOrNull(app) != null) {
                RamblerEnhancementsSettings.defaultPreferencesOrNull(app).edit().clear().commit();
            }
        } catch (Throwable ignored) {}
        try {
            app.getSharedPreferences(HexOfflineSettings.PREF_FILE, Context.MODE_PRIVATE).edit().clear().commit();
        } catch (Throwable ignored) {}
        try { GboardRamblerScriptFixSettings.setBanglaDigitsEnabled(app, false); } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // 1. HexOfflineSettings 7-engine normalization & Turkish locale safety
    // -------------------------------------------------------------------------

    @Test
    public void normalizeAndDisplayAllSevenEnginesSafelyUnderTurkishLocale() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));

        assertEquals(HexOfflineSettings.ENGINE_AUTO, HexOfflineSettings.normalizeEngine(null));
        assertEquals(HexOfflineSettings.ENGINE_AUTO, HexOfflineSettings.normalizeEngine("unknown"));
        assertEquals(HexOfflineSettings.ENGINE_AUTO,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_SENSEVOICE));
        assertEquals(HexOfflineSettings.ENGINE_SHOBDO_BANGLA,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_SHOBDO_BANGLA));
        assertEquals(HexOfflineSettings.ENGINE_ZIPFORMER_BN,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_ZIPFORMER_BN));
        assertEquals(HexOfflineSettings.ENGINE_ZIPFORMER_BN,
                HexOfflineSettings.normalizeEngine(RamblerOfflineModelCatalog.PACK_ZIPFORMER_BN));
        assertEquals(HexOfflineSettings.ENGINE_PARAKEET_TDT,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_PARAKEET_TDT));
        assertEquals(HexOfflineSettings.ENGINE_PARAKEET_TDT,
                HexOfflineSettings.normalizeEngine("parakeet_fast"));
        assertEquals(HexOfflineSettings.ENGINE_PARAKEET_TDT,
                HexOfflineSettings.normalizeEngine(RamblerOfflineModelCatalog.PACK_PARAKEET_FAST));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_TINY,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_HEX_WHISPER_TINY));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_TINY,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_WHISPER_TINY));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_TINY,
                HexOfflineSettings.normalizeEngine(RamblerOfflineModelCatalog.PACK_HEX_WHISPER_TINY));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_TINY,
                HexOfflineSettings.normalizeEngine(RamblerOfflineModelCatalog.PACK_WHISPER_TINY));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_BASE,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_HEX_WHISPER_BASE));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_BASE,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_WHISPER_BASE));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_BASE,
                HexOfflineSettings.normalizeEngine(RamblerOfflineModelCatalog.PACK_HEX_WHISPER_BASE));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_SMALL,
                HexOfflineSettings.normalizeEngine(HexOfflineSettings.ENGINE_HEX_WHISPER_SMALL));
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_SMALL,
                HexOfflineSettings.normalizeEngine(RamblerOfflineModelCatalog.PACK_HEX_WHISPER_SMALL));

        String[] allEngines = {
                HexOfflineSettings.ENGINE_AUTO,
                HexOfflineSettings.ENGINE_SHOBDO_BANGLA,
                HexOfflineSettings.ENGINE_ZIPFORMER_BN,
                HexOfflineSettings.ENGINE_PARAKEET_TDT,
                HexOfflineSettings.ENGINE_HEX_WHISPER_TINY,
                HexOfflineSettings.ENGINE_HEX_WHISPER_BASE,
                HexOfflineSettings.ENGINE_HEX_WHISPER_SMALL
        };
        for (String id : allEngines) {
            String label = HexOfflineSettings.displayEngineName(id);
            assertNotNull(label);
            assertFalse(label.trim().isEmpty());
        }
    }

    // -------------------------------------------------------------------------
    // 2. HexSpokenNumbers MIT rules + Bangla percentages + prose guard
    // -------------------------------------------------------------------------

    @Test
    public void spokenNumbersHandlesCompoundsDecimalsPercentsOrdinalsAndBengaliSafely() {
        assertEquals("25", HexSpokenNumbers.digits("twenty five"));
        assertEquals("342", HexSpokenNumbers.digits("three hundred and forty two"));
        assertEquals("2500", HexSpokenNumbers.digits("two thousand five hundred"));
        assertEquals("1.5", HexSpokenNumbers.digits("one point five"));
        assertEquals("25%", HexSpokenNumbers.digits("twenty five percent"));
        assertEquals("2.5%", HexSpokenNumbers.digits("two point five percent"));
        assertEquals("$20", HexSpokenNumbers.digits("twenty dollars"));
        assertEquals("March 21st", HexSpokenNumbers.digits("March twenty first"));

        // Convert small numbers before plural count nouns (MIT Humming parity) while preserving standalone prose
        assertEquals("I have 2 cats and 3 dogs.",
                HexSpokenNumbers.digits("I have two cats and three dogs."));
        assertEquals("I have one cat and two more.",
                HexSpokenNumbers.digits("I have one cat and two more."));

        // Bengali percentage & "এক শতাংশ" land unit guard
        assertEquals("২৫% ছাড়", HexSpokenNumbers.digits("পঁচিশ শতাংশ ছাড়", Collections.emptyList(), true));
        assertEquals("25% ছাড়", HexSpokenNumbers.digits("পঁচিশ শতাংশ ছাড়", Collections.emptyList(), false));
        assertEquals("এক শতাংশ জমি", HexSpokenNumbers.digits("এক শতাংশ জমি", Collections.emptyList(), true));
    }

    // -------------------------------------------------------------------------
    // 3. HexSpokenCleanup combining marks, reduplications, symbols, counts
    // -------------------------------------------------------------------------

    @Test
    public void cleanupProtectsBengaliCombiningMarksAndSupportsSymbolsAndCounts() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));

        // Words with vowel signs/hasanta must never be split/collapsed by EN_STUTTER
        HexSpokenCleanup.CleanupResult bnRes = HexSpokenCleanup.clean(
                "আমি ধীরে ধীরে বাংলা ভাষা শিখছি।",
                "bn", true, true, false, Collections.emptySet());
        assertEquals("আমি ধীরে ধীরে বাংলা ভাষা শিখছি।", bnRes.text);

        HexSpokenCleanup.CleanupResult multiRedup = HexSpokenCleanup.clean(
                "বড় বড় ছোট ছোট হাসে হাসে চলে যায়",
                "bn", true, true, false, Collections.emptySet());
        assertEquals("বড় বড় ছোট ছোট হাসে হাসে চলে যায়", multiRedup.text);

        // Multi-word stutter cleanup vs intentional English repeats + "uh oh"
        assertEquals("Let us review the plan.",
                HexSpokenCleanup.clean("Let us review the the the plan.",
                        "en", true, true, false, Collections.emptySet()).text);
        assertEquals("we had had a plan, bye bye",
                HexSpokenCleanup.clean("we had had a plan, bye bye",
                        "en", true, true, false, Collections.emptySet()).text);
        assertEquals("uh oh, stop",
                HexSpokenCleanup.clean("um uh oh, stop",
                        "en", true, true, false, Collections.emptySet()).text);

        // Spoken email symbols & count runs
        assertEquals("alex.doe@example.com",
                HexSpokenCleanup.symbols("alex dot doe at sign example dot com", "en"));
        assertEquals("alex.doe@example.com",
                HexSpokenCleanup.symbols("alex dot doe at the rate example dot com", "en"));
        assertEquals("1, 2, 3",
                HexSpokenCleanup.counts("one two three", "en"));
    }

    // -------------------------------------------------------------------------
    // 4. HexSpokenText NFC/combining-mark boundaries & HexLearnedFixesStore NFC
    // -------------------------------------------------------------------------

    @Test
    public void spokenTextCombiningMarkBoundariesAndLearnedFixesNfcMatch() {
        assertTrue(HexSpokenText.containsBengali("বাংলা"));
        assertFalse(HexSpokenText.containsBengali("Pure English 123"));

        // Whole-term replacement must NOT corrupt longer Bengali words with vowel marks
        assertEquals("আমাদের আমগাছ ও কাঁঠাল।",
                HexSpokenText.replaceWholeTerm("আমাদের আমগাছ ও আম।", "আম", "কাঁঠাল"));

        EditorInfo normalEditor = new EditorInfo();
        normalEditor.inputType = InputType.TYPE_CLASS_TEXT;
        // NFD decomposed "খোলা" (খ + \u09C7 + \u09BE + ল + \u09BE) vs NFC "খোলা"
        String nfdHeard = Normalizer.normalize("খোলা", Normalizer.Form.NFD);
        String nfdMeant = Normalizer.normalize("খেলা", Normalizer.Form.NFD);
        HexLearnedFixesStore.FixRule first =
                HexLearnedFixesStore.recordCorrection(app, normalEditor, nfdHeard, nfdMeant, 1000L);
        assertNotNull(first);
        assertFalse(first.promoted);

        HexLearnedFixesStore.FixRule second =
                HexLearnedFixesStore.recordCorrection(app, normalEditor, "খোলা", "খেলা", 2000L);
        assertNotNull(second);
        assertTrue(second.promoted);
        assertEquals("খোলা", second.heard);
        assertEquals("খেলা", second.meant);
        assertEquals(1, HexLearnedFixesStore.readActivePromoted(app).size());
    }

    // -------------------------------------------------------------------------
    // 5. RamblerBackupManager HexOffline round-trip without diag leak
    // -------------------------------------------------------------------------

    @Test
    public void backupManagerRoundTripsAllHexOfflineFieldsWithoutLeakingPreview() {
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        RamblerEnhancementsSettings.writeVoiceTypingMode(app, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        HexOfflineSettings.writeEngine(app, HexOfflineSettings.ENGINE_HEX_WHISPER_BASE);
        HexOfflineSettings.writeStyle(app, HexOfflineSettings.STYLE_NOTES);
        HexOfflineSettings.writeLanguage(app, "fr");
        HexOfflineSettings.writeLanguage(app, "bn");
        HexOfflineSettings.writeBoolean(app, HexOfflineSettings.PREF_KEY_VOICE_ONLY_BAR, true);
        HexOfflineSettings.writeBoolean(app, HexOfflineSettings.PREF_KEY_SOUNDS_ENABLED, false);
        String longSignature = "Best regards, Senior Staff Offline Dictation Signature Block Exceeding 128 Characters Safely With Margin.";
        assertTrue(longSignature.length() > 100);
        String longSig140 = longSignature + " Extrapadding01234567890123456789012345";
        assertTrue(longSig140.length() > 128);
        HexOfflineSettings.writeString(app, HexOfflineSettings.PREF_KEY_SIGNATURE, longSig140);
        HexOfflineSettings.recordLastSessionMetrics(app, 900L, 120L, 10L, 0.13,
                "Whisper Base", "SECRET_RAW_PREVIEW_DO_NOT_EXPORT");

        EditorInfo normalEditor = new EditorInfo();
        normalEditor.inputType = InputType.TYPE_CLASS_TEXT;
        HexVocabularyStore.addWord(app, "ShobdoEar");
        HexLearnedFixesStore.recordCorrection(app, normalEditor, "shobdo", "Shobdo", 3000L);
        HexLearnedFixesStore.recordCorrection(app, normalEditor, "shobdo", "Shobdo", 4000L);

        String json = RamblerBackupManager.exportJson(app);
        assertFalse("Diag preview must never be exported in backup JSON",
                json.contains("SECRET_RAW_PREVIEW_DO_NOT_EXPORT"));
        assertTrue(json.contains(HexOfflineSettings.ENGINE_HEX_WHISPER_BASE));
        assertTrue(json.contains("learnedFixes"));
        assertTrue(json.contains("recentLanguages"));

        // Wipe preferences & stores before import
        app.getSharedPreferences(HexOfflineSettings.PREF_FILE, Context.MODE_PRIVATE).edit().clear().commit();

        RamblerBackupManager.ImportResult res = RamblerBackupManager.importJson(app, json);
        assertTrue(res.message, res.success);

        HexOfflineSettings.Snapshot restored = HexOfflineSettings.snapshot(app);
        assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_BASE, restored.engine);
        assertEquals(HexOfflineSettings.STYLE_NOTES, restored.style);
        assertEquals("bn", restored.language);
        assertEquals("fr", restored.recentLanguages.get(1));
        assertTrue(restored.voiceOnlyBar);
        assertFalse(restored.soundsEnabled);
        assertEquals(longSig140, restored.signature);
        assertTrue(HexVocabularyStore.snapshot(app).words.contains("ShobdoEar"));
        assertEquals(1, HexLearnedFixesStore.readActivePromoted(app).size());
    }

    // -------------------------------------------------------------------------
    // 6. RamblerOfflineVoiceController capture hardening & composing hygiene
    // -------------------------------------------------------------------------

    @Test
    public void micCaptureHardeningSilencedEdgesCueMuteAndAudioFocusSafety() {
        // SilencedTracker: 24,000 zero samples trips silenced; any non-zero sample clears live state
        RamblerOfflineVoiceController.SilencedTracker silenced =
                new RamblerOfflineVoiceController.SilencedTracker();
        short[] zeroChunk = new short[640];
        for (int i = 0; i < 37; i++) {
            assertFalse(silenced.update(zeroChunk, 0, zeroChunk.length));
        }
        assertTrue(silenced.update(zeroChunk, 0, zeroChunk.length));

        RamblerOfflineVoiceController.SilencedTracker voicedThenQuiet =
                new RamblerOfflineVoiceController.SilencedTracker();
        short[] speechChunk = new short[640];
        speechChunk[100] = 2500;
        assertFalse(voicedThenQuiet.update(speechChunk, 0, speechChunk.length));
        assertTrue(voicedThenQuiet.isLive());
        for (int i = 0; i < 50; i++) {
            assertFalse(voicedThenQuiet.update(zeroChunk, 0, zeroChunk.length));
        }

        // SpeechEdgesTracker preserves 200ms margins on >1s audio, leaves <=1s short buffers intact
        short[] longBuf = new short[32_000]; // 2.0s at 16kHz
        Arrays.fill(longBuf, 10_000, 18_000, (short) 4000);
        short[] trimmed = RamblerOfflineVoiceController.SpeechEdgesTracker.trimSilenceWithPadding(
                longBuf, 10_000, 17_999, 16_000, 200);
        assertEquals(14_400, trimmed.length); // [6800 .. 21199] -> 14,400 samples

        short[] shortBuf = new short[8_000];
        assertEquals(8_000, RamblerOfflineVoiceController.SpeechEdgesTracker.trimSilenceWithPadding(
                shortBuf, 2_000, 3_000, 16_000, 200).length);

        // Start-cue bleed muting
        short[] chunk = new short[] {500, 600, 700, 800};
        RamblerOfflineVoiceController.muteStartCueBleed(chunk, 0, 4, 3_198, 3_200);
        assertEquals(0, chunk[0]);
        assertEquals(0, chunk[1]);
        assertEquals(700, chunk[2]);
        assertEquals(800, chunk[3]);

        // AudioFocus + BT routing lease never throws in Robolectric or with null context
        RamblerOfflineVoiceController.acquireAudioFocusAndBt(null).release();
        RamblerOfflineVoiceController.AudioRoutingLease lease =
                RamblerOfflineVoiceController.acquireAudioFocusAndBt(app);
        lease.release();
    }

    @Test
    public void silencedRecorderAbortsWithRetryBannerAndPreExistingComposingSurvivesCancel()
            throws Exception {
        RamblerOfflineVoiceController.setRecordAudioPermissionForTesting(true);
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        RamblerEnhancementsSettings.writeVoiceTypingMode(app, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        HexOfflineSettings.writeBoolean(app, HexOfflineSettings.PREF_KEY_SOUNDS_ENABLED, false);

        TestImeHarness h = createImeHarness(1080, 700);
        h.ic.setComposingText("keep_me", 1);

        CountDownLatch finalCalled = new CountDownLatch(1);
        RamblerOfflineVoiceController.setSpeechBackend(new RamblerOfflineVoiceController.OfflineSpeechBackend() {
            @Override public boolean isReady(Context ctx, String e, String l) { return true; }
            @Override public String getMissingModelMessage(Context ctx, String e, String l) { return ""; }
            @Override public String transcribePartial(Context ctx, short[] p, int c, String e, String l) { return ""; }
            @Override public String transcribeFinal(Context ctx, short[] p, int c, String e, String l) {
                finalCalled.countDown();
                return "should never run when mic is muted";
            }
        });
        AtomicInteger readIdx = new AtomicInteger(0);
        RamblerOfflineVoiceController.setRecorderFactoryForTesting(() -> new RamblerDirectAsrEngine.AudioRecorder() {
            @Override public boolean start(int sampleRateHz) { return true; }
            @Override public int read(short[] buffer, int offset, int maxSamples) {
                int r = readIdx.incrementAndGet();
                int n = Math.min(640, maxSamples);
                Arrays.fill(buffer, offset, offset + n, (short) 0);
                return r <= 45 ? n : -1;
            }
            @Override public void stopAndRelease() {}
        });

        assertTrue(RamblerOfflineVoiceController.startSession(app, h.service));
        long deadline = System.currentTimeMillis() + 3000L;
        while (RamblerOfflineVoiceController.isSessionActive() && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            Thread.sleep(10L);
        }
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);

        assertFalse(RamblerOfflineVoiceController.isSessionActive());
        assertEquals(1L, finalCalled.getCount());
        // Pre-existing composing text preserved cleanly when no partial was written!
        assertEquals("keep_me", h.ic.composing.toString());

        // Header bar surfaced muted-mic banner with Retry action
        View overlay = h.decorView.findViewWithTag(RamblerOfflineHeaderBarHost.OVERLAY_TAG);
        assertNotNull(overlay);
        assertTrue(collectText(overlay).contains(RamblerOfflineVoiceController.MIC_MUTED_BANNER));
        assertTrue(collectText(overlay).contains("Retry"));
        RamblerOfflineVoiceController.cancelActive();
        ShadowLooper.idleMainLooper();
    }

    @Test
    public void englishDictationNeverConvertsDigitsToBengaliAndPreExistingComposingCommitsCleanly()
            throws Exception {
        RamblerOfflineVoiceController.setRecordAudioPermissionForTesting(true);
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        RamblerEnhancementsSettings.writeVoiceTypingMode(app, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        HexOfflineSettings.writeBoolean(app, HexOfflineSettings.PREF_KEY_SOUNDS_ENABLED, false);
        GboardRamblerScriptFixSettings.setBanglaDigitsEnabled(app, true);

        TestImeHarness h = createImeHarness(1080, 700);
        h.ic.setComposingText("pre ", 1);

        CountDownLatch finished = new CountDownLatch(1);
        RamblerOfflineVoiceController.setSpeechBackend(new RamblerOfflineVoiceController.OfflineSpeechBackend() {
            @Override public boolean isReady(Context ctx, String e, String l) { return true; }
            @Override public String getMissingModelMessage(Context ctx, String e, String l) { return ""; }
            @Override public String transcribePartial(Context ctx, short[] p, int c, String e, String l) { return ""; }
            @Override public String transcribeFinal(Context ctx, short[] p, int c, String e, String l) {
                finished.countDown();
                return "twenty five";
            }
        });
        AtomicInteger readIdx = new AtomicInteger(0);
        RamblerOfflineVoiceController.setRecorderFactoryForTesting(() -> new RamblerDirectAsrEngine.AudioRecorder() {
            @Override public boolean start(int sampleRateHz) { return true; }
            @Override public int read(short[] buffer, int offset, int maxSamples) {
                int r = readIdx.incrementAndGet();
                int n = Math.min(640, maxSamples);
                Arrays.fill(buffer, offset, offset + n, (short) 6500);
                return r <= 4 ? n : -1;
            }
            @Override public void stopAndRelease() {}
        });

        assertTrue(RamblerOfflineVoiceController.startSession(app, h.service));
        assertTrue(finished.await(3, TimeUnit.SECONDS));
        for (int i = 0; i < 40 && RamblerOfflineVoiceController.isSessionActive(); i++) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            Thread.sleep(10L);
        }
        ShadowLooper.idleMainLooper();

        assertEquals("pre 25. ", h.ic.committed.toString());
        assertFalse("English dictation must NEVER produce Bengali digits",
                h.ic.committed.toString().contains("২৫"));

        // Standalone voice command ("undo") undoes previous commit cleanly on Main when commands enabled,
        // while STYLE_VERBATIM bypasses rewrites & punctuation transformations.
        RamblerEnhancementsSettings.writeVoiceControlCommandsEnabled(app, true);
        CountDownLatch undoLatch = new CountDownLatch(1);
        RamblerOfflineVoiceController.setSpeechBackend(new RamblerOfflineVoiceController.OfflineSpeechBackend() {
            @Override public boolean isReady(Context ctx, String e, String l) { return true; }
            @Override public String getMissingModelMessage(Context ctx, String e, String l) { return ""; }
            @Override public String transcribePartial(Context ctx, short[] p, int c, String e, String l) { return ""; }
            @Override public String transcribeFinal(Context ctx, short[] p, int c, String e, String l) {
                undoLatch.countDown();
                return "undo";
            }
        });
        readIdx.set(0);
        assertTrue(RamblerOfflineVoiceController.startSession(app, h.service));
        assertTrue(undoLatch.await(3, TimeUnit.SECONDS));
        for (int i = 0; i < 40 && RamblerOfflineVoiceController.isSessionActive(); i++) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            Thread.sleep(10L);
        }
        ShadowLooper.idleMainLooper();
        assertEquals("pre ", h.ic.committed.toString());

        HexOfflineSettings.writeStyle(app, HexOfflineSettings.STYLE_VERBATIM);
        CountDownLatch verbatimLatch = new CountDownLatch(1);
        RamblerOfflineVoiceController.setSpeechBackend(new RamblerOfflineVoiceController.OfflineSpeechBackend() {
            @Override public boolean isReady(Context ctx, String e, String l) { return true; }
            @Override public String getMissingModelMessage(Context ctx, String e, String l) { return ""; }
            @Override public String transcribePartial(Context ctx, short[] p, int c, String e, String l) { return ""; }
            @Override public String transcribeFinal(Context ctx, short[] p, int c, String e, String l) {
                verbatimLatch.countDown();
                return "um undo wait";
            }
        });
        readIdx.set(0);
        assertTrue(RamblerOfflineVoiceController.startSession(app, h.service));
        assertTrue(verbatimLatch.await(3, TimeUnit.SECONDS));
        for (int i = 0; i < 40 && RamblerOfflineVoiceController.isSessionActive(); i++) {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
            Thread.sleep(10L);
        }
        ShadowLooper.idleMainLooper();
        assertEquals("pre um undo wait ", h.ic.committed.toString());
    }

    @Test
    public void flagKeepScreenOnClearedOnCancelAndMidSessionFloatingExitReattachesHeader() {
        RamblerOfflineVoiceController.setRecordAudioPermissionForTesting(true);
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        RamblerEnhancementsSettings.writeVoiceTypingMode(app, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        HexOfflineSettings.writeBoolean(app, HexOfflineSettings.PREF_KEY_SOUNDS_ENABLED, false);

        TestImeHarness h = createImeHarness(1080, 700);
        RamblerOfflineVoiceController.setSpeechBackend(new RamblerOfflineVoiceController.OfflineSpeechBackend() {
            @Override public boolean isReady(Context ctx, String e, String l) { return true; }
            @Override public String getMissingModelMessage(Context ctx, String e, String l) { return ""; }
            @Override public String transcribePartial(Context ctx, short[] p, int c, String e, String l) { return ""; }
            @Override public String transcribeFinal(Context ctx, short[] p, int c, String e, String l) { return "done"; }
        });
        RamblerOfflineVoiceController.setRecorderFactoryForTesting(() -> new RamblerDirectAsrEngine.AudioRecorder() {
            @Override public boolean start(int sampleRateHz) { return true; }
            @Override public int read(short[] buffer, int offset, int maxSamples) {
                try { Thread.sleep(20L); } catch (InterruptedException ignored) { return -1; }
                Arrays.fill(buffer, offset, offset + Math.min(640, maxSamples), (short) 4000);
                return Math.min(640, maxSamples);
            }
            @Override public void stopAndRelease() {}
        });

        RamblerVoiceOrbRuntime.enterFloatingMode(app);
        ShadowLooper.idleMainLooper();
        assertTrue(RamblerVoiceOrbRuntime.isFloatingModeActive());

        assertTrue(RamblerOfflineVoiceController.startSession(app, h.service));
        ShadowLooper.idleMainLooper();
        assertTrue(RamblerOfflineVoiceController.isSessionActive());
        Window win = h.service.getWindow().getWindow();
        assertTrue((win.getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0);
        assertNull("Header host must stay detached while Floating Mode is active",
                h.decorView.findViewWithTag(RamblerOfflineHeaderBarHost.OVERLAY_TAG));

        // Exiting Floating Mode mid-session must seamlessly re-attach HeaderBarHost!
        RamblerVoiceOrbRuntime.exitFloatingMode();
        ShadowLooper.idleMainLooper();
        assertFalse(RamblerVoiceOrbRuntime.isFloatingModeActive());
        assertTrue(RamblerOfflineVoiceController.isSessionActive());
        assertNotNull("Header host must attach when exiting Floating Mode mid-session",
                h.decorView.findViewWithTag(RamblerOfflineHeaderBarHost.OVERLAY_TAG));

        RamblerOfflineVoiceController.cancelActive();
        ShadowLooper.idleMainLooper();
        assertFalse(RamblerOfflineVoiceController.isSessionActive());
        assertTrue((win.getAttributes().flags & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) == 0);
    }

    // -------------------------------------------------------------------------
    // 7. RamblerOfflineHeaderBarHost Stop button, voiceOnlyBar, RTL insets, Clip, Commit Sweep
    // -------------------------------------------------------------------------

    @Test
    public void headerBarHostStopButtonVoiceOnlyBarRtlInsetsAndCommitSweep() {
        HexOfflineSettings.writeBoolean(app, HexOfflineSettings.PREF_KEY_VOICE_ONLY_BAR, false);
        TestImeHarness h = createImeHarness(1080, 700);

        AtomicInteger stopClicks = new AtomicInteger(0);
        AtomicInteger cancelClicks = new AtomicInteger(0);
        RamblerOfflineHeaderBarHost host = new RamblerOfflineHeaderBarHost();
        assertTrue(host.attach(h.service, new RamblerOfflineHeaderBarHost.Listener() {
            @Override public void onCancelClicked() { cancelClicks.incrementAndGet(); }
            @Override public void onMenuClicked() {}
            @Override public void onTranslateChipClicked() {}
            @Override public void onStopClicked() { stopClicks.incrementAndGet(); }
        }));

        TextView stopBtn = host.getStopButtonForTesting();
        TextView statusView = host.getStatusViewForTesting();
        LinearLayout overlayRow = host.getOverlayRowForTesting();
        assertNotNull(stopBtn);
        assertEquals(View.VISIBLE, stopBtn.getVisibility());
        assertEquals("Finish offline dictation", stopBtn.getContentDescription().toString());
        assertTrue(stopBtn.getMinimumWidth() >= Math.round(48 * app.getResources().getDisplayMetrics().density));
        assertTrue(stopBtn.getMinimumHeight() >= Math.round(48 * app.getResources().getDisplayMetrics().density));
        assertTrue(overlayRow.getClipToOutline());
        assertEquals(View.VISIBLE, statusView.getVisibility());

        stopBtn.performClick();
        assertEquals(1, stopClicks.get());

        // voiceOnlyBar = true hides statusView without duplicating views and keeps stop + cancel
        HexOfflineSettings.writeBoolean(app, HexOfflineSettings.PREF_KEY_VOICE_ONLY_BAR, true);
        host.refreshFromSettings();
        assertEquals(View.GONE, statusView.getVisibility());
        assertEquals(View.VISIBLE, host.getSpacerViewForTesting().getVisibility());
        assertEquals(View.VISIBLE, stopBtn.getVisibility());

        // Banner mode hides stop button and keeps status visible even with voiceOnlyBar=true
        assertTrue(host.showBanner(h.service, "Mic muted", "Retry", () -> {}, null));
        assertEquals(View.GONE, stopBtn.getVisibility());
        assertEquals(View.VISIBLE, statusView.getVisibility());

        // Headless triggerCommitAndDetach cleans up immediately without dangling callbacks
        host.triggerCommitAndDetach();
        assertFalse(host.isAttached());

        // RTL inset checks (pre-layout & laid-out physical coordinates)
        int savedAppFlags = app.getApplicationInfo().flags;
        try {
            app.getApplicationInfo().flags |= ApplicationInfo.FLAG_SUPPORTS_RTL;
            Configuration rtlCfg = new Configuration(app.getResources().getConfiguration());
            rtlCfg.setLayoutDirection(new Locale("ar"));
            Context rtlCtx = app.createConfigurationContext(rtlCfg);
            rtlCtx.getApplicationInfo().flags |= ApplicationInfo.FLAG_SUPPORTS_RTL;
            FrameLayout rtlHolder = new FrameLayout(rtlCtx);
            rtlHolder.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            View leftSlot = new View(rtlCtx);
            View rightSlot = new View(rtlCtx);
            rightSlot.setVisibility(View.GONE);
            rtlHolder.addView(leftSlot);
            rtlHolder.addView(rightSlot);
            assertEquals(0, rtlHolder.getWidth());
            int[] preRtl = RamblerOfflineHeaderBarHost.computeHeaderHorizontalInsets(
                    rtlCtx, rtlHolder, leftSlot, rightSlot);
            assertTrue("Pre-layout RTL start slot should reserve rightInset, not huge leftInset: "
                    + Arrays.toString(preRtl), preRtl[1] > preRtl[0]);

            rtlHolder.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY));
            rtlHolder.layout(0, 0, 1080, 120);
            leftSlot.layout(960, 0, 1080, 120);
            rightSlot.setVisibility(View.VISIBLE);
            rightSlot.layout(0, 0, 100, 120);
            int[] laidOutRtl = RamblerOfflineHeaderBarHost.computeHeaderHorizontalInsets(
                    rtlCtx, rtlHolder, leftSlot, rightSlot);
            assertTrue(laidOutRtl[0] >= 100 && laidOutRtl[0] <= 360);
            assertTrue(laidOutRtl[1] >= 120 && laidOutRtl[1] <= 360);
        } finally {
            app.getApplicationInfo().flags = savedAppFlags;
        }
    }

    // -------------------------------------------------------------------------
    // 8. Spacebar Hold vs Cancel in Offline Mode & Orb Edge Handle Safe Bounds
    // -------------------------------------------------------------------------

    @Test
    public void spacebarHoldFinishVsCancelAndOrbEdgeHandleSafeBounds() throws Exception {
        RamblerOfflineVoiceController.setRecordAudioPermissionForTesting(true);
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        RamblerEnhancementsSettings.writeVoiceTypingMode(app, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        RamblerEnhancementsSettings.writeSpacebarLongPressRamblerEnabled(app, true);
        RamblerEnhancementsSettings.writeSpacebarLongPressMode(app, RamblerEnhancementsSettings.SPACEBAR_MODE_HOLD);
        HexOfflineSettings.writeBoolean(app, HexOfflineSettings.PREF_KEY_SOUNDS_ENABLED, false);

        String prevCtxField = RamblerDynamicConfig.AGENTIC_CONTEXT_FIELD;
        String prevGetKeyData = RamblerDynamicConfig.SPACEBAR_LP_EVENT_GET_KEYDATA_METHOD;
        String prevCodeField = RamblerDynamicConfig.SPACEBAR_LP_KEYDATA_CODE_FIELD;
        String prevDataField = RamblerDynamicConfig.SPACEBAR_LP_KEYDATA_DATA_FIELD;
        String prevExtCtx = RamblerDynamicConfig.SPACEBAR_LP_EXT_GET_CONTEXT_METHOD;
        try {
            RamblerDynamicConfig.AGENTIC_CONTEXT_FIELD = "b";
            RamblerDynamicConfig.SPACEBAR_LP_EVENT_GET_KEYDATA_METHOD = "g";
            RamblerDynamicConfig.SPACEBAR_LP_KEYDATA_CODE_FIELD = "c";
            RamblerDynamicConfig.SPACEBAR_LP_KEYDATA_DATA_FIELD = "e";
            RamblerDynamicConfig.SPACEBAR_LP_EXT_GET_CONTEXT_METHOD = "ac";

            long[] now = {50_000L};
            RamblerSpacebarTrigger.setClockForTesting(() -> now[0]);

            TestImeHarness h = createImeHarness(1080, 700);
            AtomicInteger finalTranscripts = new AtomicInteger(0);
            CountDownLatch finalCommitLatch = new CountDownLatch(1);
            RamblerOfflineVoiceController.setSpeechBackend(new RamblerOfflineVoiceController.OfflineSpeechBackend() {
                @Override public boolean isReady(Context ctx, String e, String l) { return true; }
                @Override public String getMissingModelMessage(Context ctx, String e, String l) { return ""; }
                @Override public String transcribePartial(Context ctx, short[] p, int c, String e, String l) { return ""; }
                @Override public String transcribeFinal(Context ctx, short[] p, int c, String e, String l) {
                    finalTranscripts.incrementAndGet();
                    finalCommitLatch.countDown();
                    return "finished utterance";
                }
            });
            AtomicInteger recorderSeq = new AtomicInteger(0);
            CountDownLatch session2ReadLatch = new CountDownLatch(1);
            RamblerOfflineVoiceController.setRecorderFactoryForTesting(() -> {
                final int idx = recorderSeq.incrementAndGet();
                return new RamblerDirectAsrEngine.AudioRecorder() {
                    @Override public boolean start(int sampleRateHz) { return true; }
                    @Override public int read(short[] buffer, int offset, int maxSamples) {
                        try { Thread.sleep(15L); } catch (InterruptedException ignored) { return -1; }
                        Arrays.fill(buffer, offset, offset + Math.min(640, maxSamples), (short) 5000);
                        if (idx >= 2) {
                            session2ReadLatch.countDown();
                        }
                        return Math.min(640, maxSamples);
                    }
                    @Override public void stopAndRelease() {}
                };
            });

            FakeSpacebarLangPicker picker = new FakeSpacebarLangPicker(app);
            FakeSpacebarEvent spaceEvent = new FakeSpacebarEvent(new FakeSpacebarKeyData(-10022, "space"));

            // 1) Hold + ACTION_CANCEL -> cancels active session immediately without transcribing/committing
            assertTrue(RamblerSpacebarTrigger.maybeHandleSpaceLongPress(picker, spaceEvent));
            assertTrue(RamblerOfflineVoiceController.isSessionActive());
            now[0] += 500L;
            MotionEvent cancelEv = MotionEvent.obtain(0L, now[0], MotionEvent.ACTION_CANCEL, 10f, 10f, 0);
            try {
                RamblerSpacebarTrigger.onKeyboardTouchEvent(cancelEv);
            } finally {
                cancelEv.recycle();
            }
            ShadowLooper.idleMainLooper();
            assertFalse("ACTION_CANCEL must cancel session immediately",
                    RamblerOfflineVoiceController.isSessionActive());
            assertEquals(0, finalTranscripts.get());

            // 2) Hold + ACTION_UP -> finishes active session cleanly and commits text
            assertTrue(RamblerSpacebarTrigger.maybeHandleSpaceLongPress(picker, spaceEvent));
            assertTrue(RamblerOfflineVoiceController.isSessionActive());
            assertTrue(session2ReadLatch.await(3, TimeUnit.SECONDS));
            now[0] += 400L;
            MotionEvent upEv = MotionEvent.obtain(0L, now[0], MotionEvent.ACTION_UP, 10f, 10f, 0);
            try {
                RamblerSpacebarTrigger.onKeyboardTouchEvent(upEv);
            } finally {
                upEv.recycle();
            }
            assertTrue(finalCommitLatch.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 40 && RamblerOfflineVoiceController.isSessionActive(); i++) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS);
                Thread.sleep(10L);
            }
            ShadowLooper.idleMainLooper();
            assertEquals(1, finalTranscripts.get());
        } finally {
            RamblerSpacebarTrigger.resetForTesting();
            RamblerDynamicConfig.AGENTIC_CONTEXT_FIELD = prevCtxField;
            RamblerDynamicConfig.SPACEBAR_LP_EVENT_GET_KEYDATA_METHOD = prevGetKeyData;
            RamblerDynamicConfig.SPACEBAR_LP_KEYDATA_CODE_FIELD = prevCodeField;
            RamblerDynamicConfig.SPACEBAR_LP_KEYDATA_DATA_FIELD = prevDataField;
            RamblerDynamicConfig.SPACEBAR_LP_EXT_GET_CONTEXT_METHOD = prevExtCtx;
        }

        // Edge handle margin respects left & right display cutout safe bounds
        RectF safe = new RectF(80f, 20f, 1000f, 680f);
        assertEquals(80, RamblerVoiceOrbRuntime.computeEdgeHandleLeftMargin(
                RamblerVoiceOrbRuntime.EDGE_DOCK_LEFT, safe, 1080, 36));
        assertEquals(964, RamblerVoiceOrbRuntime.computeEdgeHandleLeftMargin(
                RamblerVoiceOrbRuntime.EDGE_DOCK_RIGHT, safe, 1080, 36));
    }

    // -------------------------------------------------------------------------
    // 9. Studio download keeps engine, 7-engine picker, Inline Menu engine row & 15-tap gate
    // -------------------------------------------------------------------------

    @Test
    public void offlineGateStudioDownloadPreservationAndInlineMenuEngineSelectorWork() throws Exception {
        // Locked by default (OFFLINE_VOICE_MODE_PUBLIC stays false!)
        assertFalse(RamblerEnhancementsSettings.OFFLINE_VOICE_MODE_PUBLIC);
        assertFalse(RamblerEnhancementsSettings.isOfflineVoiceAvailable(app));
        TestImeHarness h = createImeHarness(1080, 700);
        assertFalse("HexInlineMenuView must fail closed when Offline Voice is locked",
                HexInlineMenuView.show(h.service, null));

        Intent lockedIntent = new Intent(app, RamblerEnhancementsActivity.class)
                .putExtra(RamblerEnhancementsActivity.EXTRA_SECTION,
                        RamblerEnhancementsActivity.SECTION_OFFLINE_VOICE);
        ActivityController<RamblerEnhancementsActivity> lockedCtrl =
                Robolectric.buildActivity(RamblerEnhancementsActivity.class, lockedIntent).setup();
        ShadowLooper.idleMainLooper();
        String lockedText = collectText(lockedCtrl.get().findViewById(android.R.id.content));
        assertTrue(lockedText.contains("Coming soon"));
        assertFalse(lockedText.contains("Offline readiness"));
        lockedCtrl.pause().stop().destroy();

        // Now unlock via Developer Options flag & test unlocked Studio + Inline Menu
        RamblerEnhancementsSettings.setDeveloperOptionsEnabledForTesting(true);
        RamblerEnhancementsSettings.writeOfflineVoiceDevUnlocked(app, true);
        assertTrue(RamblerEnhancementsSettings.isOfflineVoiceAvailable(app));
        HexOfflineSettings.writeEngine(app, HexOfflineSettings.ENGINE_HEX_WHISPER_BASE);

        File fakeNativeDir = Files.createTempDirectory("rambler-fake-native").toFile();
        File fakeLib = new File(fakeNativeDir, RamblerDirectAsrModelManager.NATIVE_LIBRARY_FILE);
        String savedNativeDir = app.getApplicationInfo().nativeLibraryDir;
        ApplicationInfo pkgAppInfo = Shadows.shadowOf(app.getPackageManager())
                .getInternalMutablePackageInfo(app.getPackageName()).applicationInfo;
        String savedPkgNativeDir = pkgAppInfo != null ? pkgAppInfo.nativeLibraryDir : null;
        try {
            try (FileOutputStream fos = new FileOutputStream(fakeLib)) {
                fos.write(new byte[] {0x7F, 'E', 'L', 'F'});
            }
            app.getApplicationInfo().nativeLibraryDir = fakeNativeDir.getAbsolutePath();
            if (pkgAppInfo != null) {
                pkgAppInfo.nativeLibraryDir = fakeNativeDir.getAbsolutePath();
            }

            ActivityController<RamblerEnhancementsActivity> studioCtrl =
                    Robolectric.buildActivity(RamblerEnhancementsActivity.class, lockedIntent).setup();
            RamblerEnhancementsActivity act = studioCtrl.get();
            String initialStudioText = collectText(act.findViewById(android.R.id.content));
            assertTrue("Expected native runtime ready banner, got:\n" + initialStudioText,
                    initialStudioText.contains("Native runtime ready")
                            && (initialStudioText.contains("ONNX Runtime, Sherpa-ONNX & libhexspeech.so (arm64-v8a) ready.")
                                    || initialStudioText.contains("Isolated worker error:")));
            assertTrue(initialStudioText.contains("Download Shobdo Ear, Zipformer-BN, Parakeet, or Hex Whisper below."));
            assertEquals(7, HexOfflineStudioSection.pickerEngineIds().length);
            ShadowLooper.idleMainLooper();

            // Invoke StudioDownloadCallback.onCompleted via reflection -> must NOT clobber ENGINE_HEX_WHISPER_BASE!
            Class<?> cbCls = Class.forName(
                    "dev.abotmaker.ramblerenhancements.HexOfflineStudioSection$StudioDownloadCallback");
            Constructor<?> cbCtor = cbCls.getDeclaredConstructor(
                    Context.class, HexOfflineStudioSection.SafHost.class, RamblerEnhancementsActivity.class);
            cbCtor.setAccessible(true);
            AtomicInteger refreshCount = new AtomicInteger(0);
            HexOfflineStudioSection.SafHost dummyHost = new HexOfflineStudioSection.SafHost() {
                @Override public void launchImportHexWords() {}
                @Override public void launchExportHexWords() {}
                @Override public void refreshUi() { refreshCount.incrementAndGet(); }
            };
            RamblerDirectAsrModelManager.DownloadCallback cb =
                    (RamblerDirectAsrModelManager.DownloadCallback) cbCtor.newInstance(app, dummyHost, act);
            cb.onCompleted(
                    RamblerOfflineModelCatalog.findPack(RamblerOfflineModelCatalog.PACK_SHOBDO_EAR),
                    app.getFilesDir(),
                    "sha256");
            ShadowLooper.idleMainLooper();
            assertEquals(HexOfflineSettings.ENGINE_HEX_WHISPER_BASE, HexOfflineSettings.snapshot(app).engine);
            assertEquals(1, refreshCount.get());
            studioCtrl.pause().stop().destroy();
        } finally {
            app.getApplicationInfo().nativeLibraryDir = savedNativeDir;
            if (pkgAppInfo != null) {
                pkgAppInfo.nativeLibraryDir = savedPkgNativeDir;
            }
            fakeLib.delete();
            fakeNativeDir.delete();
        }

        // Unlocked HexInlineMenuView shows quick ASR engine row alongside Style & Language
        assertTrue(HexInlineMenuView.show(h.service, null));
        View menuOverlay = h.decorView.findViewWithTag(HexInlineMenuView.OVERLAY_TAG);
        assertNotNull(menuOverlay);
        ViewGroup engineRow = menuOverlay.findViewWithTag(HexInlineMenuView.TAG_ENGINE_ROW);
        assertNotNull(engineRow);
        assertTrue(collectText(engineRow).contains("Parakeet"));
        TextView parakeetChip = findChipByText(engineRow, "Parakeet");
        assertNotNull(parakeetChip);
        parakeetChip.performClick();
        assertEquals(HexOfflineSettings.ENGINE_PARAKEET_TDT, HexOfflineSettings.snapshot(app).engine);
    }

    // -------------------------------------------------------------------------
    // 10. VoiceTranslate: Laary.d, Undo notice, Length-ratio guard, Sheet/Strip gates
    // -------------------------------------------------------------------------

    @Test
    public void voiceTranslateLaaryUndoNoticeRatioGuardAndSheetGates() throws Exception {
        // 1) Gboard 18.5.4 Laary.d (finalized) vs Laary.e (voiceEdit) & legacy "e" partial
        FakeRealLaaru realInterim = new FakeRealLaaru(Arrays.asList(
                new FakeRealLaaryToken("hello ", true, false),
                new FakeRealLaaryToken("wo", false, false)));
        assertNull(RamblerVoiceTranslateRuntime.extractFinalVoiceTextFromLaaru(realInterim));

        FakeRealLaaru realNotFinalWithVoiceEdit = new FakeRealLaaru(Collections.singletonList(
                new FakeRealLaaryToken("hello", false, true)));
        assertNull(RamblerVoiceTranslateRuntime.extractFinalVoiceTextFromLaaru(realNotFinalWithVoiceEdit));

        FakeRealLaaru realFinal = new FakeRealLaaru(Arrays.asList(
                new FakeRealLaaryToken("hello ", true, false),
                new FakeRealLaaryToken("world", true, false)));
        assertEquals("hello world", RamblerVoiceTranslateRuntime.extractFinalVoiceTextFromLaaru(realFinal));

        // Private/package-private Laary token class fields also extract cleanly
        PackagePrivateLaaru pkgFinal = new PackagePrivateLaaru(Arrays.asList(
                new PackagePrivateLaaryToken("kemon ", true, false),
                new PackagePrivateLaaryToken("acho", true, false)));
        assertEquals("kemon acho", RamblerVoiceTranslateRuntime.extractFinalVoiceTextFromLaaru(pkgFinal));

        // 2) Script-aware length-ratio guard rejects 5x+ chatter & prompt leakage while allowing short cross-script
        RamblerVoiceTranslateEngine.TranslationResult okShortBn =
                RamblerVoiceTranslateEngine.finalizeCloudOutput(
                        "How are you?", RamblerVoiceTranslateSettings.ENGINE_GEMINI_BYOK,
                        "আমি", "bn", "en");
        assertTrue(okShortBn.ok);

        RamblerVoiceTranslateEngine.TranslationResult okShortCjk =
                RamblerVoiceTranslateEngine.finalizeCloudOutput(
                        "How are you doing?", RamblerVoiceTranslateSettings.ENGINE_GEMINI_BYOK,
                        "你好吗", "zh", "en");
        assertTrue(okShortCjk.ok);

        RamblerVoiceTranslateEngine.TranslationResult rejectedPrefix =
                RamblerVoiceTranslateEngine.finalizeCloudOutput(
                        "Translation: Hola", RamblerVoiceTranslateSettings.ENGINE_GEMINI_BYOK,
                        "Hello", "en", "es");
        assertFalse(rejectedPrefix.ok);
        assertEquals(RamblerVoiceTranslateEngine.REASON_LEAKAGE_REJECTED, rejectedPrefix.reason);

        RamblerVoiceTranslateEngine.TranslationResult rejectedChatter =
                RamblerVoiceTranslateEngine.finalizeCloudOutput(
                        "Hola mundo, here is a super verbose assistant explanation that far exceeds five times the dictated utterance length!",
                        RamblerVoiceTranslateSettings.ENGINE_OPENAI_BYOK,
                        "Hello world", "en", "es");
        assertFalse(rejectedChatter.ok);
        assertEquals(RamblerVoiceTranslateEngine.REASON_LEAKAGE_REJECTED, rejectedChatter.reason);

        // 3) revertPendingUndo surfaces exact notice + Toast / pill
        TestImeHarness h = createImeHarness(1080, 700);
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        RamblerEnhancementsSettings.writeVoiceTypingMode(app, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        RamblerVoiceTranslateSettings.writeEnabled(app, true);
        RamblerVoiceTranslateSettings.writeEngine(app, RamblerVoiceTranslateSettings.ENGINE_OFFLINE_ONNX);
        RamblerVoiceTranslateSettings.writeSourceLang(app, "bn");
        RamblerVoiceTranslateSettings.writeTargetLang(app, "en");
        RamblerVoiceTranslateEngine.setOfflineBackend(new RamblerVoiceTranslateEngine.OfflineTranslatorBackend() {
            @Override public boolean isPairSupported(Context ctx, String s, String t) { return true; }
            @Override public String translate(Context ctx, String text, String s, String t) { return "I am well."; }
        });
        HexOfflineSettings.Snapshot cfg = HexOfflineSettings.snapshot(app);
        String out = RamblerVoiceTranslateRuntime.translateForOfflineCommit(
                app, h.editorInfo, "আমি ভালো আছি।", cfg);
        assertEquals("I am well.", out);
        h.ic.commitText("I am well.", 1);
        ShadowToast.reset();
        assertTrue(RamblerVoiceTranslateRuntime.revertPendingUndo(h.service));
        assertEquals(RamblerVoiceTranslateRuntime.UNDO_CONFIRMED_NOTICE,
                RamblerVoiceTranslateRuntime.readLastStatusNotice());
        assertEquals(RamblerVoiceTranslateRuntime.UNDO_CONFIRMED_NOTICE,
                ShadowToast.getTextOfLatestToast());

        // 4) Sheet gating while locked & refreshIfShowing when unlocked / mode switches
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(false);
        RamblerVoiceTranslateSettings.writeEnabled(app, false);
        assertFalse(RamblerVoiceTranslateStripOverlay.shouldShowOverlayPill(app));

        assertTrue(RamblerVoiceTranslateSheet.show(h.service));
        View sheetOverlay = h.decorView.findViewWithTag(RamblerVoiceTranslateSheet.SHEET_OVERLAY_TAG);
        assertNotNull(sheetOverlay);
        assertTrue(collectText(sheetOverlay).contains("On-Device NMT (Coming soon)"));
        assertTrue(collectText(sheetOverlay).contains("Offline (Coming soon)"));

        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        RamblerVoiceTranslateSettings.writeEnabled(app, true);
        RamblerVoiceTranslateRuntime.notifySettingsChanged();
        ShadowLooper.idleMainLooper();
        String refreshed = collectText(h.decorView.findViewWithTag(RamblerVoiceTranslateSheet.SHEET_OVERLAY_TAG));
        assertTrue(refreshed.contains("Offline Studio"));
        RamblerVoiceTranslateSheet.dismiss();
        assertFalse(RamblerVoiceTranslateSheet.isShowing());

        // Strip overlay removes pill cleanly while Floating Mode is active
        RamblerVoiceTranslateStripOverlay.onInputViewStarted(h.service);
        RamblerVoiceOrbRuntime.enterFloatingMode(app);
        ShadowLooper.idleMainLooper();
        RamblerVoiceTranslateStripOverlay.sync(h.service);
        assertNull(h.decorView.findViewWithTag(RamblerVoiceTranslateStripOverlay.PILL_TAG));
    }

    // -------------------------------------------------------------------------
    // Helpers & reflection test stubs
    // -------------------------------------------------------------------------

    private TestImeHarness createImeHarness(int width, int height) {
        TestImeService service = Robolectric.buildService(TestImeService.class).create().get();
        Dialog dialog = new Dialog(app);
        FrameLayout inputArea = new FrameLayout(app);
        inputArea.setId(android.R.id.inputArea);
        View primary = new View(app);
        inputArea.addView(primary, new FrameLayout.LayoutParams(width, 600));
        dialog.setContentView(inputArea);
        ViewGroup decorView = (ViewGroup) dialog.getWindow().getDecorView();
        decorView.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        decorView.layout(0, 0, width, height);

        EditorInfo info = new EditorInfo();
        info.packageName = "com.example.chat";
        info.fieldId = 7;
        info.inputType = InputType.TYPE_CLASS_TEXT;
        RecordingInputConnection ic = new RecordingInputConnection(primary);

        service.dialog = dialog;
        service.editorInfo = info;
        service.ic = ic;
        RamblerVoiceOrbRuntime.onInputViewStarted(service, info);
        RamblerOfflineVoiceController.onInputViewStarted(service);
        return new TestImeHarness(service, decorView, ic, info);
    }

    private static String collectText(View root) {
        if (root == null) return "";
        StringBuilder sb = new StringBuilder();
        collectTextInternal(root, sb);
        return sb.toString();
    }

    private static void collectTextInternal(View v, StringBuilder sb) {
        if (v instanceof TextView tv && tv.getVisibility() == View.VISIBLE) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(tv.getText());
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTextInternal(vg.getChildAt(i), sb);
            }
        }
    }

    private static TextView findChipByText(View root, String exactText) {
        if (root instanceof TextView tv && exactText.equals(String.valueOf(tv.getText()))) {
            return tv;
        }
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView hit = findChipByText(vg.getChildAt(i), exactText);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    public static final class TestImeService extends InputMethodService {
        Dialog dialog;
        EditorInfo editorInfo;
        InputConnection ic;

        @Override public Dialog getWindow() { return dialog; }
        @Override public EditorInfo getCurrentInputEditorInfo() { return editorInfo; }
        @Override public InputConnection getCurrentInputConnection() { return ic; }
    }

    private static final class TestImeHarness {
        final TestImeService service;
        final ViewGroup decorView;
        final RecordingInputConnection ic;
        final EditorInfo editorInfo;

        TestImeHarness(TestImeService service, ViewGroup decorView,
                RecordingInputConnection ic, EditorInfo editorInfo) {
            this.service = service;
            this.decorView = decorView;
            this.ic = ic;
            this.editorInfo = editorInfo;
        }
    }

    private static final class RecordingInputConnection extends BaseInputConnection {
        final StringBuilder committed = new StringBuilder();
        final StringBuilder composing = new StringBuilder();

        RecordingInputConnection(View targetView) {
            super(targetView, false);
        }

        @Override public boolean beginBatchEdit() { return true; }
        @Override public boolean endBatchEdit() { return true; }

        @Override
        public boolean setComposingText(CharSequence text, int newCursorPosition) {
            composing.setLength(0);
            if (text != null) composing.append(text);
            return true;
        }

        @Override
        public boolean finishComposingText() {
            if (composing.length() > 0) {
                committed.append(composing);
                composing.setLength(0);
            }
            return true;
        }

        @Override
        public boolean commitText(CharSequence text, int newCursorPosition) {
            composing.setLength(0);
            if (text != null) committed.append(text);
            return true;
        }

        @Override
        public CharSequence getTextBeforeCursor(int n, int flags) {
            int len = committed.length();
            return n <= 0 ? "" : committed.substring(Math.max(0, len - n), len);
        }

        @Override
        public CharSequence getTextAfterCursor(int n, int flags) {
            return "";
        }

        @Override
        public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            if (beforeLength > 0 && committed.length() > 0) {
                int cut = Math.min(beforeLength, committed.length());
                committed.delete(committed.length() - cut, committed.length());
            }
            return true;
        }
    }

    @SuppressWarnings("unused")
    public static final class FakeSpacebarKeyData {
        public final int c;
        public final Object e;
        FakeSpacebarKeyData(int code, Object data) { this.c = code; this.e = data; }
    }

    @SuppressWarnings("unused")
    public static final class FakeSpacebarEvent {
        private final FakeSpacebarKeyData data;
        FakeSpacebarEvent(FakeSpacebarKeyData data) { this.data = data; }
        public FakeSpacebarKeyData g() { return data; }
    }

    @SuppressWarnings("unused")
    public static final class FakeSpacebarLangPicker {
        private final Context ctx;
        FakeSpacebarLangPicker(Context ctx) { this.ctx = ctx; }
        public Context ac() { return ctx; }
    }

    @SuppressWarnings("unused")
    public static final class FakeRealLaaryToken {
        public final String c;
        public final boolean d;
        public final boolean e;

        FakeRealLaaryToken(String c, boolean finalized, boolean voiceEdit) {
            this.c = c;
            this.d = finalized;
            this.e = voiceEdit;
        }
    }

    @SuppressWarnings("unused")
    public static final class FakeRealLaaru {
        public final List<FakeRealLaaryToken> b;
        FakeRealLaaru(List<FakeRealLaaryToken> b) { this.b = b; }
    }

    @SuppressWarnings("unused")
    static final class PackagePrivateLaaryToken {
        final String c;
        final boolean d;
        final boolean e;

        PackagePrivateLaaryToken(String c, boolean finalized, boolean voiceEdit) {
            this.c = c;
            this.d = finalized;
            this.e = voiceEdit;
        }
    }

    @SuppressWarnings("unused")
    static final class PackagePrivateLaaru {
        final List<PackagePrivateLaaryToken> b;
        PackagePrivateLaaru(List<PackagePrivateLaaryToken> b) { this.b = b; }
    }
}
