/*
 * Deterministic spoken cleanup (Anomaly Hex MIT parity + Humming voice edits + Bangla fillers).
 *
 * Copyright (c) 2026 Christopher Langton (Anomaly Hex, MIT License)
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors (GNU GPL v3.0)
 * Licensed under the GNU General Public License v3.0. See LICENSE, ATTRIBUTION.md, and THIRD-PARTY-NOTICES.md.
 */
package dev.abotmaker.ramblerenhancements;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ultra-fast (&lt;1 ms) deterministic speech-disfluency cleaner ported from Anomaly Hex
 * ({@code SpokenCleanup.kt}) and expanded with Humming voice editing commands plus native
 * Bengali ({@code bn}) hesitation/correction rules.
 */
public final class HexSpokenCleanup {
    public static final class CleanupResult {
        public final String text;
        public final boolean clearedAll;
        public final int deletePrecedingWords;

        public CleanupResult(String text, boolean clearedAll, int deletePrecedingWords) {
            this.text = text == null ? "" : text;
            this.clearedAll = clearedAll;
            this.deletePrecedingWords = Math.max(0, deletePrecedingWords);
        }
    }

    private static final String LATIN_CHAR = "A-Za-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u024F";
    private static final Pattern EN_STUTTER = Pattern.compile(
            "(?iu)(?<![" + LATIN_CHAR + "\\p{N}])([" + LATIN_CHAR + "]{1,16})(?:\\s+\\1){1,3}(?![" + LATIN_CHAR + "\\p{N}])");
    private static final Pattern EN_MULTI_STUTTER = Pattern.compile(
            "(?iu)(?<![" + LATIN_CHAR + "\\p{N}])([" + LATIN_CHAR + "]{1,16}(?:\\s+[" + LATIN_CHAR + "]{1,16}){1,3})\\s+\\1(?![" + LATIN_CHAR + "\\p{N}])");
    private static final Pattern EN_FRAGMENT_STUTTER = Pattern.compile(
            "(?i)(?<![" + LATIN_CHAR + "])([A-Za-z]{1,3})-\\s+(?=\\1[" + LATIN_CHAR + "])");
    private static final Pattern BN_STUTTER = Pattern.compile(
            "(?u)(?<![\\u0980-\\u09FF])([\\u0980-\\u09FF]{1,18})(?:\\s+\\1){2,4}(?![\\u0980-\\u09FF])");

    private static final Pattern CLEAR_ALL_CMD = Pattern.compile(
            "(?iu)^(?:clear that|clear sentence|clear all|cancel that|বাতিল করো|সব মোছো)$");
    private static final Pattern DELETE_LAST_WORD_CMD = Pattern.compile(
            "(?iu)(?:^|\\s+)(?:scratch that|delete last word|delete that word|undo last|আগের শব্দ মোছো)$");

    private static final Pattern EN_SELF_CORRECTION = Pattern.compile(
            "(?iu)(?<![" + LATIN_CHAR + "])([" + LATIN_CHAR + "][" + LATIN_CHAR + "'-]*)(?:[\\s,]+(?:wait no|no wait|sorry i mean|actually no|actually wait)|,\\s*i mean)\\s+");
    private static final Pattern BN_SELF_CORRECTION = Pattern.compile(
            "(?u)(?<![\\u0980-\\u09FF])[\\u0980-\\u09FF]+[\\s,]+(?:সরি মানে|ভুল বললাম|না না মানে|মানে হলো না)(?![\\u0980-\\u09FF])\\s+");

    private static final Set<String> INTENTIONAL_EN_REPEATS = Set.of("had", "that", "bye", "ha", "no", "blah");
    private static final Set<String> NEGATION_PROTECT = Set.of(
            "not", "no", "never", "none", "nothing", "nobody", "nowhere", "neither", "nor",
            "cannot", "cant", "dont", "doesnt", "didnt", "wont", "wouldnt", "shouldnt",
            "couldnt", "isnt", "arent", "wasnt", "werent", "hasnt", "havent", "hadnt",
            "mustnt", "neednt", "aint");

    private static final Pattern EN_FILLER_WORDS = Pattern.compile(
            "(?iu)(?:^|(?<=\\s|[(\\[\"]))((?:uh+|um+|uhm+|er+|erm+|ah+|hmm+|mhm+|mm+))(?!\\s+oh\\b)(?:,\\s*)?(?=$|[\\s,.;:!?)'\"\\]])");
    private static final Pattern ES_FILLER_WORDS = Pattern.compile(
            "(?iu)(?:^|(?<=\\s))(eh+|este+|pues bueno|o sea)(?:,\\s*)?(?=$|[\\s,.;:!?])");
    private static final Pattern DE_FILLER_WORDS = Pattern.compile(
            "(?iu)(?:^|(?<=\\s))(äh+|ähm+|hm+|öhm+|tja)(?:,\\s*)?(?=$|[\\s,.;:!?])");
    private static final Pattern NO_FILLER_WORDS = Pattern.compile(
            "(?iu)(?:^|(?<=\\s))(øh+|eh+|hm+|liksom)(?:,\\s*)?(?=$|[\\s,.;:!?])");
    private static final Pattern BN_FILLER_WORDS = Pattern.compile(
            "(?u)(?:^|(?<=\\s|[।,(\\[\"]))(উম+|আহ+|অ্যাঁ+|হুঁ+|ইয়ে মানে|আসলে মানে)(?![\\u0980-\\u09FF])(?:[।,]\\s*)?(?=$|[\\s।,.;:!?)'\"\\]])");

    private static final Pattern AGGRESSIVE_HEDGES = Pattern.compile(
            "(?iu)(?:^|(?<=\\s|[(\"]))(you know|sort of|kind of|basically|literally)(?:,\\s*)?(?=$|[\\s,.;:!?])");

    private static final Pattern LEADING_ELLIPSIS_BEFORE_FILLER = Pattern.compile(
            "(?iu)^(?:\\.\\.\\.|\\u2026)\\s+(?=(?:uh+|um+|uhm+|er+|erm+|ah+|hmm+|mhm+|mm+|eh+|este+|äh+|ähm+|øh+|উম+|আহ+|অ্যাঁ+|হুঁ+)(?:$|[\\s,.;:!?।]))");
    private static final Pattern MULTI_COMMA_CLEAN = Pattern.compile("\\s*,\\s*(?:,\\s*)+");
    private static final Pattern LEADING_COMMA_CLEAN = Pattern.compile("^\\s*,+\\s*");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile("\\s+([,.;:!?।])");
    private static final Pattern MULTI_SPACES = Pattern.compile("[ \\t]{2,}");

    private static final String CLOSE_MARKS = ",.;:!?\u2026\"\u201D\u00BB)";
    private static final Set<String> SUPPORTED_LANGUAGES = Set.of("en", "es", "de", "no", "nb", "nn", "bn");
    private static final Map<String, Integer> COUNT_WORDS = buildCountWords();
    private static final Map<String, Pattern> LANG_FILLERS = buildLangFillers();

    private HexSpokenCleanup() {}

    public static boolean supports(String code) {
        return SUPPORTED_LANGUAGES.contains(normalizeLangPrefix(code));
    }

    public static CleanupResult clean(
            String input,
            String languageCode,
            boolean removeFillers,
            boolean voiceEditCommands,
            boolean aggressiveHedges,
            Set<String> protectedTokens) {
        if (input == null) return new CleanupResult("", false, 0);
        String work = input.trim();
        if (work.isEmpty()) return new CleanupResult("", false, 0);

        Set<String> protectedLower = lowerSet(protectedTokens);

        if (voiceEditCommands) {
            if (CLEAR_ALL_CMD.matcher(work).matches()) {
                return new CleanupResult("", true, 0);
            }
            if (DELETE_LAST_WORD_CMD.matcher(work).find()) {
                String stripped = DELETE_LAST_WORD_CMD.matcher(work).replaceAll("").trim();
                if (stripped.isEmpty()) {
                    return new CleanupResult("", false, 1);
                }
                work = dropLastWord(stripped);
            }
            // Spoken inline correction e.g. "Tuesday wait no Wednesday" -> "Wednesday"
            work = applyEnglishSelfCorrections(work);
            work = BN_SELF_CORRECTION.matcher(work).replaceAll("");
        }

        if (removeFillers) {
            work = LEADING_ELLIPSIS_BEFORE_FILLER.matcher(work).replaceFirst("");
            work = EN_FRAGMENT_STUTTER.matcher(work).replaceAll("");
            work = deduplicateStutters(work, protectedLower);
            String lang = normalizeLangPrefix(languageCode);
            Pattern langPattern = LANG_FILLERS.getOrDefault(lang, EN_FILLER_WORDS);
            work = stripProtectedAware(work, EN_FILLER_WORDS, protectedLower);
            if (langPattern != EN_FILLER_WORDS) {
                work = stripProtectedAware(work, langPattern, protectedLower);
            }
            work = stripProtectedAware(work, BN_FILLER_WORDS, protectedLower);
            if (aggressiveHedges) {
                work = stripProtectedAware(work, AGGRESSIVE_HEDGES, protectedLower);
            }
            work = LEADING_COMMA_CLEAN.matcher(work).replaceFirst("");
        }

        work = MULTI_COMMA_CLEAN.matcher(work).replaceAll(", ");
        work = SPACE_BEFORE_PUNCT.matcher(work).replaceAll("$1");
        work = MULTI_SPACES.matcher(work).replaceAll(" ").trim();
        return new CleanupResult(work, false, 0);
    }

    /**
     * Converts spoken "@"/"at sign"/"at the rate" email addresses (MIT {@code SpokenCleanup.symbols}).
     */
    public static String symbols(String text, String lang) {
        if (text == null || text.isEmpty() || !isEnglishLang(lang)) return text == null ? "" : text;
        if (!text.toLowerCase(Locale.ROOT).contains("at")) return text;
        List<SpanToken> tokens = gluedDomains(tokenizeSpans(text));
        List<TextEdit> edits = new ArrayList<>();
        int consumedUntil = -1;
        int i = 0;
        while (i < tokens.size()) {
            int[] marker = symbolMarker(tokens, i);
            if (marker == null) {
                i++;
                continue;
            }
            int end = marker[0];
            boolean ambiguous = marker[1] == 1;
            int next = end + 1;
            if (ambiguous && next < tokens.size() && "of".equals(bareToken(tokens.get(next).word))) {
                i = next;
                continue;
            }
            DomainMatch domain = addressDomain(tokens, next);
            if (domain != null) {
                int start = i;
                List<String> local = new ArrayList<>();
                if (i - 1 > consumedUntil && i - 1 >= 0) {
                    String part = localPart(tokens.get(i - 1).word);
                    if (part != null) {
                        local.add(part);
                        start = i - 1;
                        while (start - 2 > consumedUntil && start >= 2
                                && "dot".equals(tokens.get(start - 1).word.toLowerCase(Locale.ROOT))) {
                            String before = localPart(tokens.get(start - 2).word);
                            if (before == null) break;
                            local.add(0, before);
                            start -= 2;
                        }
                    }
                }
                String address = (String.join(".", local) + "@" + String.join(".", domain.labels))
                        .toLowerCase(Locale.ROOT);
                edits.add(new TextEdit(tokens.get(start).start, tokens.get(domain.endIndex).end, address + domain.trailing));
                consumedUntil = domain.endIndex;
                i = domain.endIndex + 1;
            } else if (!ambiguous && !"language".equals(next < tokens.size() ? bareToken(tokens.get(next).word) : "")) {
                String last = tokens.get(end).word;
                edits.add(new TextEdit(tokens.get(i).start, tokens.get(end).end, "@" + takeTrailingMarks(last)));
                consumedUntil = end;
                i = end + 1;
            } else {
                i = end + 1;
            }
        }
        return spliceEdits(text, edits);
    }

    /**
     * Converts spoken count runs of 3+ numbers starting at 1 (MIT {@code SpokenCleanup.counts}).
     */
    public static String counts(String text, String lang) {
        if (text == null || text.isEmpty() || !isEnglishLang(lang)) return text == null ? "" : text;
        List<SpanToken> tokens = tokenizeSpans(text);
        List<TextEdit> edits = new ArrayList<>();
        int i = 0;
        while (i < tokens.size()) {
            String joined = joinedCount(tokens, i);
            if (joined != null) {
                edits.add(new TextEdit(tokens.get(i).start, tokens.get(i).end, joined));
                i++;
                continue;
            }
            List<CountEntry> count = new ArrayList<>();
            while (i + count.size() < tokens.size()) {
                CountEntry num = countNumber(tokens.get(i + count.size()).word);
                if (num == null || num.value != count.size() + 1) break;
                count.add(num);
                if (!num.trailing.isEmpty() && !",".equals(num.trailing)) break;
            }
            String previous = i > 0 ? bareToken(tokens.get(i - 1).word) : "";
            boolean followsNumber = countNumber(previous) != null || "zero".equals(previous)
                    || (!previous.isEmpty() && isAllAsciiDigits(previous));
            if (count.size() < 3 || followsNumber) {
                i++;
                continue;
            }
            int last = i + count.size() - 1;
            StringBuilder written = new StringBuilder();
            for (int n = 0; n < count.size(); n++) {
                if (n > 0) written.append(' ');
                written.append(count.get(n).value);
                written.append(n == count.size() - 1 ? count.get(n).trailing : ",");
            }
            edits.add(new TextEdit(tokens.get(i).start, tokens.get(last).end, written.toString()));
            i = last + 1;
        }
        return spliceEdits(text, edits);
    }

    private static String applyEnglishSelfCorrections(String text) {
        Matcher m = EN_SELF_CORRECTION.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String replacedWord = m.group(1);
            String lower = replacedWord == null ? ""
                    : replacedWord.replace('\u2019', '\'').toLowerCase(Locale.ROOT);
            if (NEGATION_PROTECT.contains(lower) || lower.endsWith("n't")) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            } else {
                m.appendReplacement(sb, "");
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String deduplicateStutters(String text, Set<String> protectedLower) {
        String pass1 = deduplicateWithPattern(text, EN_STUTTER, protectedLower);
        String pass2 = deduplicateMultiWordStutters(pass1, protectedLower);
        return deduplicateWithPattern(pass2, BN_STUTTER, protectedLower);
    }

    private static String deduplicateMultiWordStutters(String text, Set<String> protectedLower) {
        Matcher m = EN_MULTI_STUTTER.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String phrase = m.group(1);
            String[] parts = phrase == null ? new String[0] : phrase.trim().split("\\s+");
            boolean keep = parts.length == 0;
            for (String p : parts) {
                String lower = p.toLowerCase(Locale.ROOT);
                if (protectedLower.contains(lower) || INTENTIONAL_EN_REPEATS.contains(lower)) {
                    keep = true;
                    break;
                }
            }
            if (keep) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(phrase));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String deduplicateWithPattern(String text, Pattern pattern, Set<String> protectedLower) {
        Matcher m = pattern.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String word = m.group(1);
            String lower = word == null ? "" : word.toLowerCase(Locale.ROOT);
            if (!lower.isEmpty() && (protectedLower.contains(lower) || INTENTIONAL_EN_REPEATS.contains(lower))) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(word == null ? "" : word));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String stripProtectedAware(String text, Pattern p, Set<String> protectedLower) {
        Matcher m = p.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String fullMatch = m.group(0);
            String coreWord = m.groupCount() >= 1 ? m.group(1) : fullMatch;
            String key = coreWord == null ? "" : coreWord.trim().toLowerCase(Locale.ROOT);
            if (!key.isEmpty() && protectedLower.contains(key)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(fullMatch));
            } else {
                m.appendReplacement(sb, "");
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String dropLastWord(String s) {
        String trimmed = s.trim();
        int idx = trimmed.lastIndexOf(' ');
        return idx <= 0 ? "" : trimmed.substring(0, idx).trim();
    }

    private static Set<String> lowerSet(Set<String> src) {
        if (src == null || src.isEmpty()) return Collections.emptySet();
        Set<String> out = new HashSet<>(src.size());
        for (String w : src) {
            if (w != null && !w.trim().isEmpty()) {
                out.add(w.trim().toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static String normalizeLangPrefix(String code) {
        if (code == null || code.isEmpty()) return "en";
        String clean = code.trim();
        int dash = clean.indexOf('-');
        int under = clean.indexOf('_');
        int sep = dash > 0 && under > 0 ? Math.min(dash, under) : Math.max(dash, under);
        String base = (sep > 0 ? clean.substring(0, sep) : clean).trim().toLowerCase(Locale.ROOT);
        return base.isEmpty() ? "en" : base;
    }

    private static boolean isEnglishLang(String lang) {
        return lang == null || lang.trim().isEmpty() || "en".equals(normalizeLangPrefix(lang));
    }

    private static final class SpanToken {
        final String word;
        final int start;
        final int end;

        SpanToken(String word, int start, int end) {
            this.word = word;
            this.start = start;
            this.end = end;
        }
    }

    private static final class TextEdit {
        final int start;
        final int end;
        final String value;

        TextEdit(int start, int end, String value) {
            this.start = start;
            this.end = end;
            this.value = value;
        }
    }

    private static final class DomainMatch {
        final List<String> labels;
        final int endIndex;
        final String trailing;

        DomainMatch(List<String> labels, int endIndex, String trailing) {
            this.labels = labels;
            this.endIndex = endIndex;
            this.trailing = trailing;
        }
    }

    private static final class CountEntry {
        final int value;
        final String trailing;

        CountEntry(int value, String trailing) {
            this.value = value;
            this.trailing = trailing;
        }
    }

    private static List<SpanToken> tokenizeSpans(String text) {
        List<SpanToken> list = new ArrayList<>();
        Matcher m = Pattern.compile("\\S+").matcher(text);
        while (m.find()) {
            list.add(new SpanToken(m.group(), m.start(), m.end()));
        }
        return list;
    }

    private static String coreWord(String word) {
        int end = word.length();
        while (end > 0 && CLOSE_MARKS.indexOf(word.charAt(end - 1)) >= 0) end--;
        return word.substring(0, end);
    }

    private static String takeTrailingMarks(String word) {
        return word.substring(coreWord(word).length());
    }

    private static String bareToken(String word) {
        int start = 0;
        String openMarks = "¿¡\"\u201C\u00AB(\u201E";
        while (start < word.length() && openMarks.indexOf(word.charAt(start)) >= 0) start++;
        int end = word.length();
        while (end > start && CLOSE_MARKS.indexOf(word.charAt(end - 1)) >= 0) end--;
        return word.substring(start, end).toLowerCase(Locale.ROOT);
    }

    private static boolean endsSentenceToken(String word) {
        int end = word.length();
        while (end > 0 && "\"\u201D\u00BB)".indexOf(word.charAt(end - 1)) >= 0) end--;
        if (end == 0) return false;
        char c = word.charAt(end - 1);
        return c == '.' || c == '!' || c == '?' || c == '\u2026';
    }

    private static String spliceEdits(String text, List<TextEdit> edits) {
        if (edits.isEmpty()) return text;
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        for (TextEdit edit : edits) {
            if (edit.start < cursor || edit.end < edit.start || edit.end > text.length()) continue;
            out.append(text, cursor, edit.start).append(edit.value);
            cursor = edit.end;
        }
        out.append(text, cursor, text.length());
        return out.toString();
    }

    private static List<SpanToken> gluedDomains(List<SpanToken> tokens) {
        List<SpanToken> out = new ArrayList<>(tokens.size());
        for (int i = 0; i < tokens.size(); i++) {
            SpanToken token = tokens.get(i);
            String lower = token.word.toLowerCase(Locale.ROOT);
            String before = i > 0 ? tokens.get(i - 1).word.toLowerCase(Locale.ROOT) : null;
            if ("at".equals(before) && lower.startsWith("therate") && isDomain(token.word.substring(7))) {
                out.add(new SpanToken(token.word.substring(0, 3), token.start, token.start + 3));
                out.add(new SpanToken(token.word.substring(3, 7), token.start + 3, token.start + 7));
                out.add(new SpanToken(token.word.substring(7), token.start + 7, token.end));
                continue;
            }
            String prefix = null;
            if ("the".equals(before) && i >= 2 && "at".equals(tokens.get(i - 2).word.toLowerCase(Locale.ROOT))
                    && lower.startsWith("rate")) {
                prefix = "rate";
            } else if ("at".equals(before) && lower.startsWith("sign")) {
                prefix = "sign";
            }
            if (prefix != null && isDomain(token.word.substring(prefix.length()))) {
                out.add(new SpanToken(token.word.substring(0, prefix.length()),
                        token.start, token.start + prefix.length()));
                out.add(new SpanToken(token.word.substring(prefix.length()),
                        token.start + prefix.length(), token.end));
            } else {
                out.add(token);
            }
        }
        return out;
    }

    private static boolean isDomain(String word) {
        String[] labels = coreWord(word).split("\\.", -1);
        if (labels.length < 2) return false;
        String top = labels[labels.length - 1];
        if (top.length() < 2) return false;
        for (int i = 0; i < top.length(); i++) {
            if (!Character.isLetter(top.charAt(i))) return false;
        }
        for (String label : labels) {
            if (!isLabel(label)) return false;
        }
        return true;
    }

    private static int[] symbolMarker(List<SpanToken> tokens, int i) {
        if ("at-sign".equals(bareToken(tokens.get(i).word))) return new int[] {i, 0};
        if (!"at".equals(tokens.get(i).word.toLowerCase(Locale.ROOT))) return null;
        if (i + 1 < tokens.size() && "sign".equals(bareToken(tokens.get(i + 1).word))) {
            return new int[] {i + 1, 0};
        }
        if (i + 2 < tokens.size()
                && "the".equals(tokens.get(i + 1).word.toLowerCase(Locale.ROOT))
                && "rate".equals(bareToken(tokens.get(i + 2).word))) {
            return new int[] {i + 2, 1};
        }
        return null;
    }

    private static DomainMatch addressDomain(List<SpanToken> tokens, int from) {
        List<String> labels = new ArrayList<>();
        int position = from;
        String trailing = "";
        while (position < tokens.size()) {
            String word = tokens.get(position).word;
            String core = coreWord(word);
            String[] parts = core.split("\\.", -1);
            if (core.isEmpty()) return null;
            for (String p : parts) {
                if (!isLabel(p)) return null;
                labels.add(p);
            }
            trailing = word.substring(core.length());
            SpanToken following = position + 2 < tokens.size() ? tokens.get(position + 2) : null;
            if (!trailing.isEmpty()
                    || position + 1 >= tokens.size()
                    || !"dot".equals(tokens.get(position + 1).word.toLowerCase(Locale.ROOT))
                    || following == null) {
                break;
            }
            String firstNext = coreWord(following.word).split("\\.", -1)[0];
            if (!isLabel(firstNext)) break;
            position += 2;
        }
        if (labels.size() < 2) return null;
        String top = labels.get(labels.size() - 1);
        if (top.length() < 2) return null;
        for (int i = 0; i < top.length(); i++) {
            if (!Character.isLetter(top.charAt(i))) return null;
        }
        return new DomainMatch(labels, position, trailing);
    }

    private static boolean isLabel(String label) {
        if (label.isEmpty() || label.length() > 63 || label.charAt(0) == '-'
                || label.charAt(label.length() - 1) == '-') {
            return false;
        }
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c >= 128 || (!Character.isLetterOrDigit(c) && c != '-')) return false;
        }
        return true;
    }

    private static String localPart(String word) {
        if (word.isEmpty() || !Character.isLetterOrDigit(word.charAt(0))
                || !Character.isLetterOrDigit(word.charAt(word.length() - 1))) {
            return null;
        }
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c >= 128 || (!Character.isLetterOrDigit(c) && "._-+".indexOf(c) < 0)) return null;
        }
        return word;
    }

    private static CountEntry countNumber(String word) {
        String core = coreWord(word);
        String trailing = word.substring(core.length());
        Integer mapped = COUNT_WORDS.get(core.toLowerCase(Locale.ROOT));
        if (mapped != null) return new CountEntry(mapped, trailing);
        if (core.isEmpty() || core.length() > 2 || core.charAt(0) == '0' || !isAllAsciiDigits(core)) {
            return null;
        }
        return new CountEntry(Integer.parseInt(core), trailing);
    }

    private static String joinedCount(List<SpanToken> tokens, int i) {
        if (i <= 0) return null;
        SpanToken before = tokens.get(i - 1);
        String bareBefore = bareToken(before.word);
        if ((!"test".equals(bareBefore) && !"testing".equals(bareBefore)) || endsSentenceToken(before.word)) {
            return null;
        }
        String word = tokens.get(i).word;
        String core = coreWord(word);
        String trailing = word.substring(core.length());
        if (core.length() < 3 || !"123456789".startsWith(core)
                || (trailing.isEmpty() && i != tokens.size() - 1)) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < core.length(); k++) {
            if (k > 0) sb.append(", ");
            sb.append(core.charAt(k));
        }
        sb.append(trailing);
        return sb.toString();
    }

    private static boolean isAllAsciiDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return !s.isEmpty();
    }

    private static Map<String, Integer> buildCountWords() {
        String[] words = {
                "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
                "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
                "eighteen", "nineteen", "twenty"
        };
        Map<String, Integer> m = new HashMap<>(words.length);
        for (int i = 0; i < words.length; i++) m.put(words[i], i + 1);
        return Collections.unmodifiableMap(m);
    }

    private static Map<String, Pattern> buildLangFillers() {
        Map<String, Pattern> m = new HashMap<>();
        m.put("en", EN_FILLER_WORDS);
        m.put("es", ES_FILLER_WORDS);
        m.put("de", DE_FILLER_WORDS);
        m.put("no", NO_FILLER_WORDS);
        m.put("nb", NO_FILLER_WORDS);
        m.put("nn", NO_FILLER_WORDS);
        m.put("bn", BN_FILLER_WORDS);
        return Collections.unmodifiableMap(m);
    }
}
