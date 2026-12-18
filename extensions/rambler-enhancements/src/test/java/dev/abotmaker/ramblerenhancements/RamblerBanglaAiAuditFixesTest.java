/*
 * Robolectric regression suite for PR3 Bangla AI & UX audit fixes.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerBanglaLM;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerBanglaNormalizer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowToast;

import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
public final class RamblerBanglaAiAuditFixesTest {

    public static final class FakeCandidate {
        public CharSequence a;
        public CharSequence b;
        public String c;
        public Object m;
        public int w = 1;

        public FakeCandidate(CharSequence a, CharSequence b, Object m, int w) {
            this.a = a;
            this.b = b;
            this.c = a == null ? null : a.toString();
            this.m = m;
            this.w = w;
        }
    }

    public static final class FakeBuilder {
        public CharSequence a;
        public CharSequence b;
        public String c;
        public boolean f;
        public int k;
        public int l;
        public Object m;
        public int w = 1;

        public FakeBuilder() {}

        public void b(FakeCandidate orig) {
            this.a = orig.a;
            this.b = orig.b;
            this.c = orig.c;
            this.m = orig.m;
            this.w = orig.w;
        }

        public FakeCandidate a() {
            return new FakeCandidate(a, b, m, w);
        }
    }

    public static final class FakeKeyboard {
        public long state;

        public long en() {
            return state;
        }

        public boolean eA(long mask) {
            return true;
        }

        public void ev(long mask, boolean enable) {
            if (enable) state |= mask;
            else state &= ~mask;
        }
    }

    public static final class FakeController {
        public final List<Object> lastShown = new ArrayList<>();
        public Object lastBest;
        public boolean lastHasMore;
        public int appendCalls;

        public void c(List<?> list, FakeCandidate best, boolean hasMore) {
            appendCalls++;
            lastShown.clear();
            if (list != null) lastShown.addAll(list);
            lastBest = best;
            lastHasMore = hasMore;
        }
    }

    public static final class FakeWrapper {
        public final FakeController s = new FakeController();
        public final FakeKeyboard d = new FakeKeyboard();

        public boolean p() {
            return true;
        }
    }

    public static final class FakeBundle {
        public final FakeWrapper k = new FakeWrapper();
        public int kCalls;
        public boolean lastKHasCandidates;
        public Runnable onEffectiveTrue;

        public void K(boolean hasCandidates) {
            kCalls++;
            boolean effective = RamblerAtMentionStripRuntime.onTextCandidatesUpdated(this, hasCandidates);
            lastKHasCandidates = effective;
            if (effective && onEffectiveTrue != null) {
                onEffectiveTrue.run();
            }
        }
    }

    public static final class FakeDelegate {
        public final FakeBundle a;

        public FakeDelegate(FakeBundle a) {
            this.a = a;
        }
    }

    public static final class FakeKeyData {
        public final int c;
        public final Object e;

        FakeKeyData(int c, Object e) {
            this.c = c;
            this.e = e;
        }
    }

    public static final class FakeEvent {
        public final FakeKeyData[] b;

        FakeEvent(FakeKeyData... data) {
            this.b = data;
        }
    }

    private static final class RecordingInputConnection extends BaseInputConnection {
        String before = "";
        String after = "";
        String selected = "";
        int lastDeletedLeft;
        int lastDeletedRight;

        RecordingInputConnection(Context ctx) {
            super(new View(ctx), true);
        }

        @Override
        public CharSequence getSelectedText(int flags) {
            return selected.isEmpty() ? null : selected;
        }

        @Override
        public CharSequence getTextBeforeCursor(int n, int flags) {
            if (before.length() <= n) return before;
            return before.substring(before.length() - n);
        }

        @Override
        public CharSequence getTextAfterCursor(int n, int flags) {
            if (after.length() <= n) return after;
            return after.substring(0, n);
        }

        @Override
        public boolean finishComposingText() {
            return true;
        }

        @Override
        public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            lastDeletedLeft = beforeLength;
            lastDeletedRight = afterLength;
            if (beforeLength > 0) {
                if (beforeLength > before.length()) return false;
                before = before.substring(0, before.length() - beforeLength);
            }
            if (afterLength > 0) {
                if (afterLength > after.length()) return false;
                after = after.substring(afterLength);
            }
            return true;
        }

        @Override
        public boolean commitText(CharSequence text, int newCursorPosition) {
            if (!selected.isEmpty()) selected = "";
            before = before + (text == null ? "" : text);
            return true;
        }
    }

    private static final class FakeImeService extends InputMethodService {
        final FakeBundle bundle;
        final RecordingInputConnection ic;
        final FrameLayout decorView;
        final Dialog dialog;
        EditorInfo editorInfo;

        FakeImeService(Context base, FakeBundle bundle, RecordingInputConnection ic) {
            attachBaseContext(base);
            this.bundle = bundle;
            this.ic = ic;
            this.decorView = new FrameLayout(base);
            this.decorView.layout(0, 0, 1080, 1920);
            this.dialog = new Dialog(base) {
                @Override
                public Window getWindow() {
                    return new ForwardingWindow(base, super.getWindow(), decorView);
                }
            };
        }

        public FakeBundle ah() {
            return bundle;
        }

        @Override
        public Dialog getWindow() {
            return dialog;
        }

        @Override
        public InputConnection getCurrentInputConnection() {
            return ic;
        }

        @Override
        public EditorInfo getCurrentInputEditorInfo() {
            return editorInfo;
        }
    }

    @SuppressWarnings("deprecation")
    private static final class ForwardingWindow extends Window {
        private final Window delegate;
        private final View decor;

        ForwardingWindow(Context ctx, Window delegate, View decor) {
            super(ctx);
            this.delegate = delegate;
            this.decor = decor;
        }

        @Override public View getDecorView() { return decor; }
        @Override public View peekDecorView() { return decor; }
        @Override public void takeSurface(android.view.SurfaceHolder.Callback2 cb) {}
        @Override public void takeInputQueue(android.view.InputQueue.Callback cb) {}
        @Override public boolean isFloating() { return false; }
        @Override public void setContentView(int layoutResID) {}
        @Override public void setContentView(View view) {}
        @Override public void setContentView(View view, ViewGroup.LayoutParams params) {}
        @Override public void addContentView(View view, ViewGroup.LayoutParams params) {}
        @Override public View getCurrentFocus() { return null; }
        @Override public android.view.LayoutInflater getLayoutInflater() { return delegate.getLayoutInflater(); }
        @Override public void setTitle(CharSequence title) {}
        @Override public void setTitleColor(int textColor) {}
        @Override public void openPanel(int featureId, android.view.KeyEvent event) {}
        @Override public void closePanel(int featureId) {}
        @Override public void togglePanel(int featureId, android.view.KeyEvent event) {}
        @Override public void invalidatePanelMenu(int featureId) {}
        @Override public boolean performPanelShortcut(int featureId, int keyCode, android.view.KeyEvent event, int flags) { return false; }
        @Override public boolean performPanelIdentifierAction(int featureId, int id, int flags) { return false; }
        @Override public void closeAllPanels() {}
        @Override public boolean performContextMenuIdentifierAction(int id, int flags) { return false; }
        @Override public void onConfigurationChanged(android.content.res.Configuration newConfig) {}
        @Override public void setBackgroundDrawable(android.graphics.drawable.Drawable drawable) {}
        @Override public void setFeatureDrawableResource(int featureId, int resId) {}
        @Override public void setFeatureDrawableUri(int featureId, android.net.Uri uri) {}
        @Override public void setFeatureDrawable(int featureId, android.graphics.drawable.Drawable drawable) {}
        @Override public void setFeatureDrawableAlpha(int featureId, int alpha) {}
        @Override public void setFeatureInt(int featureId, int value) {}
        @Override public void takeKeyEvents(boolean get) {}
        @Override public boolean superDispatchKeyEvent(android.view.KeyEvent event) { return false; }
        @Override public boolean superDispatchKeyShortcutEvent(android.view.KeyEvent event) { return false; }
        @Override public boolean superDispatchTouchEvent(android.view.MotionEvent event) { return false; }
        @Override public boolean superDispatchTrackballEvent(android.view.MotionEvent event) { return false; }
        @Override public boolean superDispatchGenericMotionEvent(android.view.MotionEvent event) { return false; }
        @Override public View findViewById(int id) { return decor.findViewById(id); }
        @Override public boolean isShortcutKey(int keyCode, android.view.KeyEvent event) { return false; }
        @Override public void setVolumeControlStream(int streamType) {}
        @Override public int getVolumeControlStream() { return 0; }
        @Override public int getStatusBarColor() { return 0; }
        @Override public void setStatusBarColor(int color) {}
        @Override public int getNavigationBarColor() { return 0; }
        @Override public void setNavigationBarColor(int color) {}
        @Override public void setDecorCaptionShade(int decorCaptionShade) {}
        @Override public void setResizingCaptionDrawable(android.graphics.drawable.Drawable drawable) {}
        @Override public void onActive() {}
        @Override public void setChildDrawable(int featureId, android.graphics.drawable.Drawable drawable) {}
        @Override public void setChildInt(int featureId, int value) {}
        @Override public void restoreHierarchyState(android.os.Bundle savedInstanceState) {}
        @Override public android.os.Bundle saveHierarchyState() { return new android.os.Bundle(); }
        @Override public android.view.WindowInsetsController getInsetsController() { return null; }
    }

    private Application app;
    private String savedCandidateClass;
    private String savedBuilderClass;
    private boolean savedAtMentionFeature;
    private boolean savedVoiceOrbFeature;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        RamblerFlagRuntime.seedApplicationContext(app);
        clearAllPrefs();
        RamblerWritingStyleStore.setExecutorForTesting(Runnable::run);
        RamblerWritingStyleStore.resetAll(app);
        RamblerBanglaContextSuggester.clearClipboardCacheForTesting();
        RamblerBanglaAiSheet.dismiss();
        RamblerAtMentionStripRuntime.resetStripCaseForTesting();
        RamblerAtMentionStore.clearAll(app);
        RamblerAtMentionStore.resetCacheForTesting();
        RamblerSwiftKeyShortcutsStore.clearAll(app);
        RamblerSwiftKeyShortcutsStore.resetCacheForTesting();
        RamblerMuseStatsBridge.setBackendForTesting(null);
        GboardRamblerBanglaNormalizer.setUserDictionaryWords(Collections.emptyList());
        ShadowToast.reset();

        savedCandidateClass = RamblerDynamicConfig.AT_MENTION_CANDIDATE_CLASS;
        savedBuilderClass = RamblerDynamicConfig.AT_MENTION_CANDIDATE_BUILDER_CLASS;
        savedAtMentionFeature = RamblerDynamicConfig.FEATURE_AT_MENTION_SUGGESTIONS;
        savedVoiceOrbFeature = RamblerDynamicConfig.FEATURE_VOICE_ORB;

        RamblerDynamicConfig.FEATURE_AT_MENTION_SUGGESTIONS = true;
        RamblerDynamicConfig.AT_MENTION_CANDIDATE_CLASS = FakeCandidate.class.getName();
        RamblerDynamicConfig.AT_MENTION_CANDIDATE_BUILDER_CLASS = FakeBuilder.class.getName();
    }

    @After
    public void tearDown() {
        RamblerBanglaAiSheet.dismiss();
        RamblerAtMentionStripRuntime.resetStripCaseForTesting();
        RamblerBanglaContextSuggester.clearClipboardCacheForTesting();
        RamblerWritingStyleStore.resetAll(app);
        RamblerWritingStyleStore.setExecutorForTesting(null);
        RamblerAtMentionStore.clearAll(app);
        RamblerAtMentionStore.resetCacheForTesting();
        RamblerSwiftKeyShortcutsStore.clearAll(app);
        RamblerSwiftKeyShortcutsStore.resetCacheForTesting();
        RamblerMuseStatsBridge.setBackendForTesting(null);
        GboardRamblerBanglaNormalizer.setUserDictionaryWords(Collections.emptyList());
        clearAllPrefs();
        RamblerDynamicConfig.AT_MENTION_CANDIDATE_CLASS = savedCandidateClass;
        RamblerDynamicConfig.AT_MENTION_CANDIDATE_BUILDER_CLASS = savedBuilderClass;
        RamblerDynamicConfig.FEATURE_AT_MENTION_SUGGESTIONS = savedAtMentionFeature;
        RamblerDynamicConfig.FEATURE_VOICE_ORB = savedVoiceOrbFeature;
        RamblerFlagRuntime.clearForTesting();
        ShadowToast.reset();
    }

    private void clearAllPrefs() {
        SharedPreferences dePrefs = RamblerEnhancementsSettings.preferencesOrNull(app);
        if (dePrefs != null) dePrefs.edit().clear().commit();
        SharedPreferences cePrefs = RamblerEnhancementsSettings.preferencesCredentialOnlyOrNull(app);
        if (cePrefs != null) cePrefs.edit().clear().commit();
        SharedPreferences def = RamblerEnhancementsSettings.defaultPreferencesOrNull(app);
        if (def != null) def.edit().clear().commit();
    }

    private static EditorInfo normalEditorInfo() {
        EditorInfo info = new EditorInfo();
        info.packageName = "com.example.chat";
        info.fieldId = 42;
        info.inputType = InputType.TYPE_CLASS_TEXT;
        return info;
    }

    // -------------------------------------------------------------------------
    // 1. RamblerBanglaAiSheet: boundary snap, cluster safety, IME focus-steal, toolbar
    // -------------------------------------------------------------------------

    @Test
    public void sheetExtractSentenceSnapsTruncatedLookbackAndPreservesBengaliClusters() {
        // Leading truncated combining mark / conjunct at BEFORE_LOOKBACK_CHARS (512)
        String padWords = "আমি বাংলায় গান গাই এবং প্রতিদিন সুন্দর কথা লিখি ";
        StringBuilder before512 = new StringBuilder("\u09BEংলাদেশ ");
        while (before512.length() < 512) {
            before512.append(padWords);
        }
        String exactBefore512 = before512.substring(0, 512);
        // Ensure no sentence break was inserted and index 0 starts mid-cluster
        assertFalse(exactBefore512.contains("\u0964"));

        // Trailing truncated word & hasanta conjunct at AFTER_LOOKBACK_CHARS (128)
        StringBuilder after128 = new StringBuilder("সুন্দর একটি দিন");
        while (after128.length() < 120) {
            after128.append(" এবং ভালো");
        }
        while (after128.length() < 126) {
            after128.append(' ');
        }
        after128.append("ক\u09CD"); // truncated conjunct right at 128 boundary
        String exactAfter128 = after128.substring(0, 128);

        RamblerBanglaAiSheet.TargetTextSnapshot snap =
                RamblerBanglaAiSheet.extractSentenceAroundCursor(exactBefore512, exactAfter128);
        assertTrue(snap.hasTargetText());
        assertFalse("Must snap forward past leading truncated partial word/matra",
                snap.cleanText.startsWith("\u09BE") || snap.cleanText.startsWith("ংলাদেশ"));
        assertFalse("Must snap backward past trailing truncated conjunct",
                snap.cleanText.endsWith("\u09CD") || snap.cleanText.endsWith("ক"));

        // Partial ASCII/Bangla word at index 0 of >=512-char before must also snap cleanly
        String partialLeadBefore = "দেশ " + repeatStr("কথা ", 130);
        RamblerBanglaAiSheet.TargetTextSnapshot snappedLead =
                RamblerBanglaAiSheet.extractSentenceAroundCursor(partialLeadBefore, "শেষ কথা।");
        assertTrue(snappedLead.cleanText.startsWith("কথা "));
        assertFalse(snappedLead.cleanText.startsWith("দেশ "));

        // Trailing partial word in >=128-char after must snap backward cleanly
        StringBuilder longAfter = new StringBuilder("নতুন খবর ");
        while (longAfter.length() + 5 <= 121) {
            longAfter.append("ভালো ");
        }
        while (longAfter.length() < 121) {
            longAfter.append(' ');
        }
        longAfter.append("বাংলাদে");
        String afterCut = longAfter.toString();
        assertEquals(128, afterCut.length());
        assertTrue(afterCut.endsWith("বাংলাদে"));
        RamblerBanglaAiSheet.TargetTextSnapshot snappedTrail =
                RamblerBanglaAiSheet.extractSentenceAroundCursor("আজকের ", afterCut);
        assertFalse("Must snap backward before truncated trailing word 'বাংলাদে'",
                snappedTrail.cleanText.endsWith("বাংলাদে"));

        // Cursor right inside a Bengali conjunct ("স\u09CD" | "বাধীন") keeps the whole cluster intact
        RamblerBanglaAiSheet.TargetTextSnapshot conjunctSnap =
                RamblerBanglaAiSheet.extractSentenceAroundCursor("আমি স\u09CD", "বাধীন দেশ।");
        assertEquals("আমি স্বাধীন দেশ।", conjunctSnap.cleanText);

        // resolveTargetText integration via FakeImeService
        FakeBundle bundle = new FakeBundle();
        RecordingInputConnection ic = new RecordingInputConnection(app);
        ic.before = "\u09CDষয় " + repeatStr("বাংলা ", 90);
        ic.after = "সমাপ্তি " + repeatStr("কাজ ", 40) + "প্র\u09CD";
        FakeImeService ime = new FakeImeService(app, bundle, ic);
        ime.editorInfo = normalEditorInfo();
        RamblerBanglaAiSheet.TargetTextSnapshot liveTarget = RamblerBanglaAiSheet.resolveTargetText(ime);
        assertTrue(liveTarget.hasTargetText());
        assertFalse(liveTarget.cleanText.startsWith("\u09CD"));
        assertFalse(liveTarget.cleanText.endsWith("\u09CD"));
    }

    @Test
    public void sheetReplyInputDisablesFocusStealAndSupportsPasteClearAndToolbarToggle() {
        assertFalse(RamblerBanglaAiSheet.toggleFromSecondToolbar(null));

        FakeBundle bundle = new FakeBundle();
        RecordingInputConnection ic = new RecordingInputConnection(app);
        ic.before = "তুমি কেমন আছো?";
        FakeImeService ime = new FakeImeService(app, bundle, ic);
        ime.editorInfo = normalEditorInfo();

        ClipboardManager cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
        assertNotNull(cm);
        cm.setPrimaryClip(ClipData.newPlainText("msg", "তুমি কখন আসবে?"));
        RamblerBanglaAiSettings.writeClipboardReplyContextEnabled(app, false);

        assertTrue(RamblerBanglaAiSheet.toggleFromSecondToolbar(ime));
        assertTrue(RamblerBanglaAiSheet.isShowing());

        View overlay = ime.decorView.findViewWithTag(RamblerBanglaAiSheet.SHEET_OVERLAY_TAG);
        assertNotNull(overlay);
        EditText replyInput = overlay.findViewWithTag(RamblerBanglaAiSheet.TAG_REPLY_CONTEXT_INPUT);
        assertNotNull(replyInput);
        assertFalse("IME EditText must not be focusable", replyInput.isFocusable());
        assertFalse("IME EditText must not be focusable in touch mode", replyInput.isFocusableInTouchMode());
        assertFalse("IME EditText must hide cursor", replyInput.isCursorVisible());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            assertFalse("IME EditText must suppress soft keyboard on focus",
                    replyInput.getShowSoftInputOnFocus());
        }

        View pasteBtn = overlay.findViewWithTag(RamblerBanglaAiSheet.TAG_REPLY_PASTE_BTN);
        View clearBtn = overlay.findViewWithTag(RamblerBanglaAiSheet.TAG_REPLY_CLEAR_BTN);
        ViewGroup chipsRow = overlay.findViewWithTag(RamblerBanglaAiSheet.TAG_REPLY_CHIPS_ROW);
        assertNotNull(pasteBtn);
        assertNotNull(clearBtn);
        assertNotNull(chipsRow);
        assertEquals("", replyInput.getText().toString());
        assertFalse(clearBtn.isEnabled());

        // Explicit 1-tap Paste populates safe clipboard snippet even if auto-clipboard is OFF
        pasteBtn.performClick();
        assertEquals("তুমি কখন আসবে?", replyInput.getText().toString());
        assertTrue(clearBtn.isEnabled());
        assertTrue(chipsRow.getChildCount() >= 1);
        List<RamblerBanglaSmartReplyEngine.ReplySuggestion> expectedEta =
                RamblerBanglaSmartReplyEngine.generateReplies(app, "তুমি কখন আসবে?");
        assertEquals("Short: " + expectedEta.get(0).replyText,
                ((TextView) chipsRow.getChildAt(0)).getText().toString());

        // Explicit 1-tap Clear resets input and updates reply chips
        clearBtn.performClick();
        assertEquals("", replyInput.getText().toString());
        assertFalse(clearBtn.isEnabled());

        // Unsafe clipboard (OTP) is rejected fail-closed by Paste
        cm.setPrimaryClip(ClipData.newPlainText("otp", "Your OTP is 482910"));
        pasteBtn.performClick();
        assertEquals("", replyInput.getText().toString());

        // Programmatic EditText.setText still triggers onTextChanged cleanly
        replyInput.setText("ধন্যবাদ ভাই");
        List<RamblerBanglaSmartReplyEngine.ReplySuggestion> expectedThanks =
                RamblerBanglaSmartReplyEngine.generateReplies(app, "ধন্যবাদ ভাই");
        assertEquals("Short: " + expectedThanks.get(0).replyText,
                ((TextView) chipsRow.getChildAt(0)).getText().toString());

        // Password field transition blocks Paste fail-closed and dismisses
        cm.setPrimaryClip(ClipData.newPlainText("safe", "কেমন আছেন?"));
        EditorInfo pwd = new EditorInfo();
        pwd.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        ime.editorInfo = pwd;
        pasteBtn.performClick();
        assertFalse(RamblerBanglaAiSheet.isShowing());

        // Toggle open/close on normal field works cleanly
        ime.editorInfo = normalEditorInfo();
        assertTrue(RamblerBanglaAiSheet.toggleFromSecondToolbar(ime));
        assertTrue(RamblerBanglaAiSheet.isShowing());
        assertTrue(RamblerBanglaAiSheet.toggleFromSecondToolbar(ime));
        assertFalse(RamblerBanglaAiSheet.isShowing());
    }

    // -------------------------------------------------------------------------
    // 2. RamblerWritingStyleStore: opt-in, caching, .apply(), PII/secret filtering
    // -------------------------------------------------------------------------

    @Test
    public void styleStoreEnforcesOptInCachingApplyAndStrictSecretPhraseFiltering() {
        EditorInfo normal = normalEditorInfo();

        // recordAcceptedTone fails closed when style learning is OFF (default)
        RamblerWritingStyleStore.recordAcceptedTone(app, RamblerBanglaSmartReplyEngine.TONE_FORMAL);
        RamblerWritingStyleStore.recordAcceptedTone(app, normal, RamblerBanglaSmartReplyEngine.TONE_FORMAL);
        assertFalse(RamblerWritingStyleStore.snapshot(app).hasData());

        RamblerBanglaAiSettings.writeStyleLearningEnabled(app, true);

        // 3-arg recordAcceptedTone fails closed on password / incognito / numeric / null
        EditorInfo pwd = new EditorInfo();
        pwd.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        RamblerWritingStyleStore.recordAcceptedTone(app, pwd, RamblerBanglaSmartReplyEngine.TONE_FORMAL);

        EditorInfo incognito = normalEditorInfo();
        incognito.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        RamblerWritingStyleStore.recordAcceptedTone(app, incognito, RamblerBanglaSmartReplyEngine.TONE_FORMAL);

        EditorInfo numeric = new EditorInfo();
        numeric.inputType = InputType.TYPE_CLASS_NUMBER;
        RamblerWritingStyleStore.recordAcceptedTone(app, numeric, RamblerBanglaSmartReplyEngine.TONE_FORMAL);

        RamblerWritingStyleStore.recordAcceptedTone(app, null, RamblerBanglaSmartReplyEngine.TONE_FORMAL);
        assertEquals(RamblerBanglaSmartReplyEngine.TONE_POLITE,
                RamblerWritingStyleStore.snapshot(app).preferredTone);

        // Valid tone + observations persist synchronously in-memory via .apply() and return cached snapshot
        RamblerWritingStyleStore.recordAcceptedTone(app, normal, RamblerBanglaSmartReplyEngine.TONE_FORMAL);
        for (int i = 0; i < 3; i++) {
            RamblerWritingStyleStore.observeTextNow(app, normal, "আপনি কেমন আছেন।");
        }
        RamblerWritingStyleStore.StyleSnapshot snap1 = RamblerWritingStyleStore.snapshot(app);
        RamblerWritingStyleStore.StyleSnapshot snap2 = RamblerWritingStyleStore.snapshot(app);
        assertEquals(RamblerBanglaSmartReplyEngine.TONE_FORMAL, snap1.preferredTone);
        assertSame("Repeated snapshot() reads must hit volatile cache", snap1, snap2);

        // Direct SharedPreferences wipe invalidates cache without stale reads
        SharedPreferences cePrefs = RamblerEnhancementsSettings.preferencesCredentialOnlyOrNull(app);
        assertNotNull(cePrefs);
        cePrefs.edit().clear().commit();
        RamblerWritingStyleStore.StyleSnapshot cleared = RamblerWritingStyleStore.snapshot(app);
        assertNotSame(snap1, cleared);
        assertFalse(cleared.hasData());

        // Whole phrases from sentences containing 4+ digits (ASCII or Bangla), emails, URLs,
        // or SECRET_KEYWORDS must NEVER be staged or promoted
        RamblerWritingStyleStore.resetAll(app);
        String[] sensitiveSentences = {
                "আপনার কোড 482910 এখন দিন।",
                "আপনার কোড ৪৮২৯১০ এখন দিন।",
                "যোগাযোগ করুন alice@example.com এখানে।",
                "ভিজিট করুন https://secret.internal এখানে।",
                "তোমার গোপন পিন দ্রুত পাঠাও।"
        };
        for (int rep = 0; rep < 4; rep++) {
            for (String sent : sensitiveSentences) {
                RamblerWritingStyleStore.observeTextNow(app, normal, sent);
            }
        }
        RamblerWritingStyleStore.StyleSnapshot afterSecrets = RamblerWritingStyleStore.snapshot(app);
        assertTrue("No phrases may be promoted from secret/PII sentences",
                afterSecrets.promotedPhrases.isEmpty());
        String rawJson = cePrefs.getString(RamblerWritingStyleStore.PREF_KEY_STYLE_JSON, "");
        assertFalse(rawJson.contains("এখন দিন"));
        assertFalse(rawJson.contains("যোগাযোগ করুন"));
        assertFalse(rawJson.contains("ভিজিট করুন"));
        assertFalse(rawJson.contains("দ্রুত পাঠাও"));
        assertFalse(rawJson.contains("482910"));
        assertFalse(rawJson.contains("৪৮২৯১০"));
        assertFalse(rawJson.contains("alice@example.com"));
        assertFalse(rawJson.contains("secret.internal"));
        assertFalse(rawJson.contains("গোপন"));
    }

    // -------------------------------------------------------------------------
    // 3. RamblerBanglaContextSuggester: TTL clipboard cache + NFD raw deleteCount
    // -------------------------------------------------------------------------

    @Test
    public void contextSuggesterCachesClipboardWithTtlAndComputesRawNfdDeleteCount() {
        ClipboardManager cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
        assertNotNull(cm);
        cm.setPrimaryClip(ClipData.newPlainText("msg", "আজ কখন মিটিং?"));

        RamblerBanglaAiSettings.writeClipboardReplyContextEnabled(app, false);
        assertEquals("", RamblerBanglaContextSuggester.readSafeClipboardSnippetIfEnabled(app));
        assertEquals(0, RamblerBanglaContextSuggester.clipboardPrimaryReadsForTesting);

        RamblerBanglaAiSettings.writeClipboardReplyContextEnabled(app, true);
        for (int i = 0; i < 5; i++) {
            assertEquals("আজ কখন মিটিং?",
                    RamblerBanglaContextSuggester.readSafeClipboardSnippetIfEnabled(app));
        }
        assertEquals("Repeated calls within 2s TTL must read getPrimaryClip() only once",
                1, RamblerBanglaContextSuggester.clipboardPrimaryReadsForTesting);

        // Changing primary clip immediately invalidates via listener
        cm.setPrimaryClip(ClipData.newPlainText("msg2", "ধন্যবাদ ভাই"));
        assertEquals("ধন্যবাদ ভাই",
                RamblerBanglaContextSuggester.readSafeClipboardSnippetIfEnabled(app));
        assertEquals(2, RamblerBanglaContextSuggester.clipboardPrimaryReadsForTesting);

        // Advancing elapsedRealtime beyond 2000ms TTL forces fresh read
        ShadowSystemClock.advanceBy(Duration.ofMillis(2_100));
        assertEquals("ধন্যবাদ ভাই",
                RamblerBanglaContextSuggester.readSafeClipboardSnippetIfEnabled(app));
        assertEquals(3, RamblerBanglaContextSuggester.clipboardPrimaryReadsForTesting);

        // NFD-decomposed Bengali: "ভাল\u09C7\u09BE" (5 UTF-16 chars vs NFC "ভালো" 4 chars)
        assertTrue(GboardRamblerBanglaLM.loadBlockingForTesting() >= 10_000);
        String nfdBhalo = "আমি ভাল\u09C7\u09BE"; // ভ + া + ল + ে + া (raw token len = 5)
        assertTrue(RamblerBanglaContextSuggester.hasTriggerContext(nfdBhalo));
        List<RamblerBanglaContextSuggester.ContextSuggestion> bhaloSuggestions =
                RamblerBanglaContextSuggester.suggest(app, nfdBhalo, 4);
        assertFalse(bhaloSuggestions.isEmpty());
        assertEquals(5, bhaloSuggestions.get(0).deleteCount);

        // NFD "ভ\u09AF\u09BC" (3 UTF-16 chars vs NFC "ভয়" 2 chars)
        String nfdBhoy = "আমি ভ\u09AF\u09BC";
        assertTrue(RamblerBanglaContextSuggester.hasTriggerContext(nfdBhoy));
        List<RamblerBanglaContextSuggester.ContextSuggestion> bhoySuggestions =
                RamblerBanglaContextSuggester.suggest(app, nfdBhoy, 4);
        assertFalse(bhoySuggestions.isEmpty());
        assertEquals(3, bhoySuggestions.get(0).deleteCount);
    }

    // -------------------------------------------------------------------------
    // 4. RamblerAtMentionStripRuntime: priority, mid-word tail, NFD, stale guard
    // -------------------------------------------------------------------------

    @Test
    public void stripRuntimePrioritizesContextChipsAndFixesMidWordNfdAndStaleCommit() {
        assertTrue(GboardRamblerBanglaLM.loadBlockingForTesting() >= 10_000);
        FakeBundle bundle = new FakeBundle();
        FakeDelegate delegate = new FakeDelegate(bundle);
        bundle.onEffectiveTrue = () ->
                RamblerAtMentionStripRuntime.trySupplyNativeCandidatesFromDelegate(delegate, 5);
        RecordingInputConnection ic = new RecordingInputConnection(app);
        FakeImeService ime = new FakeImeService(app, bundle, ic);
        ime.editorInfo = normalEditorInfo();
        RamblerAtMentionStripRuntime.onInputViewStarted(ime, ime.editorInfo);

        RamblerBanglaAiSettings.writeContextSuggestionsEnabled(app, true);
        RamblerBanglaAiSettings.writeStyleLearningEnabled(app, true);

        // A. prioritizeContextChips puts Bangla AI chips ahead of SwiftKey shortcuts & stock candidates
        SharedPreferences prefs = RamblerEnhancementsSettings.preferencesOrNull(app);
        assertNotNull(prefs);
        prefs.edit()
                .putBoolean(RamblerSwiftKeyShortcutsStore.PREF_KEY_SWIFTKEY_ENABLED, true)
                .putBoolean(RamblerSwiftKeyShortcutsStore.PREF_KEY_SHORTCUTS_ENABLED, true)
                .commit();
        assertTrue(RamblerSwiftKeyShortcutsStore.putShortcut(app, "ভাল", "আমার শর্টকাট"));

        ic.before = "আমি ভাল";
        RamblerBanglaAiSettings.writePrioritizeContextChips(app, false);
        assertTrue(RamblerAtMentionStripRuntime.trySupplyNativeCandidatesFromDelegate(delegate, 5));
        FakeCandidate firstWithoutPrio = (FakeCandidate) bundle.k.s.lastShown.get(0);
        assertFalse(((RamblerAtMentionStripRuntime.NativeMentionTag) firstWithoutPrio.m).isContextSuggestion);

        RamblerBanglaAiSettings.writePrioritizeContextChips(app, true);
        assertTrue(RamblerAtMentionStripRuntime.trySupplyNativeCandidatesFromDelegate(delegate, 5));
        FakeCandidate firstWithPrio = (FakeCandidate) bundle.k.s.lastShown.get(0);
        assertTrue(((RamblerAtMentionStripRuntime.NativeMentionTag) firstWithPrio.m).isContextSuggestion);

        // Also overrides stock Gboard candidates when prioritizeContextChips is enabled
        FakeCandidate stock0 = new FakeCandidate("ভাল", null, "stock0", 1);
        FakeCandidate stock1 = new FakeCandidate("ভালবাসা", null, "stock1", 1);
        assertTrue(RamblerAtMentionStripRuntime.onNativeAppendTextCandidates(
                delegate, Arrays.asList(stock0, stock1), stock0, false));
        FakeCandidate appendedFirst = (FakeCandidate) bundle.k.s.lastShown.get(0);
        assertTrue(((RamblerAtMentionStripRuntime.NativeMentionTag) appendedFirst.m).isContextSuggestion);

        // B. Mid-word completion consumes afterCursor word tail cleanly without double suffix
        ic.before = "আমি বা";
        ic.after = "ংলা যাবে";
        FakeCandidate midWordCand = new FakeCandidate(
                "বাংলাদেশ", null,
                RamblerAtMentionStripRuntime.NativeMentionTag.contextSuggestion("বাংলাদেশ", 2), 1);
        assertTrue(RamblerAtMentionStripRuntime.tryHandleNativeCandidateEvent(
                ime, new FakeEvent(new FakeKeyData(
                        RamblerAtMentionStripRuntime.KEYCODE_SELECT_TEXT_CANDIDATE, midWordCand))));
        assertEquals("আমি বাংলাদেশ", ic.before);
        assertEquals(" যাবে", ic.after);
        assertEquals(2, ic.lastDeletedLeft);
        assertEquals(3, ic.lastDeletedRight);
        assertTrue(RamblerAtMentionStripRuntime.tryUndoLastSuggestionOnBackspace(ime));
        assertEquals("আমি বাংলা", ic.before);
        assertEquals(" যাবে", ic.after);

        // C. NFD-decomposed Bengali sequence deletes exact raw UTF-16 code units (4, not 3)
        ic.before = "আমি কর\u09C7\u09BE";
        ic.after = "";
        FakeCandidate nfdCand = new FakeCandidate(
                "করোনা", null,
                RamblerAtMentionStripRuntime.NativeMentionTag.contextSuggestion("করোনা", 3), 1);
        assertTrue(RamblerAtMentionStripRuntime.tryHandleNativeCandidateEvent(
                ime, new FakeEvent(new FakeKeyData(
                        RamblerAtMentionStripRuntime.KEYCODE_SELECT_TEXT_CANDIDATE, nfdCand))));
        assertEquals("আমি করোনা ", ic.before);
        assertEquals(4, ic.lastDeletedLeft);

        // D. Stale async chip cannot delete newly typed unrelated text or insert mid-word
        ic.before = "আমি তুমি";
        ic.after = "";
        FakeCandidate stalePrefixCand = new FakeCandidate(
                "ভালো", null,
                RamblerAtMentionStripRuntime.NativeMentionTag.contextSuggestion("ভালো", 2), 1);
        assertTrue(RamblerAtMentionStripRuntime.tryHandleNativeCandidateEvent(
                ime, new FakeEvent(new FakeKeyData(
                        RamblerAtMentionStripRuntime.KEYCODE_SELECT_TEXT_CANDIDATE, stalePrefixCand))));
        assertEquals("আমি তুমি", ic.before);

        ic.before = "আমি কর";
        FakeCandidate staleNextWordCand = new FakeCandidate(
                "ভালো", null,
                RamblerAtMentionStripRuntime.NativeMentionTag.contextSuggestion("ভালো", 0), 1);
        assertTrue(RamblerAtMentionStripRuntime.tryHandleNativeCandidateEvent(
                ime, new FakeEvent(new FakeKeyData(
                        RamblerAtMentionStripRuntime.KEYCODE_SELECT_TEXT_CANDIDATE, staleNextWordCand))));
        assertEquals("আমি কর", ic.before);
    }

    // -------------------------------------------------------------------------
    // 5. RamblerBanglaRewriteEngine: noun/homograph/1st-person guards + proofreadMasked
    // -------------------------------------------------------------------------

    @Test
    public void rewriteEngineProtectsBanglaNounsHomographsFirstPersonAndMaskPlaceholders() {
        // A. Casual mode must never corrupt noun "দিন" into "দাও"
        String[] dinNounSamples = {
                "ভালো দিন",
                "দুই দিন",
                "সারাদিন",
                "প্রতি দিন",
                "কয়েক দিন",
                "এই দিন",
                "এক দিন",
                "দিন ভালো যাচ্ছে।"
        };
        for (String sample : dinNounSamples) {
            RamblerBanglaRewriteEngine.RewriteResult res =
                    RamblerBanglaRewriteEngine.rewrite(app, sample, RamblerBanglaRewriteEngine.MODE_CASUAL);
            assertFalse("Must NOT convert noun 'দিন' to 'দাও' in: " + sample + " -> " + res.rewritten,
                    res.rewritten.contains("দাও"));
            assertTrue("Expected 'দিন' preserved in: " + res.rewritten,
                    res.rewritten.contains("দিন"));
        }

        // Formal imperative verb "দিন" still converts cleanly to "দাও" in Casual mode
        RamblerBanglaRewriteEngine.RewriteResult dinVerb = RamblerBanglaRewriteEngine.rewrite(
                app, "আপনি একটু সময় দিন। দয়া করে কাজটা করে দিন।",
                RamblerBanglaRewriteEngine.MODE_CASUAL);
        assertTrue(dinVerb.rewritten.contains("তুমি একটু সময় দাও।"));
        assertTrue(dinVerb.rewritten.contains("করে দাও।"));

        // B. Nouns, homographs, and -ভাবে / -বি / -লি / -লে / খান / চালান protected in Formal & Casual
        String protectedPhrases =
                "মান ও সম্মান। গরিবকে দান। পান পাতা। আমার কাজ শেষ। "
                        + "আলী খান ও দুই খান বই। চাবি ও দাবি। বাঙালি ও সোনালি। "
                        + "ভালোভাবে এভাবে হিসাবে সকালে হোটেলে ছেলে।";
        RamblerBanglaRewriteEngine.RewriteResult formalProtected = RamblerBanglaRewriteEngine.rewrite(
                app, protectedPhrases, RamblerBanglaRewriteEngine.MODE_FORMAL);
        for (String expected : Arrays.asList(
                "মান", "দান", "পান", "কাজ", "আলী খান", "দুই খান",
                "চাবি", "দাবি", "বাঙালি", "সোনালি", "ভালোভাবে", "এভাবে",
                "হিসাবে", "সকালে", "হোটেলে", "ছেলে")) {
            assertTrue("Formal mode corrupted '" + expected + "' -> " + formalProtected.rewritten,
                    formalProtected.rewritten.contains(expected));
        }

        RamblerBanglaRewriteEngine.RewriteResult casualProtected = RamblerBanglaRewriteEngine.rewrite(
                app, protectedPhrases, RamblerBanglaRewriteEngine.MODE_CASUAL);
        for (String expected : Arrays.asList(
                "মান", "দান", "পান", "কাজ", "আলী খান", "দুই খান",
                "চাবি", "দাবি", "বাঙালি", "সোনালি", "ভালোভাবে", "এভাবে",
                "হিসাবে", "সকালে", "হোটেলে", "ছেলে")) {
            assertTrue("Casual mode corrupted '" + expected + "' -> " + casualProtected.rewritten,
                    casualProtected.rewritten.contains(expected));
        }

        // C. 1st-person predicates ("আমি ...") must not be rewritten or mis-inflected
        String firstPerson = "আমি কাজ করি। আমি বলি। আমি যাই। আমি আসি। আমি দেখি। "
                + "আমি ভালো দিন কাটাই। আমার পরীক্ষা হবে। আমি তোমাকে বলেছি।";
        RamblerBanglaRewriteEngine.RewriteResult formalFirst = RamblerBanglaRewriteEngine.rewrite(
                app, firstPerson, RamblerBanglaRewriteEngine.MODE_FORMAL);
        for (String expected : Arrays.asList(
                "আমি কাজ করি।", "আমি বলি।", "আমি যাই।", "আমি আসি।", "আমি দেখি।",
                "আমি ভালো দিন কাটাই।", "আমার পরীক্ষা হবে।", "আমি আপনাকে বলেছি।")) {
            assertTrue("Formal mode broke 1st-person '" + expected + "' -> " + formalFirst.rewritten,
                    formalFirst.rewritten.contains(expected));
        }

        RamblerBanglaRewriteEngine.RewriteResult casualFirst = RamblerBanglaRewriteEngine.rewrite(
                app, firstPerson, RamblerBanglaRewriteEngine.MODE_CASUAL);
        for (String expected : Arrays.asList(
                "আমি কাজ করি।", "আমি বলি।", "আমি যাই।", "আমি আসি।", "আমি দেখি।",
                "আমি ভালো দিন কাটাই।", "আমার পরীক্ষা হবে।", "আমি তোমাকে বলেছি।")) {
            assertTrue("Casual mode broke 1st-person '" + expected + "' -> " + casualFirst.rewritten,
                    casualFirst.rewritten.contains(expected));
        }

        // D. proofreadMasked preserves __ENT_n__ untouched, keeps 2-word Bengali reduplications
        // (including matra-free pairs like "বড় বড়", "গরম গরম"), collapses 3+ stutters, and respects protectedWords
        Set<String> prot = new HashSet<>(Arrays.asList("বাঙালী", "করো"));
        String maskedInput = "আমি আমি আমি __ENT_0__ বড় বড় গরম গরম বাঙালী করো __ENT_100__.";
        String proofed = RamblerBanglaRewriteEngine.proofreadMasked(maskedInput, prot, true);
        assertTrue(proofed.contains("__ENT_0__"));
        assertTrue(proofed.contains("__ENT_100__"));
        assertFalse(proofed.contains("আমি আমি আমি"));
        assertTrue("Matra-free reduplication 'বড় বড়' must be preserved: " + proofed,
                proofed.contains("বড় বড়"));
        assertTrue("Matra-free reduplication 'গরম গরম' must be preserved: " + proofed,
                proofed.contains("গরম গরম"));
        assertTrue("protectedWords must prevent normalizer mutation: " + proofed,
                proofed.contains("বাঙালী") && proofed.contains("করো"));
    }

    // -------------------------------------------------------------------------
    // 6. GboardRamblerBanglaLM: lazy sorted UTF-8 prefix binary search
    // -------------------------------------------------------------------------

    @Test
    public void banglaLmSortedUtf8PrefixIndexPredictsAccuratelyAndHandlesExactWordPrefixes() {
        assertTrue(GboardRamblerBanglaLM.loadBlockingForTesting() >= 10_000);

        List<String> bhaloPrefix = GboardRamblerBanglaLM.predictNextWords(null, null, "ভালো", 8);
        assertFalse("Expected completions strictly longer than exact vocab word 'ভালো'",
                bhaloPrefix.isEmpty());
        for (String w : bhaloPrefix) {
            assertTrue("Expected prefix 'ভালো' match, got: " + w, w.startsWith("ভালো"));
            assertTrue("Must exclude exact prefix itself, got: " + w, w.length() > "ভালো".length());
            assertEquals(Normalizer.normalize(w, Normalizer.Form.NFC), w);
        }

        List<String> banglaPrefix = GboardRamblerBanglaLM.predictNextWords(null, null, "বাংলা", 6);
        assertFalse(banglaPrefix.isEmpty());
        for (String w : banglaPrefix) {
            assertTrue(w.startsWith("বাংলা") && w.length() > "বাংলা".length());
        }

        assertTrue(GboardRamblerBanglaLM.predictNextWords(null, null, "জজজজজ", 5).isEmpty());

        // User-dictionary protection in RamblerMuseStatsBridge still respected in rewrite()
        RamblerMuseStatsBridge.setBackendForTesting(new RamblerMuseStatsBridge.Backend() {
            @Override public List<String> readWords(Context context) { return Collections.singletonList("বাঙালী"); }
            @Override public boolean addWords(Context context, Collection<String> words) { return false; }
            @Override public boolean removeWord(Context context, String word) { return false; }
            @Override public boolean clearAllWords(Context context) { return false; }
            @Override public String readCustomInstruction(Context context) { return ""; }
            @Override public boolean writeCustomInstruction(Context context, String value) { return false; }
        });
        RamblerBanglaRewriteEngine.RewriteResult dictProof = RamblerBanglaRewriteEngine.rewrite(
                app, "আমি __ENT_0__ এবং বাঙালী।", RamblerBanglaRewriteEngine.MODE_PROOFREAD);
        assertTrue(dictProof.rewritten.contains("__ENT_0__"));
        assertTrue(dictProof.rewritten.contains("বাঙালী"));
    }

    private static String repeatStr(String s, int count) {
        StringBuilder sb = new StringBuilder(s.length() * count);
        for (int i = 0; i < count; i++) {
            sb.append(s);
        }
        return sb.toString();
    }
}
