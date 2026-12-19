/*
 * In-IME Universal Dictation Translation Mode bottom sheet (zero focus loss).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.inputmethodservice.InputMethodService;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.lang.ref.WeakReference;
import java.util.Locale;

/** Theme-synced in-IME sheet for configuring Dictation Translation Mode without losing focus. */
public final class RamblerVoiceTranslateSheet {
    public static final String SHEET_OVERLAY_TAG = "rambler_voice_translate_sheet_overlay";
    private static WeakReference<View> activeOverlayRef = new WeakReference<>(null), activeCardRef = new WeakReference<>(null);
    private static WeakReference<InputMethodService> activeServiceRef = new WeakReference<>(null);
    private static RamblerKeyboardThemeSampler.KeyboardPalette activePalette;
    private static boolean pickingSource;
    private static String filterQuery = "";

    private RamblerVoiceTranslateSheet() {}

    public static boolean isShowing() { View v = activeOverlayRef.get(); return v != null && v.getParent() != null; }

    public static void dismiss() {
        View v = activeOverlayRef.get();
        activeOverlayRef = new WeakReference<>(null); activeServiceRef = new WeakReference<>(null);
        activeCardRef = new WeakReference<>(null); activePalette = null;
        if (v != null && v.getParent() instanceof ViewGroup vg) { vg.removeView(v); vg.requestLayout(); }
    }

    public static void refreshIfShowing() {
        if (!isShowing()) return;
        InputMethodService svc = activeServiceRef.get(); View card = activeCardRef.get(); RamblerKeyboardThemeSampler.KeyboardPalette pal = activePalette;
        if (svc == null || !(card instanceof LinearLayout ll) || pal == null) dismiss(); else renderCardContents(svc, ll, pal);
    }

    /** Reflective entry point called from Gboard's Second Toolbar and Strip buttons. */
    public static boolean toggleFromSecondToolbar(InputMethodService service) {
        if (service == null) return false;
        if (isShowing()) { dismiss(); return true; }
        return show(service);
    }

    public static boolean show(InputMethodService service) {
        if (service == null) return false;
        try {
            FrameLayout decor = HexInlineMenuView.resolveDecorFrame(service); if (decor == null) return false;
            dismiss(); RamblerVoiceOrbRuntime.dismissHexInlineMenuIfOpen(); pickingSource = false; filterQuery = "";
            RamblerKeyboardThemeSampler.KeyboardPalette pal = RamblerKeyboardThemeSampler.sampleFromInputView(service, decor, null, false);
            FrameLayout scrim = HexInlineMenuView.createOverlayScrim(service, SHEET_OVERLAY_TAG, v -> dismiss());
            LinearLayout card = HexInlineMenuView.createOverlayCard(service, pal);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
            HexInlineMenuView.applySafeSheetMargins(service, decor, lp, decor.getRootWindowInsets());
            scrim.addView(card, lp);
            scrim.setOnApplyWindowInsetsListener((v, wi) -> {
                if (card.getLayoutParams() instanceof FrameLayout.LayoutParams clp) { HexInlineMenuView.applySafeSheetMargins(service, decor, clp, wi); card.setLayoutParams(clp); }
                return wi;
            });
            activeServiceRef = new WeakReference<>(service); activeCardRef = new WeakReference<>(card); activePalette = pal;
            renderCardContents(service, card, pal);
            decor.addView(scrim, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            activeOverlayRef = new WeakReference<>(scrim);
            decor.requestLayout();
            return true;
        } catch (Throwable err) { android.util.Log.w("RamblerVoiceTranslate", "Failed to show translation sheet", err); dismiss(); return false; }
    }

    private static void renderCardContents(InputMethodService svc, LinearLayout card, RamblerKeyboardThemeSampler.KeyboardPalette pal) {
        card.removeAllViews(); Context ctx = svc;
        RamblerVoiceTranslateSettings.Snapshot s = RamblerVoiceTranslateSettings.snapshot(ctx);
        boolean offlineMode = RamblerEnhancementsSettings.isOfflineVoiceMode(ctx);
        String vm = RamblerEnhancementsSettings.readVoiceTypingMode(ctx);
        String modeLabel = offlineMode ? "Offline \u2B21 (On-Device Only)"
                : (RamblerEnhancementsSettings.VOICE_MODE_STANDARD.equals(vm) ? "Standard Gboard" : "Rambler+");

        LinearLayout hdr = RamblerUiFactory.rowCenter(ctx), titleCol = RamblerUiFactory.col(ctx);
        titleCol.addView(RamblerUiFactory.text(ctx, "Dictation Translation", 15.5f, pal.foreground, true));
        titleCol.addView(RamblerUiFactory.text(ctx, "Active mode: " + modeLabel, 11.5f, pal.foregroundMuted, false));
        hdr.addView(titleCol, RamblerUiFactory.weight1());
        TextView done = HexInlineMenuView.makePill(ctx, "Done", true, pal, 7); done.setOnClickListener(v -> dismiss()); hdr.addView(done);
        card.addView(hdr, RamblerUiFactory.matchWrap(ctx, 0, 10));

        LinearLayout pairRow = RamblerUiFactory.rowCenter(ctx);
        addPairPill(pairRow, HexInlineMenuView.makePill(ctx, s.enabled ? "ON \u2713" : "Off", s.enabled, pal, 7), RamblerUiFactory.wrap(ctx, 0, 8),
                () -> { RamblerVoiceTranslateRuntime.clearLastStatusNotice(); RamblerVoiceTranslateSettings.writeEnabled(ctx, !s.enabled); RamblerVoiceTranslateRuntime.notifySettingsChanged(); renderCardContents(svc, card, pal); });
        addPairPill(pairRow, HexInlineMenuView.makePill(ctx, RamblerVoiceTranslateSettings.badgeForCode(s.sourceLang) + " \u25BE", pickingSource, pal, 7), RamblerUiFactory.weight1(ctx, 0, 4),
                () -> { pickingSource = true; renderCardContents(svc, card, pal); });
        addPairPill(pairRow, HexInlineMenuView.makePill(ctx, "\u21C4", false, pal, 7), RamblerUiFactory.wrap(ctx, 4, 4),
                () -> { RamblerVoiceTranslateSettings.swapSourceAndTarget(ctx); RamblerVoiceTranslateRuntime.notifySettingsChanged(); renderCardContents(svc, card, pal); });
        addPairPill(pairRow, HexInlineMenuView.makePill(ctx, RamblerVoiceTranslateSettings.badgeForCode(s.targetLang) + " \u25BE", !pickingSource, pal, 7), RamblerUiFactory.weight1(ctx, 4, 0),
                () -> { pickingSource = false; renderCardContents(svc, card, pal); });
        card.addView(pairRow, RamblerUiFactory.matchWrap(ctx, 0, 8));

        LinearLayout recRow = HexInlineMenuView.hScrollRow(ctx, card, 8);
        if (pickingSource) addLangQuickChip(ctx, recRow, "Auto-detect", "auto", s.sourceLang, true, svc, card, pal);
        String curCode = pickingSource ? s.sourceLang : s.targetLang;
        for (String c : s.recentTargets) addLangQuickChip(ctx, recRow, RamblerVoiceTranslateSettings.displayName(c), c, curCode, pickingSource, svc, card, pal);

        EditText searchBox = new EditText(ctx);
        searchBox.setHint(pickingSource ? "Search dictate-from language..." : "Search output language...");
        searchBox.setSingleLine(true); searchBox.setTextColor(pal.foreground); searchBox.setHintTextColor(pal.foregroundMuted);
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        int sh = HexInlineMenuView.dp(ctx, 10), sv = HexInlineMenuView.dp(ctx, 7); searchBox.setPadding(sh, sv, sh, sv);
        searchBox.setBackground(RamblerUiFactory.roundedBg(ctx, pal.surfaceElevated, 10, 1, pal.border));
        if (!filterQuery.isEmpty()) { searchBox.setText(filterQuery); searchBox.setSelection(filterQuery.length()); }
        card.addView(searchBox, RamblerUiFactory.matchWrap(ctx, 0, 6));

        ScrollView scroll = new ScrollView(ctx); LinearLayout list = RamblerUiFactory.col(ctx); scroll.addView(list);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, HexInlineMenuView.dp(ctx, 140));
        slp.bottomMargin = HexInlineMenuView.dp(ctx, 8); card.addView(scroll, slp);

        Runnable populate = () -> {
            list.removeAllViews(); String q = filterQuery == null ? "" : filterQuery.trim().toLowerCase(Locale.ROOT);
            for (RamblerVoiceTranslateSettings.LanguageEntry e : RamblerVoiceTranslateSettings.LANGUAGES) {
                if ((!pickingSource && "auto".equals(e.code)) || (!q.isEmpty() && !e.englishName.toLowerCase(Locale.ROOT).contains(q)
                        && !e.nativeName.toLowerCase(Locale.ROOT).contains(q) && !e.code.toLowerCase(Locale.ROOT).contains(q))) continue;
                boolean sel = e.code.equals(curCode);
                LinearLayout row = RamblerUiFactory.rowCenter(ctx, 10, 7, 10, 7);
                row.setBackground(RamblerUiFactory.roundedBg(ctx, sel ? pal.badgeBg : pal.surfaceElevated, 8));
                row.addView(RamblerUiFactory.text(ctx, RamblerVoiceTranslateSettings.displayName(e.code), 12.5f, sel ? pal.badgeFg : pal.foreground, sel), RamblerUiFactory.weight1());
                row.addView(RamblerUiFactory.text(ctx, e.badgeCode, 11f, sel ? pal.badgeFg : pal.foregroundMuted, true));
                row.setOnClickListener(v -> selectLang(ctx, pickingSource, e.code, svc, card, pal));
                list.addView(row, RamblerUiFactory.matchWrap(ctx, 0, 4));
            }
        };
        RamblerUiFactory.onTextChanged(searchBox, t -> { filterQuery = t; populate.run(); }); populate.run();

        LinearLayout optsRow = HexInlineMenuView.hScrollRow(ctx, card, 8);
        HexInlineMenuView.addToggleChip(ctx, optsRow, "Next dictation only", s.nextDictationOnly, pal,
                () -> { RamblerVoiceTranslateSettings.writeNextDictationOnly(ctx, !s.nextDictationOnly); renderCardContents(svc, card, pal); });
        Object[][] bools = {
                {"Keep style", RamblerVoiceTranslateSettings.PREF_KEY_KEEP_STYLE, s.applyStyleAfterTranslate, false},
                {"Undo chip", RamblerVoiceTranslateSettings.PREF_KEY_UNDO_CHIP, s.showUndoOriginalChip, false},
                {"Under strip", RamblerVoiceTranslateSettings.PREF_KEY_UNDER_STRIP_BUTTON, s.showButtonUnderStrip, true}};
        for (Object[] b : bools) {
            String lbl = (String) b[0], key = (String) b[1]; boolean cur = (Boolean) b[2], ntf = (Boolean) b[3];
            HexInlineMenuView.addToggleChip(ctx, optsRow, lbl, cur, pal, () -> {
                RamblerVoiceTranslateSettings.writeBoolean(ctx, key, !cur);
                if (ntf) RamblerVoiceTranslateRuntime.notifySettingsChanged();
                renderCardContents(svc, card, pal);
            });
        }

        LinearLayout engRow = HexInlineMenuView.hScrollRow(ctx, card, 8);
        boolean offAvail = RamblerEnhancementsSettings.isOfflineVoiceAvailable(ctx);
        addEngineChip(ctx, engRow, offlineMode ? "Auto (On-Device)" : "Auto (Google)", RamblerVoiceTranslateSettings.ENGINE_AUTO, s.engine, false, pal,
                () -> setEngineAndRefresh(ctx, RamblerVoiceTranslateSettings.ENGINE_AUTO, svc, card, pal));
        addEngineChip(ctx, engRow, offlineMode ? "Google (Offline blocked)" : "Google Translate", RamblerVoiceTranslateSettings.ENGINE_GOOGLE_TRANSLATE, s.engine, offlineMode, pal,
                () -> { if (!RamblerEnhancementsSettings.isOfflineVoiceMode(ctx)) setEngineAndRefresh(ctx, RamblerVoiceTranslateSettings.ENGINE_GOOGLE_TRANSLATE, svc, card, pal); else renderCardContents(svc, card, pal); });
        addEngineChip(ctx, engRow, offAvail ? "On-Device NMT" : "On-Device NMT (Coming soon)", RamblerVoiceTranslateSettings.ENGINE_OFFLINE_ONNX, s.engine, !offAvail, pal,
                () -> { if (RamblerEnhancementsSettings.isOfflineVoiceAvailable(ctx)) setEngineAndRefresh(ctx, RamblerVoiceTranslateSettings.ENGINE_OFFLINE_ONNX, svc, card, pal); else renderCardContents(svc, card, pal); });
        addEngineChip(ctx, engRow, offlineMode ? "Gemini (Offline blocked)" : "Gemini BYOK", RamblerVoiceTranslateSettings.ENGINE_GEMINI_BYOK, s.engine, offlineMode, pal,
                () -> { if (!RamblerEnhancementsSettings.isOfflineVoiceMode(ctx)) setEngineAndRefresh(ctx, RamblerVoiceTranslateSettings.ENGINE_GEMINI_BYOK, svc, card, pal); else renderCardContents(svc, card, pal); });
        addEngineChip(ctx, engRow, offlineMode ? "OpenAI (Offline blocked)" : "OpenAI BYOK", RamblerVoiceTranslateSettings.ENGINE_OPENAI_BYOK, s.engine, offlineMode, pal,
                () -> { if (!RamblerEnhancementsSettings.isOfflineVoiceMode(ctx)) setEngineAndRefresh(ctx, RamblerVoiceTranslateSettings.ENGINE_OPENAI_BYOK, svc, card, pal); else renderCardContents(svc, card, pal); });

        LinearLayout footer = RamblerUiFactory.rowCenter(ctx);
        String notice = RamblerVoiceTranslateRuntime.readLastStatusNotice();
        TextView infoTv = RamblerUiFactory.text(ctx, !notice.isEmpty() ? notice : ("Active: " + RamblerVoiceTranslateSettings.displayEngineName(RamblerVoiceTranslateSettings.effectiveEngine(ctx, offlineMode), offlineMode)),
                11f, pal.foregroundMuted, false);
        infoTv.setEllipsize(TextUtils.TruncateAt.END); infoTv.setSingleLine(true); footer.addView(infoTv, RamblerUiFactory.weight1());
        TextView studioBtn = HexInlineMenuView.makeChip(ctx, offAvail ? "Offline Studio" : "Offline (Coming soon)", false, pal);
        if (offAvail) studioBtn.setOnClickListener(v -> {
            if (!RamblerEnhancementsSettings.isOfflineVoiceAvailable(ctx)) { renderCardContents(svc, card, pal); return; }
            dismiss(); HexInlineMenuView.openOfflineStudio(ctx);
        });
        else { studioBtn.setEnabled(false); studioBtn.setClickable(false); studioBtn.setFocusable(false); studioBtn.setAlpha(0.45f); }
        footer.addView(studioBtn); card.addView(footer);
    }

    private static void addPairPill(LinearLayout row, TextView pill, LinearLayout.LayoutParams lp, Runnable click) {
        pill.setOnClickListener(v -> click.run()); row.addView(pill, lp);
    }
    private static void addLangQuickChip(Context ctx, LinearLayout row, String lbl, String c, String cur, boolean asSrc,
            InputMethodService svc, LinearLayout card, RamblerKeyboardThemeSampler.KeyboardPalette pal) {
        TextView chip = HexInlineMenuView.makeChip(ctx, lbl, c.equals(cur), pal);
        chip.setOnClickListener(v -> selectLang(ctx, asSrc, c, svc, card, pal)); row.addView(chip, RamblerUiFactory.wrap(ctx, 0, 6));
    }
    private static void selectLang(Context ctx, boolean asSrc, String c, InputMethodService svc, LinearLayout card, RamblerKeyboardThemeSampler.KeyboardPalette pal) {
        if (asSrc) RamblerVoiceTranslateSettings.writeSourceLang(ctx, c); else RamblerVoiceTranslateSettings.writeTargetLang(ctx, c);
        RamblerVoiceTranslateSettings.writeEnabled(ctx, true); RamblerVoiceTranslateRuntime.notifySettingsChanged(); renderCardContents(svc, card, pal);
    }
    private static void setEngineAndRefresh(Context ctx, String eng, InputMethodService svc, LinearLayout card, RamblerKeyboardThemeSampler.KeyboardPalette pal) {
        RamblerVoiceTranslateRuntime.clearLastStatusNotice();
        RamblerVoiceTranslateSettings.writeEngine(ctx, eng); RamblerVoiceTranslateRuntime.notifySettingsChanged(); renderCardContents(svc, card, pal);
    }
    private static void addEngineChip(Context ctx, LinearLayout row, String lbl, String id, String sel, boolean blk,
            RamblerKeyboardThemeSampler.KeyboardPalette pal, Runnable click) {
        TextView chip = HexInlineMenuView.makeChip(ctx, lbl, !blk && id.equals(sel), pal);
        chip.setEnabled(!blk); chip.setAlpha(blk ? 0.42f : 1.0f); if (!blk) chip.setOnClickListener(v -> click.run());
        row.addView(chip, RamblerUiFactory.wrap(ctx, 0, 6));
    }
}
