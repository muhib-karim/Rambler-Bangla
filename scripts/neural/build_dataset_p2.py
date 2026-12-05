#!/usr/bin/env python3
"""Phase 2: Strict Zero-Leakage Holdout Lockbox + 4-Pillar Bangla & Mixed Dataset Builder.

Outputs under /content/data_p2/:
  - eval_holdout.jsonl      (8 strict holdout buckets, locked FIRST)
  - train.jsonl / val.jsonl (deduplicated, zero holdout leakage)
  - sp_train_{src,tgt}.{bin,idx} & sp_val_{src,tgt}.{bin,idx} (uint16 pretokenized)
  - p2_stats.json           (pillar/mode/identity/leakage audit)
"""
import argparse
import bz2
import collections
import csv
import gc
import gzip
import hashlib
import heapq
import html
import io
import json
import math
import os
import pathlib
import random
import re
import shutil
import struct
import tarfile
import time
import unicodedata
import urllib.request
import zipfile

import numpy as np
import sentencepiece as spm


BUNDLE = pathlib.Path("/content/bundle")
WORK = pathlib.Path("/content/p2_work")
OUT_DIR = pathlib.Path("/content/data_p2")
STATUS_PATH = pathlib.Path("/content/p2_status.json")
SEED = 42

BN_CHAR_RE = re.compile(r"[\u0980-\u09ff]")
LATIN_CHAR_RE = re.compile(r"[A-Za-z]")
SENTINEL_OR_DIGIT_RE = re.compile(r"__P\d+__|[0-9]+")
SENTINEL_RE = re.compile(r"__P\d+__")
PUNCT_STRIP_RE = re.compile(r"[।॥.,!?;:'\"“”‘’—–\-…()\[\]{}/\\]+")
SPACE_BEFORE_PUNCT_RE = re.compile(r"\s+([।॥,?!;:])")
MULTI_SPACE_RE = re.compile(r"\s+")

# Archaic -> modern Bangla Academy standard spellings (strict word boundaries)
MODERN_SPELLING_MAP = {
    "জরুরী": "জরুরি",
    "সরকারী": "সরকারি",
    "গাড়ী": "গাড়ি",
    "বাড়ী": "বাড়ি",
    "শাড়ী": "শাড়ি",
    "কাহিনী": "কাহিনি",
    "শ্রেণী": "শ্রেণি",
    "ধরণ": "ধরন",
    "ধারনা": "ধারণা",
    "দুরে": "দূরে",
    "উচিৎ": "উচিত",
    "জিনিষ": "জিনিস",
    "পুরষ্কার": "পুরস্কার",
    "নিশ্চই": "নিশ্চয়ই",
    "ষ্টেশন": "স্টেশন",
    "মাষ্টার": "মাস্টার",
    "পোষ্ট": "পোস্ট",
    "বেশী": "বেশি",
    "দেরী": "দেরি",
    "বাকী": "বাকি",
    "নীচে": "নিচে",
    "চাকরী": "চাকরি",
    "দামী": "দামি",
    "রাজী": "রাজি",
    "বিদেশী": "বিদেশি",
    "ডিগ্রী": "ডিগ্রি",
    "আসামী": "আসামি",
    "দাবী": "দাবি",
    "গরীব": "গরিব",
    "ডাইনী": "ডাইনি",
    "মুরগী": "মুরগি",
    "দাদী": "দাদি",
    "ঠাণ্ডা": "ঠান্ডা",
    "প্লীজ": "প্লিজ",
    "তৈরী": "তৈরি",
    "ইংরেজী": "ইংরেজি",
    "পাখী": "পাখি",
    "ইতিমধ্যে": "ইতোমধ্যে",
    "মূহুর্ত": "মুহূর্ত",
    "মুহুর্ত": "মুহূর্ত",
    "অদ্ভূত": "অদ্ভুত",
    "পরিস্কার": "পরিষ্কার",
    "আবিস্কার": "আবিষ্কার",
    "সাধারন": "সাধারণ",
    "কারন": "কারণ",
    "দূর্ঘটনা": "দুর্ঘটনা",
    "দূর্নীতি": "দুর্নীতি",
    "দূর্বল": "দুর্বল",
    "ভূল": "ভুল",
    "সাক্ষাত": "সাক্ষাৎ",
    "যাবত": "যাবৎ",
    "টীম": "টিম",
    "কীবোর্ড": "কিবোর্ড",
    "কীবোর্ডে": "কিবোর্ডে",
}
MODERN_SPELLING_RE = re.compile(
    r"(?<![\u0980-\u09ff])(" + "|".join(re.escape(k) for k in sorted(MODERN_SPELLING_MAP, key=len, reverse=True)) + r")(?![\u0980-\u09ff])"
)

ASCII_TO_BN = str.maketrans("0123456789", "০১২৩৪৫৬৭৮৯")
BN_TO_ASCII = str.maketrans("০১২৩৪৫৬৭৮৯", "0123456789")


# Populated dynamically from /content/ugm_safe_chars.json or spiece.model at startup so 0% chance of <unk>/byte tokens!
UGM_SAFE_SET: set[str] = set()
UGM_BYTE_IDS: set[int] = set()


def get_byte_token_ids(sp: spm.SentencePieceProcessor) -> set[int]:
    byte_fn = getattr(sp, "is_byte", None) or getattr(sp, "IsByte", None)
    byte_re = re.compile(r"^<0x[0-9A-Fa-f]{2}>$")
    out = set()
    for i in range(sp.vocab_size()):
        if (byte_fn is not None and byte_fn(i)) or byte_re.match(sp.id_to_piece(i)):
            out.add(i)
    return out


def init_ugm_safe_chars(sp: spm.SentencePieceProcessor):
    UGM_SAFE_SET.clear()
    UGM_BYTE_IDS.clear()
    UGM_BYTE_IDS.update(get_byte_token_ids(sp))
    safe_json = pathlib.Path("/content/ugm_safe_chars.json")
    if safe_json.is_file():
        chars = json.loads(safe_json.read_text(encoding="utf-8"))
        UGM_SAFE_SET.update(chars)
        UGM_SAFE_SET.add(" ")
        print(f"UGM_SAFE_SET loaded from {safe_json}: {len(UGM_SAFE_SET)} chars, {len(UGM_BYTE_IDS)} byte_ids", flush=True)
        return
    candidates = (
        [chr(c) for c in range(32, 127)]
        + ["\n", "\t", "।", "॥", "—", "–", "…", "‘", "’", "“", "”", "৳", "\u200c", "\u200d"]
        + [chr(c) for c in range(0x0980, 0x0A00)]
    )
    for ch in candidates:
        ids = sp.encode(ch)
        if ids and (2 not in ids) and not any(t in UGM_BYTE_IDS for t in ids):
            UGM_SAFE_SET.add(ch)
    UGM_SAFE_SET.add(" ")
    print(f"UGM_SAFE_SET initialized fallback: {len(UGM_SAFE_SET)} chars verified zero-<unk>/zero-byte", flush=True)


def sanitize_ugm(s: str) -> str:
    if not s:
        return ""
    s = s.replace("\xa0", " ").replace("\u200b", "")
    if not UGM_SAFE_SET:
        cleaned = "".join(ch for ch in s if ord(ch) >= 32)
        return MULTI_SPACE_RE.sub(" ", cleaned).strip()
    cleaned = "".join(ch for ch in s if ch in UGM_SAFE_SET)
    return MULTI_SPACE_RE.sub(" ", cleaned).strip()


def write_status(stage: str, **kwargs):
    data = {"stage": stage, "ts": time.time(), **kwargs}
    STATUS_PATH.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"[P2:{stage}] {json.dumps(kwargs, ensure_ascii=False)}", flush=True)


def convert_digits_safe(text: str, to_bengali: bool) -> str:
    """Converts digits WITHOUT mutating __P0__..__P9__ sentinels."""
    parts = SENTINEL_RE.split(text)
    seps = SENTINEL_RE.findall(text)
    trans = ASCII_TO_BN if to_bengali else BN_TO_ASCII
    out = []
    for i, part in enumerate(parts):
        out.append(part.translate(trans))
        if i < len(seps):
            out.append(seps[i])
    return "".join(out)


def canon_bn_target(text: str, mode: int = 0) -> str:
    s = unicodedata.normalize("NFC", text).strip()
    if not s:
        return ""
    s = s.replace("\u09bc\u09bc", "\u09bc")
    s = s.replace("\u09cd\u09df", "\u09cd\u09af").replace("\u09cd\u09af\u09bc", "\u09cd\u09af")
    s = MODERN_SPELLING_RE.sub(lambda m: MODERN_SPELLING_MAP[m.group(1)], s)
    s = SPACE_BEFORE_PUNCT_RE.sub(r"\1", s)
    s = sanitize_ugm(MULTI_SPACE_RE.sub(" ", s).strip())
    if mode in (0, 2) and BN_CHAR_RE.search(s):
        s = re.sub(r"([\u0980-\u09ff০-৯0-9])\.$", r"\1।", s)
    if mode == 0:
        s = convert_digits_safe(s, to_bengali=True)
    elif mode == 2:
        s = convert_digits_safe(s, to_bengali=False)
    return s


def norm_key(s: str) -> str:
    s = unicodedata.normalize("NFC", s).lower().strip()
    s = PUNCT_STRIP_RE.sub(" ", s)
    s = MULTI_SPACE_RE.sub(" ", s).strip()
    return s


def ngrams_8(s: str) -> list[tuple[str, ...]]:
    ws = norm_key(s).split()
    if len(ws) < 8:
        return []
    return [tuple(ws[i : i + 8]) for i in range(len(ws) - 7)]


FORBIDDEN_EXACT: set[str] = set()
FORBIDDEN_NGRAMS: set[tuple[str, ...]] = set()


def lock_holdout_text(s: str):
    k = norm_key(s)
    if k:
        FORBIDDEN_EXACT.add(k)
    for ng in ngrams_8(s):
        FORBIDDEN_NGRAMS.add(ng)


def is_leaked(s: str) -> bool:
    if norm_key(s) in FORBIDDEN_EXACT:
        return True
    for ng in ngrams_8(s):
        if ng in FORBIDDEN_NGRAMS:
            return True
    return False


def edit_distance_seq(a, b) -> int:
    if a == b:
        return 0
    la, lb = len(a), len(b)
    if la == 0:
        return lb
    if lb == 0:
        return la
    if la < lb:
        a, b = b, a
        la, lb = lb, la
    prev = list(range(lb + 1))
    for i, ca in enumerate(a, 1):
        curr = [i]
        for j, cb in enumerate(b, 1):
            curr.append(min(curr[-1] + 1, prev[j] + 1, prev[j - 1] + (0 if ca == cb else 1)))
        prev = curr
    return prev[-1]


# Simple rule-based Bengali -> Banglish phonetic fallback + English -> Bengali loan fallback
BN_TO_LATIN_CHAR = {
    "অ": "o", "আ": "a", "ই": "i", "ঈ": "i", "উ": "u", "ঊ": "u", "ঋ": "ri",
    "এ": "e", "ঐ": "oi", "ও": "o", "ঔ": "ou",
    "া": "a", "ি": "i", "ী": "i", "ু": "u", "ূ": "u", "ৃ": "ri",
    "ে": "e", "ৈ": "oi", "ো": "o", "ৌ": "ou", "ঁ": "", "ং": "ng", "ঃ": "h", "ৎ": "t",
    "ক": "k", "খ": "kh", "গ": "g", "ঘ": "gh", "ঙ": "ng",
    "চ": "ch", "ছ": "ch", "জ": "j", "ঝ": "jh", "ঞ": "n",
    "ট": "t", "ঠ": "th", "ড": "d", "ঢ": "dh", "ণ": "n",
    "ত": "t", "থ": "th", "দ": "d", "ধ": "dh", "ন": "n",
    "প": "p", "ফ": "f", "ব": "b", "ভ": "v", "ম": "m",
    "য": "j", "র": "r", "ল": "l", "শ": "sh", "ষ": "sh", "স": "s", "হ": "h",
    "ড়": "r", "ঢ়": "rh", "য়": "y", "্": "",
}


def bn_word_to_roman_fallback(w: str, rng: random.Random) -> str:
    w = unicodedata.normalize("NFC", w)
    out = []
    n = len(w)
    for i, ch in enumerate(w):
        if ch == "\u09cd":
            continue
        if ch in BN_TO_LATIN_CHAR:
            c = BN_TO_LATIN_CHAR[ch]
            if ch == "শ" and rng.random() < 0.35:
                c = "s"
            elif ch == "ভ" and rng.random() < 0.45:
                c = "bh"
            elif ch == "জ" and rng.random() < 0.2:
                c = "z"
            elif ch == "ছ" and rng.random() < 0.35:
                c = "s" if i > 0 else "chh"
            elif ch == "ো" and rng.random() < 0.25:
                c = "oo"
            out.append(c)
            # Inherent vowel 'o'/'a' after consonant when next isn't kar/hasanta/end
            if "\u0995" <= ch <= "\u09b9" or ch in "ড়ঢ়য়":
                nxt = w[i + 1] if i + 1 < n else ""
                if nxt and nxt not in "ািীুূৃেৈোৌ্ংঃৎঁ" and i + 1 < n:
                    if "\u0995" <= nxt <= "\u09b9" or nxt in "ড়ঢ়য়":
                        out.append(rng.choice(["o", "a", "o"]))
    res = "".join(out)
    return res if res else w


def load_resources():
    valid_bn = set((BUNDLE / "valid_bn.txt").read_text(encoding="utf-8").splitlines())
    spoken_bn = [l.strip() for l in (BUNDLE / "spoken_bn.txt").read_text(encoding="utf-8").splitlines() if l.strip()]

    loan_en_to_bn = {}
    bn_to_loan_en = collections.defaultdict(list)
    for line in (BUNDLE / "loan_en_bn.tsv").read_text(encoding="utf-8").splitlines():
        if "\t" in line:
            en, bn = line.split("\t", 1)
            en_l = en.strip().lower()
            bn_c = canon_bn_target(bn, mode=0)
            if en_l and bn_c:
                loan_en_to_bn[en_l] = bn_c
                bn_to_loan_en[bn_c].append(en_l)

    curated_loans = {}
    for line in (BUNDLE / "loan_curated.tsv").read_text(encoding="utf-8").splitlines():
        if "\t" in line:
            en, bn = line.split("\t", 1)
            curated_loans[en.strip().lower()] = canon_bn_target(bn, mode=0)
    loan_en_to_bn.update(curated_loans)
    extra_en_loans = {
        "a": "আ", "i": "আই", "u": "ইউ", "ok": "ওকে", "okay": "ওকে",
        "isn't": "ইজন্ট", "don't": "ডোন্ট", "can't": "কান্ট", "won't": "ওন্ট",
        "didn't": "ডিডন্ট", "doesn't": "ডাজন্ট", "haven't": "হ্যাভন্ট",
        "aren't": "আরন্ট", "wasn't": "ওয়াজন্ট", "i'm": "আইম", "it's": "ইটস",
        "that's": "দ্যাটস", "what's": "হোয়াটস", "there's": "দেয়ার্স",
        "let's": "লেটস", "you're": "ইউআর", "we're": "উইআর", "they're": "দেয়ার",
    }
    for ek, ev in extra_en_loans.items():
        loan_en_to_bn.setdefault(ek, canon_bn_target(ev, mode=0))
        bn_to_loan_en[canon_bn_target(ev, mode=0)].append(ek)

    # Multi-variant reverse map from Banglish table + Aksharantar ben.zip
    bn_to_romans = collections.defaultdict(list)
    roman_to_bn = {}
    for line in (BUNDLE / "banglish_bn.tsv").read_text(encoding="utf-8").splitlines():
        if "\t" in line:
            rom, bn = line.split("\t", 1)
            rom_l = rom.strip().lower()
            bn_c = canon_bn_target(bn, mode=0)
            if rom_l and bn_c:
                roman_to_bn[rom_l] = bn_c
                if len(bn_to_romans[bn_c]) < 6 and rom_l not in bn_to_romans[bn_c]:
                    bn_to_romans[bn_c].append(rom_l)

    with zipfile.ZipFile(BUNDLE / "ben.zip", "r") as zf:
        for name in zf.namelist():
            if not name.endswith(".json"):
                continue
            with zf.open(name) as f:
                for raw_line in f:
                    try:
                        obj = json.loads(raw_line)
                    except Exception:
                        continue
                    en = str(obj.get("english word", "")).strip().lower()
                    bn = canon_bn_target(str(obj.get("native word", "")).strip(), mode=0)
                    if en and bn and bn in valid_bn and en.isascii() and en.isalpha():
                        lst = bn_to_romans[bn]
                        if len(lst) < 6 and en not in lst:
                            lst.append(en)

    # Spelling & phrase corruptions (good -> list[bad])
    good_to_bad_words = collections.defaultdict(list)
    for line in (BUNDLE / "spelling_fixes.tsv").read_text(encoding="utf-8").splitlines():
        if "\t" in line:
            bad, good = line.split("\t", 1)
            good_c = canon_bn_target(good, mode=0)
            bad_c = unicodedata.normalize("NFC", bad.strip())
            if bad_c != good_c:
                good_to_bad_words[good_c].append(bad_c)

    good_to_bad_phrases = []
    for fn in ("phrase_fixes.tsv", "prefix_phrase_fixes.tsv"):
        for line in (BUNDLE / fn).read_text(encoding="utf-8").splitlines():
            if "\t" in line:
                bad, good = line.split("\t", 1)
                good_to_bad_phrases.append((unicodedata.normalize("NFC", bad), unicodedata.normalize("NFC", good)))

    en_50k = []
    for line in (BUNDLE / "en_50k.txt").read_text(encoding="utf-8").splitlines():
        parts = line.split()
        if parts and parts[0].isalpha():
            en_50k.append(parts[0].lower())
    en_vocab = set(en_50k) | set((BUNDLE / "english_words_repo.txt").read_text(encoding="utf-8").splitlines()) | set(loan_en_to_bn.keys())

    collision_map = {}
    for line in (BUNDLE / "collision_bangla.tsv").read_text(encoding="utf-8").splitlines():
        if "\t" in line:
            k, v = line.split("\t", 1)
            collision_map[k.strip().lower()] = canon_bn_target(v, mode=0)

    return {
        "valid_bn": valid_bn,
        "spoken_bn": spoken_bn,
        "spoken_bn_set": set(spoken_bn),
        "valid_set": valid_bn | set(spoken_bn),
        "loan_en_to_bn": loan_en_to_bn,
        "curated_loans": curated_loans,
        "bn_to_loan_en": bn_to_loan_en,
        "bn_to_romans": bn_to_romans,
        "roman_to_bn": roman_to_bn,
        "good_to_bad_words": good_to_bad_words,
        "good_to_bad_phrases": good_to_bad_phrases,
        "en_vocab": en_vocab,
        "collision_map": collision_map,
    }


def compound_en_to_bn(word: str, loan_map: dict[str, str]) -> str | None:
    lo = word.lower().strip(".,!?;:\"'()[]")
    if lo in loan_map:
        return loan_map[lo]
    if lo.endswith("'s") and lo[:-2] in loan_map:
        return loan_map[lo[:-2]] + "স"
    # Try splitting compound words like foolproof, darkmode, autolearn, touchscreen
    if len(lo) >= 6 and lo.isalpha():
        for i in range(3, len(lo) - 2):
            left, right = lo[:i], lo[i:]
            if left in loan_map and right in loan_map:
                return loan_map[left] + loan_map[right]
    return None


def load_openslr53_utt_map(optional: bool = False) -> dict[str, tuple[str, str]]:
    slr_dir = WORK / "openslr53"
    tsv_candidates = list(slr_dir.rglob("utt_spk_text.tsv"))
    if not tsv_candidates:
        if optional:
            return {}
        assert tsv_candidates, "Missing utt_spk_text.tsv in OpenSLR-53!"
    utt_map = {}
    for tp in tsv_candidates:
        with open(tp, "r", encoding="utf-8", errors="replace") as f:
            for line in f:
                parts = line.rstrip("\n").split("\t")
                if len(parts) >= 3:
                    uid, spk, txt = parts[0].strip(), parts[1].strip(), parts[2].strip()
                    if uid and txt:
                        utt_map[uid] = (spk, txt)
    return utt_map


def sanitize_emp_subs(emp_raw: dict, res: dict) -> dict[str, list[str]]:
    """Keep only pure Bengali (>=3 chars, no punctuation) empirical noise substitutions absent from valid_bn/spoken_bn_set."""
    pure_bn = re.compile(r"^[\u0980-\u09ff]{3,}$")
    valid_set = res["valid_set"]
    clean = {}
    for gold_w, noise_list in emp_raw.items():
        if not pure_bn.match(gold_w):
            continue
        kept = []
        for nw in noise_list:
            if nw != gold_w and pure_bn.match(nw) and nw not in valid_set and nw not in kept:
                kept.append(nw)
        if kept:
            clean[gold_w] = kept[:4]
    return clean


def fetch_openslr53(res: dict | None = None) -> tuple[dict[str, tuple[str, str]], list[tuple[str, str, str]]]:
    """Ingests OpenSLR-53 transcripts (utt_spk_text.tsv) + real audio clips across all 5 shards of
    SKNahin/open-large-bengali-asr-data: extracts up to 85k speaker-disjoint wav2vec2 pairs across shards 0..4
    plus up to 15k new shard-1 audio clips for BanglaASR transcription (reusing cached shard-0 Whisper & eval).
    """
    from huggingface_hub import hf_hub_download
    import pyarrow.parquet as pq

    slr_dir = WORK / "openslr53"
    clips_dir = slr_dir / "clips"
    clips_v2_dir = slr_dir / "clips_v2"
    slr_dir.mkdir(parents=True, exist_ok=True)
    clips_dir.mkdir(parents=True, exist_ok=True)
    clips_v2_dir.mkdir(parents=True, exist_ok=True)
    (WORK / "whisper_cache").mkdir(parents=True, exist_ok=True)

    tsv_path = slr_dir / "utt_spk_text.tsv"
    if not tsv_path.is_file() or tsv_path.stat().st_size < 10_000_000:
        cached_tsv = pathlib.Path("/tmp/utt_test.tsv")
        if cached_tsv.is_file() and cached_tsv.stat().st_size > 10_000_000:
            shutil.copy2(cached_tsv, tsv_path)
        else:
            rc = os.system(f"curl -4 -fL --retry 3 --connect-timeout 20 -o {tsv_path}.tmp 'http://www.openslr.org/resources/53/utt_spk_text.tsv' && mv {tsv_path}.tmp {tsv_path}")
            assert rc == 0 and tsv_path.is_file() and tsv_path.stat().st_size > 10_000_000, "Failed to fetch OpenSLR-53 utt_spk_text.tsv!"

    utt_map = load_openslr53_utt_map()

    # Always lock ALL transcripts from held-out speakers (hash(spk) % 20 == 0) + cached eval_openslr BEFORE touching shards!
    heldout_slr_path = WORK / "heldout_slr_texts.json"
    heldout_slr_texts = []
    for uid, (spk, txt) in utt_map.items():
        if int(hashlib.md5(spk.encode("utf-8")).hexdigest(), 16) % 20 == 0:
            g = canon_bn_target(txt, mode=0)
            if g:
                lock_holdout_text(g)
                heldout_slr_texts.append(g)
    heldout_slr_path.write_text(json.dumps(heldout_slr_texts, ensure_ascii=False), encoding="utf-8")

    eval_slr_cache = WORK / "whisper_cache/eval_openslr.jsonl"
    need_heldout_clips = not eval_slr_cache.is_file()
    if eval_slr_cache.is_file():
        for line in eval_slr_cache.read_text(encoding="utf-8").splitlines():
            if line.strip():
                r = json.loads(line)
                lock_holdout_text(r["input"])
                lock_holdout_text(r["target"])

    clip_files_v2 = list(clips_v2_dir.glob("*.mp3"))
    w2v_v2_cache = WORK / "whisper_cache/train_wav2vec2_v2.jsonl"

    if len(clip_files_v2) < 14000 or not w2v_v2_cache.is_file() or (need_heldout_clips and len(list(clips_dir.glob("*.mp3"))) < 1500):
        heldout_saved = len(list(clips_dir.glob("*.mp3")))
        train_v2_saved = len(clip_files_v2)
        seen_w2v = set()
        w2v_pairs = []
        for shard_idx in range(5):
            pq_path = hf_hub_download(
                "SKNahin/open-large-bengali-asr-data",
                f"data/openslr-0000{shard_idx}-of-00005.parquet",
                repo_type="dataset",
            )
            pf = pq.ParquetFile(pq_path)
            for rg in range(pf.num_row_groups):
                rows = pf.read_row_group(rg).to_pylist()
                for row in rows:
                    aud = row.get("audio")
                    if not isinstance(aud, dict):
                        continue
                    apath = aud.get("path") or ""
                    abytes = aud.get("bytes")
                    if not apath or not abytes:
                        continue
                    uid = pathlib.Path(apath).stem
                    if uid.startswith("openslr_"):
                        uid = uid[len("openslr_"):]
                    if uid not in utt_map:
                        continue
                    spk, txt = utt_map[uid]
                    is_heldout = (int(hashlib.md5(spk.encode("utf-8")).hexdigest(), 16) % 20 == 0)
                    if is_heldout:
                        if need_heldout_clips and heldout_saved < 2000:
                            fp = clips_dir / f"{uid}.mp3"
                            if not fp.is_file():
                                fp.write_bytes(abytes)
                                heldout_saved += 1
                        continue
                    gold_c = canon_bn_target(txt, mode=0)
                    if not gold_c or is_leaked(gold_c):
                        continue
                    if shard_idx in (0, 1) and train_v2_saved < 18000:
                        fp2 = clips_v2_dir / f"{uid}.mp3"
                        if not fp2.is_file():
                            fp2.write_bytes(abytes)
                            train_v2_saved += 1
                    w2v = str(row.get("wav2vec2pred") or "").strip()
                    if w2v and len(w2v_pairs) < 85000:
                        pred_c = unicodedata.normalize("NFC", MULTI_SPACE_RE.sub(" ", w2v).strip())
                        if pred_c and BN_CHAR_RE.search(pred_c) and not is_leaked(pred_c):
                            # Add trailing । to both src & tgt on 75% of pairs lacking punctuation to align with Whisper
                            if pred_c[-1] not in "।?!." and gold_c[-1] not in "।?!.":
                                if int(hashlib.md5(uid.encode("utf-8")).hexdigest(), 16) % 4 != 0:
                                    pred_c = pred_c + "।"
                                    gold_c = gold_c + "।"
                            ed = edit_distance_seq(pred_c, gold_c)
                            cer_v = ed / max(1, len(gold_c))
                            lr = len(pred_c) / max(1, len(gold_c))
                            if 0.02 <= cer_v <= 0.45 and 0.55 <= lr <= 1.65:
                                key = (pred_c, gold_c)
                                if key not in seen_w2v:
                                    seen_w2v.add(key)
                                    w2v_pairs.append({"src": pred_c, "tgt": gold_c, "cer": round(cer_v, 3)})
                if shard_idx >= 1 and train_v2_saved >= 18000 and len(w2v_pairs) >= 85000:
                    break
            print(f"Processed openslr shard {shard_idx}/4: clips_v2={train_v2_saved}, wav2vec2={len(w2v_pairs)}", flush=True)
            if len(w2v_pairs) >= 85000 and train_v2_saved >= 18000:
                break
        with open(w2v_v2_cache, "w", encoding="utf-8") as fw:
            for item in w2v_pairs:
                fw.write(json.dumps(item, ensure_ascii=False) + "\n")
        print(f"Extracted 5-shard OpenSLR-53 HF clips: heldout={heldout_saved}, clips_v2={train_v2_saved}, wav2vec2_v2={len(w2v_pairs)}", flush=True)

    local_clips = []
    if need_heldout_clips:
        for fp in clips_dir.glob("*.mp3"):
            uid = fp.stem
            if uid in utt_map:
                spk, _ = utt_map[uid]
                local_clips.append((uid, spk, str(fp)))
    for fp in clips_v2_dir.glob("*.mp3"):
        uid = fp.stem
        if uid in utt_map:
            spk, _ = utt_map[uid]
            local_clips.append((uid, spk, str(fp)))

    print(f"OpenSLR-53 ready: total_transcripts={len(utt_map)}, local_audio_clips={len(local_clips)}", flush=True)
    return utt_map, local_clips


def build_pure_english_list(holdout_count: int = 200) -> tuple[list[str], list[str]]:
    """Builds disjoint Pure English holdout (200) and train sentences (~100k) from Tatoeba eng_sentences.tsv.bz2,
    falling back gracefully to templated natural English if Tatoeba download is unavailable.
    """
    tatoeba_bz2 = WORK / "eng_sentences.tsv.bz2"
    if not tatoeba_bz2.is_file() or tatoeba_bz2.stat().st_size < 1_000_000:
        alt_tatoeba = pathlib.Path("/content/g3_work/eng_sentences.tsv.bz2")
        if alt_tatoeba.is_file() and alt_tatoeba.stat().st_size > 1_000_000:
            tatoeba_bz2 = alt_tatoeba
    tatoeba_urls = [
        "https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2",
    ]
    if not tatoeba_bz2.is_file() or tatoeba_bz2.stat().st_size < 1_000_000:
        for url in tatoeba_urls:
            print(f"Downloading {url} ...", flush=True)
            rc = os.system(f"curl -4 -fL --retry 2 --connect-timeout 20 -o {tatoeba_bz2}.tmp '{url}' && mv {tatoeba_bz2}.tmp {tatoeba_bz2}")
            if rc == 0 and tatoeba_bz2.is_file() and tatoeba_bz2.stat().st_size > 1_000_000:
                break
            if (WORK / "eng_sentences.tsv.bz2.tmp").exists():
                (WORK / "eng_sentences.tsv.bz2.tmp").unlink()

    en_allowed = re.compile(r"^[A-Za-z0-9 .,?!'\":;\-]+$")
    pool = set()
    if tatoeba_bz2.is_file() and tatoeba_bz2.stat().st_size > 1_000_000:
        with bz2.open(tatoeba_bz2, "rt", encoding="utf-8", errors="replace") as f:
            for line in f:
                parts = line.rstrip("\n").split("\t")
                if len(parts) < 3:
                    continue
                sent = MULTI_SPACE_RE.sub(" ", parts[2].strip())
                if not (12 <= len(sent) <= 120):
                    continue
                ws = sent.split()
                if not (3 <= len(ws) <= 22):
                    continue
                if not en_allowed.fullmatch(sent):
                    continue
                if not sent[0].isupper() or sent[-1] not in ".?!":
                    continue
                if UGM_SAFE_SET and not all(ch in UGM_SAFE_SET for ch in sent):
                    continue
                pool.add(sent)
                if len(pool) >= 140000:
                    break
        print(f"Loaded Tatoeba English pool: {len(pool)} clean sentences", flush=True)

    if len(pool) < 5000:
        subjects = ["I", "We", "You", "They", "He", "She", "The team", "Our client", "The system", "Rambler", "Gboard", "Someone", "Everyone", "Nobody"]
        verbs_tr = ["checked", "updated", "fixed", "installed", "downloaded", "uploaded", "tested", "verified", "sent", "reviewed", "opened", "saved", "configured", "restarted", "enabled", "disabled"]
        objects = ["the app", "the keyboard settings", "the offline model", "this file", "your message", "the PDF report", "my schedule", "the browser tab", "the voice input", "a backup", "the new build", "the screenshot", "the dark mode toggle", "the deadline", "your email", "the patch notes"]
        tails = ["today.", "right now.", "already.", "yesterday morning.", "before the meeting.", "on my phone.", "in a minute.", "after lunch.", "for you.", "without any issue.", "very cleanly.", "pretty quickly."]
        questions = [
            "Why isn't {obj} working properly today?",
            "Can you send {obj} before five?",
            "Did you check {obj} on your phone?",
            "Where should I put {obj}?",
            "When does the next update arrive?",
            "How long did {obj} take to load?",
            "Should we keep {obj} enabled by default?",
            "Are you ready for the call in ten minutes?",
        ]
        rng_tmp = random.Random(SEED + 101)
        for _ in range(15000):
            sent = f"{rng_tmp.choice(subjects)} {rng_tmp.choice(verbs_tr)} {rng_tmp.choice(objects)} {rng_tmp.choice(tails)}"
            if len(sent) <= 120:
                pool.add(sent)
        for q in questions:
            for o in objects:
                pool.add(q.format(obj=o))

    pool_list = sorted(pool)
    rng = random.Random(SEED + 101)
    rng.shuffle(pool_list)

    singles = [
        "Sounds good.", "Okay, got it.", "Thanks a lot!", "Please wait a second.",
        "See you tomorrow morning.", "Let me check that.", "Everything looks clean now.",
        "No problem at all.", "Hold on, I am driving.", "Just sent you the link.",
        "Working from home today.", "Let's wrap up this task.", "Call me when you are free.",
        "That makes total sense.", "Actually, that is much better.", "Sorry I missed your call.",
        "Can you hear me clearly?", "I will be there in fifteen minutes.", "Happy birthday!",
        "Good morning everyone.", "Good night, talk tomorrow.", "Check your inbox please.",
    ]
    holdout = []
    holdout.extend(singles[:22])
    for item in pool_list:
        if len(holdout) >= holdout_count:
            break
        if item not in holdout:
            holdout.append(item)
    holdout_set = set(holdout)
    train_en = [x for x in pool_list if x not in holdout_set]
    return holdout[:holdout_count], train_en[:100000]


def corrupt_bn_word_for_noise(w: str, res: dict, rng: random.Random) -> str:
    valid_set = res["valid_set"]
    # Prefer real spelling errors from normalizer or Banglish transliteration
    g2b = res["good_to_bad_words"]
    if w in g2b and rng.random() < 0.5:
        cands = [b for b in g2b[w] if b not in valid_set]
        if cands:
            return rng.choice(cands)
    if w == "ভালো" and rng.random() < 0.35:
        return "ভালে"
    if len(w) >= 3 and rng.random() < 0.03:
        mixed_typos = {"করো": "কoro", "করে": "কre", "হবে": "হbe", "দিন": "dিন", "যাই": "যai"}
        if w in mixed_typos:
            return mixed_typos[w]
    # Phonetic Bengali swaps: NEVER mutate len <= 2 (protects কি/কী/না), reject if swap hits valid_bn/spoken_bn_set!
    r = rng.random()
    if r < 0.35 and len(w) >= 3:
        swaps = [
            ("স", "শ"), ("শ", "স"), ("ষ", "শ"),
            ("ণ", "ন"), ("ন", "ণ"),
            ("ী", "ি"), ("ি", "ী"),
            ("ূ", "ু"), ("ু", "ূ"),
            ("ড়", "র"), ("ঢ়", "র"),
            ("ঝ", "য"), ("ঝ", "জ"), ("জ", "য"),
            ("ো", "ও"), ("ও", ""),
        ]
        rng.shuffle(swaps)
        for a, b in swaps:
            if a in w:
                cand = w.replace(a, b, 1)
                if cand != w and cand and cand not in valid_set:
                    return cand
    if w in res["bn_to_romans"]:
        return rng.choice(res["bn_to_romans"][w])
    return bn_word_to_roman_fallback(w, rng)


def build_deterministic_eval_noisy(text: str, mode: int, res: dict, rng: random.Random) -> str:
    """Deterministic realistic Rambler+ noise for holdout eval_bn_noisy / eval_mixed_noisy."""
    tokens = text.split(" ")
    out = []
    corrupted = 0
    for i, raw_tok in enumerate(tokens):
        m = re.match(r"^([^\w\u0980-\u09ff]*)(.*?)([^\w\u0980-\u09ff]*)$", raw_tok)
        pre, core, post = m.groups() if m else ("", raw_tok, "")
        if not core:
            out.append(raw_tok)
            continue
        if mode == 1:
            # Mixed mode noisy: turn Bengali words into Banglish or spelling errors, keep most English words, flip 25% English->loan
            if BN_CHAR_RE.search(core):
                if rng.random() < 0.48:
                    core = corrupt_bn_word_for_noise(core, res, rng)
                    corrupted += 1
            elif core.isalpha() and rng.random() < 0.25:
                # English word slightly mis-cased or split/converted? Better: inject common Banglish next to it or loan-like error
                pass
        else:
            # Mode 0 noisy: convert ~40% Bengali words to Banglish/phonetic errors or swap । -> .
            if BN_CHAR_RE.search(core) and rng.random() < 0.45:
                core = corrupt_bn_word_for_noise(core, res, rng)
                corrupted += 1
            elif core.isalpha() and rng.random() < 0.5:
                core = core.lower()
        if post == "।" and rng.random() < 0.35:
            post = "."
        out.append(pre + core + post)
    res_s = " ".join(out)
    if corrupted == 0 and tokens:
        # Force at least one realistic corruption
        for j, t in enumerate(out):
            if BN_CHAR_RE.search(t):
                c = corrupt_bn_word_for_noise(re.sub(r"[।,?!.]", "", t), res, rng)
                if c != t:
                    out[j] = out[j].replace(re.sub(r"[।,?!.]", "", t), c, 1)
                    break
        res_s = " ".join(out)
    return res_s


def build_holdout_base(res: dict) -> tuple[list[dict], list[str], dict[str, str]]:
    """Builds all holdout buckets EXCEPT eval_openslr_whisper (which comes from Whisper stage)."""
    rng = random.Random(SEED + 7)
    eval_items = []
    bangla_eval_rows = [json.loads(l) for l in (BUNDLE / "bangla_eval.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]

    # 1 & 2. bangla_eval bn (275 clean + 275 noisy)
    bn_rows = [r for r in bangla_eval_rows if r["lang"] == "bn"]
    mx_rows = [r for r in bangla_eval_rows if r["lang"] == "mixed"]
    assert len(bn_rows) == 275 and len(mx_rows) == 78

    for r in bn_rows:
        gold = canon_bn_target(r["say"], mode=0)
        eval_items.append({"id": f"bn_clean_{r['id']}", "bucket": "eval_bn_clean", "mode": 0, "input": gold, "target": gold})
        noisy = build_deterministic_eval_noisy(gold, 0, res, rng)
        eval_items.append({"id": f"bn_noisy_{r['id']}", "bucket": "eval_bn_noisy", "mode": 0, "input": noisy, "target": gold})

    # 3 & 4. bangla_eval mixed (78 clean + 78 noisy)
    for r in mx_rows:
        gold = canon_bn_target(r["say"], mode=1)
        eval_items.append({"id": f"mx_clean_{r['id']}", "bucket": "eval_mixed_clean", "mode": 1, "input": gold, "target": gold})
        noisy = build_deterministic_eval_noisy(gold, 1, res, rng)
        eval_items.append({"id": f"mx_noisy_{r['id']}", "bucket": "eval_mixed_noisy", "mode": 1, "input": noisy, "target": gold})

    # 5. Real user complaints across Modes 0, 1, 2
    user_cases = [
        ("usr_01_m0", 0, "পৌষ মাজ, ফাল্গুন মাজ, চৈত্র মাজ।", "পৌষ মাস, ফাল্গুন মাস, চৈত্র মাস।", []),
        ("usr_02_m1", 1, "পৌষ মাজ, ফাল্গুন মাজ, চৈত্র মাজ।", "পৌষ মাস, ফাল্গুন মাস, চৈত্র মাস।", []),
        ("usr_03_m0", 0, "জ্যৈষ্ঠ, আসার, শ্রাবণ, ভদ্র, আশ্বিন মাসে বৃষ্টি হয়।", "জ্যৈষ্ঠ, আষাঢ়, শ্রাবণ, ভাদ্র, আশ্বিন মাসে বৃষ্টি হয়।", []),
        ("usr_04_m1", 1, "জ্যৈষ্ঠ, আসার, শ্রাবণ, ভদ্র, আশ্বিন মাসে বৃষ্টি হয়।", "জ্যৈষ্ঠ, আষাঢ়, শ্রাবণ, ভাদ্র, আশ্বিন মাসে বৃষ্টি হয়।", []),
        ("usr_05_m0", 0, "হোয়াই ইজন্ট দেয়ার লাইক আ ফুল্প্রুফ মেথড?", "হোয়াই ইজন্ট দেয়ার লাইক আ ফুলপ্রুফ মেথড?", ["হোয়াই ইজন্ট দেয়ার লাইক এ ফুলপ্রুফ মেথড?"]),
        ("usr_06_m0", 0, "Why isn't there like a foolproof method?", "হোয়াই ইজন্ট দেয়ার লাইক আ ফুলপ্রুফ মেথড?", ["হোয়াই ইজন্ট দেয়ার লাইক এ ফুলপ্রুফ মেথড?"]),
        ("usr_07_m1", 1, "Why isn't there like a foolproof method?", "Why isn't there like a foolproof method?", []),
        ("usr_08_m0", 0, "Bangla English মিশন বললে সবাই বুঝতে পারে।", "বাংলা ইংলিশ মিক্সড বললে সবাই বুঝতে পারে।", []),
        ("usr_09_m1", 1, "Bangla English মিশন বললে সবাই বুঝতে পারে।", "Bangla English mixed বললে সবাই বুঝতে পারে।", ["বাংলা English mixed বললে সবাই বুঝতে পারে।"]),
        ("usr_10_m0", 0, "Poush mash, Falgun mash, Choitro mash. 10 mash 10 din.", "পৌষ মাস, ফাল্গুন মাস, চৈত্র মাস। ১০ মাস ১০ দিন।", []),
        ("usr_11_m2", 2, "Poush mash, Falgun mash, Choitro mash. 10 mash 10 din.", "পৌষ মাস, ফাল্গুন মাস, চৈত্র মাস। 10 মাস 10 দিন।", []),
        ("usr_12_m1", 1, "Poush mash, Falgun mash, Choitro mash. 10 mash 10 din.", "পৌষ মাস, ফাল্গুন মাস, চৈত্র মাস। 10 মাস 10 দিন।", []),
        ("usr_13_m1", 1, "So the last one was mixed. To mixed বললাম। To choitro mas, falgoon mas, 10 mas, 10 দিন eta to বাংলায় আসার কথা, eta na এসে English-এ আসলো ken?",
         "So the last one was mixed. তো mixed বললাম। তো চৈত্র মাস, ফাল্গুন মাস, 10 মাস, 10 দিন এটা তো বাংলায় আসার কথা, এটা না এসে English-এ আসলো কেন?", []),
        ("usr_14_m0", 0, "সাব পুরোপুরি বাংলা কিবোর্ড type করলেও সবকিছু 100% accurate bangla লেখ আসতে হবে।",
         "সব পুরোপুরি বাংলা কিবোর্ড টাইপ করলেও সবকিছু ১০০% অ্যাকিউরেট বাংলা লেখা আসতে হবে।", []),
        ("usr_15_m2", 2, "সাব পুরোপুরি বাংলা কিবোর্ড type করলেও সবকিছু 100% accurate bangla লেখ আসতে হবে।",
         "সব পুরোপুরি বাংলা কিবোর্ড টাইপ করলেও সবকিছু 100% অ্যাকিউরেট বাংলা লেখা আসতে হবে।", []),
        ("usr_16_m1", 1, "সাব পুরোপুরি বাংলা কিবোর্ড type করলেও সবকিছু 100% accurate bangla লেখ আসতে হবে।",
         "সব পুরোপুরি বাংলা কিবোর্ড type করলেও সবকিছু 100% accurate বাংলা লেখা আসতে হবে।", []),
        ("usr_17_m0", 0, "অনেকের জর্জ জর্জ বললে বারি যাব ডিন ধরে আসতে কথা বলো পুরোটা কলিন আসে।",
         "অনেক জোরে জোরে বললে বাড়ি যাব দিন ধরে আস্তে কথা বলো পুরোটা ক্লিন আসে।", []),
        ("usr_18_m0", 0, "আমি জনি না কথাটা সুন্দর ভাবে বলো।", "আমি জানি না কথাটা সুন্দরভাবে বলো।", []),
        ("usr_19_m1", 1, "tumi darkmode আর autolearn চালু করো।", "তুমি darkmode আর autolearn চালু করো।", []),
        ("usr_20_m0", 0, "tumi darkmode আর autolearn চালু করো।", "তুমি ডার্কমোড আর অটোলার্ন চালু করো।", []),
        ("usr_21_m1", 1, "link-টা __P0__-এ পাঠিয়ে দাও।", "link-টা __P0__-এ পাঠিয়ে দাও।", []),
        ("usr_22_m0", 0, "লিঙ্ক-টা __P0__-এ পাঠিয়ে দাও।", "লিঙ্ক-টা __P0__-এ পাঠিয়ে দাও।", ["লিংক-টা __P0__-এ পাঠিয়ে দাও।", "লিংকটা __P0__-এ পাঠিয়ে দাও।"]),
        ("usr_23_m0", 0, "শব কিছু ভালে মত বুযে কাজ কoro।", "সবকিছু ভালো মতো বুঝে কাজ করো।", ["সবকিছু ভালোমতো বুঝে কাজ করো।", "সব কিছু ভালো মতো বুঝে কাজ করো।"]),
        ("usr_24_m2", 2, "আজকে 25 মিনিট পর 500 টাকা পাঠাব।", "আজকে 25 মিনিট পর 500 টাকা পাঠাব।", []),
        ("usr_25_m0", 0, "আজকে 25 মিনিট পর 500 টাকা পাঠাব।", "আজকে ২৫ মিনিট পর ৫০০ টাকা পাঠাব।", []),
    ]
    for uid, m, src, tgt, alts in user_cases:
        eval_items.append({"id": uid, "bucket": "eval_user_real", "mode": m, "input": src, "target": tgt, "alt_targets": alts})

    # 6. Pure English (200 in Mode 1)
    en_holdout, en_train = build_pure_english_list(200)
    for i, s in enumerate(en_holdout):
        eval_items.append({"id": f"en_clean_{i:03d}", "bucket": "eval_pure_english", "mode": 1, "input": s, "target": s})

    # 7. False-positive traps (semantic Bn + English collision + sentinels = ~100)
    fp_traps = []
    bn_semantic_traps = [
        "দাঁত মাজ ভালো করে।",
        "ভদ্র লোকের সাথে এভাবে কথা বলে না।",
        "নদীর পাড়ে বসে আছি।",
        "মুরগি প্রতিদিন ডিম পাড়ে।",
        "জনি না আসলে আজ কাজ হবে না।",
        "আমার বাড়ি আসার কথা ছিল সন্ধ্যায়।",
        "জর্জ সাহেব আজ মিটিংয়ে আসবেন।",
        "বিশ্ববিদ্যালয়ের ডিন নতুন নোটিশ দিয়েছেন।",
        "চাঁদে নতুন মিশন শুরু হয়েছে।",
        "আমি বারিধারা এলাকায় থাকি।",
        "কলিন সাহেব কিছুক্ষণ আগে ফোন করেছেন।",
        "তার হাতের লেখা অনেক সুন্দর।",
        "আজ কিবোর্ডে কাজ করতে ভালো লাগছে।",
        "সব শব্দ মনোযোগ দিয়ে শোনো।",
        "মনে হচ্ছে বাইরে বৃষ্টি শুরু হয়েছে।",
        "সকাল থেকে অনেক কাজ করেছি।",
        "আমাদের নতুন প্রজেক্ট খুব জরুরি।",
        "সরকারি অফিসে আজ ছুটি আছে।",
        "শ্মশানে শবদাহ সম্পন্ন হয়েছে।",
        "তুমি কোথায় যাচ্ছ এখন?",
        "আগামীকাল সকাল সাতটায় বের হব।",
        "পাখি আকাশে উড়ে যাচ্ছে।",
        "মাছ আর ভাত দিয়ে দুপুরের খাবার খেলাম।",
        "কাজের ফাঁকে একটু চা খেয়ে নাও।",
        "নতুন বইটা পড়ে আমার খুব ভালো লেগেছে।",
    ]
    for i, s in enumerate(bn_semantic_traps):
        fp_traps.append((f"fp_bn_m0_{i:02d}", 0, s, s))
        if i < 15:
            fp_traps.append((f"fp_bn_m1_{i:02d}", 1, s, s))

    en_collision_traps = [
        "Ken went home early.",
        "Pete ate the chocolate cake.",
        "ETA is 5pm sharp.",
        "Take the bus at eight.",
        "Rate this app five stars.",
        "Her name is Sara.",
        "I want to go to office tomorrow.",
        "Bar the gate before dark.",
        "He is a very good man.",
        "Please bare with me for one second.",
        "The big winter sale starts tomorrow.",
        "To be honest, I need a break.",
        "She wore a red sari yesterday.",
        "Do not pore over tiny details.",
        "That movie was super boring.",
        "The tire needs air right now.",
        "His son is studying abroad.",
        "Come sit at our dining table.",
        "The jar fell off the shelf.",
        "Can we meet at the main gate?",
    ]
    for i, s in enumerate(en_collision_traps):
        fp_traps.append((f"fp_encoll_{i:02d}", 1, s, s))

    sentinel_traps = [
        (0, "লিংকটা __P0__ এখান থেকে নাও।"),
        (0, "__P0__-এ মেসেজ পাঠিয়ে দাও।"),
        (0, "__P0__-কে বলে দিও আজ __P1__-এ মিটিং।"),
        (1, "Please check __P0__ and send __P1__ to me."),
        (1, "আমার __P0__-এ file টা upload করে __P1__ এ লিংক দাও।"),
        (1, "__P0__ না খুললে __P1__ ব্যবহার করো।"),
        (2, "ভার্শন __P0__ আজ 10 মিনিটে __P1__ থেকে ডাউনলোড করো।"),
        (0, "এই অ্যাপটা __P0__ থেকে নামাও।"),
        (1, "Email __P0__ before 5pm or check __P1__."),
        (0, "__P0__, __P1__ এবং __P2__ সব ঠিক আছে।"),
        (1, "Update __P0__ to __P1__ now."),
        (2, "মোট 25 জন __P0__-এ যোগ দিয়েছে।"),
        (0, "সকাল __P0__-টায় দেখা হবে।"),
        (1, "Call __P0__ or ping __P1__ on __P2__."),
        (0, "তাদের ঠিকানা __P0__ দেওয়া আছে।"),
        (1, "Just opened __P0__ in my browser."),
        (2, "মোট 100% সঠিক হতে হবে __P0__ এর সাথে।"),
        (0, "আজকে __P0__ একদম ঠিক চলছে।"),
        (1, "তার id হলো __P0__ আর site হলো __P1__।"),
        (0, "__P0__-টা অনেক সুন্দর হয়েছে।"),
        (1, "Check __P0__-টা আগে তারপর সিদ্ধান্ত নাও।"),
        (2, "10 জন মিলে __P0__ তৈরি করেছে।"),
        (0, "নম্বর __P0__ এবং __P1__ সংরক্ষণ করো।"),
        (1, "Wait until __P0__ finishes loading __P1__."),
        (0, "প্রতিদিন __P0__ একবার পরীক্ষা করো।"),
    ]
    for i, (m, s) in enumerate(sentinel_traps):
        fp_traps.append((f"fp_sent_{i:02d}", m, s, s))

    assert len(fp_traps) == 85
    for tid, m, src, tgt in fp_traps:
        eval_items.append({"id": tid, "bucket": "eval_fp_traps", "mode": m, "input": src, "target": tgt})

    # Lock every single holdout input and target before building any training data!
    for item in eval_items:
        lock_holdout_text(item["input"])
        lock_holdout_text(item["target"])
        for a in item.get("alt_targets", []):
            lock_holdout_text(a)

    return eval_items, en_train


def extract_whisper_and_eval(utt_map, local_clips, eval_items, res: dict):
    """Runs batched Whisper FP16 on new OpenSLR-53 shard-1 clips -> merges with cached shard-0 Whisper + sanitized emp_subs."""
    import torch
    import soundfile as sf
    import librosa
    from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor

    whisper_dir = WORK / "whisper_cache"
    whisper_dir.mkdir(parents=True, exist_ok=True)
    eval_slr_cache = whisper_dir / "eval_openslr.jsonl"
    train_v1_cache = whisper_dir / "train_whisper.jsonl"
    train_v2_cache = whisper_dir / "train_whisper_v2.jsonl"
    subs_cache = whisper_dir / "empirical_subs.json"

    heldout_slr_path = WORK / "heldout_slr_texts.json"
    if eval_slr_cache.is_file() and train_v2_cache.is_file() and subs_cache.is_file() and heldout_slr_path.is_file():
        eval_wh = [json.loads(l) for l in eval_slr_cache.read_text(encoding="utf-8").splitlines() if l.strip()]
        train_wh = [json.loads(l) for l in train_v2_cache.read_text(encoding="utf-8").splitlines() if l.strip()]
        emp_subs = sanitize_emp_subs(json.loads(subs_cache.read_text(encoding="utf-8")), res)
        for gt in json.loads(heldout_slr_path.read_text(encoding="utf-8")):
            lock_holdout_text(gt)
        for r in eval_wh:
            lock_holdout_text(r["input"])
            lock_holdout_text(r["target"])
        eval_items.extend(eval_wh)
        return train_wh, emp_subs

    # Load cached shard-0 Whisper pairs if uploaded
    train_wh = []
    seen_wh = set()
    if train_v1_cache.is_file():
        for line in train_v1_cache.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            if not is_leaked(r["src"]) and not is_leaked(r["tgt"]):
                key = (r["src"], r["tgt"])
                if key not in seen_wh:
                    seen_wh.add(key)
                    train_wh.append(r)

    eval_wh = []
    have_eval_cache = eval_slr_cache.is_file()
    if have_eval_cache:
        eval_wh = [json.loads(l) for l in eval_slr_cache.read_text(encoding="utf-8").splitlines() if l.strip()]
        for r in eval_wh:
            lock_holdout_text(r["input"])
            lock_holdout_text(r["target"])

    holdout_clips = []
    train_clips = []
    for uid, spk, fpath in local_clips:
        _, txt = utt_map[uid]
        gold = canon_bn_target(txt, mode=0)
        if not gold or len(gold.split()) < 3 or not BN_CHAR_RE.search(gold):
            continue
        h = int(hashlib.md5(spk.encode("utf-8")).hexdigest(), 16) % 20
        if h == 0:
            lock_holdout_text(gold)
            if not have_eval_cache:
                holdout_clips.append((uid, fpath, gold))
        else:
            if not is_leaked(gold):
                train_clips.append((uid, fpath, gold))

    random.Random(SEED + 2).shuffle(holdout_clips)
    random.Random(SEED + 3).shuffle(train_clips)
    gpu_bf16 = bool(json.loads(pathlib.Path("/content/gpu_info.json").read_text()).get("bf16", False)) if pathlib.Path("/content/gpu_info.json").is_file() else False
    clip_cap = 18000 if gpu_bf16 else 11500
    train_clips = train_clips[:clip_cap]

    write_status("whisper_init", holdout_pool=len(holdout_clips), train_pool=len(train_clips), cached_wh=len(train_wh))

    device = "cuda"
    dtype = torch.float16
    model_id = "bangla-speech-processing/BanglaASR"
    processor = AutoProcessor.from_pretrained(model_id)
    model = AutoModelForSpeechSeq2Seq.from_pretrained(model_id, dtype=dtype, low_cpu_mem_usage=True).to(device).eval()

    def transcribe_batch(batch_items, force_bn: bool = True):
        arrays = []
        valid_meta = []
        for uid, fpath, gold in batch_items:
            try:
                try:
                    wav, sr = sf.read(fpath, dtype="float32")
                except Exception:
                    wav, sr = librosa.load(fpath, sr=16000, mono=True)
                if wav.ndim > 1:
                    wav = wav.mean(axis=1)
                if sr != 16000:
                    wav = librosa.resample(wav, orig_sr=sr, target_sr=16000)
                if len(wav) >= 1600 and len(wav) <= 16000 * 25:
                    arrays.append(wav)
                    valid_meta.append((uid, gold))
            except Exception:
                continue
        if not arrays:
            return []
        inputs = processor(arrays, sampling_rate=16000, return_tensors="pt", return_attention_mask=True)
        feats = inputs.input_features.to(device=device, dtype=dtype)
        attn = inputs.attention_mask.to(device=device)
        with torch.no_grad():
            pred_ids = model.generate(feats, attention_mask=attn, max_new_tokens=112)
        texts = processor.batch_decode(pred_ids, skip_special_tokens=True, clean_up_tokenization_spaces=False)
        return [(uid, gold, t.strip()) for (uid, gold), t in zip(valid_meta, texts)]

    # 1. Held-out Whisper eval set (skip if pre-cached in eval_openslr.jsonl!)
    bs = 64 if gpu_bf16 else 24
    if not have_eval_cache:
        for i in range(0, len(holdout_clips), bs):
            if len(eval_wh) >= 500:
                break
            res_b = transcribe_batch(holdout_clips[i : i + bs], force_bn=True)
            for uid, gold, pred in res_b:
                pred_c = unicodedata.normalize("NFC", MULTI_SPACE_RE.sub(" ", pred).strip())
                if not pred_c or not BN_CHAR_RE.search(pred_c):
                    continue
                gold_aligned = gold
                if pred_c[-1] in ("।", ".") and gold_aligned[-1] not in "।?!.":
                    gold_aligned = gold_aligned + "।"
                ed = edit_distance_seq(pred_c, gold_aligned)
                cer_v = ed / max(1, len(gold_aligned))
                lr = len(pred_c) / max(1, len(gold_aligned))
                if 0.03 <= cer_v <= 0.45 and 0.55 <= lr <= 1.65:
                    item = {
                        "id": f"slr_wh_{uid}",
                        "bucket": "eval_openslr_whisper",
                        "mode": 0,
                        "input": pred_c,
                        "target": gold_aligned,
                    }
                    eval_wh.append(item)
                    lock_holdout_text(pred_c)
                    lock_holdout_text(gold_aligned)
                    if len(eval_wh) >= 500:
                        break
    write_status("whisper_holdout_done", eval_openslr_whisper=len(eval_wh))

    # 2. Training speaker clips (shard-1 clips merged with cached shard-0)
    raw_emp = collections.defaultdict(list)
    # Seed raw_emp from cached shard-0 pairs first
    for r in train_wh:
        pw = r["src"].split()
        gw = r["tgt"].split()
        if len(pw) == len(gw):
            for a, b in zip(pw, gw):
                if a != b and len(a) >= 3 and len(b) >= 3 and edit_distance_seq(a, b) <= 3:
                    if len(raw_emp[b]) < 6 and a not in raw_emp[b]:
                        raw_emp[b].append(a)

    t0 = time.time()
    for i in range(0, len(train_clips), bs):
        batch_c = train_clips[i : i + bs]
        # 85% forced bn, 15% auto-detect so we capture script confusion too!
        force_bn = (i // bs) % 7 != 0
        res_b = transcribe_batch(batch_c, force_bn=force_bn)
        for uid, gold, pred in res_b:
            if is_leaked(gold):
                continue
            pred_c = unicodedata.normalize("NFC", MULTI_SPACE_RE.sub(" ", pred).strip())
            if not pred_c:
                continue
            gold_aligned = gold
            if pred_c[-1] in ("।", ".") and gold_aligned[-1] not in "।?!.":
                gold_aligned = gold_aligned + "।"
            ed = edit_distance_seq(pred_c, gold_aligned)
            cer_v = ed / max(1, len(gold_aligned))
            lr = len(pred_c) / max(1, len(gold_aligned))
            if (pred_c == gold_aligned and len(train_wh) % 5 == 0) or (0.02 <= cer_v <= 0.45 and 0.55 <= lr <= 1.65):
                if not is_leaked(pred_c) and not is_leaked(gold_aligned):
                    key = (pred_c, gold_aligned)
                    if key not in seen_wh:
                        seen_wh.add(key)
                        train_wh.append({"src": pred_c, "tgt": gold_aligned, "cer": round(cer_v, 3)})
                    pw = pred_c.split()
                    gw = gold_aligned.split()
                    if len(pw) == len(gw):
                        for a, b in zip(pw, gw):
                            if a != b and len(a) >= 3 and len(b) >= 3 and edit_distance_seq(a, b) <= 3:
                                if len(raw_emp[b]) < 6 and a not in raw_emp[b]:
                                    raw_emp[b].append(a)
        if (i // bs) % 40 == 0:
            write_status("whisper_train_prog", processed=i + len(batch_c), total=len(train_clips), pairs=len(train_wh), sec=round(time.time() - t0, 1))

    del model, processor
    gc.collect()
    torch.cuda.empty_cache()

    emp_subs = sanitize_emp_subs(raw_emp, res)
    eval_wh = eval_wh[:500]
    assert len(eval_wh) >= 400, f"Too few eval_openslr_whisper items: {len(eval_wh)}"
    if not have_eval_cache:
        with open(eval_slr_cache, "w", encoding="utf-8") as f:
            for r in eval_wh:
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
    with open(train_v2_cache, "w", encoding="utf-8") as f:
        for r in train_wh:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    subs_cache.write_text(json.dumps(emp_subs, ensure_ascii=False), encoding="utf-8")
    eval_items.extend(eval_wh)
    return train_wh, emp_subs


_TEACHER_BN_SUFFIXES = (
    "গুলো", "গুলি", "দেরকে", "দের", "টার", "টির", "টা", "টি", "তে", "এর", "কে", "রা", "য়ে", "য়", "ে", "ই", "ও"
)
_BAD_PILLAR_CHARS = frozenset("[]{}<>|/*_~")


def is_clean_bn_sentence(text: str, valid_set: set, min_ratio: float = 0.75, empty_ok: bool = False) -> bool:
    """Rejects bracketed tags and OCR gibberish using valid_set + Bengali suffix matching."""
    if not text or any(ch in _BAD_PILLAR_CHARS for ch in text):
        return False
    bn_toks = re.findall(r"[\u0980-\u09ff]+", text)
    if not bn_toks:
        return empty_ok
    ok = 0
    for w in bn_toks:
        if w in valid_set or any(
            w.endswith(suf) and len(w) - len(suf) >= 2 and w[:-len(suf)] in valid_set
            for suf in _TEACHER_BN_SUFFIXES
        ):
            ok += 1
    return (ok / len(bn_toks)) >= min_ratio


def is_teacher_bn_valid(text: str, res: dict, sp: spm.SentencePieceProcessor) -> bool:
    if not text:
        return False
    if UGM_SAFE_SET and not all(ch in UGM_SAFE_SET for ch in text):
        return False
    ids = sp.encode(text)
    if (2 in ids) or any(t in UGM_BYTE_IDS for t in ids):
        return False
    return is_clean_bn_sentence(text, res["valid_set"], min_ratio=0.75, empty_ok=True)


def generate_teacher_pairs(gpu_info: dict, res: dict, sp: spm.SentencePieceProcessor) -> list[dict]:
    """Pillar C: Teacher-LLM synthesis of Dhaka Mixed Bangla+English + Minimal-Pair Confusions."""
    import torch
    from transformers import AutoModelForCausalLM, AutoTokenizer

    cache_path = WORK / "teacher_pairs.jsonl"
    if cache_path.is_file():
        rows = [json.loads(l) for l in cache_path.read_text(encoding="utf-8").splitlines() if l.strip()]
        if len(rows) >= 4000:
            return rows

    vram = gpu_info.get("vram_gib", 15.0)
    # On L4/A100/G4/H100 (VRAM >= 21 GiB): Qwen2.5-7B-Instruct BF16; on T4: Qwen2.5-3B-Instruct FP16 (no bitsandbytes OOM)
    load_kwargs = {"low_cpu_mem_usage": True}
    if vram >= 21:
        use_model = "Qwen/Qwen2.5-7B-Instruct"
        load_kwargs["torch_dtype"] = torch.bfloat16
    else:
        use_model = "Qwen/Qwen2.5-3B-Instruct"
        load_kwargs["torch_dtype"] = torch.float16

    write_status("teacher_loading", model=use_model, vram=vram)
    tok = AutoTokenizer.from_pretrained(use_model)
    tok.padding_side = "left"
    if tok.pad_token is None:
        tok.pad_token = tok.eos_token
    model = AutoModelForCausalLM.from_pretrained(use_model, **load_kwargs)
    if "device_map" not in load_kwargs:
        model = model.to("cuda")
    model.eval()

    domains = [
        "software engineering, git commits, debugging, and keyboard settings",
        "Bangladeshi university campus, dean, exams, assignments, and schedules",
        "office meetings, Zoom calls, deadlines, emails, and salary",
        "Dhaka traffic, bus, metro rail, Uber ride, and airport travel",
        "grocery shopping, fish, vegetables, cooking, and restaurant dinner",
        "doctor appointment, pharmacy, fever, and health updates",
        "banking, bKash money transfer, bills, and online orders",
        "family WhatsApp chats with parents, siblings, and friends",
        "weather, Bengali seasons and months (বৈশাখ থেকে চৈত্র), rain, and heat",
        "mobile phone battery, charger, Wi-Fi, network speed, and social media",
    ]
    hard_pairs = [
        "মাজ vs মাস (calendar month vs brushing teeth দাঁত মাজ)",
        "ভদ্র vs ভাদ্র (polite person ভদ্র লোক vs Bhadro month)",
        "আসার vs আষাঢ় (coming আসা/আসার কথা vs Asharh month)",
        "মিশন vs মিক্সড (space/job mission vs mixed Bangla-English)",
        "পাড়ে vs পারে (riverbank নদীর পাড়ে / ডিম পাড়ে vs can পারবে/পারে)",
        "বাড়ি vs বারি (home বাড়ি যাব vs rain/water/Baridhara)",
        "ডিন vs দিন (university dean vs day দুই দিন)",
        "জর্জ vs জোরে (name George vs loudly জোরে বলো)",
        "আসতে vs আস্তে (coming আসতে হবে vs slowly আস্তে কথা বলো)",
        "কলিন vs ক্লিন (name Colin vs clean audio পুরোটা ক্লিন)",
        "সাব/শব vs সব (sub/corpse শবদেহ vs সবকিছু সব)",
        "লেখ vs লেখা (written লেখাটা আসে vs imperatve)",
        "জনি না vs জানি না (person Johnny vs I don't know আমি জানি না)",
        "English collision words inside Bangla clauses: to/তো, ken/কেন, eta/এটা, mas/মাস, take/তাকে, rate/রাতে, age/আগে, name/নামে, pete/পেতে, mane/মানে, bole/বলে, din/দিন, kal/কাল, rat/রাত, hat/হাত, bar/বার, ki/কি, na/না, sale/সালে",
    ]

    prompts = []
    # Mix of code-switched Dhaka generation and minimal-pair contrast prompts (~240 batched prompts * 10 items each -> ~2,400 rich curated lines -> ~12k multi-mode items)
    for idx in range(240):
        dom = domains[idx % len(domains)]
        hp = hard_pairs[idx % len(hard_pairs)]
        if idx % 3 == 0:
            user_msg = (
                f"Generate 8 natural colloquial Bangladeshi Dhaka Bengali+English mixed voice messages about {dom}.\n"
                f"Include realistic Rambler/ASR mistakes on half and clean sentences on half.\n"
                f"Output ONLY JSON lines, one object per line with keys: noisy_mx, clean_mx, clean_bn.\n"
                f"In noisy_mx include natural Banglish words (eta, to, ken, mas, korbo, asbe, ache) or phonetic Bangla mistakes.\n"
                f"In clean_mx keep genuine English words in Latin script and Bengali words in clean NFC Bengali script.\n"
                f"In clean_bn convert ALL words into natural Bengali script."
            )
        elif idx % 3 == 1:
            user_msg = (
                f"Generate 8 contrast sentence pairs for Bengali ASR disambiguation focusing on: {hp}.\n"
                f"4 sentences where the mistake MUST be corrected in context, and 4 sentences where the word is actually INTENDED and MUST stay unchanged!\n"
                f"Output ONLY JSON lines with keys: noisy_bn, clean_bn, clean_mx."
            )
        else:
            user_msg = (
                f"Generate 8 realistic multi-sentence or short reply mixed English + Bangla dictation lines about {dom} "
                f"(including English clauses followed by Bangla clauses, dates/times, and -এ/-টা enclitics on English words).\n"
                f"Output ONLY JSON lines with keys: noisy_mx, clean_mx, clean_bn."
            )
        txt = tok.apply_chat_template(
            [{"role": "system", "content": "You output strictly valid JSONL lines only, no markdown fences, no commentary."},
             {"role": "user", "content": user_msg}],
            tokenize=False, add_generation_prompt=True,
        )
        prompts.append(txt)

    teacher_rows = []
    filtered_out = 0
    bs = 24 if vram >= 35 else (8 if vram >= 21 else 12)
    t0 = time.time()
    for i in range(0, len(prompts), bs):
        batch_p = prompts[i : i + bs]
        enc = tok(batch_p, return_tensors="pt", padding=True, truncation=True, max_length=512).to(model.device)
        with torch.no_grad():
            gen = model.generate(**enc, max_new_tokens=512, do_sample=True, temperature=0.85, top_p=0.92, pad_token_id=tok.pad_token_id)
        for j in range(len(batch_p)):
            out_ids = gen[j][enc["input_ids"].shape[1]:]
            txt = tok.decode(out_ids, skip_special_tokens=True)
            for raw_l in txt.splitlines():
                raw_l = raw_l.strip().strip("`")
                if not raw_l.startswith("{") or not raw_l.endswith("}"):
                    continue
                try:
                    obj = json.loads(raw_l)
                except Exception:
                    continue
                # Extract clean & noisy variants safely
                c_bn = canon_bn_target(str(obj.get("clean_bn", "")), mode=0)
                c_mx = canon_bn_target(str(obj.get("clean_mx", "")), mode=1)
                n_bn = sanitize_ugm(unicodedata.normalize("NFC", str(obj.get("noisy_bn", "")).strip()))
                n_mx = sanitize_ugm(unicodedata.normalize("NFC", str(obj.get("noisy_mx", "")).strip()))
                # Basic sanity filter: no leaked holdout, reasonable length, valid UGM/Bengali lexicon check
                for fld in (c_bn, c_mx, n_bn, n_mx):
                    if fld and is_leaked(fld):
                        c_bn = c_mx = ""
                        break
                if c_bn and not is_teacher_bn_valid(c_bn, res, sp):
                    c_bn = ""
                    filtered_out += 1
                if c_mx and not is_teacher_bn_valid(c_mx, res, sp):
                    c_mx = ""
                    filtered_out += 1
                if c_bn and 3 <= len(c_bn) <= 220 and BN_CHAR_RE.search(c_bn) and not LATIN_CHAR_RE.search(c_bn):
                    if n_bn and 3 <= len(n_bn) <= 220 and not LATIN_CHAR_RE.search(n_bn):
                        teacher_rows.append({"src": n_bn, "tgt": c_bn, "mode": 0, "kind": "teacher_bn"})
                    teacher_rows.append({"src": c_bn, "tgt": c_bn, "mode": 0, "kind": "teacher_bn_id"})
                if c_mx and 3 <= len(c_mx) <= 220 and (BN_CHAR_RE.search(c_mx) or LATIN_CHAR_RE.search(c_mx)):
                    if n_mx and 3 <= len(n_mx) <= 220:
                        teacher_rows.append({"src": n_mx, "tgt": c_mx, "mode": 1, "kind": "teacher_mx"})
                    teacher_rows.append({"src": c_mx, "tgt": c_mx, "mode": 1, "kind": "teacher_mx_id"})
                    if c_bn and not LATIN_CHAR_RE.search(c_bn):
                        if n_mx:
                            teacher_rows.append({"src": n_mx, "tgt": c_bn, "mode": 0, "kind": "teacher_mx2bn"})
        if (i // bs) % 4 == 0:
            write_status("teacher_prog", batch=i // bs, total=(len(prompts) + bs - 1) // bs, rows=len(teacher_rows), filtered=filtered_out, sec=round(time.time() - t0, 1))

    del model, tok
    gc.collect()
    torch.cuda.empty_cache()

    with open(cache_path, "w", encoding="utf-8") as f:
        for r in teacher_rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    write_status("teacher_done", rows=len(teacher_rows), filtered=filtered_out)
    return teacher_rows


def stream_pillar_a_sentences(utt_map: dict, res: dict, max_total: int = 420000) -> list[str]:
    """Collects clean canonicalized Bangladeshi & colloquial Bengali sentences from OpenSLR-53, OpenSubtitles, and Leipzig."""
    rng = random.Random(SEED + 19)
    seen = set()
    sents = []
    valid_set = res["valid_set"]

    def try_add(raw_s: str, allow_short: bool = True, from_openslr: bool = False) -> bool:
        c = canon_bn_target(raw_s, mode=0)
        if not c or len(c) < 4 or len(c) > 200:
            return False
        if LATIN_CHAR_RE.search(c) or not BN_CHAR_RE.search(c):
            return False
        ws = c.split()
        if len(ws) > 45 or (not allow_short and len(ws) < 3):
            return False
        if is_leaked(c):
            return False
        if not is_clean_bn_sentence(c, valid_set, min_ratio=0.60 if from_openslr else 0.75):
            return False
        nk = norm_key(c)
        if nk in seen or len(nk) < 3:
            return False
        seen.add(nk)
        if from_openslr and c[-1] not in "।?!." and rng.random() < 0.5:
            c = c + "।"
        sents.append(c)
        return True

    # 1. OpenSLR-53 transcripts (~190k real spoken Bangladeshi Bengali)
    for uid, (_, raw_t) in utt_map.items():
        try_add(raw_t, allow_short=True, from_openslr=True)
        if len(sents) >= max_total:
            break
    slr_cnt = len(sents)

    # 2. OpenSubtitles v2024 + v2018 (colloquial spoken dialogues)
    for gz_name in ("opensub_v2024_sample_bn.txt.gz", "opensub_v2018_bn.txt.gz"):
        with gzip.open(BUNDLE / gz_name, "rt", encoding="utf-8", errors="replace") as f:
            for line in f:
                if len(sents) >= max_total:
                    break
                try_add(line.strip("-—• \t\r\n"), allow_short=True)
    sub_cnt = len(sents) - slr_cnt

    # 3. Leipzig ben_wiki_300k
    with tarfile.open(BUNDLE / "ben_wiki_300k.tar.gz", "r:gz") as tf:
        for m in tf:
            if m.isfile() and m.name.endswith("-sentences.txt"):
                with tf.extractfile(m) as f:
                    for raw_l in f:
                        if len(sents) >= max_total:
                            break
                        line = raw_l.decode("utf-8", errors="replace")
                        if "\t" in line:
                            line = line.split("\t", 1)[1]
                        try_add(line, allow_short=False)
                break

    wiki_cnt = len(sents) - slr_cnt - sub_cnt
    write_status("pillar_a_done", slr=slr_cnt, opensub=sub_cnt, wiki=wiki_cnt, total=len(sents))
    return sents


def make_targeted_curriculum_examples(res: dict) -> list[tuple[int, str, str, str, int]]:
    """Curated minimal-pair & multi-mode programmatic examples -> returns (mode, src, tgt, kind, upsample)."""
    rng = random.Random(SEED + 31)
    ex = []
    # Collect items with (mode, src, tgt, kind, up) and filter leaks at end
    def add(m, s, t, k, up=1):
        ex.append((m, s, t, k, up))

    # 1. Bengali calendar & seasonal confusions (capped at 900 loops so it doesn't drown দাঁত মাজ)
    months_bn = ["বৈশাখ", "জ্যৈষ্ঠ", "আষাঢ়", "শ্রাবণ", "ভাদ্র", "আশ্বিন", "কার্তিক", "অগ্রহায়ণ", "পৌষ", "মাঘ", "ফাল্গুন", "চৈত্র"]
    months_noise = {
        "জ্যৈষ্ঠ": ["জৈষ্ঠ", "জ্যৈষ্ঠ্য", "joistho", "jyoishtho"],
        "আষাঢ়": ["আসার", "আষাড়", "ashar", "asar"],
        "ভাদ্র": ["ভদ্র", "bhadro", "vadra"],
        "পৌষ": ["পৌশ", "poush", "pous"],
        "ফাল্গুন": ["ফালগুন", "falgun", "falgoon"],
        "চৈত্র": ["চৈত্রো", "choitro", "choitra"],
        "বৈশাখ": ["বৈশাক", "boishakh", "boisakh"],
        "শ্রাবণ": ["শ্রাবন", "shrabon", "srabon"],
        "আশ্বিন": ["আশ্বীন", "ashwin", "aswin"],
        "কার্তিক": ["কারতিক", "kartik"],
        "অগ্রহায়ণ": ["অগ্রহায়ন", "agrohayan"],
        "মাঘ": ["মাগ", "magh"],
    }
    mas_noise = ["মাজ", "মাশ", "mas", "mash"]
    templates_cal = [
        "{m1} {mas}, {m2} {mas} এবং {m3} {mas}।",
        "{m1} থেকে {m2} {mas} পর্যন্ত গরম থাকে।",
        "এবার {m1} মাসে ভালো ফসল হয়েছে।",
        "{m1}, {m2}, {m3} মাসে প্রচুর বৃষ্টি নামে।",
        "আগামী {m1} মাসে গ্রামে যাব।",
        "{n} {mas} {n2} দিন ধরে অপেক্ষা করছি।",
    ]
    for _ in range(900):
        m1, m2, m3 = rng.sample(months_bn, 3)
        n, n2 = rng.randint(2, 12), rng.randint(2, 28)
        tmpl = rng.choice(templates_cal)
        tgt_m0 = convert_digits_safe(tmpl.format(m1=m1, m2=m2, m3=m3, mas="মাস", n=n, n2=n2), True)
        tgt_m2 = convert_digits_safe(tmpl.format(m1=m1, m2=m2, m3=m3, mas="মাস", n=n, n2=n2), False)
        src_noisy = tmpl.format(
            m1=rng.choice(months_noise.get(m1, [m1])),
            m2=rng.choice(months_noise.get(m2, [m2])),
            m3=rng.choice(months_noise.get(m3, [m3])),
            mas=rng.choice(mas_noise),
            n=n, n2=n2,
        )
        add(0, src_noisy, tgt_m0, "curr_cal_m0", 1)
        add(2, src_noisy, tgt_m2, "curr_cal_m2", 1)
        add(1, src_noisy, tgt_m2, "curr_cal_m1", 1)
        if rng.random() < 0.35:
            add(0, tgt_m0, tgt_m0, "curr_cal_id", 1)

    # 2. Negative semantic traps (combinatorial unique templates, upsample=2)
    # MUST NOT turn দাঁত মাজ->মাস, ডিন->দিন, ভদ্র লোক->ভদ্রলোক, ছোট ভাই->ছোটভাই, শার্ট পরতে->পড়তে, দশ মিনিট->১০, কী->কি
    neg_frames = []
    for voc in ("", "ভাই, ", "সোনা, ", "তানভীর, ", "মিনা, ", "রাফি, ", "বন্ধু, "):
        for adv in ("", "এখন ", "প্রতিদিন ", "সকালে ", "রাতে ঘুমানোর আগে ", "ঘুম থেকে উঠে ", "খাওয়ার পর ", "ভালো করে ", "তাড়াতাড়ি "):
            for tail in ("।", ", তারপর নাস্তা করো।", ", ও মুখ ধুয়ে নাও।", ", দেরি হয়ে যাচ্ছে।", ", নাহলে দাঁতে ব্যথা হবে।", ", আমি অপেক্ষা করছি।", " প্রতিদিন।"):
                cand = f"{voc}{adv}দাঁত মাজ{tail}".strip()
                if cand != "দাঁত মাজ ভালো করে।":
                    neg_frames.append(cand)
    for subj in ("ছেলেটি", "মেয়েটি", "আমাদের নতুন সহকর্মী", "উনি", "তোমার বন্ধু", "শিক্ষকটি", "পাশের বাসার ছেলেটা", "এই ছাত্রটি", "রায়হান ভাই"):
        for adv in ("খুব", "বেশ", "অত্যন্ত", "সত্যিই", "সবার কাছে", "সবসময়ই"):
            for pred in ("ভদ্র এবং শান্ত।", "ভদ্র স্বভাবের মানুষ।", "ভদ্র ব্যবহার করে।", "ভদ্রভাবে কথা বলে।", "ভদ্র ও নম্র স্বভাবের।"):
                neg_frames.append(f"{subj} {adv} {pred}")
    for pre in ("একজন ", "সেই ", "সব ", "আমাদের পাড়ার ", "অফিসের ", "গ্রামের ", "কোনো "):
        for mid in ("ভদ্র লোক ", "ভদ্র লোকের কাছে ", "ভদ্র লোকের সাথে "):
            for end in ("এভাবে কথা বলে না।", "মিথ্যা বলা মানায় না।", "সবার শ্রদ্ধা থাকে।", "সত্যি বলতে ভালো লাগে।", "আলাপ করে শান্তি পেলাম।"):
                neg_frames.append(f"{pre}{mid}{end}")
    for rel in ("ছোট ভাই", "ছোট ভাইটা", "বড় ভাই", "ফুফু কাল", "মামা কাল", "নানু"):
        for ctx in ("সকালে স্কুলে যাচ্ছে।", "বাসায় এসেছিল, তাই ঘর গুছিয়ে রাখো।", "বিকেলে পড়তে বসবে।", "অনেক সুন্দর গল্প বলেন।", "বাজারে গিয়েছিল।"):
            neg_frames.append(f"আমার {rel} {ctx}")
    for clo in ("শার্ট", "প্যান্ট", "নতুন জামা", "জুতা", "পাঞ্জাবি", "কোটি", "হেডফোন", "চশমা"):
        for ctx in ("কাল সকালে", "অফিসে যাওয়ার আগে", "অনুষ্ঠানে", "ইস্তিরি করে", "বাইরে বের হলে"):
            for end in ("পরতে হবে।", "পরে কথা বলছি।", "পরে নিতে হয়।", "পরতে ভালোবাসে।"):
                neg_frames.append(f"আমার {clo} {ctx} {end}")
    for wh in ("তোমার", "তার", "আপনার", "ছাত্রটির", "মেয়েটির", "নতুন বন্ধুর"):
        for q in ("নাম কী?", "বাড়ি কোথায়?", "কাজ কেমন চলছে?"):
            neg_frames.append(f"{wh} {q}")
    for q in ("তুমি কী করছ এখন?", "সে কী বলছে আজ?", "তারা কী করছে এখন?", "আপনি কী ভাবছেন?", "আজকে কী হয়েছে?"):
        for pre in ("", "বন্ধু, ", "ভাই, ", "শোনো, ", "আচ্ছা, "):
            neg_frames.append(f"{pre}{q}")
    for tm in ("এই কাজটা শেষ করতে", "নতুন প্রজেক্ট শুরু হতে", "ফলাফল বের হতে", "আমাদের অফিসে পৌঁছাতে"):
        for dur in ("আরো দুই দিন লাগবে, তাই তাড়াহুড়ো করছি না।", "এখনো সময় লাগবে।", "আরও কিছুটা সময় দরকার।"):
            neg_frames.append(f"{tm} {dur}")
    for lead_st in ("নতুন প্রজেক্টটা আগামী সপ্তাহে শুরু হবে,", "আমাদের কাজটা এখনও শেষ হয়নি,", "বাইরের সব আয়োজন এখনও প্রস্তুত নয়,"):
        for end_st in ("এখনো সব ঠিক হয়নি।", "আরও একটু সময় লাগবে।", "তাড়াহুড়ো করার দরকার নেই।"):
            neg_frames.append(f"{lead_st} {end_st}")
    for bev in ("চা", "কফি", "শরবত", "নাস্তা"):
        for pre in ("চলো", "আসো সবাই", "বাইরে গিয়ে", "কাজের ফাঁকে"):
            neg_frames.append(f"{pre} {bev} খেতে যাই।")
    for bird in ("পাখিটা", "হাঁসটা", "মুরগিটা", "কবুতরটা"):
        for loc in ("বাসায়", "খাঁচায়", "খড়ের গাদায়", "পুকুর পাড়ে"):
            neg_frames.append(f"{bird} {loc} ডিম পাড়ে প্রতিদিন।")
    for num_w in ("পাঁচ", "দশ", "পনেরো", "বিশ", "ত্রিশ"):
        for unit in ("মিনিট দূর।", "কিলোমিটার দূরে, গাড়িতে যেতে হবে।", "মিনিট পর ট্রেন ছাড়বে।", "দিন আগে দেখা হয়েছিল।"):
            neg_frames.append(f"বাড়ি থেকে অফিস {num_w} {unit}")
    for tm in ("আজ", "সময়ের আগেই", "বিকেলে", "সন্ধ্যায়", "সকাল দশটায়", "দুপুরের মধ্যে", "মিটিংয়ের আগে", "রোববার"):
        for owner in ("তার", "বন্ধুদের", "আমাদের", "অতিথিদের", "বসের", "ভাইয়ার", "ডাক্তারের"):
            for end in ("আসার কথা ছিল।", "ফিরে আসার সময় হয়েছে।", "এখানে আসার সম্ভাবনা বেশি।", "অফিসে আসার খবর পেয়েছি।"):
                neg_frames.append(f"{tm} {owner} {end}")
    for plc in ("নদীর পাড়ে", "পুকুরের পাড়ে", "খালের পাড়ে", "লেকের পাড়ে", "বিলের পাড়ে"):
        for grp in ("ছেলেরা", "আমরা", "গ্রামবাসীরা", "পর্যটকরা", "বাচ্চারা", "বিকেলে অনেকেই"):
            for act in ("ফুটবল খেলছে।", "বসে গল্প করছে।", "হাঁটাহাঁটি করছে।", "ছবি তুলছে।", "বাতাস খাচ্ছে।"):
                neg_frames.append(f"{plc} {grp} {act}")
    for fac in ("বিশ্ববিদ্যালয়ের", "কলেজের", "বিজ্ঞান অনুষদের", "আমাদের নতুন", "প্রকৌশল বিভাগের", "মেডিকেল কলেজের", "আইন অনুষদের"):
        for title in ("ডিন", "ডিন স্যার", "ডিন মহোদয়", "সহকারী ডিন"):
            for act in ("ছাত্রদের সাথে কথা বললেন।", "নতুন নোটিশ দিয়েছেন।", "সকালের সভায় উপস্থিত ছিলেন।", "গবেষণার প্রশংসা করলেন।", "রেজাল্ট প্রকাশ করেছেন।"):
                neg_frames.append(f"{fac} {title} {act}")
    for who in ("জনি", "আমার বন্ধু জনি", "জর্জ", "প্রফেসর জর্জ", "কলিন", "আমার সহকর্মী কলিন"):
        for act in ("আজকে সেমিনারে বলবেন।", "খুব পুরনো বন্ধু।", "একসাথে প্রজেক্ট করে।", "না এলে কাজ হবে না।", "রিপোর্ট জমা দিয়েছে।"):
            neg_frames.append(f"{who} {act}")
    for org in ("বিজ্ঞানীরা", "নাসা", "মহাকাশ সংস্থা", "গবেষক দল", "ইউরোপীয় সংস্থা"):
        for adj in ("মঙ্গলে নতুন", "চাঁদে নতুন", "গভীর মহাকাশে", "জরুরি বৈজ্ঞানিক"):
            for act in ("মিশন পাঠাচ্ছেন।", "মিশন শুরু করেছে।", "মিশন সফল হয়েছে।"):
                neg_frames.append(f"{org} {adj} {act}")
    for sub_pre in ("স্থানীয় সাব-অফিস", "প্রকল্পের সাব-কমিটি", "পুরনো সাব-স্টেশন", "মূল সাব-ডোমেইন"):
        for act in ("আজ খোলা আছে।", "থেকে তথ্য এসেছে।", "নতুন সিদ্ধান্ত নিয়েছে।"):
            neg_frames.append(f"{sub_pre} {act}")
    # Dhaka proper place names (বারিধারা != বাড়িধারা) & person name জনি + conditional না
    for loc_b in ("বারিধারা", "বারিধারা ডিওএইচএস", "বারিধারার", "বারিধারায়"):
        for act in ("আমাদের অফিস আছে।", "এলাকায় অনেক গাছপালা।", "থেকে গুলশান খুব কাছে।", "আজকে একটা মিটিং আছে।", "বড় একটা পার্ক রয়েছে।", "রাস্তাগুলো বেশ পরিষ্কার।"):
            neg_frames.append(f"{loc_b} {act}")
    for who_j in ("জনি", "বন্ধু জনি", "আমাদের জনি", "ভাই জনি"):
        for cond in ("না আসলে মিটিং শুরু হবে না।", "না এলে সবাই অপেক্ষা করবে।", "না গেলে অনুষ্ঠান জমবে না।", "না বললে কেউ জানত না।", "না থাকলে টিম অসম্পূর্ণ।"):
            neg_frames.append(f"{who_j} {cond}")
    for rit in ("শ্মশানে শবদাহ", "শ্মশানঘাটে শবদাহ", "নদীর তীরে শবদাহ"):
        for act in ("করা হয়েছে।", "শুরু হলো বিকেলে।", "শেষ করে সবাই ফিরল।"):
            neg_frames.append(f"{rit} {act}")
    for hh in ("বাসন", "বাসনগুলো", "থালা-বাসন", "কলের পানি"):
        for act in ("ভালো করে ধুয়ে রাখো।", "খুব পরিষ্কার আছে আজ।", "ঠান্ডা বলে গরম করে নিলাম।"):
            neg_frames.append(f"{hh} {act}")
    neg_frames = list(dict.fromkeys(neg_frames))
    rng.shuffle(neg_frames)
    for idx_n, s in enumerate(neg_frames[:1300]):
        c0 = unicodedata.normalize("NFC", MULTI_SPACE_RE.sub(" ", s).strip())
        c0 = SPACE_BEFORE_PUNCT_RE.sub(r"\1", c0)
        add(0, c0, c0, "curr_neg_trap_m0", 2)
        if idx_n < 1000:
            add(1, c0, c0, "curr_neg_trap_m1", 2)
        if idx_n < 400:
            add(2, c0, c0, "curr_neg_trap_m2", 2)

    # 3. Positive ASR semantic confusion pairs (combinatorial unique pairs, upsample=2)
    pos_unique = []
    for lead in ("এখন", "আজকে", "সকাল থেকে", "সত্যি বলতে", "ভাই,", "বন্ধুরা,", "এখানে"):
        for verb_end in ("সুন্দর আসছে।", "স্পষ্ট দেখা যাচ্ছে।", "ভালোভাবে কাজ করছে।", "ঠিকঠাক পাওয়া যাচ্ছে।", "দ্রুত সেভ হচ্ছে।", "সহজে পড়া যাচ্ছে।"):
            pos_unique.append((f"{lead} সাব কিছু ঠিক আছে, বাংলা লেখ {verb_end}", f"{lead} সবকিছু ঠিক আছে, বাংলা লেখা {verb_end}"))
            pos_unique.append((f"{lead} সাব মানুস এই নতুন লেখ {verb_end}", f"{lead} সব মানুষ এই নতুন লেখা {verb_end}"))
    for subj in ("তোমার", "আমার", "আমাদের", "ছাত্রদের", "মিনার", "রাহুলের"):
        for what in ("বাংলা লেখ", "হাতের লেখ", "পুরনো লেখ", "আজকের লেখ"):
            for tail in ("খুব সুন্দর হয়েছে।", "এখন আরও পরিষ্কার দেখাচ্ছে।", "সবাই পছন্দ করেছে।", "খুব সাবলীল ও গোছানো।"):
                pos_unique.append((f"{subj} {what} {tail}", f"{subj} {what}া {tail}".replace("লেখাা", "লেখা")))
    for adv_v in ("জর্জ জর্জ", "একটু জর্জ করে", "এত জর্জ", "খুব জর্জ করে", "জোরে জোরে", "একটু"):
        for ctx in ("কথা বলো না, আসতে বলো।", "বললে দিন ধরে আসতে কথা বলো।", "গাইতে হবে না, আসতে গাইলেই হবে।", "মাইকে বোলো না, আসতে কথা বলো।", "হাঁকডাক কোরো না, আসতে বোঝাও।"):
            tgt_adv = adv_v.replace("জর্জ", "জোরে")
            tgt_ctx = ctx.replace("আসতে", "আস্তে")
            pos_unique.append((f"অনেক {adv_v} {ctx}", f"অনেক {tgt_adv} {tgt_ctx}"))
    for subj in ("গাড়িটা", "বাইকটা", "রাহুল", "ভাই", "তোমরা সবাই"):
        for cmd in ("আসতে চালাও।", "আসতে আসতে কথা বলো।", "আসতে কথা বলতে বলো।", "একটু আসতে বললে বুঝতে সুবিধা হয়।", "এত আসতে কথা বলো কেন?"):
            pos_unique.append((f"{subj} {cmd}", f"{subj} {cmd.replace('আসতে', 'আস্তে')}"))
    for num_w in ("কয়েক", "দুই", "তিন", "পাঁচ", "সাত", "দশ", "সারা"):
        for tail in ("ধরে বৃষ্টি হচ্ছে।", "পরে আমরা বারি ফিরে যাব।", "অপেক্ষা করেছি।", "যাবত কাজটা চলছে।", "ধরে পরিশ্রম করছি।"):
            t_tail = tail.replace("বারি", "বাড়ি")
            pos_unique.append((f"{num_w} ডিন {tail}", f"{num_w} দিন {t_tail}"))
    for ctx in ("আজকে পুরোটা", "এখন একদম", "আগের চেয়ে অনেক", "ভালোভাবে সেট করলে খুব"):
        for obj in ("অডিওটা", "ভয়েস রেকর্ডটা", "সাউন্ডটা", "ভয়েস আউটপুট"):
            for verb in ("কলিন শোনা যাচ্ছে।", "কলিন আসছে।"):
                pos_unique.append((f"{ctx} {obj} {verb}", f"{ctx} {obj} {verb.replace('কলিন', 'ক্লিন')}"))
        for obj in ("স্ক্রিনটা", "ডিজাইনটা", "ছবিটা", "নতুন লেআউটটা"):
            for verb in ("কলিন দেখাচ্ছে।", "কলিন হয়েছে।", "কলিন আসছে।"):
                pos_unique.append((f"{ctx} {obj} {verb}", f"{ctx} {obj} {verb.replace('কলিন', 'ক্লিন')}"))
    for subj in ("আমি", "আমরা", "কেউই", "সত্যি বলতে আমি", "এখনও আমি"):
        for q in ("কখন মিটিং শুরু হবে।", "উনি কখন আসবেন।", "ফাইলটা কোথায় রেখেছি।", "কাজটা কবে শেষ হবে।", "ট্রেন কয়টায় ছাড়বে।"):
            pos_unique.append((f"{subj} জনি না {q}", f"{subj} জানি না {q}"))
    for pre in ("সাব কাজ", "শব কাজ", "সবকিছু", "সাব কিছু", "শব কিছু"):
        for adv in ("ভালে মত", "ভালো মত", "ঠিক মত", "সুন্দর মত"):
            for act in ("বুঝে কাজ করো।", "দেখে পাঠিয়ে দাও।", "লিখে শেষ করো।", "পড়ে উত্তর দাও।"):
                pos_unique.append((f"{pre} {adv} {act}", f"{pre.replace('সাব', 'সব').replace('শব', 'সব').replace('সব কিছু', 'সবকিছু')} {adv.replace('ভালে', 'ভালো').replace('মত', 'মতো')} {act}"))
    for read_obj in ("বই", "পত্রিকা", "উপন্যাস", "ক্লাসের নোট", "গল্পটা", "খবরটা"):
        for tm in ("সন্ধ্যায়", "রাতে", "বিকেলে", "সকালে", "অবসরে"):
            for tail in ("পরতে বসেছে।", "পরতে ভালোবাসে।", "পরতে হবে আজ।", "পড়তে খুব ভালো লাগে।"):
                pos_unique.append((f"{tm} {read_obj} {tail}", f"{tm} {read_obj} {tail.replace('পরতে', 'পড়তে')}"))
    for bad_h, good_h in (("ফুল্প্রুফ", "ফুলপ্রুফ"), ("সফ্টওয়্যার", "সফটওয়্যার"), ("ডার্ক্মোড", "ডার্কমোড"), ("স্ক্রিন্শট", "স্ক্রিনশট"), ("টাই্পিং", "টাইপিং")):
        for tm in ("আজকে", "নতুন", "আমাদের", "এই", "পুরো"):
            for tail in ("মেথড লাগবে।", "ফিচার সুন্দর আসছে।", "সিস্টেম ঠিক আছে।", "আপডেট কাজ করছে।"):
                pos_unique.append((f"{tm} {bad_h} {tail}", f"{tm} {good_h} {tail}"))
    for lang in ("বাংলা আর ইংরেজি", "বাংলা এবং ইংলিশ", "দেশি আর বিদেশি শব্দ", "দুটো ভাষা"):
        for act in ("মিশন করে বললে সমস্যা হয়।", "মিশন মোডে লিখতে সুবিধা হয়।", "মিশন হয়ে যাচ্ছে প্রায়ই।", "মিশন করে টাইপ করছি।"):
            pos_unique.append((f"{lang} {act}", f"{lang} {act.replace('মিশন', 'মিক্সড')}"))
    pos_unique = list(dict.fromkeys(pos_unique))
    rng.shuffle(pos_unique)
    for src, tgt in pos_unique[:1200]:
        add(0, src, tgt, "curr_pos_trap", 2)
        add(1, src, convert_digits_safe(tgt, False), "curr_pos_trap_m1", 2)
        add(2, src, convert_digits_safe(tgt, False), "curr_pos_trap_m2", 2)

    # English-context মিশন -> mixed (m1) vs মিক্সড (m0) & Mode-1 lowercase bangla -> বাংলা (m1)
    for lead in ("আজকে", "সকালে", "নতুন কিবোর্ডে", "রাম্বলারে", "ফোনে", "প্রতিদিন", "সহজে", "বাংলায়"):
        for tail in ("বললে সবাই বুঝতে পারে।", "টাইপ করলে ভালো কাজ করে।", "লিখতে কোনো সমস্যা হয় না।", "মোড চালু করে কথা বলো।"):
            s_mx = f"{lead} Bangla English মিশন {tail}"
            add(0, s_mx, f"{lead} বাংলা ইংলিশ মিক্সড {tail}", "curr_pos_trap", 2)
            add(1, s_mx, f"{lead} Bangla English mixed {tail}", "curr_pos_trap_m1", 2)
            add(2, s_mx, f"{lead} বাংলা ইংলিশ মিক্সড {tail}", "curr_pos_trap_m2", 2)
    en_adj_bn = {
        "accurate": "অ্যাকিউরেট", "clean": "ক্লিন", "proper": "প্রপার",
        "simple": "সিম্পল", "natural": "ন্যাচারাল", "fast": "ফাস্ট", "clear": "ক্লিয়ার",
    }
    for en_adj in ("accurate", "clean", "proper", "simple", "natural", "fast", "clear"):
        for subj in ("বাংলা কিবোর্ড", "ভয়েস কিবোর্ড", "মোবাইলে বাংলা", "রাম্বলার দিয়ে বাংলা", "একদম পরিষ্কার"):
            for verb in ("লিখলেও", "টাইপ করলেও", "বললেও", "ব্যবহার করলেও"):
                for end in ("আসতে হবে।", "সুন্দর আসে।", "সঠিক দেখাচ্ছে।", "ভালো কাজ করে।"):
                    s_in = f"সব {subj} {verb} {en_adj} bangla লেখ {end}"
                    t_m1 = f"সব {subj} {verb} {en_adj} বাংলা লেখা {end}"
                    t_m0 = f"সব {subj} {verb} {en_adj_bn[en_adj]} বাংলা লেখা {end}"
                    add(1, s_in, t_m1, "curr_pos_trap_m1", 2)
                    add(1, t_m1, t_m1, "curr_pos_trap_m1", 1)
                    add(0, s_in, t_m0, "curr_pos_trap", 2)

    # 4. English <-> Banglish collisions in Mode 1 BOTH directions (~2,500+ unique pairs, upsample=2)
    coll_bn_frames = []
    bn_names = ["রহিম", "করিম", "তানভীর", "মিনা", "সাদিয়া", "রায়হান", "নাবিল", "আরিফ", "নিশাত"]
    bn_times = ["আজ", "কাল", "বিকেলে", "সকালে", "সন্ধ্যায়", "দুপুরে"]
    en_verbs = ["office", "report", "project", "meeting", "update", "file", "message"]
    for nm in bn_names:
        for tm in bn_times:
            ev = rng.choice(en_verbs)
            coll_bn_frames.extend([
                (f"আমি to tomake {tm} agei bollam।", f"আমি তো তোমাকে {tm} আগেই বললাম।", f"আমি তো তোমাকে {tm} আগেই বললাম।"),
                (f"ken {nm} {tm} office এ aste deri holo?", f"কেন {nm} {tm} office এ আসতে দেরি হলো?", f"কেন {nm} {tm} অফিসে আসতে দেরি হলো?"),
                (f"eta to {nm} এর বাংলায় korar kotha chilo!", f"এটা তো {nm} এর বাংলায় করার কথা ছিল!", f"এটা তো {nm} এর বাংলায় করার কথা ছিল!"),
                (f"take {tm} {ev} ta niye aste bolo।", f"তাকে {tm} {ev} টা নিয়ে আসতে বলো।", f"তাকে {tm} {ev} টা নিয়ে আসতে বলো।"),
                (f"rate {tm} basay fire kotha hobe।", f"রাতে {tm} বাসায় ফিরে কথা হবে।", f"রাতে {tm} বাসায় ফিরে কথা হবে।"),
                (f"amader name {tm} chithi eseche।", f"আমাদের নামে {tm} চিঠি এসেছে।", f"আমাদের নামে {tm} চিঠি এসেছে।"),
                (f"report pete {tm} ektu somoy lagbe।", f"report পেতে {tm} একটু সময় লাগবে।", f"রিপোর্ট পেতে {tm} একটু সময় লাগবে।"),
                (f"10 din por {nm} abar asbe।", f"10 দিন পর {nm} আবার আসবে।", f"১০ দিন পর {nm} আবার আসবে।"),
                (f"age kajta shesh koro, pore {nm} kotha bolbe।", f"আগে কাজটা শেষ করো, পরে {nm} কথা বলবে।", f"আগে কাজটা শেষ করো, পরে {nm} কথা বলবে।"),
                (f"{nm} dui bar chesta kore sofol hoyeche।", f"{nm} দুই বার চেষ্টা করে সফল হয়েছে।", f"{nm} দুই বার চেষ্টা করে সফল হয়েছে।"),
                (f"2026 sale {nm} er notun project shuru hobe।", f"2026 সালে {nm} এর নতুন project শুরু হবে।", f"২০২৬ সালে {nm} এর নতুন প্রজেক্ট শুরু হবে।"),
                (f"nodir tire bose {nm} gan gaiche।", f"নদীর তীরে বসে {nm} গান গাইছে।", f"নদীর তীরে বসে {nm} গান গাইছে।"),
                (f"son {nm}, ajke amra eksathe jabo।", f"শোন {nm}, আজকে আমরা একসাথে যাব।", f"শোন {nm}, আজকে আমরা একসাথে যাব।"),
                (f"jar {ev} ta hariyeche take call dao।", f"যার {ev} টা হারিয়েছে তাকে call দাও।", f"যার {ev} টা হারিয়েছে তাকে কল দাও।"),
                (f"notun sari টা {tm} khub sundor dekhacche।", f"নতুন শাড়িটা {tm} খুব সুন্দর দেখাচ্ছে।", f"নতুন শাড়িটা {tm} খুব সুন্দর দেখাচ্ছে।"),
                (f"So the update was clean. To {nm} {tm} office এ aslo ken?", f"So the update was clean. তো {nm} {tm} office এ আসলো কেন?", f"সো দ্য আপডেট ওয়াজ ক্লিন। তো {nm} {tm} অফিসে আসলো কেন?"),
            ])
    for nm in bn_names:
        for obj in ("প্রজেক্টটা", "ফাইলটা", "লিঙ্কটা", "রিপোর্টটা", "আপডেটটা", "মেসেজটা"):
            for lead_en in ("So the first build failed.", "Yesterday we tested mixed mode.", "The voice input worked nicely."):
                m_a, m_b = rng.sample([("boishakh", "বৈশাখ"), ("joistho", "জ্যৈষ্ঠ"), ("ashar", "আষাঢ়"), ("srabon", "শ্রাবণ"), ("poush", "পৌষ"), ("falgun", "ফাল্গুন"), ("choitro", "চৈত্র")], 2)
                coll_bn_frames.append((
                    f"{lead_en} To {m_a[0]} mas, {m_b[0]} mas eta to বাংলায় আসার কথা, eta na এসে English-এ গেল ken?",
                    f"{lead_en} তো {m_a[1]} মাস, {m_b[1]} মাস এটা তো বাংলায় আসার কথা, এটা না এসে English-এ গেল কেন?",
                    f"{lead_en} তো {m_a[1]} মাস, {m_b[1]} মাস এটা তো বাংলায় আসার কথা, এটা না এসে ইংলিশ-এ গেল কেন?",
                ))
            coll_bn_frames.extend([
                (f"Ami to already update করে {obj} পাঠিয়েছি।", f"আমি তো already update করে {obj} পাঠিয়েছি।", f"আমি তো অলরেডি আপডেট করে {obj} পাঠিয়েছি।"),
                (f"{nm} amake bollo je ajke meeting হবে।", f"{nm} আমাকে বললো যে আজকে meeting হবে।", f"{nm} আমাকে বললো যে আজকে মিটিং হবে।"),
                (f"Take bolbo {obj} sondhar moddhe pathate।", f"তাকে বলব {obj} সন্ধ্যার মধ্যে পাঠাতে।", f"তাকে বলব {obj} সন্ধ্যার মধ্যে পাঠাতে।"),
                (f"Rate বাড়ি ফিরে তোমায় call দেবো {nm}।", f"রাতে বাড়ি ফিরে তোমায় call দেব {nm}।", f"রাতে বাড়ি ফিরে তোমায় কল দেব {nm}।"),
                (f"Ken tumi kal office এ aso nai {nm}?", f"কেন তুমি কাল office এ আসো নাই {nm}?", f"কেন তুমি কাল অফিসে আসো নাই {nm}?"),
            ])
    rng.shuffle(coll_bn_frames)
    seen_cb = set()
    cb_emitted = 0
    for src_mix, tgt_m1, tgt_m0 in coll_bn_frames:
        if (src_mix, tgt_m1) in seen_cb:
            continue
        seen_cb.add((src_mix, tgt_m1))
        add(1, src_mix, tgt_m1, "curr_coll_bn_m1", 2)
        add(0, src_mix, tgt_m0, "curr_coll_bn_m0", 1)
        cb_emitted += 1
        if cb_emitted >= 1500:
            break

    en_coll_slots = {
        "Ken": ["Ken called {p} {t} ago.", "Ask Ken whether {p} updated {o}.", "Ken sent {o} before lunch."],
        "ETA": ["The ETA for {o} is {t}.", "Please share the updated ETA with {p}.", "Confirm our ETA before leaving."],
        "take": ["Please take {o} to {p}.", "It will take {t} to finish {o}.", "We can take {o} later today."],
        "rate": ["Please rate {o} five stars.", "Check the current rate for {o}.", "They adjusted the hourly rate {t}."],
        "Pete": ["Pete reviewed {o} this morning.", "Tell Pete to wait {t} at the gate.", "Pete knows where {o} is stored."],
        "name": ["Write your full name on {o}.", "His name was listed next to {p}.", "Please check the file name for {o}."],
        "sale": ["We saw a big sale on {o}.", "The weekend sale ends in {t}.", "Is {o} included in the sale?"],
        "bar": ["Check the status bar above {o}.", "They locked the back bar {t}.", "Meet {p} near the coffee bar."],
        "age": ["Verify the age requirement on {o}.", "That design looks modern for its age.", "Ask {p} to check the age field."],
        "pore": ["Examine the tiny pore under the lens.", "Water seeps through every pore slowly."],
        "tire": ["Replace the front tire before the trip.", "Check the spare tire pressure for {p}."],
        "son": ["My son finished {o} early today.", "Tell his son we called {t} ago."],
        "jar": ["Keep the cookies inside a glass jar.", "Hand {p} the empty jar from the shelf."],
        "bare": ["Don't walk on bare concrete {t}.", "Keep the bare minimum inside {o}."],
        "mixed": ["I mixed two colors carefully for {o}.", "The team got mixed feedback on {o}."],
        "so": ["So {p} finished {o} on time.", "It was so helpful when {p} tested {o}."],
        "sari": ["She bought a silk sari for {p}.", "The blue sari matched {o}.", "My mother wore a cotton sari {t}."],
        "dine": ["We plan to dine outside with {p}.", "Wait until our guests dine together."],
        "dining": ["Meet {p} in the dining hall.", "They cleaned the dining room {t}."],
        "boring": ["That lecture sounded rather boring.", "Nobody wants a boring summary of {o}."],
        "main": ["Wait near the main entrance with {p}.", "Check the main menu inside {o}."],
        "gate": ["Open the front gate for {p}.", "Wait by the departure gate until {t}."],
        "man": ["He is an honest man who helps {p}.", "Ask that man about {o}."],
    }
    en_people = ["the manager", "Sarah", "David", "the engineer", "Alex", "Rachel", "the client"]
    en_objs = ["the report", "this package", "the release build", "the document", "the settings", "the ticket", "that draft"]
    en_times = ["five minutes", "ten minutes", "two hours", "today", "yesterday"]
    en_coll_list = []
    for kw, tmpls in en_coll_slots.items():
        for tmpl in tmpls:
            for ep in en_people:
                for eo in en_objs:
                    et = rng.choice(en_times)
                    s_en = tmpl.format(p=ep, o=eo, t=et)
                    en_coll_list.append(s_en)
    en_coll_list = list(dict.fromkeys(en_coll_list))
    rng.shuffle(en_coll_list)
    for en_s in en_coll_list[:1200]:
        add(1, en_s, en_s, "curr_coll_en_m1", 2)

    # 5. Full English + Compound loanwords in Mode 0 (Pure Bangla) & Mode 2 vs Mode 1 (Mixed)
    compounds = [
        ("foolproof", "ফুলপ্রুফ"), ("waterproof", "ওয়াটারপ্রুফ"), ("soundproof", "সাউন্ডপ্রুফ"),
        ("bulletproof", "বুলেটপ্রুফ"), ("darkmode", "ডার্কমোড"), ("autolearn", "অটোলার্ন"),
        ("touchscreen", "টাচস্ক্রিন"), ("screenshot", "স্ক্রিনশট"), ("keyboard", "কিবোর্ড"),
        ("accurate", "অ্যাকিউরেট"), ("mixed", "মিক্সড"), ("typing", "টাইপিং"),
        ("method", "মেথড"), ("solution", "সল্যুশন"), ("system", "সিস্টেম"),
        ("voice", "ভয়েস"), ("rambler", "রাম্বলার"), ("percent", "পার্সেন্ট"),
        ("english", "ইংলিশ"), ("bangla", "বাংলা"),
    ]
    en_frames = [
        ("Why didn't that {w} work?", "হোয়াই ডিডন্ট দ্যাট {bn} ওয়ার্ক?"),
        ("Is there a {w} {w2} for this?", "ইজ দেয়ার আ {bn} {bn2} ফর দিস?"),
        ("We need a {w} {w2} now.", "উই নিড আ {bn} {bn2} নাও।"),
        ("Why isn't there a {w} option?", "হোয়াই ইজন্ট দেয়ার আ {bn} অপশন?"),
        ("This {w} feature is super helpful.", "দিস {bn} ফিচার ইজ সুপার হেল্পফুল।"),
        ("Try using the {w} option now.", "ট্রাই ইউজিং দ্য {bn} অপশন নাও।"),
        ("পুরো {w} সিস্টেমটা ১০০% সঠিক হতে হবে।", "পুরো {bn} সিস্টেমটা ১০০% সঠিক হতে হবে।"),
        ("তুমি {w} চালু করো তারপর {w2} দেখো।", "তুমি {bn} চালু করো তারপর {bn2} দেখো।"),
        ("My {w} works better than before.", "মাই {bn} ওয়ার্কস বেটার দ্যান বিফোর।"),
    ]
    for i in range(2500):
        w, bn = rng.choice(compounds)
        w2, bn2 = rng.choice(compounds)
        s_en, s_bn = rng.choice(en_frames)
        src = s_en.format(w=w, w2=w2)
        tgt_m0 = s_bn.format(bn=bn, bn2=bn2)
        add(0, src, tgt_m0, "curr_compound_m0", 2)
        if not BN_CHAR_RE.search(src):
            add(1, src, src, "curr_compound_m1_id", 1)
        else:
            add(1, src, src.replace("১০০%", "100%"), "curr_compound_m1", 1)
            add(2, src, convert_digits_safe(tgt_m0, False), "curr_compound_m2", 1)

    # 6. Contextual sentence frames for ALL phrase_fixes & prefix_phrase_fixes
    phrase_frames = [
        "আজকে {p} করতে হবে।",
        "সবাই {p} বলছে এখন।",
        "{p} বলে দাও সবাইকে।",
    ]
    for bad_p, good_p in res["good_to_bad_phrases"]:
        bad_p = bad_p.strip()
        good_p = canon_bn_target(good_p, mode=0)
        if not bad_p or not good_p or bad_p == good_p:
            continue
        for tmpl in phrase_frames:
            s_bad = tmpl.format(p=bad_p)
            s_good = canon_bn_target(tmpl.format(p=good_p), mode=0)
            if is_leaked(s_bad) or is_leaked(s_good):
                continue
            add(0, s_bad, s_good, "curr_phrase_m0", 1)
            add(1, s_bad, s_good, "curr_phrase_m1", 1)
            if rng.random() < 0.3:
                add(0, s_good, s_good, "curr_phrase_id", 1)

    # 7. Capitalized Banglish collisions & multi-sentence English + Banglish/Mixed code-switching
    cap_coll_pairs = [
        ("To choitro mas er por boishakh asbe.", "তো চৈত্র মাসের পর বৈশাখ আসবে।", "তো চৈত্র মাসের পর বৈশাখ আসবে।"),
        ("Eta ekdom thik kotha bolcho.", "এটা একদম ঠিক কথা বলছো।", "এটা একদম ঠিক কথা বলছ।"),
        ("Ken tumi kal office এ jao nai?", "কেন তুমি কাল অফিসে যাও নাই?", "কেন তুমি কাল office এ যাও নাই?"),
        ("Ami to already update করে দিছি।", "আমি তো অলরেডি আপডেট করে দিছি।", "আমি তো already update করে দিছি।"),
        ("Tumi darkmode চালু করে check করো।", "তুমি ডার্কমোড চালু করে চেক করো।", "তুমি darkmode চালু করে check করো।"),
        ("Choitro mas, Falgoon mas আর Poush mas খুব সুন্দর।", "চৈত্র মাস, ফাল্গুন মাস আর পৌষ মাস খুব সুন্দর।", "চৈত্র মাস, ফাল্গুন মাস আর পৌষ মাস খুব সুন্দর।"),
        ("Poush mas থেকে Mag mas পর্যন্ত শীত থাকে।", "পৌষ মাস থেকে মাঘ মাস পর্যন্ত শীত থাকে।", "পৌষ মাস থেকে মাঘ মাস পর্যন্ত শীত থাকে।"),
        ("Take bolbo kal সকালে আসতে।", "তাকে বলব কাল সকালে আসতে।", "তাকে বলব কাল সকালে আসতে।"),
        ("Rate বাড়ি ফিরে তোমায় কল দেব।", "রাতে বাড়ি ফিরে তোমায় কল দেব।", "রাতে বাড়ি ফিরে তোমায় call দেব।"),
        ("Name টা ঠিক করে লিখে পাঠাও।", "নামে টা ঠিক করে লিখে পাঠাও।", "নামে টা ঠিক করে লিখে পাঠাও।"),
    ]
    en_leadins = [
        "Please check the settings.",
        "I tested the latest build today.",
        "The keyboard update looks clean.",
        "Wait a second for the sync.",
        "Actually that was a quick fix.",
        "Can you review this update?",
        "Everything is ready on my phone.",
        "The offline engine runs smoothly.",
        "Let me explain what happened.",
        "We noticed that earlier today.",
        "Just finished checking the logs.",
        "Try switching modes right now.",
        "Hold on for just a minute.",
        "That report arrived on time.",
        "Look at how fast it responds.",
    ]
    for src_c, tgt_m0, tgt_m1 in cap_coll_pairs:
        add(0, src_c, tgt_m0, "curr_cap_coll_m0", 2)
        add(1, src_c, tgt_m1, "curr_cap_coll_m1", 2)
        for lead in en_leadins:
            add(1, f"{lead} {src_c}", f"{lead} {tgt_m1}", "curr_multiscript_coll_m1", 2)
            add(1, f"{lead} {tgt_m1}", f"{lead} {tgt_m1}", "curr_multiscript_coll_id", 1)

    # 8. Dedicated ~2,000 mid-sentence multi-sentinel examples across Modes 0, 1, 2
    sent_templates_m0 = [
        ("তার __P0__-এ আজ __P1__ পাঠিয়ে দিও।", "তার __P0__-এ আজ __P1__ পাঠিয়ে দিও।"),
        ("তার __P0__-এ আজকে বারি থেকে __P1__ পাঠিয়ে দিও।", "তার __P0__-এ আজকে বাড়ি থেকে __P1__ পাঠিয়ে দিও।"),
        ("এই __P0__ এবং __P1__ লিংকটা __P2__-এ সেভ রাখো।", "এই __P0__ এবং __P1__ লিংকটা __P2__-এ সেভ রাখো।"),
        ("10 মিনিট পর __P0__ থেকে __P1__ নামিয়ে নিও।", "১০ মিনিট পর __P0__ থেকে __P1__ নামিয়ে নিও।"),
        ("আজকে জর্জ করে বললে __P0__ এবং __P1__ কলিন আসে।", "আজকে জোরে করে বললে __P0__ এবং __P1__ ক্লিন আসে।"),
    ]
    sent_templates_m1 = [
        ("Check __P0__ and send __P1__ to __P2__.", "Check __P0__ and send __P1__ to __P2__."),
        ("আমার __P0__-এ file টা upload করে __P1__ এ পাঠাও।", "আমার __P0__-এ file টা upload করে __P1__ এ পাঠাও।"),
        ("Amar __P0__-এ file ta upload kore __P1__ এ pathao.", "আমার __P0__-এ file টা upload করে __P1__ এ পাঠাও।"),
        ("Open __P0__ first, তারপর __P1__ আর __P2__ check করো।", "Open __P0__ first, তারপর __P1__ আর __P2__ check করো।"),
        ("Total 25 জন __P0__ এবং __P1__ link ব্যবহার করছে।", "Total 25 জন __P0__ এবং __P1__ link ব্যবহার করছে।"),
    ]
    sent_templates_m2 = [
        ("মোট 25 জন __P0__ আর __P1__ ব্যবহার করছে।", "মোট 25 জন __P0__ আর __P1__ ব্যবহার করছে।"),
        ("ভার্শন ২৫ আজকে 10 মিনিটে __P0__ থেকে __P1__-এ পাঠাও।", "ভার্শন 25 আজকে 10 মিনিটে __P0__ থেকে __P1__-এ পাঠাও।"),
        ("সকাল 9 টায় __P0__-এ মিটিং আর __P1__-এ রিপোর্ট।", "সকাল 9 টায় __P0__-এ মিটিং আর __P1__-এ রিপোর্ট।"),
    ]
    names = ["রহিম", "করিম", "মিনা", "তানভীর", "সাদিয়া", "নাবিল", "রায়হান", "ফারহানা"]
    prefixes = ["", "ভাই,", "শোনো,", "দেখো,", "প্লিজ,", "আজকে"]
    for _ in range(180):
        pref = rng.choice(prefixes)
        nm = rng.choice(names)
        for s_in, s_out in sent_templates_m0:
            a, b = (f"{nm} {s_in}", f"{nm} {s_out}") if rng.random() < 0.5 else (f"{pref} {s_in}".strip(), f"{pref} {s_out}".strip())
            add(0, a, b, "curr_sentinel_m0", 1)
        for s_in, s_out in sent_templates_m1:
            a, b = (f"{nm} {s_in}", f"{nm} {s_out}") if rng.random() < 0.5 else (f"{pref} {s_in}".strip(), f"{pref} {s_out}".strip())
            add(1, a, b, "curr_sentinel_m1", 1)
        for s_in, s_out in sent_templates_m2:
            a, b = (f"{nm} {s_in}", f"{nm} {s_out}") if rng.random() < 0.5 else (f"{pref} {s_in}".strip(), f"{pref} {s_out}".strip())
            add(2, a, b, "curr_sentinel_m2", 1)

    # 8B. ~1,000 unique English imperative/action sentinel identity examples preserving Capitalization & -ing verbs
    imp_verbs = ["Update", "Check", "Open", "Download", "Upload", "Copy", "Save", "Move", "Send", "Review"]
    wait_verbs = ["loading", "syncing", "building", "uploading", "downloading", "checking", "processing", "running"]
    preps = ["to", "into", "from", "via", "for"]
    tails_en = ["now.", "today.", "before noon.", "right away.", "safely."]
    sent_en_pool = []
    for v in imp_verbs:
        for pr in preps:
            for tl in tails_en:
                sent_en_pool.append(f"{v} __P0__ {pr} __P1__ {tl}")
                sent_en_pool.append(f"{v} __P0__ first and send __P1__ {tl}")
    for wv in wait_verbs:
        for v in imp_verbs[:5]:
            for tl in tails_en:
                sent_en_pool.append(f"Wait until __P0__ finishes {wv} __P1__ {tl}")
                sent_en_pool.append(f"Please {v.lower()} __P0__ while __P1__ finishes {wv}.")
    sent_en_pool = list(dict.fromkeys(sent_en_pool))
    rng.shuffle(sent_en_pool)
    for es in sent_en_pool[:1000]:
        add(1, es, es, "curr_sentinel_en_m1", 1)

    # Filter any accidental leakage out of curriculum examples
    clean_ex = [(m, s, t, k, up) for (m, s, t, k, up) in ex if not is_leaked(s) and not is_leaked(t)]
    return clean_ex


ASR_TOKEN_CONFUSIONS = {
    "সব": ["সাব"],
    "সবকিছু": ["সাব কিছু", "সব কিছু"],
    "সবাই": ["সাবাই"],
    "লেখা": ["লেখ"],
    "লেখাটা": ["লেখটা"],
    "জোরে": ["জর্জ"],
    "আস্তে": ["আসতে"],
    "ক্লিন": ["কলিন"],
    "জানি": ["জনি"],
    "মিক্সড": ["মিশন"],
    "বাড়ি": ["বারি"],
    "বাড়িতে": ["বারিতে"],
    "মানুষ": ["মানুস"],
    "ভাদ্র": ["ভদ্র"],
    "আষাঢ়": ["আসার", "আষাড়"],
    "জ্যৈষ্ঠ": ["জৈষ্ঠ", "জ্যৈষ্ঠ্য"],
    "পৌষ": ["পৌশ"],
    "ফাল্গুন": ["ফালগুন"],
    "বৈশাখ": ["বৈশাক"],
    "হচ্ছে": ["হচছে"],
}


def corrupt_sentence_m0(tgt: str, res: dict, emp_subs: dict, rng: random.Random) -> str:
    """Stochastic realistic corruption for Pure Bangla input -> tgt."""
    s = tgt
    # Possibly inject phrase corruption first
    if rng.random() < 0.15:
        for bad_p, good_p in res["good_to_bad_phrases"]:
            if good_p in s and rng.random() < 0.25:
                s = s.replace(good_p, bad_p, 1)
                break
    if "জানি না" in s and rng.random() < 0.55:
        s = s.replace("জানি না", "জনি না", 1)
    if "সবকিছু" in s and rng.random() < 0.50:
        s = s.replace("সবকিছু", "সাব কিছু", 1)
    elif "সব কিছু" in s and rng.random() < 0.50:
        s = s.replace("সব কিছু", "সাব কিছু", 1)
    tokens = s.split(" ")
    out = []
    n_corr = 0
    for tok in tokens:
        m = re.match(r"^([^\w\u0980-\u09ff]*)(.*?)([^\w\u0980-\u09ff]*)$", tok)
        pre, core, post = m.groups() if m else ("", tok, "")
        if not core or SENTINEL_RE.fullmatch(core):
            out.append(tok)
            continue
        p = rng.random()
        if BN_CHAR_RE.search(core):
            if rng.random() < 0.45:
                for good_h, bad_h in (("লপ", "ল্প"), ("ফট", "ফ্ট"), ("পট", "প্ট"), ("কট", "ক্ট"), ("নশ", "ন্শ"), ("কম", "ক্ম")):
                    if good_h in core:
                        core = core.replace(good_h, bad_h, 1)
                        n_corr += 1
                        break
            if core in ASR_TOKEN_CONFUSIONS and rng.random() < 0.35:
                core = rng.choice(ASR_TOKEN_CONFUSIONS[core])
                n_corr += 1
            elif core in emp_subs and p < 0.22:
                core = rng.choice(emp_subs[core])
                n_corr += 1
            elif p < 0.36:
                core = corrupt_bn_word_for_noise(core, res, rng)
                n_corr += 1
            elif p < 0.43 and core in res["bn_to_loan_en"]:
                core = rng.choice(res["bn_to_loan_en"][core])
                n_corr += 1
        elif core.translate(BN_TO_ASCII).isdigit() and rng.random() < 0.5:
            core = core.translate(BN_TO_ASCII)
        if post == "।" and rng.random() < 0.45:
            post = "."
        out.append(pre + core + post)
    res_s = " ".join(out)
    # 12% full-sentence Romanization so Mode 0 handles pure Banglish utterances gracefully!
    if rng.random() < 0.12:
        rom_toks = []
        for tok in s.split(" "):
            m = re.match(r"^([^\w\u0980-\u09ff]*)(.*?)([^\w\u0980-\u09ff]*)$", tok)
            pre, core, post = m.groups() if m else ("", tok, "")
            if core in res["bn_to_romans"]:
                core = rng.choice(res["bn_to_romans"][core])
            elif core in res["bn_to_loan_en"]:
                core = rng.choice(res["bn_to_loan_en"][core])
            elif BN_CHAR_RE.search(core):
                core = bn_word_to_roman_fallback(core, rng)
            rom_toks.append(pre + core + post.replace("।", "."))
        res_s = " ".join(rom_toks)
    return res_s


_PHONETIC_SWAPS = [
    ("দ", "ধ"), ("ধ", "দ"), ("ত", "থ"), ("থ", "ত"), ("ট", "ঠ"), ("ঠ", "ট"),
    ("ক", "খ"), ("খ", "ক"), ("প", "ফ"), ("ফ", "প"), ("ব", "ভ"), ("ভ", "ব"),
    ("গ", "ঘ"), ("ঘ", "গ"), ("চ", "ছ"), ("ছ", "চ"), ("র", "ড়"), ("ড়", "র"),
    ("স", "শ"), ("শ", "স"), ("শ", "ষ"), ("ন", "ণ"), ("জ", "য"),
    ("প্র", "প"), ("ষ্ট", "স্ট"), ("ত্ত", "ত"), ("স্থ", "স"), ("ন্দ", "ন"), ("ত্র", "ত"), ("জ্ঞ", "গ"), ("ক্ষ", "খ"),
    ("ী", "ি"), ("ি", "ী"), ("ূ", "ু"), ("ু", "ূ"), ("ে", "ৈ"), ("ো", "ৌ"), ("া", "ো"),
]


def corrupt_bn_phonetic_asr(tgt: str, res: dict, emp_subs: dict, rng: random.Random) -> str:
    """Pure Bengali-script acoustic ASR corruption (NEVER mutates ?, !, ,, or len<=2; rejects valid_bn collisions)."""
    valid_set = res["valid_set"]
    tokens = tgt.split(" ")
    out = []
    for tok in tokens:
        m = re.match(r"^([^\w\u0980-\u09ff]*)(.*?)([^\w\u0980-\u09ff]*)$", tok)
        pre, core, post = m.groups() if m else ("", tok, "")
        if not core or SENTINEL_RE.fullmatch(core) or not re.fullmatch(r"[\u0980-\u09ff]{3,}", core):
            out.append(tok)
            continue
        p = rng.random()
        if core in emp_subs and p < 0.30:
            cand = rng.choice(emp_subs[core])
            if cand not in valid_set:
                core = cand
        elif p < 0.48:
            swaps = list(_PHONETIC_SWAPS)
            rng.shuffle(swaps)
            for a, b in swaps:
                if a in core:
                    cand = core.replace(a, b, 1)
                    if cand != core and len(cand) >= 2 and cand not in valid_set:
                        core = cand
                        break
        out.append(pre + core + post)
    # 15% adjacent Bengali word merge or word split (without touching punctuation)
    if len(out) >= 3 and rng.random() < 0.15:
        bn_word_re = re.compile(r"^[\u0980-\u09ff]{3,}$")
        if rng.random() < 0.5:
            cands = [i for i in range(len(out) - 1) if bn_word_re.match(out[i]) and bn_word_re.match(out[i + 1])]
            if cands:
                idx = rng.choice(cands)
                merged = out[idx] + out[idx + 1]
                out = out[:idx] + [merged] + out[idx + 2:]
        else:
            cands = [i for i in range(len(out)) if bn_word_re.match(out[i]) and len(out[i]) >= 5]
            if cands:
                idx = rng.choice(cands)
                w = out[idx]
                cut = rng.randint(2, len(w) - 2)
                w1, w2 = w[:cut], w[cut:]
                if w1 not in valid_set and w2 not in valid_set:
                    out = out[:idx] + [w1, w2] + out[idx + 1:]
    return " ".join(out)


def build_synthetic_mixed_from_bn(bn_sent: str, res: dict, rng: random.Random) -> tuple[str, str] | None:
    """Creates realistic Dhaka Mixed Bangla+English (noisy_in, clean_mixed) from clean Bangla sentence."""
    loan_map = res["bn_to_loan_en"]
    tokens = bn_sent.split(" ")
    clean_toks = []
    swaps = 0
    for tok in tokens:
        m = re.match(r"^([^\w\u0980-\u09ff]*)(.*?)([^\w\u0980-\u09ff]*)$", tok)
        pre, core, post = m.groups() if m else ("", tok, "")
        # Replace known loanword Bengali tokens OR enclitic base (e.g. অফিসে -> office এ / office-এ)
        if core in loan_map and swaps < 2 and rng.random() < 0.7:
            en_w = rng.choice(loan_map[core])
            if rng.random() < 0.2:
                en_w = en_w.capitalize()
            clean_toks.append(pre + en_w + post)
            swaps += 1
        elif core.endswith(("ে", "তে", "টা", "টি", "এর", "কে")) and len(core) > 3 and swaps < 2 and rng.random() < 0.5:
            matched = False
            for suf, joiner in [("টা", "-টা"), ("টি", "-টি"), ("এর", " এর"), ("কে", "-কে"), ("ে", " এ"), ("তে", " তে")]:
                if core.endswith(suf) and core[:-len(suf)] in loan_map:
                    en_w = rng.choice(loan_map[core[:-len(suf)]])
                    if suf == "ে":
                        # NEVER emit invalid bare matra "-ে" after Latin words!
                        clean_toks.append(pre + en_w + (" এ" if rng.random() < 0.7 else "-এ") + post)
                    else:
                        clean_toks.append(pre + en_w + ("-" + suf if rng.random() < 0.45 else " " + suf) + post)
                    swaps += 1
                    matched = True
                    break
            if not matched:
                clean_toks.append(tok)
        else:
            clean_toks.append(tok)

    if swaps == 0:
        return None
    clean_mx = convert_digits_safe(" ".join(clean_toks), to_bengali=False)
    # Generate noisy version in 2 distinct regimes (heavy Banglish vs moderate phonetic/Banglish noise)
    # while keeping genuine English words in Latin script!
    noisy_toks = []
    heavy_mode = rng.random() < 0.30
    heavy_prob = rng.uniform(0.75, 1.0)
    mod_prob = rng.uniform(0.35, 0.55)
    has_lang_ctx = any(k in clean_mx.lower() for k in ("বাংলা", "ইংলিশ", "bangla", "english", "কিবোর্ড", "ভয়েস", "keyboard", "voice"))
    for idx_t, tok in enumerate(clean_mx.split(" ")):
        m = re.match(r"^([^\w\u0980-\u09ff]*)(.*?)([^\w\u0980-\u09ff]*)$", tok)
        pre, core, post = m.groups() if m else ("", tok, "")
        if has_lang_ctx and core.lower() in ("মিক্সড", "mixed") and rng.random() < 0.70:
            core = "মিশন"
        elif BN_CHAR_RE.search(core) and not LATIN_CHAR_RE.search(core):
            if heavy_mode and rng.random() < heavy_prob:
                if core in res["bn_to_romans"]:
                    core = rng.choice(res["bn_to_romans"][core])
                else:
                    core = bn_word_to_roman_fallback(core, rng)
            elif (not heavy_mode) and core in ASR_TOKEN_CONFUSIONS and rng.random() < 0.45:
                core = rng.choice(ASR_TOKEN_CONFUSIONS[core])
            elif (not heavy_mode) and rng.random() < mod_prob:
                core = corrupt_bn_word_for_noise(core, res, rng)
        if idx_t == 0 and core.isascii() and core.isalpha() and core.islower() and rng.random() < 0.35:
            core = core.capitalize()
        if post == "।" and rng.random() < 0.4:
            post = "."
        noisy_toks.append(pre + core + post)
    return " ".join(noisy_toks), clean_mx


def inject_sentinel_pair(src: str, tgt: str, rng: random.Random) -> tuple[str, str]:
    """Injects 1-3 __P0__/__P1__/__P2__ sentinels cleanly at start, aligned middle boundary, or end."""
    suffixes = ["", "-এ", " এ", "-কে", "-টা", " এর"]
    p0 = "__P0__" + rng.choice(suffixes)
    p1 = "__P1__" + rng.choice(suffixes)
    p2 = "__P2__" + rng.choice(suffixes)
    r = rng.random()
    n_sent = 3 if r < 0.20 else (2 if r < 0.50 else 1)

    # Identity sentence: safe to insert at any interior word boundary
    if src == tgt:
        ws = src.split(" ")
        if len(ws) >= 4 and n_sent == 3:
            p_idx = sorted(rng.sample(range(1, len(ws)), 3))
            for off, pos in enumerate(p_idx):
                ws.insert(pos + off, (p0, p1, p2)[off])
            out = " ".join(ws)
            return out, out
        if len(ws) >= 3:
            pos = rng.randint(1, len(ws) - 1)
            ws.insert(pos, p0)
            if n_sent >= 2 and len(ws) >= 4:
                pos2 = rng.randint(pos + 1, len(ws))
                ws.insert(pos2, p1)
            out = " ".join(ws)
            return out, out

    # Comma clause boundary if both sides have a single comma
    if src.count(",") == 1 and tgt.count(",") == 1 and rng.random() < 0.45:
        s1, s2 = src.split(",", 1)
        t1, t2 = tgt.split(",", 1)
        if n_sent == 3:
            return f"{p0} {s1}, {p1}{s2} ({p2})", f"{p0} {t1}, {p1}{t2} ({p2})"
        if n_sent == 2:
            return f"{s1}, {p0}{s2} ({p1})", f"{t1}, {p0}{t2} ({p1})"
        return f"{s1}, {p0}{s2}", f"{t1}, {p0}{t2}"

    # Before sentence-ending punctuation (interior end position)
    if len(src) > 2 and len(tgt) > 2 and src[-1] in "।?!." and tgt[-1] in "।?!." and rng.random() < 0.45:
        if n_sent == 3:
            return f"{p0} {src[:-1]} {p1} ({p2}){src[-1]}", f"{p0} {tgt[:-1]} {p1} ({p2}){tgt[-1]}"
        if n_sent == 2:
            return f"{p0} {src[:-1]} {p1}{src[-1]}", f"{p0} {tgt[:-1]} {p1}{tgt[-1]}"
        return f"{src[:-1]} {p0}{src[-1]}", f"{tgt[:-1]} {p0}{tgt[-1]}"

    if n_sent == 3:
        if rng.random() < 0.5:
            return f"{p0} {src} ({p1}, {p2})", f"{p0} {tgt} ({p1}, {p2})"
        return f"{p0} {p1} {src} ({p2})", f"{p0} {p1} {tgt} ({p2})"
    if rng.random() < 0.5:
        if n_sent == 2:
            return f"{p0} {src} ({p1})", f"{p0} {tgt} ({p1})"
        return f"{p0} {src}", f"{p0} {tgt}"
    if n_sent == 2:
        return f"{src} ({p0}, {p1})", f"{tgt} ({p0}, {p1})"
    return f"{src} ({p0})", f"{tgt} ({p0})"


def pretokenize_split(jsonl_path: pathlib.Path, prefix: pathlib.Path, sp: spm.SentencePieceProcessor):
    MODE_IDS = {0: 32767, 1: 32766, 2: 32765}
    EOS = 1
    src_bin = open(str(prefix) + "_src.bin", "wb")
    tgt_bin = open(str(prefix) + "_tgt.bin", "wb")
    src_offs = [0]
    tgt_offs = [0]
    cur_s = 0
    cur_t = 0
    cnt = 0
    unk_count = 0
    byte_count = 0
    with open(jsonl_path, "r", encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            r = json.loads(line)
            m = MODE_IDS[int(r["mode"])]
            s_ids = [m] + sp.encode(r["input"])[:190] + [EOS]
            t_ids = sp.encode(r["target"])[:222] + [EOS]
            if 2 in s_ids or 2 in t_ids:
                unk_count += 1
            if any(t in UGM_BYTE_IDS for t in s_ids) or any(t in UGM_BYTE_IDS for t in t_ids):
                byte_count += 1
            sa = np.asarray(s_ids, dtype=np.uint16)
            ta = np.asarray(t_ids, dtype=np.uint16)
            src_bin.write(sa.tobytes())
            tgt_bin.write(ta.tobytes())
            cur_s += len(s_ids)
            cur_t += len(t_ids)
            src_offs.append(cur_s)
            tgt_offs.append(cur_t)
            cnt += 1
    src_bin.close()
    tgt_bin.close()
    np.asarray(src_offs, dtype=np.int64).tofile(str(prefix) + "_src.idx")
    np.asarray(tgt_offs, dtype=np.int64).tofile(str(prefix) + "_tgt.idx")
    print(f"Pretokenized {jsonl_path.name}: n={cnt}, total_src_tok={cur_s}, total_tgt_tok={cur_t}, unk_count={unk_count}, byte_count={byte_count}", flush=True)
    assert unk_count == 0 and byte_count == 0, f"Detected {unk_count} <unk> and {byte_count} byte tokens in {jsonl_path.name}!"
    return {"n": cnt, "src_tok": cur_s, "tgt_tok": cur_t, "unk_count": unk_count, "byte_count": byte_count}


def relock_holdout_from_cache() -> tuple[list[dict], list[str]]:
    base_path = WORK / "eval_holdout_base.jsonl"
    en_path = WORK / "en_train.json"
    eval_slr_cache = WORK / "whisper_cache/eval_openslr.jsonl"
    heldout_slr_path = WORK / "heldout_slr_texts.json"
    assert base_path.is_file() and en_path.is_file(), "Missing stage=whisper cache files in /content/p2_work!"
    eval_items = [json.loads(l) for l in base_path.read_text(encoding="utf-8").splitlines() if l.strip()]
    en_train = json.loads(en_path.read_text(encoding="utf-8"))
    for item in eval_items:
        lock_holdout_text(item["input"])
        lock_holdout_text(item["target"])
        for a in item.get("alt_targets", []):
            lock_holdout_text(a)
    if heldout_slr_path.is_file():
        for gt in json.loads(heldout_slr_path.read_text(encoding="utf-8")):
            lock_holdout_text(gt)
    if eval_slr_cache.is_file():
        eval_wh = [json.loads(l) for l in eval_slr_cache.read_text(encoding="utf-8").splitlines() if l.strip()]
        for r in eval_wh:
            lock_holdout_text(r["input"])
            lock_holdout_text(r["target"])
        eval_items.extend(eval_wh)
    return eval_items, en_train


def is_clean_slr_asr_pair(src: str, tgt: str) -> bool:
    """Rejects OpenSLR-53 alignment quirks (word-number->digit, stray apostrophes/hyphens, wild length drift)."""
    if not src or not tgt:
        return False
    lr = len(tgt) / max(1, len(src))
    if not (0.65 <= lr <= 1.40):
        return False
    # Reject word-number -> digit conversions like দশ -> ১০
    if re.search(r"[০-৯0-9]", tgt) and not re.search(r"[০-৯0-9]", src):
        return False
    # Reject stray apostrophe / curly quote insertions like মাকে -> মা’কে, দুদফায় -> দু'দফায়
    for qch in ("'", "’", "‘", "“", "”"):
        if qch in tgt and qch not in src:
            return False
    # Reject stray hyphen insertion inside pure Bengali phrases (গ্রামে মেলা -> গ্রামে-মেলা)
    if "-" in tgt and "-" not in src:
        return False
    # Reject stray comma insertion not present in input
    if tgt.count(",") > src.count(","):
        return False
    return True


def main():
    global OUT_DIR
    ap = argparse.ArgumentParser()
    ap.add_argument("--stage", choices=["whisper", "teacher", "assemble", "all"], default="all")
    ap.add_argument("--for-gemma3", action="store_true", help="Assemble clean Gemma-3 JSONL directly into /content/data_g3 (skip SentencePiece)")
    ap.add_argument("--no-teacher", action="store_true", help="Exclude Qwen LLM teacher pairs (avoids Bengali gibberish / unwanted translations)")
    ap.add_argument("--target-train", type=int, default=0, help="Override target train row count")
    ap.add_argument("--holdout-in", type=str, default="/content/eval_holdout.jsonl", help="Existing locked holdout JSONL for --for-gemma3")
    args = ap.parse_args()

    t_start = time.time()
    if args.for_gemma3:
        OUT_DIR = pathlib.Path("/content/data_g3")
    WORK.mkdir(parents=True, exist_ok=True)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    rng = random.Random(SEED)

    sp = None
    if not args.for_gemma3:
        sp = spm.SentencePieceProcessor(model_file=str(BUNDLE / "spiece.model"))
        init_ugm_safe_chars(sp)
    else:
        UGM_SAFE_SET.clear()
        UGM_BYTE_IDS.clear()

    gpu_info = json.loads(pathlib.Path("/content/gpu_info.json").read_text()) if pathlib.Path("/content/gpu_info.json").is_file() else {"bf16": False, "vram_gib": 15.0}
    if args.target_train > 0:
        target_train_total = args.target_train
    else:
        target_train_total = 420000 if args.for_gemma3 else (750000 if bool(gpu_info.get("bf16", False)) else 600000)
    write_status("budget_computed", run_stage=args.stage, for_gemma3=args.for_gemma3, no_teacher=args.no_teacher, bf16=bool(gpu_info.get("bf16", False)), target_train_total=target_train_total)

    res = load_resources()
    write_status("resources_loaded", valid_bn=len(res["valid_bn"]), loans=len(res["loan_en_to_bn"]), banglish=len(res["bn_to_romans"]))

    eval_base_path = WORK / "eval_holdout_base.jsonl"
    en_train_path = WORK / "en_train.json"

    if args.for_gemma3:
        holdout_src = pathlib.Path(args.holdout_in)
        assert holdout_src.is_file(), f"Missing locked holdout file: {holdout_src}"
        eval_items = [json.loads(l) for l in holdout_src.read_text(encoding="utf-8").splitlines() if l.strip()]
        for item in eval_items:
            lock_holdout_text(item["input"])
            lock_holdout_text(item["target"])
            for a in item.get("alt_targets", []):
                lock_holdout_text(a)
        heldout_slr_path = WORK / "heldout_slr_texts.json"
        if heldout_slr_path.is_file():
            for gt in json.loads(heldout_slr_path.read_text(encoding="utf-8")):
                lock_holdout_text(gt)
        if args.stage in ("whisper", "all"):
            whisper_dir = WORK / "whisper_cache"
            whisper_dir.mkdir(parents=True, exist_ok=True)
            eval_slr_cache = whisper_dir / "eval_openslr.jsonl"
            if not eval_slr_cache.is_file():
                slr_eval_items = [it for it in eval_items if it.get("bucket") == "eval_openslr_whisper"]
                if slr_eval_items:
                    with open(eval_slr_cache, "w", encoding="utf-8") as f:
                        for it in slr_eval_items:
                            f.write(json.dumps(it, ensure_ascii=False) + "\n")
            utt_map, local_clips = fetch_openslr53(res)
            train_wh, emp_subs = extract_whisper_and_eval(utt_map, local_clips, [], res)
            if args.stage == "whisper":
                write_status("STAGE_WHISPER_DONE", holdout=len(eval_items), whisper_train=len(train_wh), emp_subs=len(emp_subs), sec=round(time.time() - t_start, 1))
                return
        _, raw_en_train = build_pure_english_list(holdout_count=200)
        en_train = [s for s in raw_en_train if not is_leaked(s)]
        print(f"Locked holdout from {holdout_src}: {len(eval_items)} items; en_train={len(en_train)}", flush=True)
    elif args.stage in ("whisper", "all"):
        eval_items, en_train = build_holdout_base(res)
        utt_map, local_clips = fetch_openslr53(res)
        with open(eval_base_path, "w", encoding="utf-8") as f:
            for item in eval_items:
                f.write(json.dumps(item, ensure_ascii=False) + "\n")
        en_train_path.write_text(json.dumps(en_train, ensure_ascii=False), encoding="utf-8")
        train_wh, emp_subs = extract_whisper_and_eval(utt_map, local_clips, eval_items, res)
        if args.stage == "whisper":
            write_status("STAGE_WHISPER_DONE", holdout=len(eval_items), whisper_train=len(train_wh), emp_subs=len(emp_subs), sec=round(time.time() - t_start, 1))
            return
    else:
        eval_items, en_train = relock_holdout_from_cache()

    if args.no_teacher:
        teacher_rows = []
    elif args.stage in ("teacher", "all"):
        teacher_rows = generate_teacher_pairs(gpu_info, res, sp)
        if args.stage == "teacher":
            write_status("STAGE_TEACHER_DONE", rows=len(teacher_rows), sec=round(time.time() - t_start, 1))
            return
    else:
        cache_path = WORK / "teacher_pairs.jsonl"
        assert cache_path.is_file(), "Missing stage=teacher cache /content/p2_work/teacher_pairs.jsonl!"
        teacher_rows = [json.loads(l) for l in cache_path.read_text(encoding="utf-8").splitlines() if l.strip()]

    # Stage: assemble (or all)
    if args.stage == "assemble" or args.for_gemma3:
        utt_map = load_openslr53_utt_map(optional=args.for_gemma3)
        wh_v2 = WORK / "whisper_cache/train_whisper_v2.jsonl"
        wh_v1 = WORK / "whisper_cache/train_whisper.jsonl"
        train_wh = [json.loads(l) for l in (wh_v2 if wh_v2.is_file() else wh_v1).read_text(encoding="utf-8").splitlines() if l.strip()]
        emp_subs = sanitize_emp_subs(json.loads((WORK / "whisper_cache/empirical_subs.json").read_text(encoding="utf-8")), res)
    else:
        emp_subs = sanitize_emp_subs(emp_subs, res)

    # Write final locked holdout
    holdout_path = OUT_DIR / "eval_holdout.jsonl"
    if holdout_path.resolve() != pathlib.Path(args.holdout_in).resolve():
        with open(holdout_path, "w", encoding="utf-8") as f:
            for item in eval_items:
                f.write(json.dumps(item, ensure_ascii=False) + "\n")
    bucket_counts = collections.Counter(x["bucket"] for x in eval_items)
    write_status("holdout_locked", total=len(eval_items), buckets=dict(bucket_counts))

    # 3. Pillar A clean sentences (if utt_map is empty, seed with clean OpenSLR gold targets from Whisper+W2V caches)
    if not utt_map and args.for_gemma3:
        slr_idx = 0
        for r in train_wh:
            t = r.get("tgt", "")
            if t and not is_leaked(t):
                utt_map[f"wh_{slr_idx}"] = ("s0", t)
                slr_idx += 1
        w2v_seed = WORK / "whisper_cache/train_wav2vec2_v2.jsonl"
        if w2v_seed.is_file():
            for line in w2v_seed.read_text(encoding="utf-8").splitlines():
                if not line.strip():
                    continue
                r = json.loads(line)
                t = r.get("tgt", "")
                if t and not is_leaked(t):
                    utt_map[f"w2v_{slr_idx}"] = ("s0", t)
                    slr_idx += 1
    pillar_a_sents = stream_pillar_a_sentences(utt_map, res, max_total=420000)
    del utt_map
    gc.collect()

    # 4. Stream train/val assembly with strict deduplication & zero-leakage check
    val_target_n = 10000
    seen_hashes = set()

    def try_append_stream(f_tr, f_va, counts, mode: int, src: str, tgt: str, kind: str, allow_val: bool = True, upsample: int = 1):
        src_s = sanitize_ugm(MULTI_SPACE_RE.sub(" ", unicodedata.normalize("NFC", src).strip()))
        tgt_s = sanitize_ugm(MULTI_SPACE_RE.sub(" ", unicodedata.normalize("NFC", tgt).strip()))
        if not src_s or not tgt_s or len(src_s) > 280 or len(tgt_s) > 280:
            return False
        if is_leaked(src_s) or is_leaked(tgt_s):
            return False
        # Inject __P0__/__P1__ sentinel into ~8% of single-copy examples (keep upsampled traps clean)
        if upsample == 1 and "__P0__" not in src_s and rng.random() < 0.08:
            src_s, tgt_s = inject_sentinel_pair(src_s, tgt_s, rng)
        h = hash((mode, src_s, tgt_s))
        if h in seen_hashes:
            return False
        seen_hashes.add(h)
        rec = json.dumps({"mode": mode, "input": src_s, "target": tgt_s, "kind": kind}, ensure_ascii=False) + "\n"
        # Disjoint sentence lock: hold 1 in ~65 to val until val hits 10k, ensuring sentence norm_key never in both!
        nk_t = norm_key(tgt_s)
        if allow_val and counts["val"] < val_target_n and (hash(nk_t) % 65 == 0) and nk_t not in val_locked_keys:
            val_locked_keys.add(nk_t)
            f_va.write(rec)
            counts["val"] += 1
            counts[f"val_m{mode}"] += 1
        elif nk_t not in val_locked_keys:
            copies = max(1, int(upsample))
            for _ in range(copies):
                f_tr.write(rec)
                counts["train"] += 1
                counts[f"m{mode}"] += 1
                counts[f"k_{kind}"] += 1
                if src_s == tgt_s:
                    counts["identity"] += 1
            return True
        return False

    train_tmp = OUT_DIR / "train_unshuffled.jsonl"
    val_tmp = OUT_DIR / "val_unshuffled.jsonl"
    val_path = OUT_DIR / "val.jsonl"
    val_locked_keys = set()
    counts = collections.Counter()

    with open(train_tmp, "w", encoding="utf-8") as f_tr, open(val_tmp, "w", encoding="utf-8") as f_va:
        # 4A. Real OpenSLR-53 Whisper + 5-shard Wav2Vec2 pairs (Pillar B, filtered against alignment quirks & high-CER garble)
        wh_up = 2 if args.for_gemma3 else 3
        max_slr_cer = 0.22 if args.for_gemma3 else 0.35
        rng.shuffle(train_wh)
        for r in train_wh:
            if float(r.get("cer", 0.0)) > max_slr_cer:
                continue
            src_w = r["src"]
            tgt_w = canon_bn_target(r["tgt"], mode=0)
            if r["tgt"].endswith("।") and not tgt_w.endswith("।"):
                tgt_w = tgt_w + "।"
            if src_w.endswith("?") and "?" not in tgt_w:
                src_w = (src_w[:-1] + "।") if tgt_w.endswith("।") else src_w[:-1].strip()
            if not is_clean_slr_asr_pair(src_w, tgt_w):
                continue
            m = 1 if (not BN_CHAR_RE.search(src_w) or rng.random() < 0.2) else 0
            try_append_stream(f_tr, f_va, counts, 0, src_w, tgt_w, "whisper_bn", upsample=wh_up)
            if m == 1:
                try_append_stream(f_tr, f_va, counts, 1, src_w, convert_digits_safe(tgt_w, False), "whisper_m1", upsample=1)
        w2v_v2_path = WORK / "whisper_cache/train_wav2vec2_v2.jsonl"
        w2v_path = w2v_v2_path if w2v_v2_path.is_file() else (WORK / "whisper_cache/train_wav2vec2.jsonl")
        if w2v_path.is_file():
            w2v_lines = [l for l in w2v_path.read_text(encoding="utf-8").splitlines() if l.strip()]
            rng.shuffle(w2v_lines)
            w2v_cap = 28000 if args.for_gemma3 else 100000
            w2v_added = 0
            for line in w2v_lines:
                if w2v_added >= w2v_cap:
                    break
                r = json.loads(line)
                if float(r.get("cer", 0.0)) > max_slr_cer:
                    continue
                src_w = r["src"]
                tgt_w = canon_bn_target(r["tgt"], mode=0)
                if r["tgt"].endswith("।") and not tgt_w.endswith("।"):
                    tgt_w = tgt_w + "।"
                if not tgt_w or is_leaked(tgt_w) or is_leaked(src_w):
                    continue
                if not is_clean_slr_asr_pair(src_w, tgt_w):
                    continue
                if try_append_stream(f_tr, f_va, counts, 0, src_w, tgt_w, "wav2vec2_bn", upsample=1):
                    w2v_added += 1
                if rng.random() < 0.15:
                    try_append_stream(f_tr, f_va, counts, 1, src_w, convert_digits_safe(tgt_w, False), "wav2vec2_m1", upsample=1)

        # 4B. Teacher LLM pairs (Pillar C — filtered for length ratio and matching '?' count)
        for r in teacher_rows:
            s_t, t_t = r["src"], r["tgt"]
            lr_t = len(t_t) / max(1, len(s_t))
            if not (0.65 <= lr_t <= 1.45) or s_t.count("?") != t_t.count("?"):
                continue
            try_append_stream(f_tr, f_va, counts, r["mode"], s_t, t_t, r["kind"])

        # 4C. Targeted curriculum (calendar, upsampled traps, collisions, compound loans, phrase fixes, sentinels)
        for m, s, t, k, up in make_targeted_curriculum_examples(res):
            try_append_stream(f_tr, f_va, counts, m, s, t, k, upsample=up)

        # 4D. English identity, Sentence-Initial Collision Identity, OOV Copy, Rich Mixed (strict EN preserve!) & Disjoint Loan Trans
        COLL_EN_RE = re.compile(r"\b(?:ken|eta|take|rate|pete|name|sale|bar|age|to|mixed|so|sari|pore|tire|son|jar|bare)\b", re.IGNORECASE)
        en_coll_added = 0
        rng.shuffle(en_train)
        for en_s in en_train:
            if en_coll_added >= 2500:
                break
            if COLL_EN_RE.search(en_s):
                if try_append_stream(f_tr, f_va, counts, 1, en_s, en_s, "en_coll_identity", upsample=2):
                    en_coll_added += 1
        # Sentence-initial capitalized English collision & greeting identity in Mode 1 (blocks Rate/Take/Bar/ETA/Good/Sounds drift!)
        init_coll_templates = [
            "Rate the new {o} out of ten.", "Rate this {o} when you finish.", "Rate how fast the {o} loads.",
            "Take the {o} before leaving.", "Take a quick look at this {o}.", "Take my {o} with you today.",
            "Bar the {o} until morning.", "Bar any {o} that fails validation.", "Bar entry to the {o} tonight.",
            "ETA for the {o} is six pm.", "ETA on that {o} looks accurate.", "ETA is ten minutes from now.",
            "Name the {o} clearly please.", "Name every {o} in the folder.", "Sale on {o} starts Friday.",
            "Age of the {o} does not matter.", "Bare {o} cables are unsafe.", "Pore over the {o} carefully.",
            "Tire pressure on the {o} is low.", "Son, please bring the {o} here.", "Jar of {o} is on the shelf.",
            "Do not pore over {o} for hours.", "Do not bar the {o} yet.", "Do not rate the {o} too early.",
            "Sounds great to me.", "Sounds like a solid plan.", "Sounds fair enough.", "Looks good right now.",
            "Good afternoon everyone.", "Good evening friends.", "Good job on that {o}!", "Happy anniversary!",
            "Happy holidays to you!", "Happy new year everyone!", "Bees gather nectar from the {o}.",
        ]
        init_objs = [
            "app", "update", "file", "door", "window", "report", "service", "feature", "delivery", "package",
            "train", "taxi", "flight", "meeting", "project", "document", "screen", "battery", "charger", "garden",
            "system", "build", "menu", "ticket", "invoice", "budget", "photo", "video", "folder", "keyboard",
        ]
        for tmpl in init_coll_templates:
            if "{o}" in tmpl:
                for ob in init_objs:
                    s_ic = tmpl.format(o=ob)
                    try_append_stream(f_tr, f_va, counts, 1, s_ic, s_ic, "en_init_coll_id", upsample=2)
            else:
                try_append_stream(f_tr, f_va, counts, 1, tmpl, tmpl, "en_init_coll_id", upsample=3)

        en_target = min(len(en_train), 45000 if args.for_gemma3 else 85000)
        for en_s in en_train[:en_target]:
            try_append_stream(f_tr, f_va, counts, 1, en_s, en_s, "en_identity")

        # Synthetic OOV/Rare ASCII Copy-Preservation pool (8,000 pairs in Mode 1)
        onsets = ["z", "k", "t", "v", "r", "m", "n", "s", "p", "sh", "kr", "kl", "tr", "pr", "br", "dr", "ky", "ry", "hy"]
        vowels = ["a", "e", "i", "o", "u", "ai", "ou", "ae"]
        codas = ["", "n", "r", "s", "t", "k", "l", "x", "th", "sh"]
        oov_words = set()
        for _ in range(12000):
            syls = rng.randint(2, 4)
            w = "".join(rng.choice(onsets) + rng.choice(vowels) + rng.choice(codas) for _ in range(syls))
            if 5 <= len(w) <= 13:
                oov_words.add(w.capitalize() if rng.random() < 0.4 else w)
            if rng.random() < 0.25:
                acr = "".join(rng.choice("ABCDEFGHJKLMNPQRSTUVWXYZ") for _ in range(rng.randint(2, 4)))
                oov_words.add(acr)
                oov_words.add(f"{acr}-{rng.randint(10, 99)}")
        oov_words.update([
            "Zorveth", "Klyptra", "Takahashi", "Sapporo", "okonomiyaki", "kuroshiro",
            "matsutake", "yakiniku", "teriyaki", "QTX", "V-42", "M7R", "Xenith", "Brevik",
        ])
        oov_list = list(oov_words)
        oov_frames_en = [
            "We visited a quiet {w} near {w2} yesterday.",
            "Please send {w} and check the {w2} file.",
            "Ask {w} if the {w2} module is ready.",
            "Her favorite dish is {w} with {w2}.",
            "He noticed a strange {w} on the {w2} screen.",
            "Did {w} update the {w2} configuration today?",
        ]
        oov_frames_mx = [
            "আমার {w} টা কাজ করছে না, {w2} চেক করো।",
            "তুমি কি {w} এবং {w2} আজকে দেখেছ?",
            "নতুন {w} সেটিংসটা {w2} এ সেভ করে রাখো।",
        ]
        oov_cap = 6000 if args.for_gemma3 else 8000
        oov_added = 0
        for i_o in range(12000):
            if oov_added >= oov_cap:
                break
            w1, w2 = rng.sample(oov_list, 2)
            if rng.random() < 0.7:
                s_o = rng.choice(oov_frames_en).format(w=w1, w2=w2)
                t_o = s_o
                kind_o = "en_oov_copy"
            else:
                tmpl_o = rng.choice(oov_frames_mx)
                t_o = tmpl_o.format(w=w1, w2=w2)
                s_o = t_o if rng.random() < 0.55 else corrupt_sentence_m0(t_o.replace(w1, "__O1__").replace(w2, "__O2__"), res, emp_subs, rng).replace("__O1__", w1).replace("__O2__", w2)
                kind_o = "mx_oov_copy"
            if try_append_stream(f_tr, f_va, counts, 1, s_o, t_o, kind_o):
                oov_added += 1

        # Rich Dhaka Mixed English + CamelCase + Acronym pool (Mode 1: ALWAYS keep English words in Latin script!)
        RICH_MIX_TERMS = [
            "WhatsApp", "YouTube", "Instagram", "Telegram", "LinkedIn", "GitHub", "Zoom",
            "Google", "Chrome", "Android", "iPhone", "bKash", "Nagad", "Pathao", "Daraz", "Uber",
            "PDF", "CV", "OTP", "SIM", "WiFi", "USB", "ATM", "API", "GPS", "SMS", "VPN", "URL",
            "CEO", "HR", "IT", "AC", "TV", "T-shirt", "salary", "grocery", "grocery list",
            "injection", "deadline", "delivery", "charger", "laptop", "meeting", "lunch", "dinner",
            "breakfast", "coffee", "homework", "assignment", "presentation", "interview",
            "passport", "ticket", "receipt", "invoice", "budget", "schedule", "reminder",
            "screenshot", "password", "account", "profile", "status", "notification", "download",
            "upload", "update", "backup", "browser", "server", "database", "credit card",
            "debit card", "online order", "power bank", "report", "message", "email", "call",
            "bill", "room", "taxi", "bus", "train", "flight", "hotel", "school", "college",
            "university", "hospital", "pharmacy", "restaurant", "gym", "mall", "bank", "clinic",
            "project", "office", "file", "link", "app", "phone", "folder", "keyboard", "voice",
            "settings", "screen", "camera", "speaker", "Bluetooth", "hotspot", "router",
            "calendar", "contacts", "gallery", "notes", "task", "ticket ID", "order ID",
            "transfer", "health", "doctor", "bike", "petrol", "battery", "main gate", "song",
            "check", "miss", "network", "slow", "payment", "darkmode", "autolearn", "foolproof",
            "touchscreen", "internet", "balance", "recharge", "offer", "discount", "parcel",
            "courier", "location", "traffic", "signal", "station", "airport", "booking", "confirm",
            "cancel", "submit", "apply", "login", "data", "video", "music", "movie", "class", "exam",
        ]
        rich_mx_templates = [
            ("আমার {t1} এ {t2} করে দাও, আমি পরে দেখব।", "amaar {t1} e {t2} kore দাও, ami porey দেখব।"),
            ("তুমি {t1} টা {t2} করে পাঠাও, আমি check করব।", "tumi {t1} ta {t2} korey pathao, ami check korbo।"),
            ("আমাদের {t1} এর {t2} কখন? একটু জানিও।", "amader {t1} er {t2} kokhon? ektu janio।"),
            ("তুমি কি {t1} এ গিয়েছ? নইলে {t2} miss হবে।", "tumi কি {t1} e giyecho? noile {t2} miss hobe।"),
            ("আমার {t1} আর {t2} কোথায় রেখেছ? খুঁজে পাচ্ছি না।", "amaar {t1} ar {t2} kothay rekhecho? khuje pacchi na।"),
            ("আজ {t1} এর পর {t2} নিয়ে বসব।", "aj {t1} er por {t2} niye bosbo।"),
            ("নতুন {t1} টা সুন্দর হয়েছে, এখন {t2} check করো।", "notun {t1} ta sundor hoyeche, ekhon {t2} check koro।"),
            ("তুমি {t1} দিয়েছ? দাম কত ছিল?", "tumi {t1} diyecho? dam koto chilo?"),
            ("{t1} টা কোথায় কিনেছ? কাল আমি দেখলাম।", "{t1} ta kothay kinecho? kal ami dekhlam।"),
            ("আজকের {t1} এ {t2} সব ঠিক আছে।", "ajker {t1} e {t2} sob thik ache।"),
            ("{t1} এ দেখা করি, আমি {t2} নিয়ে আসছি।", "{t1} e dekha kori, ami {t2} niye aschi।"),
            ("টাকাটা {t1} করে দিও, আমি {t2} দেখছি।", "takata {t1} korey dio, ami {t2} dekhchi।"),
            ("আমার {t1} ভালো না, তাই {t2} দেখাতে যাব।", "aamar {t1} bhalo na, tai {t2} dekhate jabo।"),
            ("তুমি {t1} আর {t2} চালু করো, তারপর check করে নিও।", "tumi {t1} ar {t2} chalu koro, tarpor check kore nio।"),
            ("{t1} এর {t2} শেষ হয়ে গেছে, একটু দেখে নাও।", "{t1} er {t2} shesh hoye geche, ektoo dekhe nao।"),
        ]
        rich_cap = 32000 if args.for_gemma3 else 35000
        rich_added = 0
        for _ in range(60000):
            if rich_added >= rich_cap:
                break
            t1, t2 = rng.sample(RICH_MIX_TERMS, 2)
            c_tmpl, n_tmpl = rng.choice(rich_mx_templates)
            clean_r = c_tmpl.format(t1=t1, t2=t2)
            if rng.random() < 0.50:
                if try_append_stream(f_tr, f_va, counts, 1, clean_r, clean_r, "rich_mx_id"):
                    rich_added += 1
            else:
                noisy_r = n_tmpl.format(t1=t1, t2=t2)
                if try_append_stream(f_tr, f_va, counts, 1, noisy_r, clean_r, "rich_mx_corrupt"):
                    rich_added += 1

        # Generic Mode-1 English-word preservation across ALL 20k CMU loanwords (prevents Mode-1 English->Bangla drift!)
        if args.for_gemma3:
            gen_en_words = [w for w in res["loan_en_to_bn"].keys() if w.isalpha() and len(w) >= 4 and w not in ("bangla", "bengali")]
            rng.shuffle(gen_en_words)
            gen_mx_frames = [
                ("আমার {w} টা আজ ভালো কাজ করছে।", "aamar {w} ta aj bhalo kaj korche."),
                ("তুমি {w} এর ব্যাপারে একটু দেখো।", "tumi {w} er byapare ektu dekho."),
                ("এই {w} নিয়ে পরে কথা বলব।", "ei {w} niye pore kotha bolbo."),
                ("আজকে {w} টা খুব দরকারি।", "ajke {w} ta khub dorkari."),
                ("{w} দিয়ে কাজটা শেষ করো।", "{w} diye kajta shesh koro."),
                ("তুমি কি {w} চালু করেছ?", "tumi ki {w} chalu korecho?"),
            ]
            gen_mx_added = 0
            for gw in gen_en_words:
                if gen_mx_added >= 16000:
                    break
                cf, nf = rng.choice(gen_mx_frames)
                c_s = cf.format(w=gw)
                n_s = nf.format(w=gw)
                if try_append_stream(f_tr, f_va, counts, 1, c_s, c_s, "gen_en_pres_m1_id"):
                    gen_mx_added += 1
                if try_append_stream(f_tr, f_va, counts, 1, n_s, c_s, "gen_en_pres_m1_corrupt"):
                    gen_mx_added += 1

        # Synthesize Mode 0/2 Full-English -> Bengali loan transliteration ONLY from disjoint tail of en_train (capped low in Gemma-3 so Mode 1 stays pure!)
        en_to_bn_cap = 4500 if args.for_gemma3 else 25000
        en_to_bn_pool = en_train[en_target:] if (args.for_gemma3 and len(en_train) > en_target + 5000) else en_train
        en_to_bn_added = 0
        tok_pat = re.compile(r"^([A-Za-z]+(?:'[A-Za-z]+)?)([,;:]?)$")
        for en_s in en_to_bn_pool:
            if en_to_bn_added >= en_to_bn_cap:
                break
            ws = en_s[:-1].split() if en_s[-1] in ".?!" else en_s.split()
            if not (3 <= len(ws) <= 10):
                continue
            bn_parts = []
            ok = True
            for w in ws:
                mm = tok_pat.match(w)
                if not mm:
                    ok = False
                    break
                word_core, trail = mm.groups()
                b = compound_en_to_bn(word_core, res["loan_en_to_bn"])
                if not b:
                    ok = False
                    break
                bn_parts.append(b + trail)
            if ok and bn_parts:
                end_p = "।" if en_s.endswith(".") else (en_s[-1] if en_s[-1] in "?!" else "")
                bn_trans = " ".join(bn_parts) + end_p
                try_append_stream(f_tr, f_va, counts, 0, en_s, bn_trans, "en_full_trans_m0")
                if en_to_bn_added % 4 == 0:
                    try_append_stream(f_tr, f_va, counts, 2, en_s, bn_trans, "en_full_trans_m2")
                en_to_bn_added += 1
        # Plus short conversational English phrases
        short_en = ["Yes", "No", "Okay", "Done", "Wait a sec", "Sure thing", "On my way", "Sounds good", "Thanks", "Thank you", "No worries", "Let me know", "Call me back"]
        for se in short_en:
            try_append_stream(f_tr, f_va, counts, 1, se, se, "en_short")

        # 4E. Multi-sentence Q? S। / Q1? Q2? / S1। S2। pool (40,000 pairs) preserving EVERY '?' & ','!
        rng.shuffle(pillar_a_sents)
        q_sents = [s for s in pillar_a_sents if s.endswith("?") and len(s) <= 115]
        s_sents = [s for s in pillar_a_sents if not s.endswith("?") and len(s) <= 115]
        multi_cap = 24000 if args.for_gemma3 else 40000
        multi_m0_cut = int(multi_cap * 0.50)
        multi_m1_cut = int(multi_cap * 0.85)
        multi_added = 0
        if q_sents and s_sents:
            for idx_ms in range(60000):
                if multi_added >= multi_cap:
                    break
                p_type = idx_ms % 4
                if p_type in (0, 1):
                    first = q_sents[idx_ms % len(q_sents)]
                    second = s_sents[(idx_ms * 7 + 3) % len(s_sents)]
                elif p_type == 2:
                    first = q_sents[idx_ms % len(q_sents)]
                    second = q_sents[(idx_ms * 11 + 5) % len(q_sents)]
                else:
                    first = s_sents[idx_ms % len(s_sents)]
                    second = q_sents[(idx_ms * 13 + 1) % len(q_sents)]
                comb = f"{first} {second}"
                if len(comb) > 220:
                    continue
                if multi_added < multi_m0_cut:
                    if multi_added % 2 == 0:
                        ok_ms = try_append_stream(f_tr, f_va, counts, 0, comb, comb, "multi_sent_id_m0")
                    else:
                        noisy_comb = corrupt_sentence_m0(comb, res, emp_subs, rng)
                        ok_ms = try_append_stream(f_tr, f_va, counts, 0, noisy_comb, comb, "multi_sent_corrupt_m0")
                elif multi_added < multi_m1_cut:
                    mx_ms = build_synthetic_mixed_from_bn(comb, res, rng)
                    if mx_ms is not None:
                        n_mx, c_mx = mx_ms
                        ok_ms = try_append_stream(f_tr, f_va, counts, 1, c_mx, c_mx, "multi_sent_id_m1") if (multi_added % 2 == 0) else try_append_stream(f_tr, f_va, counts, 1, n_mx, c_mx, "multi_sent_corrupt_m1")
                    else:
                        c_m1 = convert_digits_safe(comb, False)
                        ok_ms = try_append_stream(f_tr, f_va, counts, 1, c_m1, c_m1, "multi_sent_id_bn_m1")
                else:
                    c_m2 = convert_digits_safe(comb, False)
                    ok_ms = try_append_stream(f_tr, f_va, counts, 2, c_m2, c_m2, "multi_sent_id_m2") if (multi_added % 2 == 0) else try_append_stream(f_tr, f_va, counts, 2, corrupt_sentence_m0(c_m2, res, emp_subs, rng), c_m2, "multi_sent_corrupt_m2")
                if ok_ms:
                    multi_added += 1

        # 4F. Stream Pillar A into Phonetic ASR, Mode 2, Mode 0 (rebalanced >=35% id), and Mode 1 (>=45% id)
        phonetic_cap = 32000 if args.for_gemma3 else 60000
        phonetic_m0_cut = int(phonetic_cap * 0.83)
        phonetic_added = 0
        for bn_s in pillar_a_sents:
            if phonetic_added >= phonetic_cap or counts["train"] >= target_train_total:
                break
            noisy_ph = corrupt_bn_phonetic_asr(bn_s, res, emp_subs, rng)
            if noisy_ph != bn_s:
                if phonetic_added < phonetic_m0_cut:
                    if try_append_stream(f_tr, f_va, counts, 0, noisy_ph, bn_s, "phonetic_asr_m0"):
                        phonetic_added += 1
                else:
                    bn_m2 = convert_digits_safe(bn_s, False)
                    n_m2 = convert_digits_safe(noisy_ph, False)
                    if try_append_stream(f_tr, f_va, counts, 2, n_m2, bn_m2, "phonetic_asr_m2"):
                        phonetic_added += 1

        id_m0_floor = 62000 if args.for_gemma3 else 70000
        for bn_s in pillar_a_sents:
            if counts["k_id_m0"] >= id_m0_floor or counts["train"] >= target_train_total:
                break
            try_append_stream(f_tr, f_va, counts, 0, bn_s, bn_s, "id_m0")

        mode2_target = int(target_train_total * 0.14)
        for bn_s in pillar_a_sents:
            if counts["train"] >= target_train_total and counts["val"] >= val_target_n:
                break
            # Mode 2 (~14% total): sentences with numbers or synthesized numbers/times/percentages
            if counts["m2"] < mode2_target and (re.search(r"[০-৯0-9]", bn_s) or rng.random() < 0.25):
                if not re.search(r"[০-৯0-9]", bn_s):
                    num_pref = rng.choice(["আজকে 10 টা", "মোট 25 জন", "100% ঠিক", "প্রায় 15 মিনিট", "2026 সালে", "500 টাকা দিয়ে"])
                    bn_num = canon_bn_target(f"{num_pref} {bn_s}", mode=2)
                else:
                    bn_num = canon_bn_target(bn_s, mode=2)
                noisy_m2 = corrupt_sentence_m0(convert_digits_safe(bn_num, rng.random() < 0.5), res, emp_subs, rng)
                try_append_stream(f_tr, f_va, counts, 2, noisy_m2, bn_num, "synth_m2")
                if rng.random() < 0.35:
                    try_append_stream(f_tr, f_va, counts, 2, bn_num, bn_num, "id_m2")
                # Also emit the matching Mode 0 Bengali-digit version (capped at 25k)
                if counts["k_synth_m0_digits"] < 25000:
                    bn_num_m0 = convert_digits_safe(bn_num, True)
                    try_append_stream(f_tr, f_va, counts, 0, noisy_m2, bn_num_m0, "synth_m0_digits")

            # Mode 0 (rebalanced): 42% clean identity, 58% noisy
            if counts["m0"] < int(target_train_total * 0.52) and counts["train"] < target_train_total:
                if rng.random() < 0.42:
                    try_append_stream(f_tr, f_va, counts, 0, bn_s, bn_s, "id_m0")
                else:
                    noisy_m0 = corrupt_sentence_m0(bn_s, res, emp_subs, rng)
                    if noisy_m0 != bn_s:
                        try_append_stream(f_tr, f_va, counts, 0, noisy_m0, bn_s, "corrupt_m0")

            # Mode 1 (rebalanced >=42% clean identity): Mixed + Bn-in-Mixed + Multi-sentence code-switching
            if counts["m1"] < int(target_train_total * 0.38) and counts["train"] < target_train_total:
                mx = build_synthetic_mixed_from_bn(bn_s, res, rng)
                if mx is not None:
                    noisy_mx, clean_mx = mx
                    if rng.random() < 0.45:
                        try_append_stream(f_tr, f_va, counts, 1, clean_mx, clean_mx, "id_m1")
                    else:
                        try_append_stream(f_tr, f_va, counts, 1, noisy_mx, clean_mx, "corrupt_m1")
                elif rng.random() < 0.35:
                    bn_as = convert_digits_safe(bn_s, False)
                    if rng.random() < 0.45:
                        try_append_stream(f_tr, f_va, counts, 1, bn_as, bn_as, "id_bn_in_m1")
                    else:
                        noisy_m1 = corrupt_sentence_m0(bn_as, res, emp_subs, rng)
                        try_append_stream(f_tr, f_va, counts, 1, noisy_m1, bn_as, "corrupt_bn_in_m1")
                elif en_train and rng.random() < 0.18:
                    en_c = rng.choice(en_train)
                    comb_tgt = f"{en_c} {bn_s}"
                    noisy_bn_part = corrupt_sentence_m0(bn_s, res, emp_subs, rng)
                    comb_src = f"{en_c} {noisy_bn_part}"
                    if rng.random() < 0.45:
                        try_append_stream(f_tr, f_va, counts, 1, comb_tgt, comb_tgt, "id_multiscript_m1")
                    else:
                        try_append_stream(f_tr, f_va, counts, 1, comb_src, comb_tgt, "corrupt_multiscript_m1")

    write_status("shuffling_train_and_val", raw_train=counts["train"], val=counts["val"])
    train_path = OUT_DIR / "train.jsonl"
    for src_tmp, dst_out, seed_off in ((train_tmp, train_path, 701), (val_tmp, val_path, 709)):
        lines = src_tmp.read_text(encoding="utf-8").splitlines(keepends=True)
        random.Random(SEED + seed_off).shuffle(lines)
        dst_out.write_text("".join(lines), encoding="utf-8")
        src_tmp.unlink()

    # Strict final Zero-Leakage verification scan over ALL written train & val files
    leaks = 0
    for fp in (train_path, val_path):
        with open(fp, "r", encoding="utf-8") as f:
            for line in f:
                r = json.loads(line)
                if is_leaked(r["input"]) or is_leaked(r["target"]):
                    leaks += 1
    assert leaks == 0, f"CRITICAL: Found {leaks} holdout leaks!"
    print(f"LEAKAGE_CHECK=0 (train={counts['train']}, val={counts['val']})", flush=True)

    # Pre-tokenize cleanly into uint16 mmap-ready binary files (mT5 path only)
    if not args.for_gemma3:
        tok_train = pretokenize_split(train_path, OUT_DIR / "sp_train", sp)
        tok_val = pretokenize_split(val_path, OUT_DIR / "sp_val", sp)
    else:
        tok_train = {"n": counts["train"], "skipped_sp": True}
        tok_val = {"n": counts["val"], "skipped_sp": True}

    stats = {
        "counts": dict(counts),
        "holdout_buckets": dict(bucket_counts),
        "tok_train": tok_train,
        "tok_val": tok_val,
        "leakage": leaks,
        "elapsed_sec": round(time.time() - t_start, 1),
    }
    (OUT_DIR / "p2_stats.json").write_text(json.dumps(stats, ensure_ascii=False, indent=2), encoding="utf-8")
    write_status("COMPLETE", **stats)


if __name__ == "__main__":
    main()
