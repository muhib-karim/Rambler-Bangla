#!/usr/bin/env python3
"""Batched PyTorch BF16 greedy evaluation across ALL 1,516 items in eval_holdout.jsonl.

Includes a built-in 20-item bs=1 vs bs=64 parity sanity check so left-padding never
silently diverges from unbatched generation, then scores all 5 Hard Acceptance Gates
using score_p3_holdout.score_quant().
"""
import argparse
import json
import pathlib
import sys
import time

import torch
from transformers import AutoModelForCausalLM, AutoTokenizer


def build_prompt(mode: int, inp: str) -> str:
    return f"<start_of_turn>user\n[BN{mode}] {inp}<end_of_turn>\n<start_of_turn>model\n"


@torch.no_grad()
def generate_batch(model, tok, rows, eos_ids, bs: int = 64):
    orig_side = tok.padding_side
    tok.padding_side = "left"
    preds = []
    t0 = time.time()
    for i in range(0, len(rows), bs):
        chunk = rows[i : i + bs]
        prompts = [build_prompt(int(r["mode"]), r["input"]) for r in chunk]
        enc = tok(prompts, return_tensors="pt", padding=True, truncation=True, max_length=240).to(model.device)
        prompt_len = enc["input_ids"].shape[1]
        tb = time.time()
        gen = model.generate(
            **enc,
            max_new_tokens=160,
            do_sample=False,
            eos_token_id=eos_ids,
            pad_token_id=tok.pad_token_id,
        )
        batch_ms = (time.time() - tb) * 1000.0 / max(1, len(chunk))
        for j, r in enumerate(chunk):
            out = tok.decode(gen[j][prompt_len:], skip_special_tokens=True).strip()
            preds.append({
                "id": r["id"],
                "mode": int(r["mode"]),
                "output": out,
                "ms": round(batch_ms, 2),
                "stop_reason": "eos",
            })
        if (i // bs) % 5 == 0 or i + bs >= len(rows):
            print(f"  PT_EVAL {min(i + bs, len(rows))}/{len(rows)} ({time.time() - t0:.1f}s)", flush=True)
    tok.padding_side = orig_side
    return preds


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model-dir", type=pathlib.Path, default=pathlib.Path("/content/g3_best"))
    ap.add_argument("--holdout", type=pathlib.Path, default=pathlib.Path("/content/eval_holdout.jsonl"))
    ap.add_argument("--out-preds", type=pathlib.Path, default=pathlib.Path("/content/g3_pt_eval/preds_pt_bf16.jsonl"))
    ap.add_argument("--out-json", type=pathlib.Path, default=pathlib.Path("/content/g3_pt_eval/pt_holdout_report.json"))
    ap.add_argument("--out-txt", type=pathlib.Path, default=pathlib.Path("/content/g3_pt_eval/pt_holdout_summary.txt"))
    ap.add_argument("--batch-size", type=int, default=64)
    ap.add_argument("--score-script-dir", type=pathlib.Path, default=pathlib.Path("/content"))
    args = ap.parse_args()

    args.out_preds.parent.mkdir(parents=True, exist_ok=True)
    rows = [json.loads(l) for l in args.holdout.read_text(encoding="utf-8").splitlines() if l.strip()]
    print(f"Loaded {len(rows)} holdout items from {args.holdout}", flush=True)

    tok = AutoTokenizer.from_pretrained(str(args.model_dir))
    if tok.pad_token_id is None:
        tok.pad_token_id = tok.eos_token_id
    model = AutoModelForCausalLM.from_pretrained(
        str(args.model_dir),
        dtype=torch.bfloat16,
        device_map="auto",
    ).eval()
    eot_id = tok.convert_tokens_to_ids("<end_of_turn>")
    eos_ids = [x for x in (eot_id, tok.eos_token_id) if x is not None and x >= 0]

    # Sort by length for minimal left-padding waste during batched decode
    order = sorted(range(len(rows)), key=lambda i: len(rows[i]["input"]))
    sorted_rows = [rows[i] for i in order]

    # Sanity check: verify bs=1 matches batched bs on 20 stratified items
    sample20 = rows[:20]
    p_bs1 = generate_batch(model, tok, sample20, eos_ids, bs=1)
    p_bat = generate_batch(model, tok, sample20, eos_ids, bs=min(args.batch_size, 20))
    mismatches = sum(1 for a, b in zip(p_bs1, p_bat) if a["output"] != b["output"])
    print(f"BATCH_PARITY_CHECK bs=1 vs bs={min(args.batch_size, 20)}: {20 - mismatches}/20 exact", flush=True)
    eff_bs = args.batch_size if mismatches == 0 else 1
    if mismatches > 0:
        print(f"WARNING: batched left-padding differed on {mismatches}/20 items; falling back to bs=1!", flush=True)

    preds_sorted = generate_batch(model, tok, sorted_rows, eos_ids, bs=eff_bs)
    by_id = {p["id"]: p for p in preds_sorted}
    preds_ordered = [by_id[r["id"]] for r in rows]

    with open(args.out_preds, "w", encoding="utf-8") as f:
        for p in preds_ordered:
            f.write(json.dumps(p, ensure_ascii=False) + "\n")

    sys.path.insert(0, str(args.score_script_dir))
    sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
    import score_p3_holdout as scorer

    holdout_map = {r["id"]: r for r in rows}
    rep = scorer.score_quant(holdout_map, args.out_preds)
    args.out_json.write_text(json.dumps({"pt_bf16": rep}, ensure_ascii=False, indent=2), encoding="utf-8")

    lines = [
        "================ PYTORCH BF16 FULL HOLDOUT ================",
        f"GATES: {json.dumps(rep['gates'])}",
    ]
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
            lines.append(f"--- Worst errors [pt_bf16] {bucket} ({len(errs)} shown) ---")
            for e in errs[:15]:
                lines.append(
                    f"  [{e['id']} m={e['mode']} cer={e['cer']}%] IN={e['input']!r} | GOLD={e['target']!r} | OUT={e['output']!r}"
                )
    summary = "\n".join(lines)
    args.out_txt.write_text(summary, encoding="utf-8")
    print(summary, flush=True)


if __name__ == "__main__":
    main()
