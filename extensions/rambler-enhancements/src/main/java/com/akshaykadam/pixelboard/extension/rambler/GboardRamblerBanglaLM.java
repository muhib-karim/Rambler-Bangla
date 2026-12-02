package com.akshaykadam.pixelboard.extension.rambler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * Lightweight 100%-offline statistical Bengali context language model (unigrams + clause-scoped
 * adjacent bigrams quantized from ~7.6M Bengali tokens). Never blocks voice commits on cold boot
 * beyond a single bounded wait, and only alters an observed word when context + confusion skeleton
 * strongly agree.
 */
public final class GboardRamblerBanglaLM {
    private static final double UNK_UNIGRAM_LOG_P = -7.25;
    private static final double BACKOFF_FLOOR_LOG_P = -7.95;
    private static final double BACKOFF_PENALTY = 1.35;
    private static final int TOP_SKEL_WORDS = 20000;
    private static final int TOP_CON_WORDS = 12000;
    private static final int MAX_BUCKET_ENTRIES = 24;

    private static volatile Snapshot snapshot;
    private static volatile boolean loading;
    private static volatile long loadMs = -1L;
    private static final CountDownLatch READY = new CountDownLatch(1);
    private static final ThreadLocal<Boolean> COLD_WAITED = new ThreadLocal<>();

    static final class Snapshot {
        final int vocabCount;
        final String[] idToWord;
        final HashMap<String, Integer> wordToId;
        final byte[] unigramQ;
        final long[] bigramEntries; // sorted ascending on (entry >>> 8) = ((long) w1 << 16) | w2
        final HashMap<String, int[]> skel1Index;
        final HashMap<String, int[]> skel2Index;
        final HashMap<String, int[]> conKeyIndex;

        Snapshot(
                int vocabCount,
                String[] idToWord,
                HashMap<String, Integer> wordToId,
                byte[] unigramQ,
                long[] bigramEntries,
                HashMap<String, int[]> skel1Index,
                HashMap<String, int[]> skel2Index,
                HashMap<String, int[]> conKeyIndex) {
            this.vocabCount = vocabCount;
            this.idToWord = idToWord;
            this.wordToId = wordToId;
            this.unigramQ = unigramQ;
            this.bigramEntries = bigramEntries;
            this.skel1Index = skel1Index;
            this.skel2Index = skel2Index;
            this.conKeyIndex = conKeyIndex;
        }
    }

    private GboardRamblerBanglaLM() {
    }

    /** Starts one-time background decompression & indexing; never throws. */
    public static void preload() {
        if (snapshot != null || loading) {
            return;
        }
        synchronized (GboardRamblerBanglaLM.class) {
            if (snapshot != null || loading) {
                return;
            }
            loading = true;
        }
        try {
            Thread t = new Thread(GboardRamblerBanglaLM::loadNow, "rambler-bn-lm");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY);
            t.start();
        } catch (Throwable ignored) {
            synchronized (GboardRamblerBanglaLM.class) {
                loading = false;
            }
            READY.countDown();
        }
    }

    static void resetColdWaitForVoice() {
        COLD_WAITED.remove();
    }

    /** Returns the loaded LM snapshot, waiting once up to 80 ms on voice cold start. */
    static Snapshot ensureSnapshotNonBlocking() {
        Snapshot s = snapshot;
        if (s != null) {
            return s;
        }
        preload();
        if (GboardRamblerLoanSpell.inVoice() && COLD_WAITED.get() != Boolean.TRUE) {
            COLD_WAITED.set(Boolean.TRUE);
            try {
                READY.await(80L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            s = snapshot;
        }
        return s;
    }

    /** Deterministic blocking loader for JVM unit tests only. */
    public static int loadBlockingForTesting() {
        loadNow();
        Snapshot s = snapshot;
        return s == null ? 0 : s.vocabCount;
    }

    public static boolean isLoaded() {
        Snapshot s = snapshot;
        return s != null && s.vocabCount > 0;
    }

    public static long getLoadMs() {
        return loadMs;
    }

    static double unigramLogP(String word) {
        Snapshot s = ensureSnapshotNonBlocking();
        return unigramLogP(s, word);
    }

    private static double unigramLogP(Snapshot s, String word) {
        if (s == null || word == null) {
            return UNK_UNIGRAM_LOG_P;
        }
        Integer id = s.wordToId.get(word);
        if (id == null) {
            return UNK_UNIGRAM_LOG_P;
        }
        return -((s.unigramQ[id] & 0xFF) / 32.0);
    }

    static boolean hasExplicitBigram(String prev, String word) {
        Snapshot s = ensureSnapshotNonBlocking();
        return findExplicitBigramQ(s, prev, word) >= 0;
    }

    static double bigramLogP(String prev, String word) {
        Snapshot s = ensureSnapshotNonBlocking();
        return bigramLogP(s, prev, word);
    }

    private static double bigramLogP(Snapshot s, String prev, String word) {
        if (prev == null || prev.isEmpty()) {
            return unigramLogP(s, word);
        }
        int q = findExplicitBigramQ(s, prev, word);
        if (q >= 0) {
            return -(q / 32.0);
        }
        double bo = unigramLogP(s, word) - BACKOFF_PENALTY;
        return bo < BACKOFF_FLOOR_LOG_P ? BACKOFF_FLOOR_LOG_P : bo;
    }

    static double contextScore(String prev, String cand, String next) {
        Snapshot s = ensureSnapshotNonBlocking();
        return contextScore(s, prev, cand, next);
    }

    private static double contextScore(Snapshot s, String prev, String cand, String next) {
        double left = (prev != null && !prev.isEmpty())
                ? bigramLogP(s, prev, cand)
                : unigramLogP(s, cand);
        double right = (next != null && !next.isEmpty())
                ? bigramLogP(s, cand, next)
                : 0.0;
        return left + right + 0.15 * unigramLogP(s, cand);
    }

    /**
     * Contextually disambiguates homophones within clause boundaries when statistical evidence is
     * strong and supported by an explicit adjacent bigram (never crossing punctuation or Latin gaps).
     */
    public static String disambiguateSentence(String text, Set<String> protectedWords) {
        if (text == null || text.isEmpty() || !containsBengali(text)) {
            return text;
        }
        Snapshot s = ensureSnapshotNonBlocking();
        if (s == null || s.vocabCount == 0) {
            return text;
        }

        ArrayList<String> tokens = new ArrayList<>();
        ArrayList<Boolean> isBnWord = new ArrayList<>();
        int n = text.length();
        int idx = 0;
        while (idx < n) {
            char c = text.charAt(idx);
            if (isBnWordChar(c)) {
                int end = idx + 1;
                while (end < n && isBnWordChar(text.charAt(end))) {
                    end++;
                }
                tokens.add(text.substring(idx, end));
                isBnWord.add(Boolean.TRUE);
                idx = end;
            } else {
                int end = idx + 1;
                while (end < n && !isBnWordChar(text.charAt(end))) {
                    end++;
                }
                tokens.add(text.substring(idx, end));
                isBnWord.add(Boolean.FALSE);
                idx = end;
            }
        }

        int m = tokens.size();
        boolean changed = false;
        for (int t = 0; t < m; t++) {
            if (!isBnWord.get(t)) {
                continue;
            }
            String obs = tokens.get(t);
            if (obs.length() < 2) {
                continue;
            }
            if (protectedWords != null && protectedWords.contains(obs)) {
                continue;
            }
            if (GboardRamblerLoanSpell.isCuratedLoanOutput(obs)) {
                continue;
            }
            // Do not alter sub-tokens attached to a hyphen (e.g. সাব-কমিটি, বাংলা-ইংলিশ).
            if (touchesHyphen(tokens, isBnWord, t)) {
                continue;
            }

            String prev = (t >= 2 && isBnWord.get(t - 2) && isPureSpaces(tokens.get(t - 1)))
                    ? tokens.get(t - 2)
                    : null;
            String next = (t + 2 < m && isBnWord.get(t + 2) && isPureSpaces(tokens.get(t + 1)))
                    ? tokens.get(t + 2)
                    : null;
            if (prev == null && next == null) {
                continue;
            }

            String bestCand = pickBestCandidate(s, obs, prev, next);
            if (bestCand != null && !bestCand.equals(obs)) {
                tokens.set(t, bestCand);
                changed = true;
            }
        }

        if (!changed) {
            return text;
        }
        StringBuilder sb = new StringBuilder(n + 16);
        for (int i = 0; i < m; i++) {
            sb.append(tokens.get(i));
        }
        return sb.toString();
    }

    private static String pickBestCandidate(Snapshot s, String obs, String prev, String next) {
        double obsScore = contextScore(s, prev, obs, next);
        boolean prevExpObs = prev != null && findExplicitBigramQ(s, prev, obs) >= 0;
        boolean nextExpObs = next != null && findExplicitBigramQ(s, obs, next) >= 0;
        boolean doubleSupportedObs = prevExpObs && nextExpObs;
        boolean anyExpObs = prevExpObs || nextExpObs;
        double uObs = unigramLogP(s, obs);

        // Tier A: phonetic skeleton equivalents (skeleton1 / skeleton2)
        String k1 = GboardRamblerBanglaLexicon.skeleton1(obs);
        String k2 = GboardRamblerBanglaLexicon.skeleton2(obs);
        String bestTierA = null;
        double bestGainA = 0.0;

        int[][] tierABuckets = new int[][] {
                s.skel1Index.get(k1),
                s.skel2Index.get(k2)
        };
        if (!doubleSupportedObs) {
            for (int[] ids : tierABuckets) {
                if (ids == null) {
                    continue;
                }
                for (int id : ids) {
                    String cand = s.idToWord[id];
                    if (cand.equals(obs) || Math.abs(cand.length() - obs.length()) > 2) {
                        continue;
                    }
                    if (!GboardRamblerBanglaLexicon.editDistanceAtMost(obs, cand, 2)) {
                        continue;
                    }
                    boolean candExp = (prev != null && findExplicitBigramQ(s, prev, cand) >= 0)
                            || (next != null && findExplicitBigramQ(s, cand, next) >= 0);
                    if (!candExp) {
                        continue;
                    }
                    double gain = contextScore(s, prev, cand, next) - obsScore;
                    if (gain >= 1.85 && gain > bestGainA) {
                        bestGainA = gain;
                        bestTierA = cand;
                    }
                }
            }
        }
        if (bestTierA != null) {
            return bestTierA;
        }

        // Tier B: consonant-skeleton matra slips (only on lower-frequency obs with no explicit support)
        if (!anyExpObs && uObs < -4.50) {
            String ck = consonantKey(obs);
            int[] ids = s.conKeyIndex.get(ck);
            if (ids != null) {
                String bestTierB = null;
                double bestGainB = 0.0;
                for (int id : ids) {
                    String cand = s.idToWord[id];
                    if (cand.equals(obs) || Math.abs(cand.length() - obs.length()) > 2) {
                        continue;
                    }
                    if (obs.endsWith("\u09c7") && cand.length() == obs.length() - 1 && obs.startsWith(cand)) {
                        continue;
                    }
                    if (!GboardRamblerBanglaLexicon.editDistanceAtMost(obs, cand, 2)) {
                        continue;
                    }
                    boolean prevExpCand = prev != null && findExplicitBigramQ(s, prev, cand) >= 0;
                    boolean nextExpCand = next != null && findExplicitBigramQ(s, cand, next) >= 0;
                    if (!prevExpCand && !nextExpCand) {
                        continue;
                    }
                    double gain = contextScore(s, prev, cand, next) - obsScore;
                    double minGain = (prevExpCand && nextExpCand) ? 2.50 : 4.50;
                    if (gain >= minGain && gain > bestGainB) {
                        bestGainB = gain;
                        bestTierB = cand;
                    }
                }
                return bestTierB;
            }
        }
        return null;
    }

    private static int findExplicitBigramQ(Snapshot s, String w1, String w2) {
        if (s == null || w1 == null || w2 == null) {
            return -1;
        }
        Integer id1 = s.wordToId.get(w1);
        Integer id2 = s.wordToId.get(w2);
        if (id1 == null || id2 == null) {
            return -1;
        }
        long target = (((long) id1) << 16) | (id2 & 0xFFFFL);
        long[] arr = s.bigramEntries;
        int lo = 0;
        int hi = arr.length - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long val = arr[mid];
            long key = val >>> 8;
            if (key < target) {
                lo = mid + 1;
            } else if (key > target) {
                hi = mid - 1;
            } else {
                return (int) (val & 0xFFL);
            }
        }
        return -1;
    }

    private static String consonantKey(String w) {
        String s1 = GboardRamblerBanglaLexicon.skeleton1(w);
        int n = s1.length();
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            char c = s1.charAt(i);
            if ((c >= '\u09be' && c <= '\u09cc') || c == '\u09d7' || c == '\u0981') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static void addToBucket(HashMap<String, ArrayList<Integer>> map, String key, int id) {
        if (key == null || key.isEmpty()) {
            return;
        }
        ArrayList<Integer> list = map.get(key);
        if (list == null) {
            list = new ArrayList<>(4);
            map.put(key, list);
        }
        if (list.size() < MAX_BUCKET_ENTRIES) {
            list.add(id);
        }
    }

    private static HashMap<String, int[]> freezeBuckets(HashMap<String, ArrayList<Integer>> raw) {
        HashMap<String, int[]> frozen = new HashMap<>(raw.size() * 2);
        for (HashMap.Entry<String, ArrayList<Integer>> e : raw.entrySet()) {
            ArrayList<Integer> v = e.getValue();
            int[] arr = new int[v.size()];
            for (int i = 0; i < v.size(); i++) {
                arr[i] = v.get(i);
            }
            frozen.put(e.getKey(), arr);
        }
        return frozen;
    }

    private static void loadNow() {
        if (snapshot != null) {
            READY.countDown();
            return;
        }
        synchronized (GboardRamblerBanglaLM.class) {
            if (snapshot != null) {
                READY.countDown();
                return;
            }
            long t0 = System.nanoTime();
            try {
                byte[] gz = GboardRamblerBanglaLexicon.decodeBase64Chunks(
                        GboardRamblerBanglaLMData.lmGzipBase64Chunks());
                byte[] raw = gunzipAll(gz);
                if (raw.length < 16 || raw[0] != 'R' || raw[1] != 'B' || raw[2] != 'L' || raw[3] != 'M') {
                    throw new IllegalStateException("Invalid RBLM header");
                }
                int ver = u16(raw, 4);
                if (ver != 1) {
                    throw new IllegalStateException("Unsupported RBLM version: " + ver);
                }
                int vc = u16(raw, 6);
                int bc = s32(raw, 8);
                int vlen = s32(raw, 12);
                int pos = 16;
                String joined = new String(raw, pos, vlen, StandardCharsets.UTF_8);
                pos += vlen;

                String[] idToWord = joined.split("\n", vc);
                if (idToWord.length != vc) {
                    idToWord = Arrays.copyOf(idToWord, vc);
                }
                HashMap<String, Integer> wordToId = new HashMap<>(vc * 2);
                for (int i = 0; i < vc; i++) {
                    if (idToWord[i] == null) {
                        idToWord[i] = "";
                    }
                    wordToId.put(idToWord[i], i);
                }

                byte[] unigramQ = new byte[vc];
                System.arraycopy(raw, pos, unigramQ, 0, vc);
                pos += vc;

                int[] biW1 = new int[bc];
                int currW1 = 0;
                for (int i = 0; i < bc; i++) {
                    currW1 += u16(raw, pos + (i * 2));
                    biW1[i] = currW1;
                }
                pos += bc * 2;

                long[] bigramEntries = new long[bc];
                int qOff = pos + (bc * 2);
                for (int i = 0; i < bc; i++) {
                    int w2 = u16(raw, pos + (i * 2));
                    int qBi = raw[qOff + i] & 0xFF;
                    bigramEntries[i] = (((long) biW1[i]) << 24) | (((long) w2) << 8) | qBi;
                }

                HashMap<String, ArrayList<Integer>> rawS1 = new HashMap<>(TOP_SKEL_WORDS);
                HashMap<String, ArrayList<Integer>> rawS2 = new HashMap<>(TOP_SKEL_WORDS);
                HashMap<String, ArrayList<Integer>> rawCon = new HashMap<>(TOP_CON_WORDS);
                int skelLimit = Math.min(vc, TOP_SKEL_WORDS);
                for (int i = 0; i < skelLimit; i++) {
                    String w = idToWord[i];
                    if (w.length() < 2) {
                        continue;
                    }
                    addToBucket(rawS1, GboardRamblerBanglaLexicon.skeleton1(w), i);
                    addToBucket(rawS2, GboardRamblerBanglaLexicon.skeleton2(w), i);
                    if (i < TOP_CON_WORDS) {
                        addToBucket(rawCon, consonantKey(w), i);
                    }
                }

                snapshot = new Snapshot(
                        vc,
                        idToWord,
                        wordToId,
                        unigramQ,
                        bigramEntries,
                        freezeBuckets(rawS1),
                        freezeBuckets(rawS2),
                        freezeBuckets(rawCon));
                loadMs = (System.nanoTime() - t0) / 1_000_000L;
            } catch (Throwable err) {
                snapshot = new Snapshot(
                        0,
                        new String[0],
                        new HashMap<>(),
                        new byte[0],
                        new long[0],
                        new HashMap<>(),
                        new HashMap<>(),
                        new HashMap<>());
            } finally {
                READY.countDown();
            }
        }
    }

    private static byte[] gunzipAll(byte[] gz) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1_600_000);
        byte[] buf = new byte[16384];
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            int n;
            while ((n = gis.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
        }
        return out.toByteArray();
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static int s32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private static boolean containsBengali(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0980' && c <= '\u09ff') {
                return true;
            }
        }
        return false;
    }

    private static boolean isBnWordChar(char c) {
        return (c >= '\u0980' && c <= '\u09ff'
                && !(c >= '\u09e6' && c <= '\u09ef')
                && c != '\u0964' && c != '\u0965' && c != '\u09f7')
                || c == '\u200c'
                || c == '\u200d';
    }

    private static boolean isPureSpaces(String sep) {
        for (int i = 0; i < sep.length(); i++) {
            char c = sep.charAt(i);
            if (c != ' ' && c != '\t') {
                return false;
            }
        }
        return !sep.isEmpty();
    }

    private static boolean touchesHyphen(ArrayList<String> tokens, ArrayList<Boolean> isBnWord, int idx) {
        if (idx > 0 && !isBnWord.get(idx - 1)) {
            String left = tokens.get(idx - 1);
            if (!left.isEmpty() && isHyphen(left.charAt(left.length() - 1))) {
                return true;
            }
        }
        if (idx + 1 < tokens.size() && !isBnWord.get(idx + 1)) {
            String right = tokens.get(idx + 1);
            if (!right.isEmpty() && isHyphen(right.charAt(0))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHyphen(char c) {
        return c == '-' || c == '\u2010' || c == '\u2011' || c == '\u2012'
                || c == '\u2013' || c == '\u2014' || c == '\u2212';
    }
}
