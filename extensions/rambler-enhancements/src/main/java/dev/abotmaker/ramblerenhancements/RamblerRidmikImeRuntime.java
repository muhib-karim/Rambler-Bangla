/*
 * Rambler Bangla - LatinIme / IImeDelegate bridge for Avro Phonetic & Ridmik fixed Bangla layouts.
 *
 * Hooks com.google.android.apps.inputmethod.libs.latin5.LatinIme so Gboard handles
 * key sounds, haptics, popups, Shift/Caps Lock, ?১২৩/Emoji/Clipboard, Spacebar swipe,
 * and Voice Orb natively while Avro/Fixed composing stays fast, deterministic, and fail-closed.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerScriptFix;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Runtime engine bridged onto {@code LatinIme} for Avro, Probhat, Jatiya (2018), and Jatiya. */
public final class RamblerRidmikImeRuntime {
    private static final String TYPE_PRIME = "prime";
    private static final int KEYCODE_DEL = KeyEvent.KEYCODE_DEL;
    private static final int KEYCODE_SPACE = KeyEvent.KEYCODE_SPACE;
    private static final int KEYCODE_ENTER = KeyEvent.KEYCODE_ENTER;
    private static final int MAX_COMPOSING_LEN = 48;

    static final class RidmikCandidateTag {
        final String romanKey;
        final String commitText;
        final boolean isRawEnglish;
        final boolean isAvro;

        RidmikCandidateTag(String romanKey, String commitText, boolean isRawEnglish, boolean isAvro) {
            this.romanKey = romanKey;
            this.commitText = commitText;
            this.isRawEnglish = isRawEnglish;
            this.isAvro = isAvro;
        }
    }

    private static final class Handles {
        final Class<?> imeClass;
        final Field ctxField, delegateField, imeDefField, editorInfoField;
        final Field imeDefGroupField, kbdGroupVariantField;
        final Method setComposing, commitText, finishComposing, textCandidatesUpdated, appendCandidates;
        final Method beforeCursor, replaceText;
        final Class<?> candidateClass, builderClass;
        final Constructor<?> builderCtor;
        final Field bText, bDesc, bDeletable, bRank, bPos, bData, bRenderStyle;
        final Method bBuild;

        Handles(Object ime) throws Exception {
            imeClass = ime.getClass();
            ctxField = findField(imeClass, RamblerDynamicConfig.RIDMIK_IME_CONTEXT_FIELD);
            delegateField = findField(imeClass, RamblerDynamicConfig.RIDMIK_IME_DELEGATE_FIELD);
            imeDefField = findField(imeClass, RamblerDynamicConfig.RIDMIK_IME_DEF_FIELD);
            editorInfoField = findField(imeClass, RamblerDynamicConfig.RIDMIK_IME_EDITOR_INFO_FIELD);
            Class<?> imeDefCls = imeDefField.getType();
            imeDefGroupField = findField(imeDefCls, RamblerDynamicConfig.RIDMIK_IMEDEF_GROUP_FIELD);
            Class<?> grpCls = imeDefGroupField.getType();
            kbdGroupVariantField = findField(grpCls, RamblerDynamicConfig.RIDMIK_KBDGROUP_VARIANT_FIELD);
            Object delegate = delegateField.get(ime);
            Class<?> delCls = delegate != null ? delegate.getClass() : null;
            ClassLoader cl = imeClass.getClassLoader();
            candidateClass = Class.forName(RamblerDynamicConfig.AT_MENTION_CANDIDATE_CLASS, false, cl);
            builderClass = Class.forName(RamblerDynamicConfig.AT_MENTION_CANDIDATE_BUILDER_CLASS, false, cl);
            builderCtor = builderClass.getConstructor();
            bText = builderClass.getField("a");
            bDesc = builderClass.getField("c");
            bDeletable = builderClass.getField("f");
            bRank = builderClass.getField("k");
            bPos = builderClass.getField("l");
            bData = builderClass.getField("m");
            bRenderStyle = builderClass.getField("w");
            bBuild = builderClass.getMethod("a");

            setComposing = delCls != null ? findMethod(delCls, RamblerDynamicConfig.RIDMIK_DELEGATE_SET_COMPOSING_METHOD, CharSequence.class, int.class) : null;
            commitText = delCls != null ? findMethod(delCls, RamblerDynamicConfig.RIDMIK_DELEGATE_COMMIT_TEXT_METHOD, CharSequence.class, int.class) : null;
            finishComposing = delCls != null ? findMethod(delCls, RamblerDynamicConfig.RIDMIK_DELEGATE_FINISH_COMPOSING_METHOD) : null;
            textCandidatesUpdated = delCls != null ? findMethod(delCls, RamblerDynamicConfig.RIDMIK_DELEGATE_TEXT_CANDIDATES_UPDATED_METHOD, boolean.class) : null;
            appendCandidates = delCls != null ? findMethod(delCls, RamblerDynamicConfig.RIDMIK_DELEGATE_APPEND_CANDIDATES_METHOD, List.class, candidateClass, boolean.class) : null;
            beforeCursor = delCls != null ? findMethod(delCls, RamblerDynamicConfig.RIDMIK_DELEGATE_BEFORE_CURSOR_METHOD, int.class) : null;
            replaceText = delCls != null ? findMethod(delCls, RamblerDynamicConfig.RIDMIK_DELEGATE_REPLACE_TEXT_METHOD, int.class, int.class, CharSequence.class, boolean.class, boolean.class) : null;
        }
    }

    private static volatile Handles cachedHandles;
    private static volatile Field cachedKbdTypeNameField, cachedEvtActionField, cachedEvtKeyDataField, cachedKdCodeField, cachedKdDataField, cachedCandDataField;

    private static volatile boolean activelyComposing;
    private static String activeVariant = "";
    private static boolean activeIsPrime = true;
    private static boolean activeSensitive = true;
    private static boolean activeIncognito;
    private static boolean selfMutating;

    private static final StringBuilder romanBuf = new StringBuilder(32);
    private static final RamblerFixedBanglaEngine fixedEngine = new RamblerFixedBanglaEngine();
    private static List<RamblerAvroSuggester.SuggestionItem> activeCandidates = Collections.emptyList();
    private static String lastCommittedBanglaWord;
    private static boolean justInsertedDari;
    private static boolean justInsertedComma;

    private RamblerRidmikImeRuntime() {}

    /** Checked by {@code RamblerAtMentionStripRuntime} and {@code GboardSwiftKeyRuntime} to avoid double-handling. */
    public static boolean isActivelyComposing() {
        return activelyComposing;
    }

    public static void onActivate(Object ime, EditorInfo info, boolean incognito, Object keyboardType) {
        try {
            if (!RamblerDynamicConfig.FEATURE_BANGLA_RIDMIK_LAYOUTS || ime == null) {
                resetSession(false);
                return;
            }
            Handles h = ensureHandles(ime);
            if (h == null) {
                resetSession(false);
                return;
            }
            String variant = readVariant(h, ime);
            activeVariant = variant == null ? "" : variant;
            activeIsPrime = isPrimeKeyboardType(keyboardType);
            activeIncognito = incognito;
            activeSensitive = isSensitiveField(info);
            clearBuffers();
            if (RamblerFixedBanglaEngine.isRidmikVariant(activeVariant)) {
                GboardRamblerScriptFix.setActiveGboardKeyboard("bn-BD", activeVariant);
                GboardRamblerScriptFix.preloadAllEnginesQuietAsync();
            }
        } catch (Throwable ignored) {
            resetSession(false);
        }
    }

    public static void onDeactivate(Object ime) {
        try {
            if (activelyComposing && ime != null) {
                commitActiveSilently(ime);
            }
        } catch (Throwable ignored) {
        } finally {
            resetSession(false);
        }
    }

    public static void onKeyboardActivated(Object ime, Object keyboardType) {
        try {
            if (!RamblerDynamicConfig.FEATURE_BANGLA_RIDMIK_LAYOUTS || ime == null) return;
            boolean nextPrime = isPrimeKeyboardType(keyboardType);
            if (activeIsPrime && !nextPrime && activelyComposing) {
                commitActiveSilently(ime);
            }
            activeIsPrime = nextPrime;
            if (!nextPrime) {
                justInsertedDari = false;
                justInsertedComma = false;
            }
        } catch (Throwable ignored) {}
    }

    public static void onSelectionChanged(Object ime, Object reason, int oldSelStart, int oldSelEnd, int newSelStart, int newSelEnd) {
        try {
            if (!activelyComposing || selfMutating || ime == null) return;
            Handles h = ensureHandles(ime);
            Object delegate = h != null ? h.delegateField.get(ime) : null;
            clearBuffers();
            if (h != null && delegate != null && h.textCandidatesUpdated != null) {
                h.textCandidatesUpdated.invoke(delegate, Boolean.FALSE);
            }
            justInsertedDari = false;
            justInsertedComma = false;
        } catch (Throwable ignored) {}
    }

    public static void onFinishComposing(Object ime) {
        try {
            if (!activelyComposing || ime == null) return;
            commitActiveSilently(ime);
        } catch (Throwable ignored) {
            clearBuffers();
        }
    }

    /** Returns {@code true} if the event was consumed and must not reach stock {@code LatinIme}. */
    public static boolean handleEvent(Object ime, Object event) {
        try {
            if (!RamblerDynamicConfig.FEATURE_BANGLA_RIDMIK_LAYOUTS || ime == null || event == null) return false;
            if (!RamblerFixedBanglaEngine.isRidmikVariant(activeVariant) || !activeIsPrime || activeSensitive) return false;
            String action = readEventActionName(event);
            if (action == null) return false;
            boolean isPress = "PRESS".equals(action);
            boolean isLongPress = "LONG_PRESS".equals(action);
            if (!isPress && !isLongPress) return false;

            Object kd = readFirstKeyData(event);
            if (kd == null) return false;
            int code = readKeyCode(kd);
            Object rawData = readKeyDataObj(kd);
            String text = rawData instanceof CharSequence cs && cs.length() > 0 ? cs.toString() : null;

            Handles h = ensureHandles(ime);
            if (h == null) return false;
            Object delegate = h.delegateField.get(ime);
            if (delegate == null) return false;
            Context ctx = (Context) h.ctxField.get(ime);
            RamblerRidmikSettings.Config cfg = RamblerRidmikSettings.read(ctx);

            if (RamblerFixedBanglaEngine.VARIANT_AVRO.equals(activeVariant)) {
                return handleAvroEvent(h, delegate, ctx, cfg, code, text, isLongPress);
            }
            return handleFixedEvent(h, delegate, ctx, cfg, code, text, isLongPress);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Supplies Avro or Fixed-layout candidate chips directly into Gboard's suggestion strip. */
    public static boolean requestCandidates(Object ime, int maxCount, boolean autoCorrection) {
        try {
            if (!activelyComposing || activeCandidates.isEmpty() || ime == null) return false;
            Handles h = ensureHandles(ime);
            if (h == null || h.appendCandidates == null) return false;
            Object delegate = h.delegateField.get(ime);
            if (delegate == null) return false;
            boolean isAvro = RamblerFixedBanglaEngine.VARIANT_AVRO.equals(activeVariant);
            String key = isAvro ? romanBuf.toString() : fixedEngine.composingText();
            int limit = maxCount > 0 ? Math.min(maxCount, activeCandidates.size()) : activeCandidates.size();
            List<Object> nativeList = new ArrayList<>(limit);
            Object best = null;
            for (int i = 0; i < limit; i++) {
                RamblerAvroSuggester.SuggestionItem item = activeCandidates.get(i);
                RidmikCandidateTag tag = new RidmikCandidateTag(key, item.text, item.isRawEnglish, isAvro);
                Object cand = buildCandidate(h, item.text, i, tag);
                if (cand != null) {
                    nativeList.add(cand);
                    if (best == null) best = cand;
                }
            }
            if (nativeList.isEmpty()) return false;
            h.appendCandidates.invoke(delegate, nativeList, best, Boolean.FALSE);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Commits a tapped Avro or Fixed-layout candidate chip and learns the user's pick (unless incognito). */
    public static boolean selectTextCandidate(Object ime, Object candidate, boolean commit) {
        try {
            if (ime == null || candidate == null) return false;
            Handles h = ensureHandles(ime);
            if (h == null) return false;
            Field dataField = cachedCandDataField;
            if (dataField == null || dataField.getDeclaringClass() != candidate.getClass()) {
                dataField = candidate.getClass().getField("m");
                cachedCandDataField = dataField;
            }
            if (!(dataField.get(candidate) instanceof RidmikCandidateTag tag)) return false;
            Object delegate = h.delegateField.get(ime);
            if (delegate == null) return false;
            Context ctx = (Context) h.ctxField.get(ime);
            selfMutating = true;
            try {
                if (h.commitText != null) h.commitText.invoke(delegate, tag.commitText + " ", 1);
                if (h.textCandidatesUpdated != null) h.textCandidatesUpdated.invoke(delegate, Boolean.FALSE);
            } finally {
                selfMutating = false;
            }
            if (tag.isAvro && !tag.isRawEnglish && !activeIncognito && ctx != null && tag.romanKey != null && !tag.romanKey.isEmpty()) {
                RamblerRidmikSettings.recordLearnedPick(ctx, tag.romanKey, tag.commitText);
            }
            updateLastBanglaWord(tag.commitText);
            clearBuffers();
            justInsertedDari = false;
            justInsertedComma = false;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean handleAvroEvent(
            Handles h,
            Object delegate,
            Context ctx,
            RamblerRidmikSettings.Config cfg,
            int code,
            String text,
            boolean isLongPress) throws Exception {
        // Backspace pops 1 underlying Roman character while composing.
        if (code == KEYCODE_DEL && !isLongPress) {
            justInsertedDari = false;
            justInsertedComma = false;
            if (romanBuf.length() == 0) return false;
            romanBuf.deleteCharAt(romanBuf.length() - 1);
            if (romanBuf.length() == 0) {
                clearComposingUi(h, delegate);
                clearBuffers();
            } else {
                refreshAvroComposing(h, delegate, ctx, cfg);
            }
            return true;
        }

        // Space commits top candidate + space when composing; passes through when idle (swipe/double-space).
        if (code == KEYCODE_SPACE && !isLongPress) {
            justInsertedDari = false;
            justInsertedComma = false;
            if (romanBuf.length() == 0) return false;
            String top = topCandidateOr(RamblerAvroPhoneticParser.parse(romanBuf.toString(), cfg.avroBengaliDigits, cfg.avroAutoDari));
            commitAndReset(h, delegate, top + " ");
            updateLastBanglaWord(top);
            return true;
        }

        // Enter commits composing word and returns false so Gboard runs Send/Search/Newline.
        if (code == KEYCODE_ENTER && !isLongPress) {
            justInsertedDari = false;
            justInsertedComma = false;
            if (romanBuf.length() > 0) {
                String top = topCandidateOr(RamblerAvroPhoneticParser.parse(romanBuf.toString(), cfg.avroBengaliDigits, cfg.avroAutoDari));
                commitAndReset(h, delegate, top);
                updateLastBanglaWord(top);
            }
            return false;
        }

        if (text == null || text.isEmpty()) return false;

        // Long-press emits popup chars (e.g. digits/symbols): commit composing first and let popup pass through.
        if (isLongPress) {
            justInsertedDari = false;
            justInsertedComma = false;
            if (romanBuf.length() > 0) {
                String top = topCandidateOr(RamblerAvroPhoneticParser.parse(romanBuf.toString(), cfg.avroBengaliDigits, cfg.avroAutoDari));
                commitAndReset(h, delegate, top);
                updateLastBanglaWord(top);
            }
            return false;
        }

        char ch = text.length() == 1 ? text.charAt(0) : 0;

        // Period: Ridmik mobile auto-dari (. -> ।, .. -> ., literal . after digits).
        if (ch == '.' && cfg.avroAutoDari) {
            justInsertedComma = false;
            if (romanBuf.length() > 0) {
                String top = topCandidateOr(RamblerAvroPhoneticParser.parse(romanBuf.toString(), cfg.avroBengaliDigits, cfg.avroAutoDari));
                boolean endsDigit = !top.isEmpty() && isAnyDigit(top.charAt(top.length() - 1));
                String suffix = endsDigit ? "." : "\u0964";
                commitAndReset(h, delegate, top + suffix);
                updateLastBanglaWord(top);
                justInsertedDari = !endsDigit;
                return true;
            }
            CharSequence before = readBeforeCursor(h, delegate, 2);
            if (justInsertedDari && before != null && before.length() > 0 && before.charAt(before.length() - 1) == '\u0964') {
                justInsertedDari = false;
                replaceBeforeCursor(h, delegate, 1, ".");
                return true;
            }
            justInsertedDari = false;
            if (before != null && before.length() > 0 && isAnyDigit(before.charAt(before.length() - 1))) {
                return false;
            }
            commitRaw(h, delegate, "\u0964");
            justInsertedDari = true;
            return true;
        }

        // Comma: single comma commits immediately; double comma (,,) becomes Avro explicit hasanta+ZWNJ (্‌).
        if (ch == ',') {
            justInsertedDari = false;
            if (romanBuf.length() > 0) {
                String top = topCandidateOr(RamblerAvroPhoneticParser.parse(romanBuf.toString(), cfg.avroBengaliDigits, cfg.avroAutoDari));
                commitAndReset(h, delegate, top + ",");
                updateLastBanglaWord(top);
                justInsertedComma = true;
                return true;
            }
            CharSequence before = readBeforeCursor(h, delegate, 2);
            if (justInsertedComma && before != null && before.length() > 0 && before.charAt(before.length() - 1) == ',') {
                justInsertedComma = false;
                replaceBeforeCursor(h, delegate, 1, "\u09CD\u200C");
                return true;
            }
            justInsertedComma = true;
            return false;
        }

        justInsertedDari = false;
        justInsertedComma = false;

        // Composable Avro characters: ASCII letters, `, ^, :, and digits (when composing or Bengali digits ON).
        boolean isAvroChar = text.length() == 1 && (
                (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                        || ch == '`' || ch == '^' || ch == ':'
                        || (ch >= '0' && ch <= '9' && (romanBuf.length() > 0 || cfg.avroBengaliDigits)));
        if (isAvroChar && romanBuf.length() < MAX_COMPOSING_LEN) {
            romanBuf.append(ch);
            refreshAvroComposing(h, delegate, ctx, cfg);
            return true;
        }

        // Any other punctuation/symbol commits the active Avro word cleanly and lets Gboard insert the symbol.
        if (romanBuf.length() > 0) {
            String top = topCandidateOr(RamblerAvroPhoneticParser.parse(romanBuf.toString(), cfg.avroBengaliDigits, cfg.avroAutoDari));
            commitAndReset(h, delegate, top);
            updateLastBanglaWord(top);
        }
        return false;
    }

    private static boolean handleFixedEvent(
            Handles h,
            Object delegate,
            Context ctx,
            RamblerRidmikSettings.Config cfg,
            int code,
            String text,
            boolean isLongPress) throws Exception {
        if (!RamblerFixedBanglaEngine.needsEngine(activeVariant, cfg)) return false;
        if (code == KEYCODE_DEL && !isLongPress) {
            if (!fixedEngine.isComposing()) return false;
            fixedEngine.backspace();
            if (!fixedEngine.isComposing()) {
                clearComposingUi(h, delegate);
                clearBuffers();
            } else {
                refreshFixedComposing(h, delegate);
            }
            return true;
        }
        if (code == KEYCODE_SPACE && !isLongPress) {
            if (!fixedEngine.isComposing()) return false;
            String word = fixedEngine.flushAndReset(cfg);
            commitAndReset(h, delegate, word + " ");
            updateLastBanglaWord(word);
            return true;
        }
        if (code == KEYCODE_ENTER && !isLongPress) {
            if (fixedEngine.isComposing()) {
                String word = fixedEngine.flushAndReset(cfg);
                commitAndReset(h, delegate, word);
                updateLastBanglaWord(word);
            }
            return false;
        }
        if (text == null || text.isEmpty()) return false;
        if (isBengaliTypingInput(text)) {
            fixedEngine.input(text, cfg);
            refreshFixedComposing(h, delegate);
            return true;
        }
        if (fixedEngine.isComposing()) {
            String word = fixedEngine.flushAndReset(cfg);
            commitAndReset(h, delegate, word);
            updateLastBanglaWord(word);
        }
        return false;
    }

    private static void refreshAvroComposing(Handles h, Object delegate, Context ctx, RamblerRidmikSettings.Config cfg) throws Exception {
        String raw = romanBuf.toString();
        List<RamblerAvroSuggester.SuggestionItem> cands = RamblerAvroSuggester.suggest(ctx, raw, lastCommittedBanglaWord, cfg);
        activeCandidates = cands;
        activelyComposing = true;
        String preview = cfg.avroLivePreview ? (cands.isEmpty() ? raw : cands.get(0).text) : raw;
        selfMutating = true;
        try {
            if (h.setComposing != null) h.setComposing.invoke(delegate, preview, 1);
            if (h.textCandidatesUpdated != null) h.textCandidatesUpdated.invoke(delegate, Boolean.TRUE);
        } finally {
            selfMutating = false;
        }
    }

    private static void refreshFixedComposing(Handles h, Object delegate) throws Exception {
        String comp = fixedEngine.composingText();
        activeCandidates = RamblerAvroSuggester.suggestFixed(comp, lastCommittedBanglaWord, 6);
        activelyComposing = true;
        selfMutating = true;
        try {
            if (h.setComposing != null) h.setComposing.invoke(delegate, comp, 1);
            if (h.textCandidatesUpdated != null) h.textCandidatesUpdated.invoke(delegate, Boolean.TRUE);
        } finally {
            selfMutating = false;
        }
    }

    private static void commitActiveSilently(Object ime) throws Exception {
        Handles h = ensureHandles(ime);
        Object delegate = h != null ? h.delegateField.get(ime) : null;
        if (h == null || delegate == null) {
            clearBuffers();
            return;
        }
        Context ctx = (Context) h.ctxField.get(ime);
        RamblerRidmikSettings.Config cfg = RamblerRidmikSettings.read(ctx);
        String text = "";
        if (romanBuf.length() > 0) {
            text = topCandidateOr(RamblerAvroPhoneticParser.parse(romanBuf.toString(), cfg.avroBengaliDigits, cfg.avroAutoDari));
        } else if (fixedEngine.isComposing()) {
            text = fixedEngine.flushAndReset(cfg);
        }
        if (!text.isEmpty()) commitAndReset(h, delegate, text);
        else {
            clearComposingUi(h, delegate);
            clearBuffers();
        }
    }

    private static void commitAndReset(Handles h, Object delegate, String text) throws Exception {
        selfMutating = true;
        try {
            if (h.commitText != null) h.commitText.invoke(delegate, text, 1);
            if (h.textCandidatesUpdated != null) h.textCandidatesUpdated.invoke(delegate, Boolean.FALSE);
        } finally {
            selfMutating = false;
        }
        clearBuffers();
    }

    private static void commitRaw(Handles h, Object delegate, String text) throws Exception {
        selfMutating = true;
        try {
            if (h.commitText != null) h.commitText.invoke(delegate, text, 1);
        } finally {
            selfMutating = false;
        }
    }

    private static void replaceBeforeCursor(Handles h, Object delegate, int delBefore, String text) throws Exception {
        selfMutating = true;
        try {
            if (h.replaceText != null) h.replaceText.invoke(delegate, delBefore, 0, text, Boolean.FALSE, Boolean.FALSE);
        } finally {
            selfMutating = false;
        }
    }

    private static void clearComposingUi(Handles h, Object delegate) throws Exception {
        selfMutating = true;
        try {
            if (h.setComposing != null) h.setComposing.invoke(delegate, "", 1);
            if (h.finishComposing != null) h.finishComposing.invoke(delegate);
            if (h.textCandidatesUpdated != null) h.textCandidatesUpdated.invoke(delegate, Boolean.FALSE);
        } finally {
            selfMutating = false;
        }
    }

    private static CharSequence readBeforeCursor(Handles h, Object delegate, int count) {
        try {
            if (h.beforeCursor == null) return "";
            Object res = h.beforeCursor.invoke(delegate, count);
            return res instanceof CharSequence cs ? cs : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Object buildCandidate(Handles h, String text, int index, RidmikCandidateTag tag) {
        try {
            Object b = h.builderCtor.newInstance();
            h.bText.set(b, text);
            h.bDesc.set(b, text);
            h.bDeletable.setBoolean(b, false);
            h.bRank.setInt(b, index);
            h.bPos.setInt(b, index);
            h.bData.set(b, tag);
            h.bRenderStyle.setInt(b, 1);
            return h.bBuild.invoke(b);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String topCandidateOr(String fallback) {
        return !activeCandidates.isEmpty() ? activeCandidates.get(0).text : (fallback == null ? "" : fallback);
    }

    private static void updateLastBanglaWord(String word) {
        if (word == null) return;
        String t = word.trim();
        if (!t.isEmpty() && containsBengali(t)) lastCommittedBanglaWord = t;
        else if (!t.isEmpty()) lastCommittedBanglaWord = null;
    }

    private static boolean containsBengali(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return true;
        }
        return false;
    }

    private static boolean isBengaliTypingInput(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u09F3' || (c >= '\u09E6' && c <= '\u09EF')) return false;
            if ((c >= '\u0980' && c <= '\u09FF') || c == '\u200C' || c == '\u200D') continue;
            return false;
        }
        return true;
    }

    private static boolean isAnyDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= '\u09E6' && c <= '\u09EF');
    }

    static boolean isSensitiveField(EditorInfo info) {
        if (info == null) return false;
        int inputType = info.inputType;
        int cls = inputType & InputType.TYPE_MASK_CLASS;
        if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME) {
            return true;
        }
        if (cls == InputType.TYPE_CLASS_TEXT) {
            int var = inputType & InputType.TYPE_MASK_VARIATION;
            if (var == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || var == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || var == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                    || var == InputType.TYPE_TEXT_VARIATION_URI
                    || var == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    || var == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPrimeKeyboardType(Object keyboardType) {
        if (keyboardType == null) return true;
        try {
            Field f = cachedKbdTypeNameField;
            if (f == null || f.getDeclaringClass() != keyboardType.getClass()) {
                f = findField(keyboardType.getClass(), RamblerDynamicConfig.RIDMIK_KBDTYPE_NAME_FIELD);
                cachedKbdTypeNameField = f;
            }
            Object name = f.get(keyboardType);
            return name == null || TYPE_PRIME.equals(name.toString().toLowerCase(Locale.US));
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static String readVariant(Handles h, Object ime) {
        try {
            Object imeDef = h.imeDefField.get(ime);
            if (imeDef == null) return "";
            Object group = h.imeDefGroupField.get(imeDef);
            if (group == null) return "";
            Object v = h.kbdGroupVariantField.get(group);
            return v instanceof String s ? s : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readEventActionName(Object event) throws Exception {
        Field f = cachedEvtActionField;
        if (f == null || f.getDeclaringClass() != event.getClass()) {
            f = findField(event.getClass(), RamblerDynamicConfig.SPACEBAR_LP_EVENT_ACTION_FIELD);
            cachedEvtActionField = f;
        }
        Object action = f.get(event);
        return action instanceof Enum<?> en ? en.name() : (action != null ? action.toString() : null);
    }

    private static Object readFirstKeyData(Object event) throws Exception {
        Field f = cachedEvtKeyDataField;
        if (f == null || f.getDeclaringClass() != event.getClass()) {
            f = findField(event.getClass(), RamblerDynamicConfig.OFFLINE_EVENT_KEYDATA_FIELD);
            cachedEvtKeyDataField = f;
        }
        Object arr = f.get(event);
        if (arr == null || !arr.getClass().isArray() || Array.getLength(arr) == 0) return null;
        return Array.get(arr, 0);
    }

    private static int readKeyCode(Object kd) throws Exception {
        Field f = cachedKdCodeField;
        if (f == null || f.getDeclaringClass() != kd.getClass()) {
            f = findField(kd.getClass(), RamblerDynamicConfig.OFFLINE_KEYDATA_CODE_FIELD);
            cachedKdCodeField = f;
        }
        return f.getInt(kd);
    }

    private static Object readKeyDataObj(Object kd) throws Exception {
        Field f = cachedKdDataField;
        if (f == null || f.getDeclaringClass() != kd.getClass()) {
            f = findField(kd.getClass(), RamblerDynamicConfig.SPACEBAR_LP_KEYDATA_DATA_FIELD);
            cachedKdDataField = f;
        }
        return f.get(kd);
    }

    private static Handles ensureHandles(Object ime) {
        Handles h = cachedHandles;
        if (h != null && h.imeClass == ime.getClass() && h.setComposing != null) return h;
        synchronized (RamblerRidmikImeRuntime.class) {
            if (cachedHandles != null && cachedHandles.imeClass == ime.getClass() && cachedHandles.setComposing != null) {
                return cachedHandles;
            }
            try {
                Handles built = new Handles(ime);
                cachedHandles = built;
                return built;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException("Field " + name + " missing on " + cls.getName());
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    private static void clearBuffers() {
        romanBuf.setLength(0);
        fixedEngine.reset();
        activeCandidates = Collections.emptyList();
        activelyComposing = false;
    }

    private static void resetSession(boolean keepVariant) {
        clearBuffers();
        if (!keepVariant) activeVariant = "";
        activeIsPrime = true;
        activeSensitive = true;
        activeIncognito = false;
        selfMutating = false;
        justInsertedDari = false;
        justInsertedComma = false;
        lastCommittedBanglaWord = null;
    }

    static void resetForTesting() {
        resetSession(false);
        cachedHandles = null;
        cachedKbdTypeNameField = cachedEvtActionField = cachedEvtKeyDataField = cachedKdCodeField = cachedKdDataField = cachedCandDataField = null;
        RamblerRidmikSettings.resetForTesting();
    }
}
