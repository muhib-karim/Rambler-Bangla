/*
 * Shobdo Ear FC22 causal streaming Bangla/Banglish ASR frontend + stateful ONNX decoder.
 * Ported 1:1 from muhib-karim/shobdo (Apache License 2.0).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs 100% offline streaming Bangladeshi Bangla + Banglish speech recognition on
 * {@code shobdo-ear-fc22-int8.onnx} + {@code shobdo-ear-meta.json} via {@link RamblerOrtBridge}.
 */
public final class RamblerShobdoEarEngine implements Closeable {
    public static final int SAMPLE_RATE = 16_000;
    public static final int WIN_LENGTH = 400;
    public static final int HOP_LENGTH = 160;
    public static final int N_FFT = 512;
    public static final int N_BINS = N_FFT / 2 + 1;
    public static final int N_MELS = 80;
    public static final double PREEMPH = 0.97;
    public static final double LOG_FLOOR = 1e-6;
    public static final int DEFAULT_CHUNK_MEL_FRAMES = 32;
    public static final int DEFAULT_BEAM_SIZE = 8;
    private static final double BLANK_SKIP_PROB = 0.995;

    private static final double[] HANN_WINDOW = buildHannWindow();
    private static final MelBin[] MEL_BANK = buildHtkMelBank();

    private static final String[] CACHE_NAMES = {
            "cache_k", "cache_v", "cache_conv", "cache_len", "cache_s1", "cache_s2", "cache_s3"
    };
    private static final long[][] DEFAULT_CACHE_SHAPES = {
            {14, 1, 4, 64, 64},
            {14, 1, 4, 64, 64},
            {14, 1, 256, 8},
            {1},
            {1, 1, 2, 80},
            {1, 128, 2, 40},
            {1, 128, 2, 20}
    };

    private static final class MelBin {
        final int[] kIndices;
        final float[] weights;

        MelBin(int[] kIndices, float[] weights) {
            this.kIndices = kIndices;
            this.weights = weights;
        }
    }

    private final List<String> pieces;
    private final int blankId;
    private final int beamSizeDefault;
    private final int chunkMelFrames;
    private final float[] melMean;
    private final float[] melInvStd;
    private final long[][] cacheShapes;
    private long sessionPtr;

    private RamblerShobdoEarEngine(
            long sessionPtr,
            List<String> pieces,
            int blankId,
            int beamSizeDefault,
            int chunkMelFrames,
            float[] melMean,
            float[] melInvStd,
            long[][] cacheShapes) {
        this.sessionPtr = sessionPtr;
        this.pieces = pieces;
        this.blankId = blankId;
        this.beamSizeDefault = beamSizeDefault;
        this.chunkMelFrames = chunkMelFrames;
        this.melMean = melMean;
        this.melInvStd = melInvStd;
        this.cacheShapes = cacheShapes;
    }

    public static RamblerShobdoEarEngine open(Context ctx, File packDir, int threads) throws Exception {
        if (packDir == null || !packDir.isDirectory()) {
            throw new IllegalArgumentException("Shobdo Ear model directory missing.");
        }
        File onnxFile = new File(packDir, "shobdo-ear-fc22-int8.onnx");
        File metaFile = new File(packDir, "shobdo-ear-meta.json");
        if (!onnxFile.isFile() || !metaFile.isFile()) {
            throw new IllegalStateException("Shobdo Ear files incomplete in " + packDir);
        }
        JSONObject meta = new JSONObject(readUtf8(metaFile));
        List<String> pieces = parsePieces(meta.optJSONArray("pieces"));
        int blankId = meta.optInt("blank_id", 0);
        int beamDefault = meta.optInt("beam_size_default", DEFAULT_BEAM_SIZE);
        int chunkFrames = meta.optInt("chunk_mel_frames", DEFAULT_CHUNK_MEL_FRAMES);
        float[] mean = parseFloatArray(meta.optJSONArray("mel_mean"), N_MELS);
        float[] invStd = parseFloatArray(meta.optJSONArray("mel_inv_std"), N_MELS);
        long[][] shapes = parseCacheShapes(meta.optJSONObject("cache_shapes"));

        long sess = RamblerOrtBridge.createSession(ctx, onnxFile.getAbsolutePath(), Math.max(1, Math.min(4, threads)));
        return new RamblerShobdoEarEngine(sess, pieces, blankId, beamDefault, chunkFrames, mean, invStd, shapes);
    }

    public synchronized String transcribePcm16(short[] pcm16, int count) {
        if (sessionPtr == 0L || pcm16 == null || count <= 0) return "";
        int n = Math.min(count, pcm16.length);
        float[] floats = new float[n];
        for (int i = 0; i < n; i++) {
            floats[i] = pcm16[i] / 32768.0f;
        }
        return transcribeFloatPcm(floats);
    }

    public synchronized String transcribeFloatPcm(float[] samples) {
        if (sessionPtr == 0L || samples == null || samples.length < WIN_LENGTH) return "";
        float[][] rawMel = extractLogMel(samples, null, null);
        int rawFrames = rawMel.length;
        if (rawFrames == 0) return "";

        float[] padVec = new float[N_MELS];
        float logFloor = (float) Math.log(LOG_FLOOR);
        if (melMean != null && melInvStd != null) {
            for (int f = 0; f < rawFrames; f++) {
                for (int m = 0; m < N_MELS; m++) {
                    rawMel[f][m] = (rawMel[f][m] - melMean[m]) * melInvStd[m];
                }
            }
            for (int m = 0; m < N_MELS; m++) {
                padVec[m] = (logFloor - melMean[m]) * melInvStd[m];
            }
        } else {
            Arrays.fill(padVec, logFloor);
        }

        // Initialize zeroed carry-over cache tensors
        float[][] caches = new float[CACHE_NAMES.length][];
        for (int c = 0; c < CACHE_NAMES.length; c++) {
            caches[c] = new float[product(cacheShapes[c])];
        }

        String[] inNames = new String[1 + CACHE_NAMES.length];
        int[] inTypes = new int[inNames.length];
        long[][] inShapes = new long[inNames.length][];
        String[] outNames = new String[1 + CACHE_NAMES.length];
        inNames[0] = "mel";
        inTypes[0] = RamblerOrtBridge.TYPE_FLOAT;
        inShapes[0] = new long[] {1, chunkMelFrames, N_MELS};
        outNames[0] = "log_probs";
        for (int c = 0; c < CACHE_NAMES.length; c++) {
            inNames[1 + c] = CACHE_NAMES[c];
            inTypes[1 + c] = RamblerOrtBridge.TYPE_FLOAT;
            inShapes[1 + c] = cacheShapes[c];
            outNames[1 + c] = "next_" + CACHE_NAMES[c];
        }

        int vocabSize = Math.max(1, pieces.size());
        ArrayList<float[]> lpRows = new ArrayList<>();
        float[] chunkFlat = new float[chunkMelFrames * N_MELS];

        for (int st = 0; st < rawFrames; st += chunkMelFrames) {
            int chunkLen = Math.min(chunkMelFrames, rawFrames - st);
            for (int r = 0; r < chunkMelFrames; r++) {
                float[] src = r < chunkLen ? rawMel[st + r] : padVec;
                System.arraycopy(src, 0, chunkFlat, r * N_MELS, N_MELS);
            }
            Object[] inBufs = new Object[inNames.length];
            inBufs[0] = chunkFlat;
            for (int c = 0; c < CACHE_NAMES.length; c++) {
                inBufs[1 + c] = caches[c];
            }
            RamblerOrtBridge.RunResult res = RamblerOrtBridge.run(
                    sessionPtr, inNames, inTypes, inBufs, inShapes, outNames);
            float[] chunkLogProbs = res.floatOutput(0);
            long[] lpShape = res.shapes[0];
            int tSteps = (lpShape != null && lpShape.length >= 2) ? (int) lpShape[1] : (chunkMelFrames / 8);
            int vDim = (lpShape != null && lpShape.length >= 3) ? (int) lpShape[2] : vocabSize;
            for (int t = 0; t < tSteps; t++) {
                float[] row = new float[vDim];
                System.arraycopy(chunkLogProbs, t * vDim, row, 0, vDim);
                lpRows.add(row);
            }
            for (int c = 0; c < CACHE_NAMES.length; c++) {
                caches[c] = res.floatOutput(1 + c);
            }
        }

        int keep = computeExpectedOutputSteps(rawFrames);
        int used = Math.min(keep, lpRows.size());
        float[][] trimmed = lpRows.subList(0, used).toArray(new float[0][]);
        return ctcPrefixBeamDecode(trimmed, pieces, beamSizeDefault, blankId);
    }

    static int computeExpectedOutputSteps(int rawFrames) {
        if (rawFrames <= 0) return 0;
        return Math.max((rawFrames + 7) / 8, 1);
    }

    @Override
    public synchronized void close() {
        if (sessionPtr != 0L) {
            RamblerOrtBridge.releaseSession(sessionPtr);
            sessionPtr = 0L;
        }
    }

    // --- Pure Java DSP & CTC Prefix Beam Search (1:1 shobdo_ear/frontend.py parity) ---

    public static float[][] extractLogMel(float[] pcm, float[] mean, float[] invStd) {
        if (pcm == null || pcm.length < WIN_LENGTH) return new float[0][];
        int n = pcm.length;
        double[] pre = new double[n];
        double prev = 0.0;
        for (int i = 0; i < n; i++) {
            double s = pcm[i];
            pre[i] = s - PREEMPH * prev;
            prev = s;
        }
        int nFrames = Math.max(0, (n - WIN_LENGTH) / HOP_LENGTH + 1);
        float[][] frames = new float[nFrames][N_MELS];
        double[] re = new double[N_FFT];
        double[] im = new double[N_FFT];
        double[] pwr = new double[N_BINS];

        for (int f = 0; f < nFrames; f++) {
            int st = f * HOP_LENGTH;
            Arrays.fill(re, 0.0);
            Arrays.fill(im, 0.0);
            for (int i = 0; i < WIN_LENGTH; i++) {
                re[i] = pre[st + i] * HANN_WINDOW[i];
            }
            computePowerSpectrum512(re, im, pwr);
            for (int m = 0; m < N_MELS; m++) {
                MelBin bin = MEL_BANK[m];
                double e = 0.0;
                for (int j = 0; j < bin.kIndices.length; j++) {
                    e += pwr[bin.kIndices[j]] * bin.weights[j];
                }
                double lv = Math.log(Math.max(e, LOG_FLOOR));
                if (mean != null && invStd != null) {
                    lv = (lv - mean[m]) * invStd[m];
                }
                frames[f][m] = (float) lv;
            }
        }
        return frames;
    }

    public static String ctcPrefixBeamDecode(
            float[][] logProbs, List<String> pieces, int beamSize, int blankId) {
        if (logProbs == null || logProbs.length == 0 || beamSize <= 0 || pieces == null || pieces.isEmpty()) {
            return "";
        }
        final int candK = Math.max(beamSize, 8);
        Map<TokenPrefix, double[]> beams = new HashMap<>();
        beams.put(TokenPrefix.EMPTY, new double[] {0.0, Double.NEGATIVE_INFINITY});

        for (float[] row : logProbs) {
            if (row == null || blankId < 0 || blankId >= row.length) continue;
            int vLen = row.length;
            double pBlank = row[blankId];
            if (Math.exp(pBlank) > BLANK_SKIP_PROB) {
                Map<TokenPrefix, double[]> nextSkip = new HashMap<>(beams.size());
                for (Map.Entry<TokenPrefix, double[]> e : beams.entrySet()) {
                    double ptot = logAdd(e.getValue()[0], e.getValue()[1]);
                    nextSkip.put(e.getKey(), new double[] {ptot + pBlank, Double.NEGATIVE_INFINITY});
                }
                beams = nextSkip;
                continue;
            }

            List<int[]> topIndices = new ArrayList<>();
            float maxRow = Float.NEGATIVE_INFINITY;
            for (float v : row) if (v > maxRow) maxRow = v;
            double cutoff = maxRow - 10.0;
            for (int v = 0; v < vLen; v++) {
                if (v != blankId && row[v] >= cutoff) {
                    topIndices.add(new int[] {v});
                }
            }
            if (topIndices.size() > candK) {
                topIndices.sort((a, b) -> {
                    int c = Float.compare(row[b[0]], row[a[0]]);
                    return c != 0 ? c : Integer.compare(a[0], b[0]);
                });
                topIndices = topIndices.subList(0, candK);
            }

            Map<TokenPrefix, double[]> nxt = new HashMap<>();
            for (Map.Entry<TokenPrefix, double[]> e : beams.entrySet()) {
                TokenPrefix prefix = e.getKey();
                double pb = e.getValue()[0];
                double pnb = e.getValue()[1];
                double ptot = logAdd(pb, pnb);
                addBlank(nxt, prefix, ptot + pBlank);

                int endT = prefix.last();
                for (int[] idxBox : topIndices) {
                    int c = idxBox[0];
                    double lpc = row[c];
                    if (c == endT) {
                        if (pnb != Double.NEGATIVE_INFINITY) {
                            addNonBlank(nxt, prefix, pnb + lpc);
                        }
                        if (pb != Double.NEGATIVE_INFINITY) {
                            addNonBlank(nxt, prefix.append(c), pb + lpc);
                        }
                    } else {
                        addNonBlank(nxt, prefix.append(c), ptot + lpc);
                    }
                }
            }

            List<Map.Entry<TokenPrefix, double[]>> ranked = new ArrayList<>(nxt.entrySet());
            ranked.sort((a, b) -> {
                double sa = logAdd(a.getValue()[0], a.getValue()[1]);
                double sb = logAdd(b.getValue()[0], b.getValue()[1]);
                int cmp = Double.compare(sb, sa);
                return cmp != 0 ? cmp : a.getKey().compareTo(b.getKey());
            });
            beams = new HashMap<>(beamSize);
            for (int i = 0; i < Math.min(beamSize, ranked.size()); i++) {
                beams.put(ranked.get(i).getKey(), ranked.get(i).getValue());
            }
        }

        TokenPrefix best = TokenPrefix.EMPTY;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (Map.Entry<TokenPrefix, double[]> e : beams.entrySet()) {
            double s = logAdd(e.getValue()[0], e.getValue()[1]);
            if (s > bestScore) {
                bestScore = s;
                best = e.getKey();
            }
        }
        return piecesToText(best.tokens, pieces);
    }

    public static String piecesToText(int[] tokenIds, List<String> pieces) {
        if (tokenIds == null || pieces == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int id : tokenIds) {
            if (id >= 0 && id < pieces.size()) {
                String p = pieces.get(id);
                if (!"<blank>".equals(p) && !"<unk>".equals(p)) {
                    sb.append(p);
                }
            }
        }
        String raw = sb.toString().replace('\u2581', ' ').trim();
        if (raw.isEmpty()) return "";
        String norm = Normalizer.normalize(raw, Normalizer.Form.NFC);
        if (norm.indexOf('\u09bc') >= 0) {
            norm = norm.replace("\u09a1\u09bc", "\u09dc")
                    .replace("\u09a2\u09bc", "\u09dd")
                    .replace("\u09af\u09bc", "\u09df");
        }
        return norm.trim().replaceAll("\\s+", " ");
    }

    private static final class TokenPrefix implements Comparable<TokenPrefix> {
        static final TokenPrefix EMPTY = new TokenPrefix(new int[0]);
        final int[] tokens;

        TokenPrefix(int[] tokens) { this.tokens = tokens; }
        int last() { return tokens.length == 0 ? -1 : tokens[tokens.length - 1]; }
        TokenPrefix append(int t) {
            int[] next = Arrays.copyOf(tokens, tokens.length + 1);
            next[tokens.length] = t;
            return new TokenPrefix(next);
        }
        @Override public int hashCode() { return Arrays.hashCode(tokens); }
        @Override public boolean equals(Object o) {
            return o instanceof TokenPrefix tp && Arrays.equals(tokens, tp.tokens);
        }
        @Override public int compareTo(TokenPrefix o) {
            int n = Math.min(tokens.length, o.tokens.length);
            for (int i = 0; i < n; i++) {
                int c = Integer.compare(tokens[i], o.tokens[i]);
                if (c != 0) return c;
            }
            return Integer.compare(tokens.length, o.tokens.length);
        }
    }

    private static void addBlank(Map<TokenPrefix, double[]> map, TokenPrefix p, double v) {
        double[] cur = map.get(p);
        if (cur == null) map.put(p, new double[] {v, Double.NEGATIVE_INFINITY});
        else cur[0] = logAdd(cur[0], v);
    }

    private static void addNonBlank(Map<TokenPrefix, double[]> map, TokenPrefix p, double v) {
        double[] cur = map.get(p);
        if (cur == null) map.put(p, new double[] {Double.NEGATIVE_INFINITY, v});
        else cur[1] = logAdd(cur[1], v);
    }

    private static double logAdd(double a, double b) {
        if (a == Double.NEGATIVE_INFINITY) return b;
        if (b == Double.NEGATIVE_INFINITY) return a;
        if (a < b) { double t = a; a = b; b = t; }
        return a + Math.log1p(Math.exp(b - a));
    }

    private static void computePowerSpectrum512(double[] re, double[] im, double[] pwr) {
        int j = 0;
        for (int i = 1; i < N_FFT; i++) {
            int bit = N_FFT >> 1;
            while ((j & bit) != 0) {
                j ^= bit;
                bit >>= 1;
            }
            j ^= bit;
            if (i < j) {
                double tr = re[i];
                re[i] = re[j];
                re[j] = tr;
            }
        }
        for (int len = 2; len <= N_FFT; len <<= 1) {
            int half = len >> 1;
            double ang = -2.0 * Math.PI / len;
            double wlenR = Math.cos(ang);
            double wlenI = Math.sin(ang);
            for (int i = 0; i < N_FFT; i += len) {
                double wr = 1.0;
                double wi = 0.0;
                for (int k = 0; k < half; k++) {
                    int idx1 = i + k;
                    int idx2 = idx1 + half;
                    double ur = re[idx1];
                    double ui = im[idx1];
                    double vr = re[idx2] * wr - im[idx2] * wi;
                    double vi = re[idx2] * wi + im[idx2] * wr;
                    re[idx1] = ur + vr;
                    im[idx1] = ui + vi;
                    re[idx2] = ur - vr;
                    im[idx2] = ui - vi;
                    double nwr = wr * wlenR - wi * wlenI;
                    wi = wr * wlenI + wi * wlenR;
                    wr = nwr;
                }
            }
        }
        for (int k = 0; k < N_BINS; k++) {
            pwr[k] = re[k] * re[k] + im[k] * im[k];
        }
    }

    private static double[] buildHannWindow() {
        double[] w = new double[WIN_LENGTH];
        for (int i = 0; i < WIN_LENGTH; i++) {
            w[i] = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / WIN_LENGTH);
        }
        return w;
    }

    private static MelBin[] buildHtkMelBank() {
        double mLo = 2595.0 * Math.log10(1.0 + 0.0 / 700.0);
        double mHi = 2595.0 * Math.log10(1.0 + 8000.0 / 700.0);
        double[] hzPts = new double[N_MELS + 2];
        for (int i = 0; i < hzPts.length; i++) {
            double mel = mLo + (mHi - mLo) * i / (N_MELS + 1);
            hzPts[i] = 700.0 * (Math.pow(10.0, mel / 2595.0) - 1.0);
        }
        MelBin[] bank = new MelBin[N_MELS];
        for (int m = 0; m < N_MELS; m++) {
            double left = hzPts[m];
            double center = hzPts[m + 1];
            double right = hzPts[m + 2];
            ArrayList<Integer> ks = new ArrayList<>();
            ArrayList<Float> ws = new ArrayList<>();
            for (int k = 0; k < N_BINS; k++) {
                double f = SAMPLE_RATE * k / (double) N_FFT;
                double w = 0.0;
                if (left < f && f < center) {
                    w = (f - left) / Math.max(center - left, 1e-12);
                } else if (center <= f && f < right) {
                    w = (right - f) / Math.max(right - center, 1e-12);
                }
                if (w > 0.0) {
                    ks.add(k);
                    ws.add((float) w);
                }
            }
            int[] idxArr = new int[ks.size()];
            float[] wArr = new float[ws.size()];
            for (int j = 0; j < ks.size(); j++) {
                idxArr[j] = ks.get(j);
                wArr[j] = ws.get(j);
            }
            bank[m] = new MelBin(idxArr, wArr);
        }
        return bank;
    }

    private static List<String> parsePieces(JSONArray arr) {
        if (arr == null) return Collections.singletonList("<blank>");
        ArrayList<String> list = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            list.add(arr.optString(i, ""));
        }
        return Collections.unmodifiableList(list);
    }

    private static float[] parseFloatArray(JSONArray arr, int expectedLen) {
        if (arr == null || arr.length() < expectedLen) return null;
        float[] out = new float[expectedLen];
        for (int i = 0; i < expectedLen; i++) {
            out[i] = (float) arr.optDouble(i, 0.0);
        }
        return out;
    }

    private static long[][] parseCacheShapes(JSONObject obj) {
        long[][] shapes = new long[CACHE_NAMES.length][];
        for (int i = 0; i < CACHE_NAMES.length; i++) {
            JSONArray a = obj == null ? null : obj.optJSONArray(CACHE_NAMES[i]);
            if (a != null && a.length() > 0) {
                shapes[i] = new long[a.length()];
                for (int d = 0; d < a.length(); d++) shapes[i][d] = a.optLong(d, 1L);
            } else {
                shapes[i] = DEFAULT_CACHE_SHAPES[i];
            }
        }
        return shapes;
    }

    private static int product(long[] shape) {
        int p = 1;
        for (long d : shape) p *= (int) d;
        return p;
    }

    private static String readUtf8(File f) throws Exception {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < b.length) {
                int r = in.read(b, off, b.length - off);
                if (r < 0) break;
                off += r;
            }
        }
        return new String(b, StandardCharsets.UTF_8);
    }
}
