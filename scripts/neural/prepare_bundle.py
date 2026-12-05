#!/usr/bin/env python3
"""Extracts Rambler Bangla's Java lexicon, loanword, Banglish, and normalizer tables
into a flat bundle directory (default: /content/bundle) for scripts/neural/build_dataset_p2.py.

Usage:
    python3 scripts/neural/prepare_bundle.py --out-dir /content/bundle --fetch-public
"""
import argparse
import base64
import gzip
import pathlib
import re
import shutil
import subprocess
import unicodedata

REPO = pathlib.Path(__file__).resolve().parents[2]
JAVA_DIR = REPO / "extensions/rambler-enhancements/src/main/java/com/akshaykadam/pixelboard/extension/rambler"


def decode_java_unicode_escapes(s: str) -> str:
    return re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m.group(1), 16)), s)


def extract_gzip_b64_method(path: pathlib.Path, method_name: str) -> str:
    src = path.read_text(encoding="utf-8")
    idx = src.index(method_name)
    end = src.index("};", idx)
    b64 = "".join(re.findall(r'"([^"]+)"', src[idx:end]))
    return gzip.decompress(base64.b64decode(b64)).decode("utf-8")


def extract_map_calls(src: str, field_name: str) -> dict[str, str]:
    idx = src.index(field_name)
    m = re.search(r"map\s*\((.*?)\)\s*;", src[idx:], re.DOTALL)
    assert m, f"Could not find map(...) for {field_name}"
    body = re.sub(r"//.*", "", m.group(1))
    strs = [decode_java_unicode_escapes(s) for s in re.findall(r'"((?:[^"\\]|\\.)*)"', body)]
    assert len(strs) % 2 == 0, f"Odd string count in {field_name}: {len(strs)}"
    return {strs[i]: unicodedata.normalize("NFC", strs[i + 1]) for i in range(0, len(strs), 2)}


def extract_kv_array(src: str, array_name: str) -> dict[str, str]:
    idx = src.index(array_name)
    end = src.index("};", idx)
    body = re.sub(r"//.*", "", src[idx:end])
    strs = [decode_java_unicode_escapes(s) for s in re.findall(r'"((?:[^"\\]|\\.)*)"', body)]
    assert len(strs) % 2 == 0, f"Odd string count in {array_name}: {len(strs)}"
    return {strs[i]: unicodedata.normalize("NFC", strs[i + 1]) for i in range(0, len(strs), 2)}


def extract_pair_arrays(src: str, array_name: str) -> list[tuple[str, str]]:
    idx = src.index(array_name)
    end = src.index("};", idx)
    body = re.sub(r"//.*", "", src[idx:end])
    return [
        (
            unicodedata.normalize("NFC", decode_java_unicode_escapes(k)),
            unicodedata.normalize("NFC", decode_java_unicode_escapes(v)),
        )
        for k, v in re.findall(r'\{\s*"((?:[^"\\]|\\.)*)"\s*,\s*"((?:[^"\\]|\\.)*)"\s*\}', body)
    ]


def extract_put_calls(src: str) -> dict[str, str]:
    body = re.sub(r"//.*", "", src)
    out = {}
    for m in re.finditer(r'(?:m|hashMap)\.put\(\s*"((?:[^"\\]|\\.)*)"\s*,\s*"((?:[^"\\]|\\.)*)"\s*\)', body):
        out[unicodedata.normalize("NFC", decode_java_unicode_escapes(m.group(1)))] = unicodedata.normalize(
            "NFC", decode_java_unicode_escapes(m.group(2))
        )
    return out


def fetch_if_missing(dest: pathlib.Path, url: str):
    if dest.is_file() and dest.stat().st_size > 1000:
        return
    print(f"Downloading {dest.name} from {url} ...", flush=True)
    tmp = dest.with_suffix(dest.suffix + ".tmp")
    subprocess.run(["curl", "-4", "-fL", "--retry", "3", "-o", str(tmp), url], check=True)
    tmp.replace(dest)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out-dir", type=pathlib.Path, default=pathlib.Path("/content/bundle"))
    ap.add_argument("--fetch-public", action="store_true", help="Also fetch public open datasets (Aksharantar, FrequencyWords, OPUS, Leipzig)")
    args = ap.parse_args()

    out_dir: pathlib.Path = args.out_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    # 1. Bangla Lexicon (valid & spoken)
    lex_path = JAVA_DIR / "GboardRamblerBanglaLexiconData.java"
    valid_raw = extract_gzip_b64_method(lex_path, "validDeltaGzipBase64Chunks()")
    valid_words = []
    prev = ""
    for line in valid_raw.splitlines():
        if not line:
            continue
        c = ord(line[0]) - 33
        w = unicodedata.normalize("NFC", prev[:c] + line[1:])
        valid_words.append(w)
        prev = w
    (out_dir / "valid_bn.txt").write_text("\n".join(valid_words) + "\n", encoding="utf-8")

    spoken_raw = extract_gzip_b64_method(lex_path, "spokenGzipBase64Chunks()")
    spoken_words = [unicodedata.normalize("NFC", l.strip()) for l in spoken_raw.splitlines() if l.strip()]
    (out_dir / "spoken_bn.txt").write_text("\n".join(spoken_words) + "\n", encoding="utf-8")

    # 2. Loanwords
    loan_raw = extract_gzip_b64_method(JAVA_DIR / "GboardRamblerLoanTableData.java", "gzipBase64Chunks()")
    loan_map = {}
    for line in loan_raw.splitlines():
        if "\t" in line:
            k, v = line.split("\t", 1)
            loan_map[k.strip()] = unicodedata.normalize("NFC", v.strip())
    loan_spell_src = (JAVA_DIR / "GboardRamblerLoanSpell.java").read_text(encoding="utf-8")
    curated_all = {}
    curated_all.update(extract_map_calls(loan_spell_src, "CURATED_BANGLA_LOANS"))
    curated_all.update(extract_map_calls(loan_spell_src, "OVERRIDE"))
    loan_map.update(curated_all)
    (out_dir / "loan_en_bn.tsv").write_text(
        "\n".join(f"{k}\t{v}" for k, v in sorted(loan_map.items())) + "\n", encoding="utf-8"
    )
    (out_dir / "loan_curated.tsv").write_text(
        "\n".join(f"{k}\t{v}" for k, v in sorted(curated_all.items())) + "\n", encoding="utf-8"
    )

    # 3. Banglish + Exceptions + Collisions
    banglish_raw = extract_gzip_b64_method(JAVA_DIR / "GboardRamblerBanglishData.java", "gzipBase64Chunks()")
    banglish_map = {}
    for line in banglish_raw.splitlines():
        if "\t" in line:
            k, v = line.split("\t", 1)
            banglish_map[k.strip()] = unicodedata.normalize("NFC", v.strip())
    script_fix_src = (JAVA_DIR / "GboardRamblerScriptFix.java").read_text(encoding="utf-8")
    exceptions = extract_put_calls(script_fix_src)
    collisions = extract_kv_array(script_fix_src, "kv = new java.lang.String[]")
    banglish_map.update(exceptions)
    banglish_map.update(collisions)
    (out_dir / "banglish_bn.tsv").write_text(
        "\n".join(f"{k}\t{v}" for k, v in sorted(banglish_map.items())) + "\n", encoding="utf-8"
    )
    (out_dir / "banglish_exceptions.tsv").write_text(
        "\n".join(f"{k}\t{v}" for k, v in sorted(exceptions.items())) + "\n", encoding="utf-8"
    )
    (out_dir / "collision_bangla.tsv").write_text(
        "\n".join(f"{k}\t{v}" for k, v in sorted(collisions.items())) + "\n", encoding="utf-8"
    )

    # 4. Normalizer Spelling & Phrase Fixes
    norm_src = (JAVA_DIR / "GboardRamblerBanglaNormalizer.java").read_text(encoding="utf-8")
    spelling_fixes = extract_put_calls(norm_src)
    phrase_fixes = extract_pair_arrays(norm_src, "PHRASE_FIXES")
    prefix_phrase_fixes = extract_pair_arrays(norm_src, "PREFIX_PHRASE_FIXES")
    (out_dir / "spelling_fixes.tsv").write_text(
        "\n".join(f"{k}\t{v}" for k, v in sorted(spelling_fixes.items())) + "\n", encoding="utf-8"
    )
    (out_dir / "phrase_fixes.tsv").write_text(
        "\n".join(f"{k}\t{v}" for k, v in phrase_fixes) + "\n", encoding="utf-8"
    )
    (out_dir / "prefix_phrase_fixes.tsv").write_text(
        "\n".join(f"{k}\t{v}" for k, v in prefix_phrase_fixes) + "\n", encoding="utf-8"
    )

    # 5. English words & dictation eval
    en_src = (JAVA_DIR / "GboardRamblerEnglishWords.java").read_text(encoding="utf-8")
    en_words = "".join(re.findall(r'static final java\.lang\.String W\d+\s*=\s*"([^"]+)"', en_src)).split()
    (out_dir / "english_words_repo.txt").write_text("\n".join(en_words) + "\n", encoding="utf-8")
    shutil.copy2(REPO / "tests/dictation/bangla_eval.jsonl", out_dir / "bangla_eval.jsonl")

    if args.fetch_public:
        fetch_if_missing(out_dir / "ben.zip", "https://huggingface.co/datasets/ai4bharat/Aksharantar/resolve/main/ben.zip")
        fetch_if_missing(out_dir / "en_50k.txt", "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/en/en_50k.txt")
        fetch_if_missing(out_dir / "bn_50k.txt", "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/bn/bn_50k.txt")
        fetch_if_missing(out_dir / "opensub_v2018_bn.txt.gz", "https://object.pouta.csc.fi/OPUS-OpenSubtitles/v2018/mono/bn.txt.gz")
        fetch_if_missing(out_dir / "opensub_v2024_sample_bn.txt.gz", "https://object.pouta.csc.fi/OPUS-OpenSubtitles/v2024/mono/bn.txt.gz")
        fetch_if_missing(out_dir / "ben_wiki_300k.tar.gz", "https://downloads.wortschatz-leipzig.de/corpora/ben_wikipedia_2021_300K.tar.gz")

    print(
        f"Bundle ready in {out_dir}: valid_bn={len(valid_words)} spoken_bn={len(spoken_words)} "
        f"loans={len(loan_map)} banglish={len(banglish_map)} spelling={len(spelling_fixes)} en={len(en_words)}",
        flush=True,
    )


if __name__ == "__main__":
    main()
