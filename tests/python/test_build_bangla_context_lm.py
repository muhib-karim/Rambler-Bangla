#!/usr/bin/env python3
"""Integrity & schema checks for the statistical Bengali Context LM binary table."""
import os
import re
import struct
import sys
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SCRIPTS = os.path.join(ROOT, "scripts")
if SCRIPTS not in sys.path:
    sys.path.insert(0, SCRIPTS)

import build_bangla_context_lm as builder

LM_JAVA = os.path.join(
    ROOT,
    "extensions/rambler-enhancements/src/main/java/com/akshaykadam/pixelboard/extension/rambler",
    "GboardRamblerBanglaLMData.java",
)
LEX_JAVA = os.path.join(
    ROOT,
    "extensions/rambler-enhancements/src/main/java/com/akshaykadam/pixelboard/extension/rambler",
    "GboardRamblerBanglaLexiconData.java",
)


class BanglaContextLmDataTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = builder.decode_java_gzip_chunks(
            builder.pathlib.Path(LM_JAVA), "lmGzipBase64Chunks"
        )
        cls.valid = builder.load_valid_lexicon(builder.pathlib.Path(LEX_JAVA))

    def test_header_vocab_and_bigrams_decode_cleanly(self):
        magic, version, vocab_cnt, bi_cnt = struct.unpack_from(">4sHHI", self.raw, 0)
        self.assertEqual(magic, b"RBLM")
        self.assertIn(version, (1, 2))
        self.assertGreaterEqual(vocab_cnt, 10000)
        self.assertLessEqual(vocab_cnt, 32768)
        self.assertGreaterEqual(bi_cnt, 50000)

        if version == 1:
            skip_cnt = 0
            vocab_len = struct.unpack_from(">I", self.raw, 12)[0]
            off = 16
        else:
            skip_cnt = struct.unpack_from(">I", self.raw, 12)[0]
            vocab_len = struct.unpack_from(">I", self.raw, 16)[0]
            off = 20
            self.assertGreaterEqual(skip_cnt, 10000)
        vocab = self.raw[off : off + vocab_len].decode("utf-8").split("\n")
        off += vocab_len
        self.assertEqual(len(vocab), vocab_cnt)
        allowed_vocab = self.valid | builder.ONE_CHAR_BN_ALLOWED
        for w in vocab:
            self.assertTrue(
                w in allowed_vocab,
                f"LM vocab word missing from lexicon: {w}",
            )

        off += vocab_cnt  # unigram quantized bytes
        self._verify_pair_table(off, bi_cnt, vocab_cnt)
        off += bi_cnt * 5
        if skip_cnt > 0:
            self._verify_pair_table(off, skip_cnt, vocab_cnt)
            off += skip_cnt * 5
        self.assertEqual(len(self.raw), off)

    def _verify_pair_table(self, off: int, count: int, vocab_cnt: int):
        w1_off = off
        w2_off = w1_off + count * 2
        prev_w1 = 0
        prev_pair = (-1, -1)
        for i in range(count):
            dw1 = struct.unpack_from(">H", self.raw, w1_off + i * 2)[0]
            w1 = prev_w1 + dw1
            prev_w1 = w1
            w2 = struct.unpack_from(">H", self.raw, w2_off + i * 2)[0]
            self.assertLess(w1, vocab_cnt)
            self.assertLess(w2, vocab_cnt)
            self.assertGreater((w1, w2), prev_pair)
            prev_pair = (w1, w2)


if __name__ == "__main__":
    unittest.main()
