/*
 * Pinned catalog of verified on-device ASR, VAD & repair model packs (Apache-2.0 / MIT / CC-BY-4.0).
 *
 * Copyright (C) 2026 muhib-karim & Rambler Bangla contributors
 * Licensed under the GNU General Public License v3.0. See LICENSE and ATTRIBUTION.md.
 */
package dev.abotmaker.ramblerenhancements;

import android.app.ActivityManager;
import android.content.Context;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Curated offline speech model catalog combining:
 * <ul>
 *   <li><b>Shobdo Ear FC22 (INT8):</b> 23.3 MB causal streaming Bangladeshi Bangla + Banglish CTC</li>
 *   <li><b>Shobdo Sense (INT8):</b> 48.4 MB offline Bangla script &amp; ASR repair</li>
 *   <li><b>Silero VAD (INT8):</b> 213 KB speech pause detector for Humming-style chunk streaming</li>
 *   <li><b>NVIDIA Parakeet (Fast 110M / Best 0.6B / Multi v3):</b> CC-BY-4.0 via sherpa-onnx</li>
 *   <li><b>SenseVoice &amp; Whisper (Tiny / Base INT8):</b> 99-language multilingual fallback</li>
 * </ul>
 */
public final class RamblerOfflineModelCatalog {
    public static final String PACK_SILERO_VAD = "silero-vad-int8";
    public static final String PACK_SHOBDO_EAR = "shobdo-ear-fc22-int8";
    public static final String PACK_SHOBDO_SENSE = "shobdo-sense-v2-int8";
    public static final String PACK_PARAKEET_FAST = "parakeet-tdt-ctc-110m-en-int8";
    public static final String PACK_PARAKEET_BEST = "parakeet-tdt-0.6b-v2-en-int8";
    public static final String PACK_PARAKEET_MULTI = "parakeet-tdt-0.6b-v3-multi-int8";
    public static final String PACK_SENSEVOICE = "sensevoice-multi-int8";
    public static final String PACK_WHISPER_TINY = "whisper-tiny-multi-int8";
    public static final String PACK_WHISPER_BASE = "whisper-base-multi-int8";
    public static final String PACK_NMT_BN_EN = "nmt-bn-en-int8";
    public static final String PACK_NMT_EN_BN = "nmt-en-bn-int8";
    public static final String PACK_NMT_MUL_EN = "nmt-mul-en-int8";
    public static final String PACK_NMT_EN_MUL = "nmt-en-mul-int8";

    public static final String ENGINE_TYPE_VAD = "silero_vad_onnx";
    public static final String ENGINE_TYPE_SHOBDO_EAR = "shobdo_ear_ort";
    public static final String ENGINE_TYPE_SHOBDO_SENSE = "shobdo_sense_ort";
    public static final String ENGINE_TYPE_SHERPA_NEMO_CTC = "sherpa_nemo_ctc";
    public static final String ENGINE_TYPE_SHERPA_NEMO_TRANSDUCER = "sherpa_nemo_transducer";
    public static final String ENGINE_TYPE_SHERPA_SENSEVOICE = "sherpa_sensevoice";
    public static final String ENGINE_TYPE_SHERPA_WHISPER = "sherpa_whisper";
    public static final String ENGINE_TYPE_ONNX_NMT = "onnx_nmt_translate";

    private static final String SHOBDO_V2_BASE =
            "https://github.com/muhib-karim/shobdo/releases/download/v2.0.0/";
    private static final String SHERPA_ASR_BASE =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/";
    private static final String NMT_V1_BASE =
            "https://github.com/muhib-karim/Rambler-Bangla/releases/download/offline-nmt-models-v1/";

    /** Verified target ISO-639-1 codes supported directly by {@link #PACK_NMT_EN_MUL} via {@code >>iso3<<} prefix tokens. */
    public static final java.util.Set<String> EN_MUL_SUPPORTED_TARGETS = Collections.unmodifiableSet(
            new java.util.HashSet<>(Arrays.asList(
                    "af", "ar", "bn", "ca", "cs", "da", "de", "el", "es", "fa", "fi", "fr",
                    "gu", "he", "hi", "hu", "id", "it", "ja", "mr", "ms", "nl", "no", "pa",
                    "pl", "pt", "ro", "ru", "si", "sv", "ta", "te", "th", "tr", "uk", "ur",
                    "vi", "zh")));

    public static final class TranslationHop {
        public final String packId;
        public final String sourceLang;
        public final String targetLang;

        public TranslationHop(String packId, String sourceLang, String targetLang) {
            this.packId = packId;
            this.sourceLang = sourceLang;
            this.targetLang = targetLang;
        }
    }

    private static final List<RamblerDirectAsrModelManager.ModelPackDescriptor> OFFLINE_PACKS =
            Collections.unmodifiableList(Arrays.asList(
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_SILERO_VAD,
                            "Silero VAD (INT8, Humming Pause Detector)",
                            ENGINE_TYPE_VAD,
                            212_860L,
                            SHERPA_ASR_BASE + "silero_vad.int8.onnx",
                            "c36d490aff5ab924ca6c7aeec4d8f6bd3d22db6fa17611b9c5b17eae58ac3a20",
                            Collections.singletonList("silero_vad.int8.onnx"),
                            null,
                            512,
                            16,
                            "213 KB Silero VAD v4/v5 ONNX model powering 400ms Humming pause segmentation."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_SHOBDO_EAR,
                            "Shobdo Ear FC22 (Bangladeshi Bangla + Banglish)",
                            ENGINE_TYPE_SHOBDO_EAR,
                            23_331_738L,
                            SHOBDO_V2_BASE + "shobdo-ear-fc22-int8.onnx",
                            "67e1f130f4417a85f4e35056cafd88909cab18a5b91abfa2322c40dbc92c08ca",
                            Arrays.asList("shobdo-ear-fc22-int8.onnx", "shobdo-ear-meta.json"),
                            Arrays.asList(
                                    new RamblerDirectAsrModelManager.PackFileSpec(
                                            "shobdo-ear-fc22-int8.onnx",
                                            23_306_086L,
                                            SHOBDO_V2_BASE + "shobdo-ear-fc22-int8.onnx",
                                            "67e1f130f4417a85f4e35056cafd88909cab18a5b91abfa2322c40dbc92c08ca"),
                                    new RamblerDirectAsrModelManager.PackFileSpec(
                                            "shobdo-ear-meta.json",
                                            25_652L,
                                            SHOBDO_V2_BASE + "shobdo-ear-meta.json",
                                            "a3f263d3f0618f6073ac6d27fc8e0cc236534129a4aae90cf858f6cd1350d1a9")),
                            1000,
                            65,
                            "23.3 MB Apache-2.0 causal streaming Bangladeshi Bangla + Banglish ASR (~65 MB RAM)."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_SHOBDO_SENSE,
                            "Shobdo Sense v2 (Banglish -> Bangla & Repair)",
                            ENGINE_TYPE_SHOBDO_SENSE,
                            48_469_413L,
                            SHOBDO_V2_BASE + "shobdo-sense-encoder-int8.onnx",
                            "24667a2ef795c3f38a369c7f21d9c2bac2604b68dc628ed4bb1c49bbc85c1d80",
                            Arrays.asList(
                                    "shobdo-sense-encoder-int8.onnx",
                                    "shobdo-sense-decoder-int8.onnx",
                                    "shobdo-sense-tokenizer.json",
                                    "shobdo-sense-meta.json"),
                            Arrays.asList(
                                    new RamblerDirectAsrModelManager.PackFileSpec(
                                            "shobdo-sense-encoder-int8.onnx",
                                            21_179_183L,
                                            SHOBDO_V2_BASE + "shobdo-sense-encoder-int8.onnx",
                                            "24667a2ef795c3f38a369c7f21d9c2bac2604b68dc628ed4bb1c49bbc85c1d80"),
                                    new RamblerDirectAsrModelManager.PackFileSpec(
                                            "shobdo-sense-decoder-int8.onnx",
                                            26_972_332L,
                                            SHOBDO_V2_BASE + "shobdo-sense-decoder-int8.onnx",
                                            "18b816c8cab1d72fa61102a600eeb3f097b899ebf4e5e9476bad9bb9baab38cc"),
                                    new RamblerDirectAsrModelManager.PackFileSpec(
                                            "shobdo-sense-tokenizer.json",
                                            313_179L,
                                            SHOBDO_V2_BASE + "shobdo-sense-tokenizer.json",
                                            "968e2e0d562df433e5aa50b99069aa6de8ff3f3a888a7e19b9ad86e5cb4b0d10"),
                                    new RamblerDirectAsrModelManager.PackFileSpec(
                                            "shobdo-sense-meta.json",
                                            4_719L,
                                            SHOBDO_V2_BASE + "shobdo-sense-meta.json",
                                            "808d54eb23f0d7a002923706348d24f747f18166ff296dc6867898d16ff264c6")),
                            1500,
                            110,
                            "48.5 MB Apache-2.0 offline Banglish transliteration & Bangla ASR error correction."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_PARAKEET_FAST,
                            "Parakeet 110M Fast (English, 104 MB)",
                            ENGINE_TYPE_SHERPA_NEMO_CTC,
                            104_337_827L,
                            SHERPA_ASR_BASE + "sherpa-onnx-nemo-parakeet_tdt_ctc_110m-en-36000-int8.tar.bz2",
                            "17f945007b52ccd8b7200ffc7c5652e9e8e961dfdf479cefcabd06cf5703630b",
                            Arrays.asList("model.int8.onnx", "tokens.txt"),
                            null,
                            2500,
                            500,
                            "Instant English dictation (2.7% LibriSpeech WER, CC-BY-4.0 via sherpa-onnx)."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_PARAKEET_BEST,
                            "Parakeet 0.6B v2 Best (English, 482 MB)",
                            ENGINE_TYPE_SHERPA_NEMO_TRANSDUCER,
                            482_440_461L,
                            SHERPA_ASR_BASE + "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
                            "6fc4426b54aa549a0019b8a75b8dea59164e71790a37ac56a045ad57f915f714",
                            Arrays.asList("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
                            null,
                            5500,
                            1300,
                            "Highest-accuracy English model (1.8% WER; requires 6 GB+ RAM device)."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_PARAKEET_MULTI,
                            "Parakeet 0.6B v3 Multilingual (25 Euro Langs, 488 MB)",
                            ENGINE_TYPE_SHERPA_NEMO_TRANSDUCER,
                            488_251_891L,
                            SHERPA_ASR_BASE + "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
                            "a2bc508667e1016024d4a335627c1f3d866a0b9e70a2279fed299b18e756e3d1",
                            Arrays.asList("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
                            null,
                            5500,
                            1200,
                            "English + 24 European languages with auto language detection (requires 6 GB+ RAM)."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_SENSEVOICE,
                            "SenseVoice Small (EN / ZH / JA / KO / YUE, 166 MB)",
                            ENGINE_TYPE_SHERPA_SENSEVOICE,
                            165_783_878L,
                            SHERPA_ASR_BASE + "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2",
                            "7305f7905bfcf77fa0b39388a313f3da35c68d971661a65475b56fb2162c8e63",
                            Arrays.asList("model.int8.onnx", "tokens.txt"),
                            null,
                            2000,
                            380,
                            "Fast non-autoregressive CJK + English multilingual ASR via sherpa-onnx."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_WHISPER_TINY,
                            "Whisper Tiny INT8 (99 Languages incl. BN, 116 MB)",
                            ENGINE_TYPE_SHERPA_WHISPER,
                            116_204_861L,
                            SHERPA_ASR_BASE + "sherpa-onnx-whisper-tiny.tar.bz2",
                            "c46116994e539aa165266d96b325252728429c12535eb9d8b6a2b10f129e66b1",
                            Arrays.asList("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt"),
                            null,
                            1200,
                            180,
                            "Compact 99-language INT8 Whisper pack (Bangla, Hindi, Arabic, Urdu, French, etc.)."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_WHISPER_BASE,
                            "Whisper Base INT8 (99 Languages Higher Accuracy, 208 MB)",
                            ENGINE_TYPE_SHERPA_WHISPER,
                            207_557_382L,
                            SHERPA_ASR_BASE + "sherpa-onnx-whisper-base.tar.bz2",
                            "911b2083efd7c0dca2ac3b358b75222660dc09fb716d64fbfc417ba6c99ff3de",
                            Arrays.asList("base-encoder.int8.onnx", "base-decoder.int8.onnx", "base-tokens.txt"),
                            null,
                            2000,
                            320,
                            "Higher-accuracy 99-language INT8 Whisper pack for global multilingual dictation.")));

    private static final List<RamblerDirectAsrModelManager.ModelPackDescriptor> OFFLINE_TRANSLATE_PACKS =
            Collections.unmodifiableList(Arrays.asList(
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_NMT_BN_EN,
                            "Offline NMT: Bangla -> English (INT8)",
                            ENGINE_TYPE_ONNX_NMT,
                            176_610_900L,
                            NMT_V1_BASE + "rambler-nmt-bn-en-int8.zip",
                            "57046637ba004c0ec927aef843ec2c170524ed683c16625032f7cd38f06160f4",
                            Arrays.asList("encoder_int8.onnx", "decoder_int8.onnx", "tokenizer.json", "meta.json"),
                            null,
                            1500,
                            160,
                            "Apache-2.0 Helsinki-NLP OPUS-MT INT8 ONNX model translating Bangla -> English offline."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_NMT_EN_BN,
                            "Offline NMT: English -> Bangla (INT8)",
                            ENGINE_TYPE_ONNX_NMT,
                            172_396_005L,
                            NMT_V1_BASE + "rambler-nmt-en-bn-int8.zip",
                            "7b27424f753e56f45c953dad8d9fc7acfcee4232a456d768ce017ad7798faef2",
                            Arrays.asList("encoder_int8.onnx", "decoder_int8.onnx", "tokenizer.json", "meta.json"),
                            null,
                            1500,
                            160,
                            "Apache-2.0 OPUS-MT INT8 ONNX model translating English -> natural Bangla offline."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_NMT_MUL_EN,
                            "Offline NMT: Multilingual -> English (INT8)",
                            ENGINE_TYPE_ONNX_NMT,
                            168_593_566L,
                            NMT_V1_BASE + "rambler-nmt-mul-en-int8.zip",
                            "3d289751f9e58e35d5f55521107dd5232a29bc3ec63a51e8693a894f3518519c",
                            Arrays.asList("encoder_int8.onnx", "decoder_int8.onnx", "tokenizer.json", "meta.json"),
                            null,
                            1500,
                            160,
                            "Apache-2.0 Helsinki-NLP mul->en INT8 ONNX pack (ES, FR, DE, AR, HI, BN, JA, ZH + more -> EN)."),
                    new RamblerDirectAsrModelManager.ModelPackDescriptor(
                            PACK_NMT_EN_MUL,
                            "Offline NMT: English -> 38 Languages (INT8)",
                            ENGINE_TYPE_ONNX_NMT,
                            169_177_288L,
                            NMT_V1_BASE + "rambler-nmt-en-mul-int8.zip",
                            "96ec5bb845cb874ca90ca1a68ff22b6a88acc67726bdb810b7990800459a8af2",
                            Arrays.asList("encoder_int8.onnx", "decoder_int8.onnx", "tokenizer.json", "meta.json"),
                            null,
                            1500,
                            160,
                            "Apache-2.0 Helsinki-NLP en->mul INT8 ONNX pack covering 38 target languages + English pivot.")));

    private RamblerOfflineModelCatalog() {}

    public static List<RamblerDirectAsrModelManager.ModelPackDescriptor> getOfflineVoicePacks() {
        return OFFLINE_PACKS;
    }

    public static List<RamblerDirectAsrModelManager.ModelPackDescriptor> getOfflineTranslatePacks() {
        return OFFLINE_TRANSLATE_PACKS;
    }

    public static List<RamblerDirectAsrModelManager.ModelPackDescriptor> getAllOfflinePacks() {
        java.util.ArrayList<RamblerDirectAsrModelManager.ModelPackDescriptor> all =
                new java.util.ArrayList<>(OFFLINE_PACKS.size() + OFFLINE_TRANSLATE_PACKS.size());
        all.addAll(OFFLINE_PACKS);
        all.addAll(OFFLINE_TRANSLATE_PACKS);
        return Collections.unmodifiableList(all);
    }

    public static RamblerDirectAsrModelManager.ModelPackDescriptor findPack(String id) {
        if (id == null) return null;
        String needle = id.trim();
        for (RamblerDirectAsrModelManager.ModelPackDescriptor p : OFFLINE_PACKS) {
            if (p.id.equals(needle)) return p;
        }
        for (RamblerDirectAsrModelManager.ModelPackDescriptor p : OFFLINE_TRANSLATE_PACKS) {
            if (p.id.equals(needle)) return p;
        }
        return null;
    }

    public static long queryDeviceTotalRamMb(Context ctx) {
        if (ctx == null) return 0L;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return 0L;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem > 0L ? (mi.totalMem / (1024L * 1024L)) : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static boolean fitsDeviceRam(RamblerDirectAsrModelManager.ModelPackDescriptor pack, long totalRamMb) {
        if (pack == null) return false;
        return totalRamMb <= 0L || pack.minRamMb <= 0 || totalRamMb >= pack.minRamMb;
    }

    /** Resolves which installed pack to run for {@code (engineId, languageCode)}, or {@code null} if none installed. */
    public static RamblerDirectAsrModelManager.ModelPackDescriptor resolveInstalledPackFor(
            Context ctx, String engineId, String languageCode) {
        if (ctx == null) return null;
        String eng = HexOfflineSettings.normalizeEngine(engineId);
        String lang = HexOfflineSettings.normalizeLanguage(languageCode);

        if (HexOfflineSettings.ENGINE_SHOBDO_BANGLA.equals(eng)) {
            return firstInstalled(ctx, PACK_SHOBDO_EAR, PACK_WHISPER_BASE, PACK_WHISPER_TINY);
        }
        if (HexOfflineSettings.ENGINE_PARAKEET_TDT.equals(eng)) {
            return firstInstalled(ctx, PACK_PARAKEET_BEST, PACK_PARAKEET_MULTI, PACK_PARAKEET_FAST);
        }
        if (HexOfflineSettings.ENGINE_SENSEVOICE.equals(eng)) {
            return firstInstalled(ctx, PACK_SENSEVOICE, PACK_WHISPER_BASE, PACK_WHISPER_TINY);
        }
        if (HexOfflineSettings.ENGINE_WHISPER_BASE.equals(eng)) {
            return firstInstalled(ctx, PACK_WHISPER_BASE, PACK_WHISPER_TINY);
        }
        if (HexOfflineSettings.ENGINE_WHISPER_TINY.equals(eng)) {
            return firstInstalled(ctx, PACK_WHISPER_TINY, PACK_WHISPER_BASE);
        }

        // ENGINE_AUTO smart routing based on dictation language
        if ("bn".equals(lang)) {
            return firstInstalled(ctx, PACK_SHOBDO_EAR, PACK_WHISPER_BASE, PACK_WHISPER_TINY);
        }
        if ("en".equals(lang)) {
            return firstInstalled(ctx, PACK_PARAKEET_FAST, PACK_PARAKEET_BEST,
                    PACK_PARAKEET_MULTI, PACK_SENSEVOICE, PACK_WHISPER_BASE, PACK_WHISPER_TINY);
        }
        if ("zh".equals(lang) || "ja".equals(lang) || "ko".equals(lang)) {
            return firstInstalled(ctx, PACK_SENSEVOICE, PACK_WHISPER_BASE, PACK_WHISPER_TINY);
        }
        if ("es".equals(lang) || "fr".equals(lang) || "de".equals(lang)
                || "it".equals(lang) || "pt".equals(lang) || "nl".equals(lang) || "pl".equals(lang)) {
            return firstInstalled(ctx, PACK_PARAKEET_MULTI, PACK_WHISPER_BASE, PACK_WHISPER_TINY);
        }
        // "auto" or any other of the 99 languages -> Shobdo/Parakeet/Whisper fallback
        return firstInstalled(ctx, PACK_SHOBDO_EAR, PACK_WHISPER_BASE, PACK_WHISPER_TINY,
                PACK_PARAKEET_MULTI, PACK_PARAKEET_FAST, PACK_SENSEVOICE);
    }

    public static RamblerDirectAsrModelManager.ModelPackDescriptor recommendedPackFor(String engineId, String languageCode) {
        String eng = HexOfflineSettings.normalizeEngine(engineId);
        String lang = HexOfflineSettings.normalizeLanguage(languageCode);
        return switch (eng) {
            case HexOfflineSettings.ENGINE_SHOBDO_BANGLA -> findPack(PACK_SHOBDO_EAR);
            case HexOfflineSettings.ENGINE_PARAKEET_TDT -> findPack(PACK_PARAKEET_FAST);
            case HexOfflineSettings.ENGINE_SENSEVOICE -> findPack(PACK_SENSEVOICE);
            case HexOfflineSettings.ENGINE_WHISPER_BASE -> findPack(PACK_WHISPER_BASE);
            case HexOfflineSettings.ENGINE_WHISPER_TINY -> findPack(PACK_WHISPER_TINY);
            default -> {
                if ("bn".equals(lang)) yield findPack(PACK_SHOBDO_EAR);
                if ("en".equals(lang)) yield findPack(PACK_PARAKEET_FAST);
                if ("zh".equals(lang) || "ja".equals(lang) || "ko".equals(lang)) yield findPack(PACK_SENSEVOICE);
                yield findPack(PACK_WHISPER_TINY);
            }
        };
    }

    private static RamblerDirectAsrModelManager.ModelPackDescriptor firstInstalled(Context ctx, String... ids) {
        for (String id : ids) {
            RamblerDirectAsrModelManager.ModelPackDescriptor pack = findPack(id);
            if (pack != null && RamblerDirectAsrModelManager.isPackInstalled(ctx, pack)) {
                return pack;
            }
        }
        return null;
    }

    /**
     * Resolves a 1-hop direct or 2-hop English-pivot offline NMT execution plan using installed
     * packs, or an empty list if required packs are absent or target language is unsupported.
     */
    public static List<TranslationHop> resolveTranslationPlan(
            Context ctx, String sourceLang, String targetLang, String sampleText) {
        if (ctx == null) return Collections.emptyList();
        java.util.Set<String> installed = new java.util.HashSet<>();
        for (RamblerDirectAsrModelManager.ModelPackDescriptor p : OFFLINE_TRANSLATE_PACKS) {
            if (RamblerDirectAsrModelManager.isPackInstalled(ctx, p)) {
                installed.add(p.id);
            }
        }
        return resolveTranslationPlanFromInstalled(installed, sourceLang, targetLang, sampleText);
    }

    static List<TranslationHop> resolveTranslationPlanFromInstalled(
            java.util.Set<String> installedIds, String sourceLang, String targetLang, String sampleText) {
        if (installedIds == null || installedIds.isEmpty()) return Collections.emptyList();
        String src = RamblerVoiceTranslateSettings.normalizeSourceCode(sourceLang);
        String dst = RamblerVoiceTranslateSettings.normalizeTargetCode(targetLang);
        if (src.equals(dst)) return Collections.emptyList();

        if ("auto".equals(src) && sampleText != null && !sampleText.trim().isEmpty()) {
            String detected = RamblerVoiceTranslateEngine.detectScriptHeuristic(sampleText);
            if (detected != null) {
                if (detected.equals(dst)) return Collections.emptyList();
                src = detected;
            }
        }

        if ("en".equals(dst)) {
            String toEnPack = resolveSourceToEnPack(installedIds, src);
            if (toEnPack == null) return Collections.emptyList();
            return Collections.singletonList(new TranslationHop(toEnPack, src, "en"));
        }

        if ("en".equals(src)) {
            String fromEnPack = resolveEnToTargetPack(installedIds, dst);
            if (fromEnPack == null) return Collections.emptyList();
            return Collections.singletonList(new TranslationHop(fromEnPack, "en", dst));
        }

        if ("auto".equals(src)) {
            // Auto without explicit text (e.g. readiness pre-check) or undetected Latin script:
            // allow if direct en->dst exists (for spoken English) or 2-hop mul->en->dst exists.
            String fromEnPack = resolveEnToTargetPack(installedIds, dst);
            if (fromEnPack == null) return Collections.emptyList();
            if (sampleText == null || sampleText.trim().isEmpty()) {
                return Collections.singletonList(new TranslationHop(fromEnPack, "en", dst));
            }
            if (installedIds.contains(PACK_NMT_MUL_EN)) {
                return Arrays.asList(
                        new TranslationHop(PACK_NMT_MUL_EN, "auto", "en"),
                        new TranslationHop(fromEnPack, "en", dst));
            }
            return Collections.singletonList(new TranslationHop(fromEnPack, "en", dst));
        }

        // 2-hop English pivot: src -> en -> dst
        String hop1 = resolveSourceToEnPack(installedIds, src);
        String hop2 = resolveEnToTargetPack(installedIds, dst);
        if (hop1 == null || hop2 == null) return Collections.emptyList();
        return Arrays.asList(
                new TranslationHop(hop1, src, "en"),
                new TranslationHop(hop2, "en", dst));
    }

    public static List<RamblerDirectAsrModelManager.ModelPackDescriptor> recommendedTranslatePacksFor(
            String sourceLang, String targetLang) {
        String src = RamblerVoiceTranslateSettings.normalizeSourceCode(sourceLang);
        String dst = RamblerVoiceTranslateSettings.normalizeTargetCode(targetLang);
        if (src.equals(dst)) return Collections.emptyList();
        java.util.ArrayList<RamblerDirectAsrModelManager.ModelPackDescriptor> out = new java.util.ArrayList<>(2);
        if ("en".equals(dst)) {
            RamblerDirectAsrModelManager.ModelPackDescriptor p =
                    findPack("bn".equals(src) ? PACK_NMT_BN_EN : PACK_NMT_MUL_EN);
            if (p != null) out.add(p);
            return out;
        }
        if ("en".equals(src) || "auto".equals(src)) {
            if (!"en".equals(src) && !"bn".equals(dst)) {
                RamblerDirectAsrModelManager.ModelPackDescriptor p1 = findPack(PACK_NMT_MUL_EN);
                if (p1 != null) out.add(p1);
            }
            if ("bn".equals(dst)) {
                RamblerDirectAsrModelManager.ModelPackDescriptor p = findPack(PACK_NMT_EN_BN);
                if (p != null) out.add(p);
            } else if (EN_MUL_SUPPORTED_TARGETS.contains(dst)) {
                RamblerDirectAsrModelManager.ModelPackDescriptor p = findPack(PACK_NMT_EN_MUL);
                if (p != null) out.add(p);
            }
            return out;
        }
        RamblerDirectAsrModelManager.ModelPackDescriptor hop1 =
                findPack("bn".equals(src) ? PACK_NMT_BN_EN : PACK_NMT_MUL_EN);
        RamblerDirectAsrModelManager.ModelPackDescriptor hop2 =
                "bn".equals(dst) ? findPack(PACK_NMT_EN_BN)
                        : (EN_MUL_SUPPORTED_TARGETS.contains(dst) ? findPack(PACK_NMT_EN_MUL) : null);
        if (hop1 != null && hop2 != null) {
            out.add(hop1);
            out.add(hop2);
        }
        return out;
    }

    private static String resolveSourceToEnPack(java.util.Set<String> installedIds, String src) {
        if ("bn".equals(src)) {
            if (installedIds.contains(PACK_NMT_BN_EN)) return PACK_NMT_BN_EN;
            return installedIds.contains(PACK_NMT_MUL_EN) ? PACK_NMT_MUL_EN : null;
        }
        if ("auto".equals(src)) {
            if (installedIds.contains(PACK_NMT_MUL_EN)) return PACK_NMT_MUL_EN;
            return installedIds.contains(PACK_NMT_BN_EN) ? PACK_NMT_BN_EN : null;
        }
        return installedIds.contains(PACK_NMT_MUL_EN) ? PACK_NMT_MUL_EN : null;
    }

    private static String resolveEnToTargetPack(java.util.Set<String> installedIds, String dst) {
        if ("bn".equals(dst)) {
            if (installedIds.contains(PACK_NMT_EN_BN)) return PACK_NMT_EN_BN;
            return installedIds.contains(PACK_NMT_EN_MUL) ? PACK_NMT_EN_MUL : null;
        }
        if (EN_MUL_SUPPORTED_TARGETS.contains(dst) && installedIds.contains(PACK_NMT_EN_MUL)) {
            return PACK_NMT_EN_MUL;
        }
        return null;
    }
}
