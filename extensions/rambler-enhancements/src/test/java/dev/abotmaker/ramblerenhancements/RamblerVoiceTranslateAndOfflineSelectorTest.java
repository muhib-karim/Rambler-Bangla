package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.Switch;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    public interface FakeSelectorCallback {
        void a();
    }

    public static class FakeObfuscatedPreference {
        public String t;
        public CharSequence summary;
        public boolean enabled = true;

        public void n(CharSequence s) {
            this.summary = s;
        }

        public void L(boolean v) {
            this.enabled = v;
        }
    }

    public static class FakeObfuscatedTwoStatePref extends FakeObfuscatedPreference {
        public boolean checked;

        public void k(boolean v) {
            this.checked = v;
        }
    }

    public static final class FakeObfuscatedSelectorPref extends FakeObfuscatedTwoStatePref {
        public View.OnClickListener i;
        public FakeSelectorCallback c;

        public void an(View.OnClickListener listener) {
            this.i = listener;
        }
    }

    public static final class FakeObfuscatedVoiceFragment {
        private final Context context;
        private final Map<String, Object> prefs;

        FakeObfuscatedVoiceFragment(Context context, Map<String, Object> prefs) {
            this.context = context;
            this.prefs = prefs;
        }

        public Context getContext() {
            return context;
        }

        public Object d(CharSequence key) {
            return key == null ? null : prefs.get(key.toString());
        }
    }

    public static final class FakeR8ContextVoiceFragment {
        private final Context context;
        private final Map<String, Object> prefs;

        FakeR8ContextVoiceFragment(Context context, Map<String, Object> prefs) {
            this.context = context;
            this.prefs = prefs;
        }

        public Context w() {
            return context;
        }

        public Object d(CharSequence key) {
            return key == null ? null : prefs.get(key.toString());
        }
    }

    @Before
    public void setUp() {
        ctx = RuntimeEnvironment.getApplication();
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(null);
        RamblerEnhancementsSettings.preferencesOrNull(ctx).edit().clear().commit();
        RamblerVoiceTranslateEngine.setOfflineBackend(null);
        RamblerVoiceTranslateEngine.setHttpTransportForTesting(null);
    }

    @After
    public void tearDown() {
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(null);
        RamblerVoiceTranslateEngine.setOfflineBackend(null);
        RamblerVoiceTranslateEngine.setHttpTransportForTesting(null);
    }

    @Test
    public void offlineModeIsDisabledComingSoonByDefaultAndRescuesLegacyOfflineUsers() {
        assertFalse(RamblerEnhancementsSettings.isOfflineVoicePubliclyAvailable());

        // Simulate a user upgrading from v41.0.0/v41.1.0 with Offline mode persisted.
        RamblerEnhancementsSettings.preferencesOrNull(ctx).edit()
                .putString(
                        RamblerEnhancementsSettings.PREF_KEY_VOICE_TYPING_MODE,
                        RamblerEnhancementsSettings.VOICE_MODE_OFFLINE)
                .commit();
        assertEquals(
                RamblerEnhancementsSettings.VOICE_MODE_RAMBLER_PLUS,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));
        assertFalse(RamblerEnhancementsSettings.isOfflineVoiceMode(ctx));
        assertFalse(RamblerOfflineVoiceSelectorRuntime.maybeInterceptVoiceKeyCode(-10042));

        RamblerEnhancementsSettings.writeVoiceTypingMode(
                ctx, RamblerEnhancementsSettings.VOICE_MODE_OFFLINE);
        assertEquals(
                RamblerEnhancementsSettings.VOICE_MODE_RAMBLER_PLUS,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));

        FakeObfuscatedSelectorPref jetson = new FakeObfuscatedSelectorPref();
        FakeObfuscatedSelectorPref traditional = new FakeObfuscatedSelectorPref();
        FakeObfuscatedSelectorPref offline = new FakeObfuscatedSelectorPref();
        offline.checked = true;
        offline.enabled = true;
        offline.c = () -> {};
        offline.i = v -> {};
        jetson.c = () -> {
            jetson.k(true);
            traditional.k(false);
        };
        traditional.c = () -> {
            jetson.k(false);
            traditional.k(true);
        };

        Map<String, Object> prefs = new HashMap<>();
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_JETSON, jetson);
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_TRADITIONAL, traditional);
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_OFFLINE, offline);
        FakeObfuscatedVoiceFragment fragment = new FakeObfuscatedVoiceFragment(ctx, prefs);

        RamblerOfflineVoiceSelectorRuntime.syncThreeWaySelectors(fragment, true);

        assertFalse(offline.checked);
        assertFalse(offline.enabled);
        assertNull(offline.c);
        assertNull(offline.i);
        assertNotNull(offline.summary);
        assertTrue(offline.summary.toString().contains("Coming soon"));
        assertTrue(jetson.checked);
        assertFalse(traditional.checked);
        assertEquals(
                RamblerEnhancementsSettings.VOICE_MODE_RAMBLER_PLUS,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));

        // Switching between Standard and Rambler+ keeps Offline disabled and Coming soon.
        traditional.c.a();
        assertTrue(traditional.checked);
        assertFalse(jetson.checked);
        assertFalse(offline.checked);
        assertTrue(offline.summary.toString().contains("Coming soon"));
        jetson.c.a();
        assertTrue(jetson.checked);
        assertFalse(offline.checked);
    }

    @Test
    public void threeWayVoiceModeExclusivitySyncsAndIsolatesStandardAndOffline() {
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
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
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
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

    @Test
    public void syncThreeWaySelectorsPreservesFreshInstallAndSwitchesModesWithoutClobberingGear() {
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        FakeObfuscatedSelectorPref jetson = new FakeObfuscatedSelectorPref();
        FakeObfuscatedSelectorPref traditional = new FakeObfuscatedSelectorPref();
        FakeObfuscatedSelectorPref offline = new FakeObfuscatedSelectorPref();

        jetson.checked = false;
        jetson.t = "com.google.android.apps.inputmethod.latin.preference.JetsonVoiceSettingsFragment";
        traditional.checked = true;
        traditional.t = "com.google.android.apps.inputmethod.latin.preference.TraditionalVoiceSettingsFragment";
        offline.checked = true;

        AtomicInteger stockJetsonCalls = new AtomicInteger(0);
        AtomicInteger stockTraditionalCalls = new AtomicInteger(0);
        AtomicInteger stockJetsonGearCalls = new AtomicInteger(0);
        AtomicInteger stockTraditionalGearCalls = new AtomicInteger(0);

        jetson.c = () -> {
            stockJetsonCalls.incrementAndGet();
            jetson.k(true);
            traditional.k(false);
        };
        traditional.c = () -> {
            stockTraditionalCalls.incrementAndGet();
            jetson.k(false);
            traditional.k(true);
        };
        View.OnClickListener origJetsonGear = v -> {
            stockJetsonGearCalls.incrementAndGet();
            jetson.k(true);
            traditional.k(false);
        };
        View.OnClickListener origTraditionalGear = v -> {
            stockTraditionalGearCalls.incrementAndGet();
            jetson.k(false);
            traditional.k(true);
        };
        jetson.i = origJetsonGear;
        traditional.i = origTraditionalGear;

        Map<String, Object> prefs = new HashMap<>();
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_JETSON, jetson);
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_TRADITIONAL, traditional);
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_OFFLINE, offline);
        FakeObfuscatedVoiceFragment fragment = new FakeObfuscatedVoiceFragment(ctx, prefs);

        // Fresh install: no explicit mode persisted -> preserve stock Standard=true and set Offline=false.
        assertFalse(RamblerEnhancementsSettings.hasExplicitVoiceTypingMode(ctx));
        RamblerOfflineVoiceSelectorRuntime.syncThreeWaySelectors(fragment, true);

        assertFalse(RamblerEnhancementsSettings.hasExplicitVoiceTypingMode(ctx));
        assertFalse(jetson.checked);
        assertTrue(traditional.checked);
        assertFalse(offline.checked);
        assertNull(jetson.t);
        assertNull(traditional.t);
        assertNotNull(offline.summary);
        assertTrue(offline.summary.toString().contains("On-device Hex"));
        assertNotNull(offline.c);
        assertNotNull(offline.i);
        assertNotSame(origJetsonGear, jetson.i);
        assertNotSame(origTraditionalGear, traditional.i);

        View.OnClickListener wiredOfflineGear = offline.i;

        // Re-syncing must be idempotent and keep the wired Offline gear listener intact.
        RamblerOfflineVoiceSelectorRuntime.syncThreeWaySelectors(fragment, true);
        assertSame(wiredOfflineGear, offline.i);

        // Trigger Offline selector callback: checks Offline, unchecks others, updates summary, keeps gear.
        offline.c.a();
        assertTrue(offline.checked);
        assertFalse(jetson.checked);
        assertFalse(traditional.checked);
        assertTrue(RamblerEnhancementsSettings.hasExplicitVoiceTypingMode(ctx));
        assertEquals(RamblerEnhancementsSettings.VOICE_MODE_OFFLINE,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));
        assertTrue(RamblerEnhancementsSettings.isOfflineVoiceMode(ctx));
        assertNotNull(offline.summary);
        assertSame(wiredOfflineGear, offline.i);

        // Trigger Rambler+ selector callback: switches back to VOICE_MODE_RAMBLER_PLUS and unchecks Offline.
        jetson.c.a();
        assertEquals(1, stockJetsonCalls.get());
        assertTrue(jetson.checked);
        assertFalse(traditional.checked);
        assertFalse(offline.checked);
        assertEquals(RamblerEnhancementsSettings.VOICE_MODE_RAMBLER_PLUS,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));

        // Switch back to Offline, then verify Rambler+ gear syncs mode out of Offline and calls stock gear.
        offline.c.a();
        assertTrue(RamblerEnhancementsSettings.isOfflineVoiceMode(ctx));
        jetson.i.onClick(new View(ctx));
        assertEquals(1, stockJetsonGearCalls.get());
        assertEquals(RamblerEnhancementsSettings.VOICE_MODE_RAMBLER_PLUS,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));
        assertTrue(jetson.checked);
        assertFalse(offline.checked);

        // Switch back to Offline, then verify Standard gear syncs mode out of Offline and calls stock gear.
        offline.c.a();
        assertTrue(RamblerEnhancementsSettings.isOfflineVoiceMode(ctx));
        traditional.i.onClick(new View(ctx));
        assertEquals(1, stockTraditionalGearCalls.get());
        assertEquals(RamblerEnhancementsSettings.VOICE_MODE_STANDARD,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));
        assertTrue(traditional.checked);
        assertFalse(offline.checked);

        // Trigger Standard selector callback directly.
        offline.c.a();
        traditional.c.a();
        assertEquals(1, stockTraditionalCalls.get());
        assertFalse(jetson.checked);
        assertTrue(traditional.checked);
        assertFalse(offline.checked);
        assertEquals(RamblerEnhancementsSettings.VOICE_MODE_STANDARD,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));
    }

    @Test
    public void polishVoiceSettingsViewTreeFixesSwitchRadioAndGearAccessibility() {
        LinearLayout root = new LinearLayout(ctx);

        // Clickable MainSwitchBar-like parent containing a TextView + unlabeled Switch
        LinearLayout switchRow = new LinearLayout(ctx);
        switchRow.setClickable(true);
        TextView switchTitle = new TextView(ctx);
        switchTitle.setText("Voice typing");
        Switch switchWidget = new Switch(ctx);
        switchWidget.setId(android.R.id.switch_widget);
        switchWidget.setClickable(true);
        switchRow.addView(switchTitle);
        switchRow.addView(switchWidget);
        root.addView(switchRow);

        // SelectorWithWidgetPreference row with clickable root, RadioButton, and Settings gear
        LinearLayout radioRow = new LinearLayout(ctx);
        radioRow.setClickable(true);
        TextView radioTitle = new TextView(ctx);
        radioTitle.setId(android.R.id.title);
        radioTitle.setText("Offline");
        RadioButton radioButton = new RadioButton(ctx);
        radioButton.setId(android.R.id.checkbox);
        radioButton.setClickable(true);
        radioButton.setFocusable(true);
        View gearButton = new View(ctx);
        gearButton.setClickable(true);
        gearButton.setContentDescription("Settings");
        gearButton.setMinimumWidth(0);
        radioRow.addView(radioTitle);
        radioRow.addView(radioButton);
        radioRow.addView(gearButton);
        root.addView(radioRow);

        RamblerOfflineVoiceSelectorRuntime.polishVoiceSettingsViewTree(root, ctx);

        assertEquals("Voice typing", switchWidget.getContentDescription());
        assertFalse(switchWidget.isClickable());
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, switchWidget.getImportantForAccessibility());

        assertEquals("Offline", radioRow.getContentDescription());
        assertFalse(radioButton.isClickable());
        assertFalse(radioButton.isFocusable());
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, radioButton.getImportantForAccessibility());

        assertEquals("Offline Settings", gearButton.getContentDescription());
        int expectedMinW = Math.round(48 * ctx.getResources().getDisplayMetrics().density);
        assertTrue(gearButton.getMinimumWidth() >= expectedMinW);

        // Second pass must remain idempotent (no duplicate prefixing)
        RamblerOfflineVoiceSelectorRuntime.polishVoiceSettingsViewTree(root, ctx);
        assertEquals("Offline Settings", gearButton.getContentDescription());
    }

    @Test
    public void polishVoiceSettingsViewTreeUpdatesLabelsWhenViewsAreRecycled() {
        LinearLayout root = new LinearLayout(ctx);

        // Unlabeled Switch paired with a sibling TextView inside a clickable row
        LinearLayout switchRow = new LinearLayout(ctx);
        switchRow.setClickable(true);
        TextView switchTitle = new TextView(ctx);
        switchTitle.setText("Option A");
        Switch switchWidget = new Switch(ctx);
        switchWidget.setId(android.R.id.switch_widget);
        switchWidget.setClickable(true);
        switchRow.addView(switchTitle);
        switchRow.addView(switchWidget);
        root.addView(switchRow);

        // App-authored Switch label must not be overwritten across passes
        LinearLayout customSwitchRow = new LinearLayout(ctx);
        customSwitchRow.setClickable(true);
        TextView customSwitchTitle = new TextView(ctx);
        customSwitchTitle.setText("Option A");
        Switch customSwitch = new Switch(ctx);
        customSwitch.setId(android.R.id.switch_widget);
        customSwitch.setContentDescription("Custom switch");
        customSwitchRow.addView(customSwitchTitle);
        customSwitchRow.addView(customSwitch);
        root.addView(customSwitchRow);

        // Preference row with title + RadioButton + Settings gear button
        LinearLayout radioRow = new LinearLayout(ctx);
        radioRow.setClickable(true);
        TextView radioTitle = new TextView(ctx);
        radioTitle.setId(android.R.id.title);
        radioTitle.setText("Rambler");
        RadioButton radioButton = new RadioButton(ctx);
        radioButton.setId(android.R.id.checkbox);
        View gearButton = new View(ctx);
        gearButton.setClickable(true);
        gearButton.setContentDescription("Settings");
        gearButton.setMinimumWidth(0);
        radioRow.addView(radioTitle);
        radioRow.addView(radioButton);
        radioRow.addView(gearButton);
        root.addView(radioRow);

        // Initial pass
        RamblerOfflineVoiceSelectorRuntime.polishVoiceSettingsViewTree(root, ctx);
        assertEquals("Option A", switchWidget.getContentDescription());
        assertEquals("Custom switch", customSwitch.getContentDescription());
        assertEquals("Rambler", radioRow.getContentDescription());
        assertEquals("Rambler Settings", gearButton.getContentDescription());

        // Recycled pass: update sibling and row title texts on the same View instances
        switchTitle.setText("Option B");
        customSwitchTitle.setText("Option B");
        radioTitle.setText("Standard");
        RamblerOfflineVoiceSelectorRuntime.polishVoiceSettingsViewTree(root, ctx);

        assertEquals("Option B", switchWidget.getContentDescription());
        assertEquals("Custom switch", customSwitch.getContentDescription());
        assertEquals("Standard", radioRow.getContentDescription());
        assertEquals("Standard Settings", gearButton.getContentDescription());
    }

    @Test
    public void syncThreeWaySelectorsResolvesObfuscatedFragmentContextAndSwitchesToOffline() {
        RamblerEnhancementsSettings.setOfflineVoiceEnabledForTesting(true);
        FakeObfuscatedSelectorPref jetson = new FakeObfuscatedSelectorPref();
        FakeObfuscatedSelectorPref traditional = new FakeObfuscatedSelectorPref();
        FakeObfuscatedSelectorPref offline = new FakeObfuscatedSelectorPref();

        jetson.checked = false;
        traditional.checked = true;
        offline.checked = false;

        Map<String, Object> prefs = new HashMap<>();
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_JETSON, jetson);
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_TRADITIONAL, traditional);
        prefs.put(RamblerOfflineVoiceSelectorRuntime.KEY_OFFLINE, offline);
        FakeR8ContextVoiceFragment fragment = new FakeR8ContextVoiceFragment(ctx, prefs);

        RamblerOfflineVoiceSelectorRuntime.syncThreeWaySelectors(fragment, true);
        assertNotNull(offline.c);
        assertNotNull(offline.i);
        assertFalse(offline.checked);

        offline.c.a();
        assertTrue(offline.checked);
        assertFalse(jetson.checked);
        assertFalse(traditional.checked);
        assertEquals(
                RamblerEnhancementsSettings.VOICE_MODE_OFFLINE,
                RamblerEnhancementsSettings.readVoiceTypingMode(ctx));
    }
}
