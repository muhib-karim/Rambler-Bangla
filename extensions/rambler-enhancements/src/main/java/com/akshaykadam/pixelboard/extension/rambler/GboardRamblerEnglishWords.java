package com.akshaykadam.pixelboard.extension.rambler;

/**
 * Sorted lowercase ASCII English lexicon (20020 entries) moved from inline
 * {@code GZIP_BASE64_CHUNKS} into {@code assets/rambler_ml/english_words.bin.gz}.
 */
public final class GboardRamblerEnglishWords {
    static final int WORD_COUNT = 20020;
    static final int PACKED_BYTES = 135501;
    static final String ASSET_NAME = "english_words.bin.gz";

    private GboardRamblerEnglishWords() {}

    static String assetName() {
        return ASSET_NAME;
    }
}
