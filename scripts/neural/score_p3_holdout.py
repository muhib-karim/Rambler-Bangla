#!/usr/bin/env python3
"""Scores llama.cpp C++ predictions on eval_holdout.jsonl and enforces the
5 Hard Acceptance Gates across Q4_K_M, Q5_K_M, and Q8_0.
"""
import argparse
import collections
import json
import pathlib
import re
import unicodedata


SENTINEL_RE = re.compile(r"__P\d+__")
ASCII_WORD_RE = re.compile(r"[A-Za-z][A-Za-z0-9'\-]*")


def norm_eval(s: str) -> str:
    return " ".join(unicodedata.normalize("NFC", s).strip().split())


def edit_distance(a, b) -> int:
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
            cost = 0 if ca == cb else 1
            curr.append(min(curr[-1] + 1, prev[j] + 1, prev[j - 1] + cost))
        prev = curr
    return prev[-1]


def cer(pred: str, ref: str) -> tuple[int, int]:
    p = norm_eval(pred)
    r = norm_eval(ref)
    return edit_distance(p, r), max(1, len(r))


def wer(pred: str, ref: str) -> tuple[int, int]:
    pw = norm_eval(pred).split()
    rw = norm_eval(ref).split()
    return edit_distance(pw, rw), max(1, len(rw))


def score_quant(holdout: dict[str, dict], pred_path: pathlib.Path) -> dict:
    preds = {}
    for line in pred_path.read_text(encoding="utf-8", errors="replace").splitlines():
        if not line.strip():
            continue
        r = json.loads(line)
        preds[r["id"]] = r

    buckets = collections.defaultdict(list)
    missing = 0
    for item_id, ref in holdout.items():
        if item_id not in preds:
            missing += 1
            continue
        buckets[ref["bucket"]].append((ref, preds[item_id]))

    report = {"missing": missing, "buckets": {}, "gates": {}}
    worst_errors = {}

    for bucket, pairs in sorted(buckets.items()):
        exact = 0
        cer_err = 0
        cer_den = 0
        wer_err = 0
        wer_den = 0
        src_cer_err = 0
        src_wer_err = 0
        en_ok = 0
        en_tot = 0
        sent_ok = 0
        sent_tot = 0
        lat_ms = []
        errs = []

        for ref, pr in pairs:
            target = ref["target"]
            alt_targets = ref.get("alt_targets", [])
            accepted = [norm_eval(target)] + [norm_eval(a) for a in alt_targets]
            out = norm_eval(pr["output"])
            src = norm_eval(ref["input"])

            is_exact = out in accepted
            if is_exact:
                exact += 1

            # Pick best matching reference among accepted targets
            best_c = min(cer(out, a) for a in accepted)
            best_w = min(wer(out, a) for a in accepted)
            cer_err += best_c[0]
            cer_den += best_c[1]
            wer_err += best_w[0]
            wer_den += best_w[1]

            sc = min(cer(src, a) for a in accepted)
            sw = min(wer(src, a) for a in accepted)
            src_cer_err += sc[0]
            src_wer_err += sw[0]

            # English word preservation (lower-cased bag of English words in accepted target)
            ref_en = [w.lower() for w in ASCII_WORD_RE.findall(target) if not SENTINEL_RE.fullmatch(w)]
            if ref_en:
                out_en_cnt = collections.Counter(w.lower() for w in ASCII_WORD_RE.findall(out))
                for ew in ref_en:
                    en_tot += 1
                    if out_en_cnt[ew] > 0:
                        en_ok += 1
                        out_en_cnt[ew] -= 1

            # Sentinel preservation
            ref_sent = SENTINEL_RE.findall(ref["input"])
            if ref_sent:
                sent_tot += len(ref_sent)
                out_sent = SENTINEL_RE.findall(out)
                if ref_sent == out_sent:
                    sent_ok += len(ref_sent)

            lat_ms.append(pr.get("ms", 0.0))
            if not is_exact:
                errs.append({
                    "id": ref["id"],
                    "mode": ref["mode"],
                    "cer": round(100.0 * best_c[0] / best_c[1], 2),
                    "input": ref["input"],
                    "target": target,
                    "output": pr["output"],
                    "stop": pr.get("stop_reason", ""),
                })

        errs.sort(key=lambda x: (-x["cer"], x["id"]))
        n = max(1, len(pairs))
        report["buckets"][bucket] = {
            "count": len(pairs),
            "exact_pct": round(100.0 * exact / n, 2),
            "cer_pct": round(100.0 * cer_err / max(1, cer_den), 3),
            "wer_pct": round(100.0 * wer_err / max(1, wer_den), 3),
            "src_cer_pct": round(100.0 * src_cer_err / max(1, cer_den), 3),
            "src_wer_pct": round(100.0 * src_wer_err / max(1, wer_den), 3),
            "en_pres_pct": round(100.0 * en_ok / max(1, en_tot), 2) if en_tot else None,
            "sent_pres_pct": round(100.0 * sent_ok / max(1, sent_tot), 2) if sent_tot else None,
            "avg_ms": round(sum(lat_ms) / n, 1),
        }
        worst_errors[bucket] = errs[:25]

    b = report["buckets"]
    # Evaluate 5 Hard Acceptance Gates
    g1 = b.get("eval_user_real", {}).get("exact_pct", 0.0) >= 90.0 and b.get("eval_user_real", {}).get("cer_pct", 99.0) <= 1.5
    g2 = b.get("eval_bn_clean", {}).get("exact_pct", 0.0) >= 97.0 and b.get("eval_bn_clean", {}).get("cer_pct", 99.0) < 0.50
    g3 = (
        b.get("eval_mixed_clean", {}).get("exact_pct", 0.0) >= 96.0
        and b.get("eval_mixed_clean", {}).get("cer_pct", 99.0) < 0.80
        and (b.get("eval_mixed_clean", {}).get("en_pres_pct") or 0.0) >= 99.0
        and b.get("eval_mixed_noisy", {}).get("wer_pct", 99.0) < b.get("eval_mixed_noisy", {}).get("src_wer_pct", 0.0) * 0.5
        and (b.get("eval_mixed_noisy", {}).get("en_pres_pct") or 0.0) >= 99.0
    )
    g4 = b.get("eval_pure_english", {}).get("exact_pct", 0.0) >= 99.0
    trap_sent = b.get("eval_fp_traps", {}).get("sent_pres_pct")
    g5 = (
        (trap_sent is None or trap_sent >= 100.0)
        and b.get("eval_fp_traps", {}).get("exact_pct", 0.0) >= 98.0
        and b.get("eval_openslr_whisper", {}).get("cer_pct", 99.0) < b.get("eval_openslr_whisper", {}).get("src_cer_pct", 0.0) * 0.75
    )
    report["gates"] = {
        "gate1_user_real": g1,
        "gate2_bn_clean": g2,
        "gate3_mixed": g3,
        "gate4_pure_english": g4,
        "gate5_traps_and_whisper": g5,
        "all_passed": bool(g1 and g2 and g3 and g4 and g5),
    }
    report["worst_errors"] = worst_errors
    return report


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--holdout", required=True)
    ap.add_argument("--preds-dir", required=True)
    ap.add_argument("--out-json", required=True)
    ap.add_argument("--out-txt", required=True)
    args = ap.parse_args()

    holdout = {}
    for line in pathlib.Path(args.holdout).read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        r = json.loads(line)
        holdout[r["id"]] = r

    all_reports = {}
    lines = []
    for q in ("q4km", "q5km", "q8_0"):
        pred_file = pathlib.Path(args.preds_dir) / f"preds_{q}.jsonl"
        if not pred_file.is_file():
            continue
        rep = score_quant(holdout, pred_file)
        all_reports[q] = rep
        lines.append(f"================ QUANTIZATION: {q} ================")
        lines.append(f"GATES: {json.dumps(rep['gates'])}")
        for bucket, m in sorted(rep["buckets"].items()):
            lines.append(
                f"  {bucket:22s} n={m['count']:3d} exact={m['exact_pct']:6.2f}% "
                f"CER={m['cer_pct']:6.3f}% (src={m['src_cer_pct']:6.3f}%) "
                f"WER={m['wer_pct']:6.3f}% (src={m['src_wer_pct']:6.3f}%) "
                f"EN={str(m['en_pres_pct']):>5s}% SENT={str(m['sent_pres_pct']):>5s}% "
                f"avg_ms={m['avg_ms']}"
            )
        lines.append("")
        for bucket, errs in sorted(rep["worst_errors"].items()):
            if errs:
                lines.append(f"--- Worst errors [{q}] {bucket} ({len(errs)} shown) ---")
                for e in errs[:10]:
                    lines.append(
                        f"  [{e['id']} m={e['mode']} cer={e['cer']}%] IN={e['input']!r} | GOLD={e['target']!r} | OUT={e['output']!r}"
                    )
        lines.append("")

    pathlib.Path(args.out_json).write_text(json.dumps(all_reports, ensure_ascii=False, indent=2), encoding="utf-8")
    summary_text = "\n".join(lines)
    pathlib.Path(args.out_txt).write_text(summary_text, encoding="utf-8")
    print(summary_text, flush=True)


if __name__ == "__main__":
    main()
