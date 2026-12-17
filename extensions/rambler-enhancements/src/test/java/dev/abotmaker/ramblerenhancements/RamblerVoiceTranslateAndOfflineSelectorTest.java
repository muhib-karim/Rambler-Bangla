package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.inputmethod.EditorInfo;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests 3-way Voice Typing Mode ({@code Rambler+}, {@code Standard}, {@code Offline}),
 * strict zero-network isolation in Offline translation mode, {@code Next dictation only}
 * auto-reset, {@code Laaru} interim vs final extraction, and {@link RamblerToolbarAccessPoint}
 * legacy compatibility.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
public final class RamblerVoiceTranslateAndOfflineSelectorTest {
    private Context ctx;

    public static final class FakeTwoStatePref {
        public boolean checked;
        public void k(boolean v) { checked = v; }
    }

    public static final class FakeToken {
        public String c;
        public boolean e;
        FakeToken(String text, boolean interim) {
            this.c = text;
            this.e = interim;
        }
    }

    public static final class FakeLaaru {
        public List<FakeToken> b;
        FakeLaaru(List<FakeToken> items) { this.b = items; }
    }

    @Before
    public void setUp() {
        ctx = RuntimeEnvironment.getApplication();
        RamblerEnhancementsSettings.preferencesOrNull(ctx).edit().clear().commit();
        RamblerVoiceTranslateEngine.setOfflineBackend(null);
        RamblerVoiceTranslateEngine.setHttpTransportForTesting(null);
    }

    @After
    public void tearDown() {
        RamblerVoiceTranslateEngine.setOfflineBackend(null);
        RamblerVoiceTranslateEngine.setHttpTransportForTesting(null);
    }

    @Test
    public void threeWayVoiceModeExclusivitySyncsAndIsolatesStandardAndOffline() {
        FakeTwoStatePref jetson = new FakeTwoStatePref();
        FakeTwoStatePref traditional = new FakeTwoStatePref();
        FakeTwoStatePref offline = new FakeTwoStatePref();

        RamblerOfflineVoiceSelectorRuntime.applyExclusiveCheckedState(
                jetson, traditional, offline, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        assertFalse(jetson.checked);
        assertFalse(traditional.checked);
        assertTrue(offline.checked);

        RamblerOfflineVoiceSelectorRuntime.applyExclusiveCheckedState(
                jetson, traditional, offline, RamblerEnhancementsSettings.VOICE_MODE_STANDARD);
        assertFalse(jetson.checked);
        assertTrue(traditional.checked);
        assertFalse(offline.checked);

        assertTrue(RamblerEnhancementsSettings.writeVoiceTypingMode(
                ctx, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE));
        assertTrue(RamblerEnhancementsSettings.isOfflineVoiceMode(ctx));
        assertFalse(RamblerEnhancementsSettings.isStandardVoiceMode(ctx));
        assertTrue(RamblerVoiceTranslateSettings.isOnlineEngineBlocked(ctx));

        assertEquals(-10042, RamblerVoiceToolbarRuntime.resolveLaunchVoiceKeyCode(-10042));

        assertTrue(RamblerEnhancementsSettings.writeVoiceTypingMode(
                ctx, RamblerEnhancementsSettings.VOICE_MODE_STANDARD));
        assertTrue(RamblerEnhancementsSettings.isStandardVoiceMode(ctx));
        assertEquals(-10042, RamblerVoiceToolbarRuntime.resolveLaunchVoiceKeyCode(-10042));
    }

    @Test
    public void offlineModeHardBlocksCloudTranslateNetworkCallsAndConsumesNextOnly() {
        RamblerEnhancementsSettings.writeVoiceTypingMode(ctx, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        RamblerEnhancementsSettings.writeByokApiKey(ctx, "AIzaFakeKey123");
        RamblerVoiceTranslateSettings.writeEnabled(ctx, true);
        RamblerVoiceTranslateSettings.writeSourceLang(ctx, "bn");
        RamblerVoiceTranslateSettings.writeTargetLang(ctx, "en");
        RamblerVoiceTranslateSettings.writeEngine(ctx, RamblerVoiceTranslateSettings.ENGINE_GEMINI_BYOK);
        RamblerVoiceTranslateSettings.writeNextDictationOnly(ctx, true);

        AtomicInteger httpCalls = new AtomicInteger(0);
        RamblerVoiceTranslateEngine.setHttpTransportForTesting((url, headers, json, ct, rt) -> {
            httpCalls.incrementAndGet();
            return new RamblerByokCleanupEngine.HttpResponse(200, "{}");
        });

        RamblerVoiceTranslateEngine.setOfflineBackend(new RamblerVoiceTranslateEngine.OfflineTranslatorBackend() {
            @Override
            public boolean isPairSupported(Context c, String s, String t) {
                return "bn".equals(s) && "en".equals(t);
            }

            @Override
            public String translate(Context c, String text, String s, String t) {
                return "I am fine today";
            }
        });

        EditorInfo editor = new EditorInfo();
        editor.inputType = EditorInfo.TYPE_CLASS_TEXT;
        String translated = RamblerVoiceTranslateRuntime.translateForOfflineCommit(
                ctx, editor, "আমি আজকে ভালো আছি", HexOfflineSettings.Snapshot.defaults());

        assertEquals(0, httpCalls.get());
        assertEquals("I am fine today.", translated);
        assertFalse(RamblerVoiceTranslateSettings.snapshot(ctx).enabled);
        assertEquals("আমি আজকে ভালো আছি", RamblerVoiceTranslateRuntime.peekPendingUndo().originalText);
    }

    @Test
    public void laaruExtractionSkipsInterimAndReturnsFinalVoiceText() {
        FakeLaaru interim = new FakeLaaru(Arrays.asList(
                new FakeToken("hello ", false),
                new FakeToken("wo", true)));
        assertNull(RamblerVoiceTranslateRuntime.extractFinalVoiceTextFromLaaru(interim));

        FakeLaaru fin = new FakeLaaru(Arrays.asList(
                new FakeToken("hello ", false),
                new FakeToken("world", false)));
        assertEquals("hello world", RamblerVoiceTranslateRuntime.extractFinalVoiceTextFromLaaru(fin));
    }

    @Test
    public void toolbarAccessPointIncludesVoiceTranslateAndPreservesLegacyFourArgContract() {
        List<String> legacy = RamblerToolbarAccessPoint.updateCatalogTokens(
                List.of("clipboard"), true, true, true);
        assertEquals(List.of("clipboard", RamblerToolbarAccessPoint.TOKEN,
                RamblerToolbarAccessPoint.VOICE_ORB_TOKEN), legacy);

        List<String> expanded = RamblerToolbarAccessPoint.updateCatalogTokens(
                List.of("clipboard"), true, true, true, true);
        assertEquals(List.of("clipboard", RamblerToolbarAccessPoint.TOKEN,
                RamblerToolbarAccessPoint.VOICE_ORB_TOKEN,
                RamblerToolbarAccessPoint.VOICE_TRANSLATE_TOKEN), expanded);
    }
}
