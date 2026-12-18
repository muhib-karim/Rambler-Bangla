/*
 * Deterministic spoken number normalization (Anomaly Hex SpokenNumbers.kt MIT parity + Bangla ITN).
 *
 * Copyright (c) 2026 Christopher Langton (Anomaly Hex, MIT License)
 * Adapted & extended with Bengali ITN/percentages for Rambler Bangla (GNU GPL v3.0).
 * See LICENSE, ATTRIBUTION.md, and THIRD-PARTY-NOTICES.md.
 */
package dev.abotmaker.ramblerenhancements;

import com.akshaykadam.pixelboard.extension.rambler.GboardRamblerBanglaITN;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Port of Anomaly Hex {@code SpokenNumbers.kt} (hundreds/thousands/millions, decimals, percentages,
 * years, clock times, money, ranges, ordinals in dates, digit runs, negative numbers, and name/prose
 * guards) combined with Bengali spoken percentages and {@link GboardRamblerBanglaITN}.
 */
public final class HexSpokenNumbers {
    private static final Set<String> SENTENCE_ENDS = Set.of(".", "!", "?", "\u2026", ":");
    private static final Set<String> MONTHS = Set.of(
            "january", "february", "march", "april", "may", "june",
            "july", "august", "september", "october", "november", "december");
    private static final Set<String> UNITS = Set.of(
            "k", "km", "kg", "mph", "kph", "gb", "mb", "tb", "kb", "lb", "lbs", "oz", "ml", "mg",
            "cm", "mm", "ft", "mile", "foot", "inch", "kilo", "kilogram", "gram", "pound", "ounce",
            "degree", "liter", "litre", "gallon", "meter", "metre", "kilometer", "kilometre");
    private static final Set<String> ONE_UNITS = Set.of(
            "km", "kg", "mph", "gb", "mb", "tb", "kb", "lb", "oz", "mile", "inch", "kilo",
            "kilogram", "gram", "pound", "ounce", "degree", "liter", "litre", "gallon",
            "meter", "metre", "kilometer", "kilometre");
    private static final Set<String> IRREGULAR_PLURALS = Set.of(
            "people", "children", "men", "women", "feet", "teeth", "mice", "geese", "cattle");
    private static final Set<String> BRIDGES = Set.of(
            "more", "other", "extra", "new", "old", "big", "small", "little", "different",
            "separate", "additional", "whole", "full", "main", "quick", "short", "long", "free",
            "good", "great", "bad", "major", "minor", "key", "young", "large", "huge", "tiny");
    private static final Set<String> NOT_PLURAL = Set.of(
            "this", "his", "hers", "its", "yes", "less", "unless", "perhaps", "always", "towards",
            "besides", "whereas", "across", "plus", "minus", "thus", "was", "has", "does", "goes",
            "gets", "says", "seems", "means", "makes", "equals", "times", "ours", "yours",
            "theirs", "sometimes", "lets", "afterwards", "nowadays", "looks", "sounds", "needs",
            "wants", "takes", "comes", "works", "feels", "stays", "becomes", "remains", "keeps",
            "tells", "gives", "knows", "thinks");
    private static final Set<String> FRACTIONS = Set.of(
            "half", "halves", "third", "thirds", "quarter", "quarters", "fourths", "fifths",
            "sixths", "sevenths", "eighths", "ninths", "tenths");
    private static final Set<String> DECADES = Set.of(
            "twenties", "thirties", "forties", "fifties", "sixties", "seventies", "eighties",
            "nineties", "hundreds", "thousands", "millions", "billions", "dozen", "dozens");
    private static final Set<String> POINT_GUARD_WORDS = Set.of(
            "at", "some", "that", "this", "any", "the", "one", "a");
    private static final Set<String> ARITHMETIC_OPS = Set.of(
            "minus", "plus", "times", "over", "equals");
    private static final Set<String> ARITHMETIC_RESULT_VERBS = Set.of("is", "equals", "makes");
    private static final Set<String> POSSESSIVES = Set.of(
            "my", "your", "his", "her", "our", "their");
    private static final Set<String> RANGE_LINKS = Set.of("to", "through", "or", "past");

    private static final Map<String, Long> DIGIT_WORDS = Map.of(
            "zero", 0L, "one", 1L, "two", 2L, "three", 3L, "four", 4L,
            "five", 5L, "six", 6L, "seven", 7L, "eight", 8L, "nine", 9L);
    private static final Map<String, Long> TEEN_WORDS = Map.of(
            "ten", 10L, "eleven", 11L, "twelve", 12L, "thirteen", 13L, "fourteen", 14L,
            "fifteen", 15L, "sixteen", 16L, "seventeen", 17L, "eighteen", 18L, "nineteen", 19L);
    private static final Map<String, Long> TENS_WORDS = Map.of(
            "twenty", 20L, "thirty", 30L, "forty", 40L, "fifty", 50L,
            "sixty", 60L, "seventy", 70L, "eighty", 80L, "ninety", 90L);
    private static final Map<String, Long> BIG_WORDS = Map.of(
            "thousand", 1_000L, "million", 1_000_000L,
            "billion", 1_000_000_000L, "trillion", 1_000_000_000_000L);
    private static final Map<String, Long> ORDINALS = buildOrdinals();

    private static final Pattern DIGIT_PERCENT_PATTERN = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}])(\\d+|[\\u09E6-\\u09EF]+)\\s*(?:percent|শতাংশ)(?![\\p{L}\\p{N}\\u0980-\\u09FF])");
    private static final Pattern BN_WORD_PERCENT_PATTERN = Pattern.compile(
            "(?u)(?<![\\u0980-\\u09FF])([\\u0980-\\u09FF]+)\\s+(শতাংশ|পার্সেন্ট|পারসেন্ট)(?![\\u0980-\\u09FF])");
    private static final Map<String, Integer> BN_PERCENT_WORDS = buildBnPercentWords();

    private HexSpokenNumbers() {}

    public static String digits(String text) {
        return digits(text, Collections.emptyList(), false);
    }

    public static String digits(String text, List<String> protectedTerms) {
        return digits(text, protectedTerms, false);
    }

    public static String digits(String text, List<String> protectedTerms, boolean bengaliDigits) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        String out = digitsEnglish(text, protectedTerms, bengaliDigits);
        out = applyDigitPercentNormalization(out, bengaliDigits);
        if (containsBengali(out)) {
            out = applyBengaliWordPercentages(out, bengaliDigits);
            out = GboardRamblerBanglaITN.normalize(out, bengaliDigits);
        }
        return out;
    }

    private static String digitsEnglish(
            String text, List<String> protectedTerms, boolean bengaliDigits) {
        List<Token> tokens = protect(tokenize(text), protectedTerms);
        boolean anyCandidate = false;
        for (Token t : tokens) {
            if (isNumberish(t) || isOrdinal(t.word)) {
                anyCandidate = true;
                break;
            }
        }
        if (!anyCandidate) return text;

        List<Change> edits = new ArrayList<>();
        int index = 0;
        while (index < tokens.size()) {
            Outcome outcome = match(tokens, index);
            if (outcome.kind == Outcome.Kind.EDIT) {
                String replacement = bengaliDigits ? toBengaliDigits(outcome.text) : outcome.text;
                edits.add(new Change(tokens.get(outcome.first).start, tokens.get(outcome.last).end, replacement));
                index = outcome.last + 1;
            } else if (outcome.kind == Outcome.Kind.SKIP) {
                index = Math.max(outcome.last, index) + 1;
            } else {
                index++;
            }
        }
        if (edits.isEmpty()) return text;

        StringBuilder result = new StringBuilder(text.length());
        int cursor = 0;
        for (Change edit : edits) {
            result.append(text, cursor, edit.start).append(edit.text);
            cursor = edit.end;
        }
        result.append(text, cursor, text.length());
        return result.toString();
    }

    private static String applyDigitPercentNormalization(String text, boolean bengaliDigits) {
        if (!text.contains("শতাংশ") && !text.toLowerCase(Locale.ROOT).contains("percent")) {
            return text;
        }
        Matcher m = DIGIT_PERCENT_PATTERN.matcher(text);
        StringBuilder sb = null;
        int last = 0;
        while (m.find()) {
            String full = m.group(0);
            boolean isBnPercent = full.contains("শতাংশ");
            if (!bengaliDigits && !isBnPercent) {
                continue;
            }
            if (sb == null) sb = new StringBuilder(text.length());
            String num = m.group(1);
            String formatted = bengaliDigits ? toBengaliDigits(num) : toAsciiDigits(num);
            sb.append(text, last, m.start()).append(formatted).append('%');
            last = m.end();
        }
        return sb == null ? text : sb.append(text, last, text.length()).toString();
    }

    private static String applyBengaliWordPercentages(String text, boolean bengaliDigits) {
        if (!text.contains("শতাংশ") && !text.contains("পার্সেন্ট") && !text.contains("পারসেন্ট")) {
            return text;
        }
        Matcher m = BN_WORD_PERCENT_PATTERN.matcher(text);
        StringBuilder sb = null;
        int last = 0;
        while (m.find()) {
            String word = m.group(1);
            Integer value = BN_PERCENT_WORDS.get(word);
            if (value == null) continue;
            // Guard "এক শতাংশ" ("one decimal of land") in Bangladeshi Bengali prose.
            if (value < 2 && "শতাংশ".equals(m.group(2))) continue;
            if (sb == null) sb = new StringBuilder(text.length());
            String num = Integer.toString(value);
            sb.append(text, last, m.start())
                    .append(bengaliDigits ? toBengaliDigits(num) : num)
                    .append('%');
            last = m.end();
        }
        return sb == null ? text : sb.append(text, last, text.length()).toString();
    }

    // -------------------------------------------------------------------------
    // Tokenization & protection
    // -------------------------------------------------------------------------

    private static final class Change {
        final int start;
        final int end;
        final String text;

        Change(int start, int end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    private static final class Token {
        final int start;
        final int end;
        final String lead;
        final String core;
        final String trail;
        final String word;
        final boolean hasDigit;
        final boolean startsSentence;
        final boolean letters;
        boolean protectedTerm;

        Token(int start, int end, String lead, String core, String trail,
                boolean hasDigit, boolean startsSentence, boolean letters) {
            this.start = start;
            this.end = end;
            this.lead = lead;
            this.core = core;
            this.trail = trail;
            this.word = core.toLowerCase(Locale.ROOT);
            this.hasDigit = hasDigit;
            this.startsSentence = startsSentence;
            this.letters = letters;
        }

        boolean isOpen() {
            return trail.isEmpty();
        }

        boolean isCapital() {
            return !core.isEmpty() && Character.isUpperCase(core.codePointAt(0));
        }
    }

    private static int[] characters(String text) {
        BreakIterator bounds = BreakIterator.getCharacterInstance(Locale.ROOT);
        bounds.setText(text);
        List<Integer> starts = new ArrayList<>(text.length() + 1);
        int at = bounds.first();
        while (at != BreakIterator.DONE) {
            starts.add(at);
            at = bounds.next();
        }
        int[] arr = new int[starts.size()];
        for (int i = 0; i < starts.size(); i++) {
            arr[i] = starts.get(i);
        }
        return arr;
    }

    private static List<Token> tokenize(String text) {
        int[] at = characters(text);
        List<Token> tokens = new ArrayList<>();
        int previousEnd = 0;
        int c = 0;
        while (c < at.length - 1) {
            if (isSpace(text.codePointAt(at[c]))) {
                c++;
                continue;
            }
            int end = c;
            while (end < at.length - 1 && !isSpace(text.codePointAt(at[end]))) {
                end++;
            }
            int coreStart = c;
            while (coreStart < end && !isWordCharacter(text.codePointAt(at[coreStart]))) {
                coreStart++;
            }
            int coreEnd = end;
            while (coreEnd > coreStart && !isWordCharacter(text.codePointAt(at[coreEnd - 1]))) {
                coreEnd--;
            }
            Token previous = tokens.isEmpty() ? null : tokens.get(tokens.size() - 1);
            boolean hasLineBreak = false;
            for (int k = previousEnd; k < c; k++) {
                if (isLineBreak(text.codePointAt(at[k]))) {
                    hasLineBreak = true;
                    break;
                }
            }
            boolean startsSentence = previous == null || hasLineBreak
                    || (!previous.trail.isEmpty()
                            && previousEnd > 0
                            && SENTENCE_ENDS.contains(text.substring(at[previousEnd - 1], at[previousEnd])));
            boolean hasDigit = false;
            for (int k = c; k < end; k++) {
                if (isNumeral(text.codePointAt(at[k]))) {
                    hasDigit = true;
                    break;
                }
            }
            boolean allLetters = true;
            for (int k = coreStart; k < coreEnd; k++) {
                if (!Character.isAlphabetic(text.codePointAt(at[k]))) {
                    allLetters = false;
                    break;
                }
            }
            tokens.add(new Token(
                    at[c], at[end],
                    text.substring(at[c], at[coreStart]),
                    text.substring(at[coreStart], at[coreEnd]),
                    text.substring(at[coreEnd], at[end]),
                    hasDigit, startsSentence, allLetters));
            previousEnd = end;
            c = end;
        }
        return tokens;
    }

    private static boolean isSpace(int c) {
        return (c >= 0x09 && c <= 0x0D) || c == 0x20 || c == 0x85 || c == 0xA0 || c == 0x1680
                || (c >= 0x2000 && c <= 0x200A) || c == 0x2028 || c == 0x2029
                || c == 0x202F || c == 0x205F || c == 0x3000;
    }

    private static boolean isLineBreak(int c) {
        return (c >= 0x0A && c <= 0x0D) || c == 0x85 || c == 0x2028 || c == 0x2029;
    }

    private static boolean isNumeral(int c) {
        int type = Character.getType(c);
        return type == Character.DECIMAL_DIGIT_NUMBER
                || type == Character.LETTER_NUMBER
                || type == Character.OTHER_NUMBER;
    }

    private static boolean isWordCharacter(int c) {
        return Character.isAlphabetic(c) || isNumeral(c);
    }

    private static List<String> splitSubWords(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        int[] at = characters(lower);
        List<String> words = new ArrayList<>();
        int start = -1;
        for (int c = 0; c < at.length - 1; c++) {
            boolean inWord = isWordCharacter(lower.codePointAt(at[c]));
            if (inWord && start < 0) start = c;
            if (!inWord && start >= 0) {
                words.add(lower.substring(at[start], at[c]));
                start = -1;
            }
        }
        if (start >= 0) {
            words.add(lower.substring(at[start]));
        }
        return words;
    }

    private static List<Token> protect(List<Token> tokens, List<String> terms) {
        if (terms == null || terms.isEmpty() || tokens.isEmpty()) return tokens;
        List<String> flatWords = new ArrayList<>();
        List<Integer> flatTokenIndices = new ArrayList<>();
        for (int index = 0; index < tokens.size(); index++) {
            for (String w : splitSubWords(tokens.get(index).core)) {
                flatWords.add(w);
                flatTokenIndices.add(index);
            }
        }
        for (String term : terms) {
            if (term == null || term.isEmpty()) continue;
            List<String> wanted = splitSubWords(term);
            if (wanted.isEmpty() || wanted.size() > flatWords.size()) continue;
            boolean relevant = false;
            for (String w : wanted) {
                if (kind(w) != null || ORDINALS.containsKey(w) || "oh".equals(w)) {
                    relevant = true;
                    break;
                }
            }
            if (!relevant) continue;
            for (int start = 0; start <= flatWords.size() - wanted.size(); start++) {
                boolean match = true;
                for (int offset = 0; offset < wanted.size(); offset++) {
                    if (!flatWords.get(start + offset).equals(wanted.get(offset))) {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    for (int offset = 0; offset < wanted.size(); offset++) {
                        tokens.get(flatTokenIndices.get(start + offset)).protectedTerm = true;
                    }
                }
            }
        }
        return tokens;
    }

    // -------------------------------------------------------------------------
    // Number word kinds & outcomes
    // -------------------------------------------------------------------------

    private static final class Outcome {
        enum Kind { EDIT, SKIP, NONE }
        static final Outcome NONE = new Outcome(Kind.NONE, 0, 0, null);
        final Kind kind;
        final int first;
        final int last;
        final String text;

        private Outcome(Kind kind, int first, int last, String text) {
            this.kind = kind;
            this.first = first;
            this.last = last;
            this.text = text;
        }

        static Outcome edit(int first, int last, String text) {
            return new Outcome(Kind.EDIT, first, last, text);
        }

        static Outcome skip(int last) {
            return new Outcome(Kind.SKIP, 0, last, null);
        }
    }

    private static final class NumKind {
        enum Type { DIGIT, TEEN, TENS, TENS_UNIT, HUNDRED, BIG }
        final Type type;
        final long value;

        NumKind(Type type, long value) {
            this.type = type;
            this.value = value;
        }
    }

    private static List<String> hyphenParts(String word) {
        String[] raw = word.split("-", -1);
        List<String> parts = new ArrayList<>(raw.length);
        for (String p : raw) {
            if (!p.isEmpty()) parts.add(p);
        }
        return parts;
    }

    private static NumKind kind(String word) {
        Long digit = DIGIT_WORDS.get(word);
        if (digit != null) return new NumKind(NumKind.Type.DIGIT, digit);
        Long teen = TEEN_WORDS.get(word);
        if (teen != null) return new NumKind(NumKind.Type.TEEN, teen);
        Long tens = TENS_WORDS.get(word);
        if (tens != null) return new NumKind(NumKind.Type.TENS, tens);
        if ("hundred".equals(word)) return new NumKind(NumKind.Type.HUNDRED, 100L);
        Long big = BIG_WORDS.get(word);
        if (big != null) return new NumKind(NumKind.Type.BIG, big);

        List<String> parts = hyphenParts(word);
        if (parts.size() == 2) {
            Long t = TENS_WORDS.get(parts.get(0));
            Long u = DIGIT_WORDS.get(parts.get(1));
            if (t != null && u != null && u > 0) {
                return new NumKind(NumKind.Type.TENS_UNIT, t + u);
            }
        }
        return null;
    }

    private static boolean isNumberish(Token token) {
        return !token.hasDigit && !token.protectedTerm && kind(token.word) != null;
    }

    private static boolean isOrdinal(String word) {
        if (ORDINALS.containsKey(word)) return true;
        List<String> parts = hyphenParts(word);
        return parts.size() == 2
                && TENS_WORDS.containsKey(parts.get(0))
                && ORDINALS.containsKey(parts.get(1));
    }

    private static Long spokenDigit(Token token) {
        if (token.hasDigit || token.protectedTerm) return null;
        return "oh".equals(token.word) ? Long.valueOf(0L) : DIGIT_WORDS.get(token.word);
    }

    // -------------------------------------------------------------------------
    // Rule matching
    // -------------------------------------------------------------------------

    private static Outcome match(List<Token> t, int i) {
        Token token = t.get(i);
        if (token.hasDigit || token.protectedTerm) return Outcome.NONE;

        if (MONTHS.contains(token.word) && token.isOpen()
                && ((!"may".equals(token.word) && !"march".equals(token.word)) || token.isCapital())) {
            Written day = ordinal(t, i + 1);
            if (day != null) {
                return Outcome.edit(i + 1, day.end, t.get(i + 1).lead + day.text + t.get(day.end).trail);
            }
        }
        if ("the".equals(token.word) && token.isOpen()) {
            Written day = ordinal(t, i + 1);
            if (day != null && t.get(day.end).isOpen() && day.end + 2 < t.size()
                    && "of".equals(t.get(day.end + 1).word) && t.get(day.end + 1).isOpen()
                    && MONTHS.contains(t.get(day.end + 2).word)) {
                return Outcome.edit(i + 1, day.end, t.get(i + 1).lead + day.text);
            }
        }
        if (("minus".equals(token.word) || "negative".equals(token.word))
                && token.isOpen() && !followsNumber(t, i)) {
            Outcome after = number(t, i + 1, true);
            if (after.kind == Outcome.Kind.EDIT && after.first == i + 1) {
                return Outcome.edit(i, after.last, token.lead + "-" + after.text);
            }
            return Outcome.NONE;
        }
        Outcome run = digitRun(t, i);
        if (run != null) return run;
        return number(t, i, false);
    }

    private static boolean leadsScale(List<Token> t, int i) {
        return "a".equals(t.get(i).word) && t.get(i).isOpen() && i + 2 < t.size()
                && t.get(i + 1).isOpen() && !t.get(i + 1).protectedTerm && !t.get(i + 1).hasDigit
                && ("hundred".equals(t.get(i + 1).word) || "thousand".equals(t.get(i + 1).word));
    }

    private static boolean isName(List<Token> t, int i, int end) {
        if (!t.get(i).isCapital() || end + 1 >= t.size() || !t.get(end + 1).isCapital()) {
            return false;
        }
        if (t.get(i).startsSentence) {
            boolean laterCapital = false;
            if (i < end) {
                for (int k = i + 1; k <= end; k++) {
                    Token tok = t.get(k);
                    if (tok.isCapital() && !tok.core.equals(tok.core.toUpperCase(Locale.ROOT))) {
                        laterCapital = true;
                        break;
                    }
                }
            }
            if (!laterCapital) return false;
        }
        String next = t.get(end + 1).word;
        return !"i".equals(next) && !next.startsWith("i'") && !next.startsWith("i\u2019");
    }

    private static boolean followsNumber(List<Token> t, int i) {
        return i > 0 && t.get(i - 1).isOpen()
                && (t.get(i - 1).hasDigit || isNumberish(t.get(i - 1)));
    }

    private static final class Written {
        final String text;
        final int end;
        final boolean ambiguous;

        Written(String text, int end) {
            this(text, end, false);
        }

        Written(String text, int end, boolean ambiguous) {
            this.text = text;
            this.end = end;
            this.ambiguous = ambiguous;
        }
    }

    private static Written ordinal(List<Token> t, int j) {
        if (j >= t.size() || t.get(j).hasDigit || t.get(j).protectedTerm) return null;
        String word = t.get(j).word;
        Long value = null;
        int end = j;
        Long tens = TENS_WORDS.get(word);
        Long unit = (j + 1 < t.size()) ? ORDINALS.get(t.get(j + 1).word) : null;
        if (ORDINALS.containsKey(word)) {
            value = ORDINALS.get(word);
        } else if (tens != null && t.get(j).isOpen() && j + 1 < t.size()
                && !t.get(j + 1).hasDigit && !t.get(j + 1).protectedTerm
                && unit != null && unit < 10) {
            value = tens + unit;
            end = j + 1;
        } else {
            List<String> parts = hyphenParts(word);
            if (parts.size() == 2) {
                Long tensPart = TENS_WORDS.get(parts.get(0));
                Long unitPart = ORDINALS.get(parts.get(1));
                if (tensPart != null && unitPart != null && unitPart < 10) {
                    value = tensPart + unitPart;
                }
            }
        }
        if (value == null || value < 1L || value > 31L) return null;
        return new Written(value + suffix(value), end);
    }

    private static String suffix(long value) {
        long mod100 = value % 100;
        if (mod100 >= 11L && mod100 <= 13L) return "th";
        return switch ((int) (value % 10L)) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
    }

    private static Outcome digitRun(List<Token> t, int i) {
        boolean leadingOh = "oh".equals(t.get(i).word);
        if (leadingOh && (t.get(i).startsSentence || !"oh".equals(t.get(i).core) || !t.get(i).isOpen())) {
            return null;
        }
        if (!leadingOh && i > 0 && "oh".equals(t.get(i - 1).word) && t.get(i - 1).isOpen()) {
            return Outcome.skip(clusterEnd(t, i));
        }
        Long first = spokenDigit(t.get(i));
        if (first == null || followsNumber(t, i)) return null;

        List<Long> digits = new ArrayList<>();
        digits.add(first);
        List<Integer> groups = new ArrayList<>();
        int group = 1;
        int end = i;
        while (end + 1 < t.size()) {
            Long next = spokenDigit(t.get(end + 1));
            if (next == null) break;
            if (!t.get(end).isOpen() && !",".equals(t.get(end).trail)) break;
            if (!t.get(end).isOpen()) {
                groups.add(group);
                group = 0;
            }
            digits.add(next);
            group++;
            end++;
        }
        groups.add(group);
        if (digits.size() < 3) return null;
        if (leadingOh && groups.size() > 1) return null;
        if (t.get(end).isOpen() && end + 1 < t.size()) {
            if (isMeridiem(t.get(end + 1))) return null;
            if (isNumberish(t.get(end + 1)) || t.get(end + 1).hasDigit) return Outcome.skip(end);
        }
        StringBuilder joined = new StringBuilder(digits.size());
        for (Long d : digits) joined.append(d);
        if (digits.size() == 10 && (groups.equals(List.of(10)) || groups.equals(List.of(3, 3, 4)))) {
            String s = joined.toString();
            return Outcome.edit(i, end,
                    t.get(i).lead + s.substring(0, 3) + "-" + s.substring(3, 6) + "-"
                            + s.substring(6) + t.get(end).trail);
        }
        if (groups.size() != 1) return null;
        return Outcome.edit(i, end, t.get(i).lead + joined + t.get(end).trail);
    }

    private static final class Cardinal {
        final long value;
        final int end;
        final int words;
        final boolean isYear;
        final boolean hasScale;
        long bigScaleValue;
        String bigScaleWord;
        int bigScales;
        boolean ambiguous;
        Long single;

        Cardinal(long value, int end, int words, boolean isYear, boolean hasScale) {
            this.value = value;
            this.end = end;
            this.words = words;
            this.isYear = isYear;
            this.hasScale = hasScale;
        }
    }

    private enum Last { NONE, UNITS, TEEN, TENS, HUNDRED, BIG, AND }

    private static Cardinal year(List<Token> t, int i) {
        if (!t.get(i).isOpen() || i + 1 >= t.size() || t.get(i + 1).hasDigit) return null;
        long century;
        if ("nineteen".equals(t.get(i).word)) century = 19L;
        else if ("twenty".equals(t.get(i).word)) century = 20L;
        else return null;

        int j = i + 1;
        Long rest = null;
        int end = j;
        NumKind k = kind(t.get(j).word);
        if (k != null && k.type == NumKind.Type.TEEN) {
            rest = k.value;
        } else if (k != null && k.type == NumKind.Type.TENS) {
            rest = k.value;
            Long unit = nonzeroDigitAfter(t, j);
            if (unit != null) {
                rest = k.value + unit;
                end = j + 1;
            }
        } else if (k != null && k.type == NumKind.Type.TENS_UNIT) {
            rest = k.value;
        } else if ("oh".equals(t.get(j).word)) {
            Long unit = nonzeroDigitAfter(t, j);
            if (unit != null) {
                rest = unit;
                end = j + 1;
            }
        }
        if (rest == null) return null;
        return new Cardinal(century * 100L + rest, end, end - i + 1, true, false);
    }

    private static Long nonzeroDigitAfter(List<Token> t, int after) {
        if (!t.get(after).isOpen() || after + 1 >= t.size() || t.get(after + 1).hasDigit) return null;
        NumKind k = kind(t.get(after + 1).word);
        return (k != null && k.type == NumKind.Type.DIGIT && k.value > 0L) ? k.value : null;
    }

    private static Cardinal cardinal(List<Token> t, int i) {
        if (i >= t.size() || !(isNumberish(t.get(i)) || leadsScale(t, i))) return null;
        Cardinal parsed = year(t, i);
        if (parsed == null) {
            boolean fromA = leadsScale(t, i);
            long total = 0L;
            long current = fromA ? 1L : 0L;
            Last last = fromA ? Last.UNITS : Last.NONE;
            int words = fromA ? 1 : 0;
            int end = i;
            int j = fromA ? i + 1 : i;
            boolean hasScale = false;
            long lastBigValue = 0L;
            String lastBigWord = null;
            int bigScales = 0;
            boolean ambiguous = false;
            boolean zero = false;

            while (j < t.size()) {
                Token token = t.get(j);
                if (token.hasDigit) break;
                if ("and".equals(token.word) && (last == Last.HUNDRED || last == Last.BIG)
                        && token.isOpen() && j + 1 < t.size()
                        && isNumberish(t.get(j + 1)) && additive(kind(t.get(j + 1).word))) {
                    last = Last.AND;
                    j++;
                    continue;
                }
                NumKind found = kind(token.word);
                if (found == null) break;
                boolean canAdd = last == Last.NONE || last == Last.HUNDRED
                        || last == Last.BIG || last == Last.AND;
                if (found.type == NumKind.Type.DIGIT) {
                    if (found.value == 0L) {
                        if (words != 0) {
                            ambiguous = true;
                            break;
                        }
                        zero = true;
                    } else {
                        if (!canAdd && last != Last.TENS) {
                            ambiguous = true;
                            break;
                        }
                        current += found.value;
                    }
                    last = Last.UNITS;
                } else if (found.type == NumKind.Type.TEEN || found.type == NumKind.Type.TENS
                        || found.type == NumKind.Type.TENS_UNIT) {
                    if (!canAdd) {
                        ambiguous = true;
                        break;
                    }
                    current += found.value;
                    if (found.type == NumKind.Type.TENS) last = Last.TENS;
                    else if (found.type == NumKind.Type.TEEN) last = Last.TEEN;
                    else last = Last.UNITS;
                } else if (found.type == NumKind.Type.HUNDRED) {
                    if ((last != Last.UNITS && last != Last.TEEN && last != Last.TENS)
                            || current < 1L || current > 99L) {
                        ambiguous = words > 0;
                        break;
                    }
                    current *= 100L;
                    last = Last.HUNDRED;
                    hasScale = true;
                } else if (found.type == NumKind.Type.BIG) {
                    if ((last != Last.UNITS && last != Last.TEEN && last != Last.TENS && last != Last.HUNDRED)
                            || current <= 0L || (lastBigWord != null && found.value >= lastBigValue)) {
                        ambiguous = words > 0;
                        break;
                    }
                    total += current * found.value;
                    current = 0L;
                    last = Last.BIG;
                    hasScale = true;
                    lastBigValue = found.value;
                    lastBigWord = token.word;
                    bigScales++;
                }
                words++;
                end = j;
                j++;
                if (zero || !token.isOpen()) break;
            }
            if (words == 0) return null;
            if (fromA && end <= i + 1) return null;
            parsed = new Cardinal(total + current, end, words, false, hasScale);
            if (last == Last.BIG && lastBigWord != null) {
                parsed.bigScaleValue = lastBigValue;
                parsed.bigScaleWord = lastBigWord;
            }
            parsed.bigScales = bigScales;
            parsed.ambiguous = ambiguous;
            NumKind firstKind = kind(t.get(i).word);
            if (words == 1 && firstKind != null && firstKind.type == NumKind.Type.DIGIT) {
                parsed.single = firstKind.value;
            }
        }
        if (t.get(parsed.end).isOpen() && parsed.end + 1 < t.size() && isNumberish(t.get(parsed.end + 1))) {
            parsed.ambiguous = true;
        }
        if (followsNumber(t, i) && !t.get(i - 1).hasDigit) {
            parsed.ambiguous = true;
        }
        if (i >= 2 && t.get(i - 1).isOpen() && t.get(i - 2).isOpen()
                && !t.get(i - 2).hasDigit && !t.get(i - 2).protectedTerm
                && (("and".equals(t.get(i - 1).word)
                        && ("hundred".equals(t.get(i - 2).word) || BIG_WORDS.containsKey(t.get(i - 2).word)))
                        || ("point".equals(t.get(i - 1).word) && kind(t.get(i - 2).word) != null))) {
            parsed.ambiguous = true;
        }
        return parsed;
    }

    private static boolean additive(NumKind kind) {
        if (kind == null) return false;
        return (kind.type == NumKind.Type.DIGIT && kind.value > 0L)
                || kind.type == NumKind.Type.TEEN
                || kind.type == NumKind.Type.TENS
                || kind.type == NumKind.Type.TENS_UNIT;
    }

    private static int clusterEnd(List<Token> t, int i) {
        int j = i;
        while (j + 1 < t.size() && t.get(j).isOpen()
                && (isNumberish(t.get(j + 1)) || "point".equals(t.get(j + 1).word))) {
            j++;
        }
        return j;
    }

    private static String written(Cardinal number) {
        if (number.isYear) return Long.toString(number.value);
        if (number.bigScaleWord != null && number.bigScales == 1
                && number.bigScaleValue >= 1_000_000L && number.value % number.bigScaleValue == 0L) {
            return (number.value / number.bigScaleValue) + " " + number.bigScaleWord;
        }
        return grouped(number.value);
    }

    private static String grouped(long value) {
        String plain = Long.toString(value);
        if (value < 10_000L) return plain;
        StringBuilder out = new StringBuilder(plain.length() + plain.length() / 3);
        int len = plain.length();
        for (int idx = 0; idx < len; idx++) {
            if (idx > 0 && (len - idx) % 3 == 0) out.append(',');
            out.append(plain.charAt(idx));
        }
        return out.toString();
    }

    private static Written decimal(List<Token> t, Cardinal number, int i) {
        if (number.isYear || number.bigScaleWord != null || !t.get(number.end).isOpen()
                || number.end + 2 >= t.size() || !"point".equals(t.get(number.end + 1).word)
                || !t.get(number.end + 1).isOpen() || t.get(number.end + 1).hasDigit) {
            return null;
        }
        if (number.value == 1L && number.words == 1 && i > 0
                && POINT_GUARD_WORDS.contains(t.get(i - 1).word)) {
            return null;
        }
        StringBuilder text = new StringBuilder(Long.toString(number.value));
        int end = number.end;
        int points = 0;
        int j = number.end + 1;
        while (j + 1 < t.size() && t.get(end).isOpen()
                && "point".equals(t.get(j).word) && t.get(j).isOpen() && !t.get(j).hasDigit) {
            StringBuilder digits = new StringBuilder();
            int k = j + 1;
            Written pair = twoDigits(t, k);
            if (pair != null) {
                digits.append(pair.text);
                end = pair.end;
                k = pair.end + 1;
            } else {
                while (k < t.size()) {
                    Long digit = spokenDigit(t.get(k));
                    if (digit == null) break;
                    digits.append(digit);
                    end = k;
                    k++;
                    if (!t.get(end).isOpen()) break;
                }
            }
            if (digits.length() == 0) break;
            text.append('.').append(digits);
            points++;
            j = k;
        }
        if (points == 0) return null;
        if (points == 1 && t.get(end).isOpen() && end + 1 < t.size() && !t.get(end + 1).hasDigit) {
            Long big = BIG_WORDS.get(t.get(end + 1).word);
            if (big != null && big >= 1_000_000L) {
                text.append(' ').append(t.get(end + 1).word);
                end++;
            }
        }
        boolean amb = t.get(end).isOpen() && end + 1 < t.size() && isNumberish(t.get(end + 1));
        return new Written(text.toString(), end, amb);
    }

    private static Written twoDigits(List<Token> t, int k) {
        if (k >= t.size() || t.get(k).hasDigit || t.get(k).protectedTerm) return null;
        NumKind kind = kind(t.get(k).word);
        if (kind == null) return null;
        if (kind.type == NumKind.Type.TEEN || kind.type == NumKind.Type.TENS_UNIT) {
            return new Written(Long.toString(kind.value), k);
        }
        if (kind.type == NumKind.Type.TENS) {
            NumKind unit = (t.get(k).isOpen() && k + 1 < t.size()
                    && !t.get(k + 1).hasDigit && !t.get(k + 1).protectedTerm)
                    ? kind(t.get(k + 1).word) : null;
            if (unit != null && unit.type == NumKind.Type.DIGIT && unit.value > 0L) {
                return new Written(Long.toString(kind.value + unit.value), k + 1);
            }
            return new Written(Long.toString(kind.value), k);
        }
        return null;
    }

    private static Outcome number(List<Token> t, int i, boolean forced) {
        if (i >= t.size() || !(isNumberish(t.get(i)) || leadsScale(t, i))) return Outcome.NONE;
        Outcome clock = clockTime(t, i);
        if (clock != null) return clock;

        Cardinal parsed = cardinal(t, i);
        if (parsed == null) return Outcome.NONE;
        if (parsed.ambiguous) return Outcome.skip(clusterEnd(t, i));

        String text = written(parsed);
        int end = parsed.end;
        boolean isDecimal = false;
        Written point = decimal(t, parsed, i);
        if (point != null) {
            if (point.ambiguous) return Outcome.skip(clusterEnd(t, point.end));
            text = point.text;
            end = point.end;
            isDecimal = true;
        }
        String lead = t.get(i).lead;
        int next = end + 1;
        boolean open = t.get(end).isOpen() && next < t.size();
        if (open && t.get(next).hasDigit) return Outcome.skip(end);
        if (i > 0 && t.get(i - 1).isOpen() && t.get(i - 1).hasDigit) return Outcome.skip(end);
        if (!forced && isName(t, i, end)) return Outcome.skip(end);

        boolean plain = !isDecimal && !parsed.isYear && !parsed.hasScale;
        if (open && !forced && ARITHMETIC_OPS.contains(t.get(next).word) && t.get(next).isOpen()
                && next + 1 < t.size() && isNumberish(t.get(next + 1))) {
            int last = clusterEnd(t, next + 1);
            if (t.get(last).isOpen() && last + 2 < t.size()
                    && ARITHMETIC_RESULT_VERBS.contains(t.get(last + 1).word)
                    && t.get(last + 1).isOpen() && isNumberish(t.get(last + 2))) {
                last = clusterEnd(t, last + 2);
            }
            return Outcome.skip(last);
        }

        if (open && !forced && plain) {
            Integer second = ratioSecond(t, end);
            if (second != null) {
                Outcome after = number(t, second, false);
                if (after.kind == Outcome.Kind.EDIT && after.first == second) {
                    return Outcome.edit(i, end, lead + text);
                }
            }
        }
        if (!forced && plain && parsed.value <= 11L && i >= 2
                && ("foot".equals(t.get(i - 1).word) || "feet".equals(t.get(i - 1).word))
                && t.get(i - 1).isOpen() && t.get(i - 2).isOpen()
                && (t.get(i - 2).hasDigit || height(t, i - 2))) {
            return Outcome.edit(i, end, lead + text + t.get(end).trail);
        }
        if (open) {
            String word = t.get(next).word;
            if ("percent".equals(word)) {
                return Outcome.edit(i, next, lead + text + "%" + t.get(next).trail);
            }
            if ("per".equals(word) && t.get(next).isOpen() && next + 1 < t.size()
                    && "cent".equals(t.get(next + 1).word)) {
                return Outcome.edit(i, next + 1, lead + text + "%" + t.get(next + 1).trail);
            }
            if ("dollar".equals(word) || "dollars".equals(word)) {
                return money(t, i, text, isDecimal, next);
            }
            if (isOrdinal(word)) return Outcome.skip(next);
            if (plain && parsed.value >= 1L && parsed.value <= 12L
                    && (isMeridiem(t.get(next)) || "o'clock".equals(word) || "o\u2019clock".equals(word))) {
                return Outcome.edit(i, end, lead + text);
            }
            if (!forced && plain && parsed.value < 100L) {
                Outcome rangeOut = range(t, parsed, i, end, lead + text);
                if (rangeOut != null) return rangeOut;
            }
            if (isCountNoun(t, next)) {
                if (forced || !plain || parsed.value >= 10L) return Outcome.edit(i, end, lead + text);
                Long single = parsed.single;
                if (single != null) {
                    boolean possessive = i > 0 && POSSESSIVES.contains(t.get(i - 1).word);
                    if (single >= 2L && !("cents".equals(word) && possessive)) {
                        return Outcome.edit(i, end, lead + text);
                    }
                    if (single == 1L && ONE_UNITS.contains(word)) {
                        return Outcome.edit(i, end, lead + text);
                    }
                }
                return Outcome.skip(end);
            }
            if (FRACTIONS.contains(word) || DECADES.contains(word)) return Outcome.skip(end);
            if ("and".equals(word) && next + 2 < t.size() && "a".equals(t.get(next + 1).word)
                    && FRACTIONS.contains(t.get(next + 2).word)) {
                return Outcome.skip(end);
            }
        }
        if (forced || !plain || parsed.value >= 10L) {
            return Outcome.edit(i, end, lead + text + t.get(end).trail);
        }
        return Outcome.skip(end);
    }

    private static Integer ratioSecond(List<Token> t, int end) {
        int k = end + 1;
        if ("times".equals(openWord(t, k))) k++;
        if ("in".equals(openWord(t, k)) && k == end + 1) k++;
        else if ("out".equals(openWord(t, k)) && "of".equals(openWord(t, k + 1))) k += 2;
        else return null;
        return (k < t.size() && isNumberish(t.get(k))) ? k : null;
    }

    private static String openWord(List<Token> t, int k) {
        return (k < t.size() && t.get(k).isOpen()) ? t.get(k).word : null;
    }

    private static boolean height(List<Token> t, int k) {
        Cardinal feet = cardinal(t, k);
        if (feet == null || feet.ambiguous || feet.end != k) return false;
        return feet.single != null && feet.single >= 2L;
    }

    private static Outcome range(List<Token> t, Cardinal first, int i, int end, String text) {
        int link = end + 1;
        String word = t.get(link).word;
        boolean between = "and".equals(word) && i > 0 && "between".equals(t.get(i - 1).word);
        if (!(RANGE_LINKS.contains(word) || between) || !t.get(link).isOpen()) return null;
        Cardinal second = cardinal(t, link + 1);
        if (second == null || second.ambiguous) return null;

        int secondEnd = second.end;
        boolean secondPlain = !second.isYear && !second.hasScale && second.value < 100L;
        Written point = decimal(t, second, link + 1);
        if (point != null) {
            secondEnd = point.end;
            secondPlain = false;
        }
        if (!secondPlain) {
            boolean endsWithScale = "hundred".equals(t.get(secondEnd).word)
                    || BIG_WORDS.containsKey(t.get(secondEnd).word);
            if ("past".equals(word) || (endsWithScale && ("or".equals(word) || first.value >= 2L))) {
                return Outcome.skip(secondEnd);
            }
            return Outcome.edit(i, end, text);
        }
        String after = (secondEnd + 1 < t.size() && t.get(secondEnd).isOpen()) ? t.get(secondEnd + 1).word : "";
        boolean percent = "percent".equals(after)
                || ("per".equals(after) && secondEnd + 2 < t.size() && "cent".equals(t.get(secondEnd + 2).word));
        boolean unitAfter = t.get(secondEnd).isOpen() && (isCountNoun(t, secondEnd + 1) || percent);
        if ("past".equals(word) || !unitAfter || ("or".equals(word) && Long.valueOf(1L).equals(first.single))) {
            return Outcome.skip(secondEnd);
        }
        return Outcome.edit(i, end, text);
    }

    private static Outcome clockTime(List<Token> t, int i) {
        if (i + 2 >= t.size() || !t.get(i).isOpen() || !t.get(i + 1).isOpen() || t.get(i + 1).hasDigit) {
            return null;
        }
        NumKind first = kind(t.get(i).word);
        long hour;
        if (first != null && first.type == NumKind.Type.DIGIT && first.value > 0L) {
            hour = first.value;
        } else if (first != null && first.type == NumKind.Type.TEEN && first.value <= 12L) {
            hour = first.value;
        } else {
            return null;
        }
        Long minutes = null;
        int end = i + 1;
        NumKind third = !t.get(i + 2).hasDigit ? kind(t.get(i + 2).word) : null;
        Long unit = (third != null && third.type == NumKind.Type.DIGIT && third.value > 0L) ? third.value : null;
        NumKind second = kind(t.get(i + 1).word);
        if (second != null && second.type == NumKind.Type.TEEN) {
            minutes = second.value;
        } else if (second != null && second.type == NumKind.Type.TENS && second.value <= 50L) {
            minutes = second.value;
            if (unit != null) {
                minutes = second.value + unit;
                end = i + 2;
            }
        } else if (second != null && second.type == NumKind.Type.TENS_UNIT && second.value < 60L) {
            minutes = second.value;
        } else if ("oh".equals(t.get(i + 1).word) && unit != null) {
            minutes = unit;
            end = i + 2;
        }
        if (minutes == null || !t.get(end).isOpen() || end + 1 >= t.size() || !isMeridiem(t.get(end + 1))) {
            return null;
        }
        return Outcome.edit(i, end,
                t.get(i).lead + hour + ":" + (minutes < 10L ? "0" : "") + minutes);
    }

    private static boolean isMeridiem(Token token) {
        String plain = token.word.replace(".", "");
        return !token.hasDigit && ("am".equals(plain) || "pm".equals(plain));
    }

    private static Outcome money(List<Token> t, int i, String amount, boolean isDecimal, int dollars) {
        String written = amount;
        int end = dollars;
        int dot = written.indexOf('.');
        if (isDecimal && dot >= 0 && written.length() - dot == 2) written += "0";
        if (!isDecimal && written.indexOf(' ') < 0 && t.get(dollars).isOpen()) {
            int j = dollars + 1;
            if (j < t.size() && "and".equals(t.get(j).word) && t.get(j).isOpen()) j++;
            Cardinal cents = cardinal(t, j);
            if (cents != null && !cents.ambiguous && !cents.isYear && !cents.hasScale
                    && cents.value >= 1L && cents.value <= 99L && t.get(cents.end).isOpen()
                    && cents.end + 1 < t.size()
                    && ("cents".equals(t.get(cents.end + 1).word) || "cent".equals(t.get(cents.end + 1).word))) {
                written += "." + (cents.value < 10L ? "0" : "") + cents.value;
                end = cents.end + 1;
            }
        }
        return Outcome.edit(i, end, t.get(i).lead + "$" + written + t.get(end).trail);
    }

    private static boolean isCountNoun(List<Token> t, int k) {
        if (k >= t.size() || t.get(k).hasDigit || t.get(k).core.isEmpty()) return false;
        String word = t.get(k).word;
        if (UNITS.contains(word)) return true;
        if (BRIDGES.contains(word) && t.get(k).isOpen()) return isPlural(t, k + 1);
        return isPlural(t, k);
    }

    private static boolean isPlural(List<Token> t, int k) {
        if (k >= t.size() || t.get(k).hasDigit || t.get(k).core.isEmpty()
                || !Character.isLowerCase(t.get(k).core.codePointAt(0)) || !t.get(k).letters) {
            return false;
        }
        String word = t.get(k).word;
        if (IRREGULAR_PLURALS.contains(word)) return true;
        if (word.length() < 3 || !word.endsWith("s")
                || NOT_PLURAL.contains(word) || FRACTIONS.contains(word) || DECADES.contains(word)) {
            return false;
        }
        return !word.endsWith("ss") && !word.endsWith("us") && !word.endsWith("is");
    }

    // -------------------------------------------------------------------------
    // Helpers & Bengali word tables
    // -------------------------------------------------------------------------

    static String toBengaliDigits(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') sb.append((char) ('\u09E6' + (c - '0')));
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String toAsciiDigits(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u09E6' && c <= '\u09EF') sb.append((char) ('0' + (c - '\u09E6')));
            else sb.append(c);
        }
        return sb.toString();
    }

    private static boolean containsBengali(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') return true;
        }
        return false;
    }

    private static Map<String, Long> buildOrdinals() {
        Map<String, Long> m = new HashMap<>();
        m.put("first", 1L); m.put("second", 2L); m.put("third", 3L); m.put("fourth", 4L);
        m.put("fifth", 5L); m.put("sixth", 6L); m.put("seventh", 7L); m.put("eighth", 8L);
        m.put("ninth", 9L); m.put("tenth", 10L); m.put("eleventh", 11L); m.put("twelfth", 12L);
        m.put("thirteenth", 13L); m.put("fourteenth", 14L); m.put("fifteenth", 15L);
        m.put("sixteenth", 16L); m.put("seventeenth", 17L); m.put("eighteenth", 18L);
        m.put("nineteenth", 19L); m.put("twentieth", 20L); m.put("thirtieth", 30L);
        m.put("fortieth", 40L); m.put("fiftieth", 50L); m.put("sixtieth", 60L);
        m.put("seventieth", 70L); m.put("eightieth", 80L); m.put("ninetieth", 90L);
        m.put("hundredth", 100L); m.put("thousandth", 1_000L);
        return Collections.unmodifiableMap(m);
    }

    private static Map<String, Integer> buildBnPercentWords() {
        Map<String, Integer> m = new HashMap<>();
        m.put("শূন্য", 0); m.put("এক", 1); m.put("দুই", 2); m.put("তিন", 3); m.put("চার", 4);
        m.put("পাঁচ", 5); m.put("ছয়", 6); m.put("ছয়", 6); m.put("সাত", 7); m.put("আট", 8);
        m.put("নয়", 9); m.put("নয়", 9); m.put("দশ", 10); m.put("এগারো", 11); m.put("বারো", 12);
        m.put("তেরো", 13); m.put("চৌদ্দ", 14); m.put("পনেরো", 15); m.put("ষোলো", 16);
        m.put("সতেরো", 17); m.put("আঠারো", 18); m.put("উনিশ", 19); m.put("বিশ", 20);
        m.put("একুশ", 21); m.put("বাইশ", 22); m.put("তেইশ", 23); m.put("চব্বিশ", 24);
        m.put("পঁচিশ", 25); m.put("ছাব্বিশ", 26); m.put("সাতাশ", 27); m.put("আটাশ", 28);
        m.put("ঊনত্রিশ", 29); m.put("ত্রিশ", 30); m.put("তিরিশ", 30); m.put("পঁয়ত্রিশ", 35);
        m.put("চল্লিশ", 40); m.put("পঁয়তাল্লিশ", 45); m.put("পঞ্চাশ", 50); m.put("পঞ্চান্ন", 55);
        m.put("ষাট", 60); m.put("সত্তর", 70); m.put("পঁচাত্তর", 75); m.put("আশি", 80);
        m.put("নব্বই", 90); m.put("একশ", 100); m.put("একশো", 100);
        return Collections.unmodifiableMap(m);
    }
}
