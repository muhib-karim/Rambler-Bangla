/*
 * Rambler Bangla - Avro Phonetic candidate ranking & suggestion generator.
 *
 * Combines learned user picks, OpenBangla GPL-3.0 autocorrect shortcuts, deterministic
 * OmicronLab Avro Phonetic output, the 150k Bangla lexicon / LM / phonetic decoder,
 * and an optional 1-tap raw English/Latin chip.
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerBanglaLM;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerBanglaLexicon;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerPhoneticDecoder;
import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerScriptFix;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Produces ranked candidate chips for live Avro Phonetic composing. */
public final class RamblerAvroSuggester {
    private static final int MAX_BANGLA_CANDIDATES = 7;

    public static final class SuggestionItem {
        public final String text;
        public final boolean isRawEnglish;
        public final boolean isExactAvro;

        public SuggestionItem(String text, boolean isRawEnglish, boolean isExactAvro) {
            this.text = text;
            this.isRawEnglish = isRawEnglish;
            this.isExactAvro = isExactAvro;
        }
    }

    private RamblerAvroSuggester() {}

    /**
     * Generates ranked candidates for the active Avro Roman buffer.
     *
     * @param ctx application/IME context (may be {@code null} in pure JVM tests)
     * @param rawRoman exact typed ASCII buffer (case preserved)
     * @param prevBn previous committed Bengali word for bigram ranking (may be {@code null})
     * @param cfg live Ridmik settings snapshot
     */
    public static List<SuggestionItem> suggest(
            Context ctx,
            String rawRoman,
            String prevBn,
            RamblerRidmikSettings.Config cfg) {
        List<SuggestionItem> out = new ArrayList<>(8);
        if (rawRoman == null || rawRoman.isEmpty()) return out;
        RamblerRidmikSettings.Config c = cfg != null ? cfg : RamblerRidmikSettings.Config.defaults();

        String exactAvro = toNfc(RamblerAvroPhoneticParser.parse(rawRoman, c.avroBengaliDigits, c.avroAutoDari));
        if (exactAvro == null || exactAvro.isEmpty()) exactAvro = rawRoman;
        boolean showRaw = c.avroEnglishChip && !rawRoman.equals(exactAvro);

        if (!c.avroSmartSuggestions) {
            out.add(new SuggestionItem(exactAvro, false, true));
            if (showRaw) out.add(new SuggestionItem(rawRoman, true, false));
            return out;
        }

        String lower = rawRoman.toLowerCase(Locale.US);
        boolean alphaOnly = isAsciiAlpha(lower);
        Set<String> seen = new LinkedHashSet<>();

        // 1. User's learned pick for this exact Roman token.
        String learned = ctx != null ? toNfc(RamblerRidmikSettings.getLearnedPick(ctx, rawRoman)) : null;
        if (learned != null && !learned.isEmpty() && !learned.equals(rawRoman) && seen.add(learned)) {
            out.add(new SuggestionItem(learned, false, learned.equals(exactAvro)));
        }

        // 2. OpenBangla curated autocorrect (e.g., shortcuts or refined phonetic spellings)
        //    vs exact deterministic Avro output (always guaranteed in top 2 slots).
        String autoCorr = alphaOnly || rawRoman.indexOf('^') >= 0 || rawRoman.indexOf(':') >= 0 || rawRoman.indexOf('`') >= 0
                ? toNfc(RamblerAvroAutoCorrect.lookupBangla(rawRoman))
                : null;
        boolean exactValid = GboardRamblerBanglaLexicon.isValid(exactAvro);
        if (autoCorr != null && !autoCorr.equals(exactAvro)) {
            if (exactValid && seen.add(exactAvro)) {
                out.add(new SuggestionItem(exactAvro, false, true));
                if (seen.add(autoCorr)) out.add(new SuggestionItem(autoCorr, false, false));
            } else {
                if (seen.add(autoCorr)) out.add(new SuggestionItem(autoCorr, false, false));
                if (seen.add(exactAvro)) out.add(new SuggestionItem(exactAvro, false, true));
            }
        } else {
            if (seen.add(exactAvro)) out.add(new SuggestionItem(exactAvro, false, true));
        }

        // Check whether this looks like a real English word not matching a valid Bangla word,
        // so English chips like "update", "WhatsApp", "Android" sit in slot 2 for effortless 1-tap commit.
        boolean promoteEnglish = showRaw && alphaOnly && lower.length() >= 3
                && !exactValid && autoCorr == null
                && safeIsEnglishWord(lower);
        if (promoteEnglish) {
            out.add(new SuggestionItem(rawRoman, true, false));
            seen.add(rawRoman);
        }

        // 3. Dictionary-backed phonetic decoder alternative (handles colloquial spellings without Shift).
        if (alphaOnly && lower.length() >= 2 && countBangla(out) < MAX_BANGLA_CANDIDATES) {
            String decoded = toNfc(safePhoneticDecode(lower, prevBn));
            if (decoded != null && !decoded.isEmpty() && seen.add(decoded)) {
                out.add(new SuggestionItem(decoded, false, decoded.equals(exactAvro)));
            }
        }

        // 4. Context-aware LM completions / next-word matches starting with exactAvro.
        if (exactAvro.length() >= 2 && countBangla(out) < MAX_BANGLA_CANDIDATES && GboardRamblerBanglaLM.isLoaded()) {
            try {
                List<String> preds = GboardRamblerBanglaLM.predictNextWords(null, toNfc(prevBn), exactAvro, 4);
                if (preds != null) {
                    for (String p : preds) {
                        if (countBangla(out) >= MAX_BANGLA_CANDIDATES) break;
                        String normP = toNfc(p);
                        if (normP != null && !normP.isEmpty() && seen.add(normP)) {
                            out.add(new SuggestionItem(normP, false, normP.equals(exactAvro)));
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 5. Fallback raw English/Latin 1-tap chip.
        if (showRaw && !promoteEnglish && seen.add(rawRoman)) {
            out.add(new SuggestionItem(rawRoman, true, false));
        }
        return out;
    }

    /** Generates dictionary prefix completions for fixed layouts (Probhat / Jatiya 2018 / Jatiya). */
    public static List<SuggestionItem> suggestFixed(String composingBangla, String prevBn, int maxResults) {
        List<SuggestionItem> out = new ArrayList<>(Math.max(1, maxResults));
        if (composingBangla == null || composingBangla.isEmpty()) return out;
        String normComp = toNfc(composingBangla);
        Set<String> seen = new LinkedHashSet<>();
        seen.add(normComp);
        out.add(new SuggestionItem(normComp, false, true));
        if (normComp.length() >= 2 && GboardRamblerBanglaLM.isLoaded()) {
            try {
                List<String> preds = GboardRamblerBanglaLM.predictNextWords(null, toNfc(prevBn), normComp, Math.max(2, maxResults - 1));
                if (preds != null) {
                    for (String p : preds) {
                        if (out.size() >= maxResults) break;
                        String normP = toNfc(p);
                        if (normP != null && !normP.isEmpty() && seen.add(normP)) {
                            out.add(new SuggestionItem(normP, false, false));
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return out;
    }

    /** Zero-allocation fast path normalizing precomposed Bengali nukta letters to NFC decomposed form. */
    static String toNfc(String s) {
        if (s == null || s.isEmpty()) return s;
        StringBuilder sb = null;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            char base = switch (ch) {
                case '\u09DC' -> '\u09A1';
                case '\u09DD' -> '\u09A2';
                case '\u09DF' -> '\u09AF';
                default -> 0;
            };
            if (base != 0) {
                if (sb == null) {
                    sb = new StringBuilder(s.length() + 2);
                    sb.append(s, 0, i);
                }
                sb.append(base).append('\u09BC');
            } else if (sb != null) {
                sb.append(ch);
            }
        }
        return sb == null ? s : sb.toString();
    }

    private static int countBangla(List<SuggestionItem> list) {
        int n = 0;
        for (SuggestionItem it : list) if (!it.isRawEnglish) n++;
        return n;
    }

    private static String safePhoneticDecode(String lower, String prevBn) {
        try {
            return GboardRamblerPhoneticDecoder.decode(lower, prevBn, null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean safeIsEnglishWord(String lower) {
        try {
            return GboardRamblerScriptFix.isEnglishWord(lower);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isAsciiAlpha(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 'a' || c > 'z') return false;
        }
        return true;
    }
}
