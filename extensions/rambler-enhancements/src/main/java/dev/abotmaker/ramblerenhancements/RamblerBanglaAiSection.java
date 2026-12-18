/*
 * On-Device Bangla AI Settings Section (SECTION_BANGLA_AI): Strictly Opt-In Toggles,
 * Mode Picker, Safe Clipboard Opt-In, Learned Writing Profile Inspector & Reset Controls.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.view.View;
import android.widget.*;
import java.util.*;

/** Renders {@code SECTION_BANGLA_AI} settings inside {@link RamblerEnhancementsActivity}. */
final class RamblerBanglaAiSection {
    static final String TAG_PRIVACY_HEADER_CARD = "bangla_ai_privacy_header_card", TAG_PROFILE_CARD = "bangla_ai_profile_card",
            TAG_VIEW_PHRASES_BTN = "bangla_ai_view_phrases_btn", TAG_RESET_PROFILE_BTN = "bangla_ai_reset_profile_btn";
    private static final String[] REWRITE_MODES = {
            RamblerBanglaRewriteEngine.MODE_PROOFREAD, RamblerBanglaRewriteEngine.MODE_FORMAL,
            RamblerBanglaRewriteEngine.MODE_CASUAL, RamblerBanglaRewriteEngine.MODE_SHORTER, RamblerBanglaRewriteEngine.MODE_SUMMARIZE
    };

    private RamblerBanglaAiSection() {}

    static void build(RamblerEnhancementsActivity act, LinearLayout container, Runnable onRefresh) {
        if (act == null || container == null) return;
        RamblerWaveformDialogs.Palette pal = RamblerUiFactory.palette(act);
        RamblerBanglaAiSettings.Snapshot snap = RamblerBanglaAiSettings.snapshot(act);
        RamblerWritingStyleStore.StyleSnapshot style = RamblerWritingStyleStore.snapshot(act);

        LinearLayout hdr = RamblerUiFactory.card(act, 16, 13, false); hdr.setTag(TAG_PRIVACY_HEADER_CARD);
        hdr.setContentDescription("100% local on-device Bangla AI. Strictly opt-in, all off by default, never learns in passwords, incognito, or locked Direct Boot.");
        hdr.addView(RamblerUiFactory.text(act, "100% Local On-Device Bangla AI", 15.5f, pal.primary, true));
        hdr.addView(RamblerUiFactory.text(act, "100% local on-device \u00B7 Strictly opt-in (all OFF by default) \u00B7 Never learns in passwords, incognito fields, or Locked Direct-Boot storage.",
                12.5f, pal.secondary, false), RamblerUiFactory.matchWrap(act, 4, 0));
        container.addView(hdr, RamblerUiFactory.matchWrap(act, 0, 12));

        RamblerUiFactory.addSectionHeader(act, container, "On-device AI features (opt-in)", pal);
        addToggle(act, container, "Offline Bangla Rewrite & Summarize", "Proofread, Formal (\u0986\u09AA\u09A8\u09BF), Casual (\u09A4\u09C1\u09AE\u09BF), Shorter & Summarize locally inside the Bangla AI toolbar sheet.",
                snap.rewriteEnabled, v -> { RamblerBanglaAiSettings.writeRewriteEnabled(act, v); notifyToolbar(act, onRefresh); });
        if (snap.rewriteEnabled) {
            String modeLbl = RamblerBanglaRewriteEngine.displayModeLabel(snap.preferredRewriteMode);
            LinearLayout row = RamblerUiFactory.addSettingsRow(act, container, "Default rewrite mode",
                    "Preselected rewrite style when opening the Bangla AI sheet.", modeLbl, true, () -> showRewriteModePicker(act, snap.preferredRewriteMode, onRefresh));
            applyTouchA11y(act, row, "Default rewrite mode: " + modeLbl);
        }
        if (snap.rewriteEnabled || snap.smartRepliesEnabled) {
            addToggle(act, container, "Show Bangla AI toolbar button", "Exposes the Bangla AI button in Gboard's toolbar catalog and Second Toolbar.",
                    snap.showToolbarButton, v -> { RamblerBanglaAiSettings.writeShowToolbarButton(act, v); notifyToolbar(act, onRefresh); });
        }
        addToggle(act, container, "Bangla Smart Replies (Short / Polite / Formal)", "Shows 1-tap Short, Polite, and Formal Bangla reply chips in empty compose bars and the Bangla AI sheet.",
                snap.smartRepliesEnabled, v -> { RamblerBanglaAiSettings.writeSmartRepliesEnabled(act, v); notifyToolbar(act, onRefresh); });
        if (snap.smartRepliesEnabled) {
            addToggle(act, container, "Use safe clipboard text as reply prompt", "Opt-in: inspects safe non-sensitive clipboard text as incoming message context for Smart Replies (OFF by default).",
                    snap.clipboardReplyContextEnabled, v -> { RamblerBanglaAiSettings.writeClipboardReplyContextEnabled(act, v); if (onRefresh != null) onRefresh.run(); });
        }
        addToggle(act, container, "Context-Aware Bangla Suggestions", "RBLM v5 next-word & prefix completions blended with your personal writing-style profile.",
                snap.contextSuggestionsEnabled, v -> { RamblerBanglaAiSettings.writeContextSuggestionsEnabled(act, v); if (onRefresh != null) onRefresh.run(); });
        if (snap.contextSuggestionsEnabled) {
            addToggle(act, container, "Prioritize Bangla context chips", "Prioritize context-aware Bangla chips on Gboard's native suggestion strip when available.",
                    snap.prioritizeContextChips, v -> { RamblerBanglaAiSettings.writePrioritizeContextChips(act, v); if (onRefresh != null) onRefresh.run(); });
        }
        addToggle(act, container, "Personal Writing-Style Learning", "CE-only local profile of sentence rhythm, \u0986\u09AA\u09A8\u09BF/\u09A4\u09C1\u09AE\u09BF register, \u0964/. punctuation & 3-hit favorite phrases (excluded from backups).",
                snap.styleLearningEnabled, v -> { RamblerBanglaAiSettings.writeStyleLearningEnabled(act, v); if (onRefresh != null) onRefresh.run(); });

        RamblerUiFactory.addSectionHeader(act, container, "Learned writing profile (device-only)", pal);
        LinearLayout profCard = RamblerUiFactory.card(act, 16, 13, false); profCard.setTag(TAG_PROFILE_CARD);
        if (style != null && style.hasData()) profCard.addView(RamblerUiFactory.text(act, style.registerSummary(), 12.5f, pal.accent, true), RamblerUiFactory.matchWrap(act, 0, 6));
        int phraseCount = (style != null && style.promotedPhrases != null) ? style.promotedPhrases.size() : 0;
        String reg = style != null && style.hasData() ? ("formal".equals(style.dominantRegister) ? "Formal (\u0986\u09AA\u09A8\u09BF)"
                : ("casual_tumi".equals(style.dominantRegister) ? "Casual (\u09A4\u09C1\u09AE\u09BF)" : ("casual_tui".equals(style.dominantRegister) ? "Casual (\u09A4\u09C1\u0987)" : "Balanced"))) : "No data yet (Balanced)";
        String[][] metrics = {
                {"Preferred register", reg},
                {"Avg words/sentence", (style != null && style.hasData()) ? String.format(Locale.US, "%.1f words/sentence (%d samples)", style.avgWordsPerSentence, style.sampleCount) : "0 samples"},
                {"Ending punctuation", style != null ? ("\u0964 Dari: " + style.dariCount + " \u00B7 . Period: " + style.periodCount + " \u00B7 Bare: " + style.bareCount) : "No punctuation stats yet"},
                {"Script mix", style != null ? ("Pure Bangla: " + style.pureBnCount + " \u00B7 Mixed: " + style.mixedCount + " \u00B7 Digits (\u09E6-\u09EF/0-9): " + style.bnDigitCount + "/" + style.asciiDigitCount) : "No script mix stats yet"},
                {"Promoted phrases count", phraseCount + " promoted phrase" + (phraseCount == 1 ? "" : "s")}
        };
        for (String[] m : metrics) {
            LinearLayout r = RamblerUiFactory.rowCenter(act); r.setMinimumHeight(RamblerUiFactory.dp(act, 32));
            r.addView(RamblerUiFactory.text(act, m[0], 13f, pal.secondary, false), RamblerUiFactory.weight1(act, 0, 8));
            r.addView(RamblerUiFactory.text(act, m[1], 13f, pal.primary, true), RamblerUiFactory.wrap());
            profCard.addView(r, RamblerUiFactory.matchWrap(act, 0, 4));
        }
        LinearLayout actionRow = RamblerUiFactory.rowCenter(act);
        actionRow.addView(profileBtn(act, pal, "View & remove phrases", TAG_VIEW_PHRASES_BTN, "View and remove learned phrases", () -> showPhrasesDialog(act, onRefresh)), RamblerUiFactory.weight1(act, 0, 4));
        actionRow.addView(profileBtn(act, pal, "Reset writing profile", TAG_RESET_PROFILE_BTN, "Reset personal writing profile", () -> showResetConfirmDialog(act, onRefresh)), RamblerUiFactory.weight1(act, 4, 0));
        profCard.addView(actionRow, RamblerUiFactory.matchWrap(act, 8, 0));
        container.addView(profCard, RamblerUiFactory.matchWrap(act, 0, 10));
    }

    private static TextView profileBtn(RamblerEnhancementsActivity act, RamblerWaveformDialogs.Palette pal, String l, String tag, String desc, Runnable onClick) {
        TextView b = RamblerUiFactory.chipButton(act, l, pal, false, 10, pal.surface, 10, 10);
        b.setTag(tag); b.setContentDescription(desc); b.setOnClickListener(v -> onClick.run()); return b;
    }

    private static void showRewriteModePicker(RamblerEnhancementsActivity act, String curMode, Runnable onRefresh) {
        String[] labels = new String[REWRITE_MODES.length];
        for (int i = 0; i < REWRITE_MODES.length; i++) labels[i] = RamblerBanglaRewriteEngine.displayModeLabel(REWRITE_MODES[i]);
        RamblerUiFactory.showSingleChoiceDialog(act, "Default rewrite mode", labels, REWRITE_MODES, curMode,
                c -> { RamblerBanglaAiSettings.writePreferredRewriteMode(act, c); if (onRefresh != null) onRefresh.run(); });
    }

    private static void showPhrasesDialog(RamblerEnhancementsActivity act, Runnable onRefresh) {
        if (!RamblerUiFactory.isUsable(act)) return;
        RamblerWaveformDialogs.Palette pal = RamblerUiFactory.palette(act);
        LinearLayout listBox = RamblerUiFactory.col(act, 16, 8, 16, 8);
        Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            listBox.removeAllViews();
            RamblerWritingStyleStore.StyleSnapshot fresh = RamblerWritingStyleStore.snapshot(act);
            List<RamblerWritingStyleStore.PhraseEntry> phrases = fresh != null ? fresh.promotedPhrases : null;
            if (phrases == null || phrases.isEmpty()) {
                listBox.addView(RamblerUiFactory.emptyMessage(act, "No promoted phrases learned yet (phrases promote after 3 repeated uses).", pal)); return;
            }
            for (RamblerWritingStyleStore.PhraseEntry e : phrases) {
                if (e == null || e.phrase == null || e.phrase.isEmpty()) continue;
                LinearLayout row = RamblerUiFactory.setMinTouch(RamblerUiFactory.rowCenter(act, 8, 4, 8, 4), act, false);
                row.setBackground(RamblerUiFactory.subTileBackground(act, pal));
                LinearLayout tc = RamblerUiFactory.col(act);
                tc.addView(RamblerUiFactory.text(act, e.phrase, 14f, pal.primary, true));
                tc.addView(RamblerUiFactory.text(act, "Used " + e.count + " time(s)", 11.5f, pal.secondary, false));
                row.addView(tc, RamblerUiFactory.weight1(act, 0, 8));
                TextView rem = RamblerUiFactory.linkAction(act, "Remove", 13f, pal.accent, 10, 8, 10, 8, () -> {
                    RamblerWritingStyleStore.removePromotedPhrase(act, e.phrase);
                    Toast.makeText(act, "Removed \"" + e.phrase + "\".", Toast.LENGTH_SHORT).show();
                    rebuild[0].run(); if (onRefresh != null) onRefresh.run();
                });
                rem.setContentDescription("Remove phrase " + e.phrase); row.addView(rem);
                listBox.addView(row, RamblerUiFactory.matchWrap(act, 0, 6));
            }
        };
        rebuild[0].run();
        RamblerUiFactory.showContentDialog(act, "Learned phrases", RamblerUiFactory.wrapScroll(act, listBox), null, null, "Close");
    }

    private static void showResetConfirmDialog(RamblerEnhancementsActivity act, Runnable onRefresh) {
        if (!RamblerUiFactory.isUsable(act)) return;
        RamblerUiFactory.showConfirm(act, "Reset writing profile?",
                "Clears all locally learned writing register stats, punctuation tendencies, and promoted phrases. Your feature toggles stay unchanged.", "Reset",
                () -> { RamblerWritingStyleStore.resetAll(act); Toast.makeText(act, "Writing profile reset.", Toast.LENGTH_SHORT).show(); if (onRefresh != null) onRefresh.run(); });
    }

    private static void addToggle(Context ctx, LinearLayout c, String t, String s, boolean checked, java.util.function.Consumer<Boolean> onToggle) {
        applyTouchA11y(ctx, RamblerUiFactory.addToggleRow(ctx, c, t, null, s, checked, onToggle), t + ". " + s);
    }
    private static void applyTouchA11y(Context ctx, View v, String desc) {
        if (v == null) return; v.setMinimumHeight(RamblerUiFactory.dp(ctx, 48)); if (desc != null && !desc.isEmpty()) v.setContentDescription(desc);
    }
    private static void notifyToolbar(RamblerEnhancementsActivity act, Runnable onRefresh) {
        RamblerToolbarAccessPoint.refreshRegisteredControllers(act);
        try { Class.forName("dev.jason.gboardpatches.extension.secondtoolbar.GboardSecondToolbarRuntime").getMethod("requestLiveRefresh").invoke(null); } catch (Throwable ignored) {}
        if (onRefresh != null) onRefresh.run();
    }
}
