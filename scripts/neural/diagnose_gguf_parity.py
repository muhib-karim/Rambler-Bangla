#!/usr/bin/env python3
"""Diagnostic tool for Section 5 (PyTorch vs llama.cpp GGUF Parity Bug).

Systematically tests:
  - Hypothesis 3: config.json diff & weight tensor absmax/FP16-overflow audit
  - Hypothesis 1: --outtype f32 vs --outtype bf16 vs --outtype f16 GGUF conversion
  - Hypothesis 2: 1-item vs sequential 100-item KV-cache isolation + exact token ID parity
                  (both whole-prompt and JNI 3-segment tokenization!)
"""
import argparse
import json
import pathlib
import subprocess
import sys

import torch
from safetensors import safe_open
from transformers import AutoModelForCausalLM, AutoTokenizer

BEST_DIR = pathlib.Path("/content/g3_best")
OUT_DIR = pathlib.Path("/content/g3_diag")
HOLDOUT = pathlib.Path("/content/eval_holdout.jsonl")
HOST_CLI = pathlib.Path("/content/g3_host_proj/build/rambler_g3_cli")

SPOT8 = [
    {"id": "spot_0", "mode": 1, "input": "We made him cry.", "target": "We made him cry."},
    {"id": "spot_1", "mode": 1, "input": "Good morning everyone.", "target": "Good morning everyone."},
    {"id": "spot_2", "mode": 1, "input": "An izakaya is a Japanese-style pub.", "target": "An izakaya is a Japanese-style pub."},
    {"id": "spot_3", "mode": 0, "input": "আমরা কাল বেড়াতে যাব।", "target": "আমরা কাল বেড়াতে যাব।"},
    {"id": "spot_4", "mode": 0, "input": "বাড়ির কাজ শেষ করে নাও।", "target": "বাড়ির কাজ শেষ করে নাও।"},
    {"id": "spot_5", "mode": 1, "input": "টাকাটা transfer korey দিও।", "target": "টাকাটা transfer করে দিও।"},
    {"id": "spot_6", "mode": 1, "input": "aamar health ভালো না.", "target": "আমার health ভালো না।"},
    {"id": "spot_7", "mode": 1, "input": "Rate this app five stars.", "target": "Rate this app five stars."},
]


def run(cmd: str, check: bool = True) -> str:
    print(f"+ {cmd}", flush=True)
    proc = subprocess.Popen(
        cmd, shell=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, errors="replace", bufsize=1,
    )
    out = []
    for line in proc.stdout:
        print(line, end="", flush=True)
        out.append(line)
    rc = proc.wait()
    if check and rc != 0:
        raise RuntimeError(f"Command failed ({rc}): {cmd}")
    return "".join(out)


def audit_config_and_weights(best_dir: pathlib.Path):
    print("\n=== [H3] CONFIG.JSON DIFF (base vs fine-tuned) ===", flush=True)
    from huggingface_hub import snapshot_download
    base_dir = pathlib.Path(snapshot_download("unsloth/gemma-3-270m-it", allow_patterns=["config.json"]))
    base_cfg = json.loads((base_dir / "config.json").read_text(encoding="utf-8"))
    ft_cfg = json.loads((best_dir / "config.json").read_text(encoding="utf-8"))
    all_keys = sorted(set(base_cfg) | set(ft_cfg))
    diffs = 0
    for k in all_keys:
        if base_cfg.get(k) != ft_cfg.get(k):
            print(f"  CFG_DIFF {k}: base={base_cfg.get(k)!r} | ft={ft_cfg.get(k)!r}", flush=True)
            diffs += 1
    print(f"Total config.json diffs: {diffs}", flush=True)

    print("\n=== [H1] WEIGHT TENSOR RANGE / FP16 OVERFLOW AUDIT ===", flush=True)
    overflow_tensors = []
    large_tensors = []
    for st in sorted(best_dir.glob("*.safetensors")):
        with safe_open(str(st), framework="pt", device="cpu") as f:
            for k in f.keys():
                t = f.get_tensor(k)
                tf = t.float()
                amax = float(tf.abs().max().item())
                n_nan = int(torch.isnan(tf).sum().item())
                n_inf = int(torch.isinf(tf).sum().item())
                if n_nan or n_inf or amax > 65504.0:
                    overflow_tensors.append((k, str(t.dtype), amax, n_nan, n_inf))
                elif amax > 100.0:
                    large_tensors.append((k, str(t.dtype), round(amax, 3)))
    print(f"Overflow/NaN/Inf tensors (>65504): {len(overflow_tensors)}", flush=True)
    for item in overflow_tensors[:20]:
        print("  OVERFLOW:", item, flush=True)
    print(f"Large-magnitude tensors (>100): {len(large_tensors)}", flush=True)
    for item in sorted(large_tensors, key=lambda x: -x[2])[:15]:
        print("  LARGE:", item, flush=True)


def run_pt_reference(best_dir: pathlib.Path, items: list[dict]):
    tok = AutoTokenizer.from_pretrained(str(best_dir))
    eot_id = tok.convert_tokens_to_ids("<end_of_turn>")
    eos_ids = [x for x in (eot_id, tok.eos_token_id) if x is not None and x >= 0]

    results = {}
    for dtype_name, dt in (("pt_bf16", torch.bfloat16), ("pt_fp32", torch.float32)):
        model = AutoModelForCausalLM.from_pretrained(str(best_dir), dtype=dt, device_map="auto").eval()
        preds = {}
        for r in items:
            prompt = f"<start_of_turn>user\n[BN{r['mode']}] {r['input']}<end_of_turn>\n<start_of_turn>model\n"
            enc = tok(prompt, return_tensors="pt").to(model.device)
            with torch.no_grad():
                gen = model.generate(**enc, max_new_tokens=160, do_sample=False, eos_token_id=eos_ids, pad_token_id=tok.pad_token_id)
            preds[r["id"]] = tok.decode(gen[0][enc["input_ids"].shape[1]:], skip_special_tokens=True).strip()
        results[dtype_name] = preds
        del model
        torch.cuda.empty_cache()
    return tok, results


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--best-dir", type=pathlib.Path, default=BEST_DIR)
    ap.add_argument("--out-dir", type=pathlib.Path, default=OUT_DIR)
    ap.add_argument("--holdout", type=pathlib.Path, default=HOLDOUT)
    args = ap.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    audit_config_and_weights(args.best_dir)

    rows = [json.loads(l) for l in args.holdout.read_text(encoding="utf-8").splitlines() if l.strip()]
    by_b = {}
    for r in rows:
        by_b.setdefault(r["bucket"], []).append(r)
    sample20 = []
    for b in ("eval_user_real", "eval_bn_clean", "eval_bn_noisy", "eval_mixed_clean", "eval_mixed_noisy", "eval_pure_english", "eval_fp_traps"):
        sample20.extend(by_b.get(b, [])[:3])
    sample20 = sample20[:20]
    all_items = SPOT8 + sample20

    tok, pt_res = run_pt_reference(args.best_dir, all_items)
    pt_bf16 = pt_res["pt_bf16"]
    pt_fp32 = pt_res["pt_fp32"]
    bf_vs_fp = sum(1 for r in all_items if pt_bf16[r["id"]] == pt_fp32[r["id"]])
    print(f"\nPT_BF16 vs PT_FP32 parity: {bf_vs_fp}/{len(all_items)}", flush=True)

    diag_in = args.out_dir / "diag_in.jsonl"
    diag_in.write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in all_items) + "\n", encoding="utf-8")

    # Convert to f32, bf16, and f16 GGUF to isolate Hypothesis 1
    ggufs = {}
    for outtype in ("f32", "bf16", "f16"):
        gp = args.out_dir / f"g3_{outtype}.gguf"
        run(f"python3 /content/llama.cpp/convert_hf_to_gguf.py {args.best_dir} --outfile {gp} --outtype {outtype}")
        ggufs[outtype] = gp

    # Dump GGUF metadata for f32
    run(f"python3 /content/llama.cpp/gguf-py/scripts/gguf_dump.py --no-tensors {ggufs['f32']} | head -n 90", check=False)

    # Check tokenizer ID parity on all_items using f32 GGUF
    tok_out = args.out_dir / "tok_parity.jsonl"
    run(f"{HOST_CLI} --parity-check {ggufs['f32']} {diag_in} {tok_out}")
    cpp_rows = {r["id"]: r for r in map(json.loads, tok_out.read_text(encoding="utf-8").splitlines()) if r}
    tok_exact = 0
    tok_3old = 0
    tok_3fix = 0
    for r in all_items:
        prompt = f"<start_of_turn>user\n[BN{r['mode']}] {r['input']}<end_of_turn>\n<start_of_turn>model\n"
        hf_ids = tok.encode(prompt, add_special_tokens=True)
        cr = cpp_rows.get(r["id"], {})
        if hf_ids == cr.get("toks"):
            tok_exact += 1
        else:
            print(f"  TOK_MISMATCH [{r['id']}]: hf={hf_ids[:16]} cpp={cr.get('toks', [])[:16]}", flush=True)
        if hf_ids == cr.get("toks_3seg_old"):
            tok_3old += 1
        elif tok_3old == 0:
            print(f"  JNI_3SEG_OLD_DIFF [{r['id']}]: hf={hf_ids[:14]} old={cr.get('toks_3seg_old', [])[:14]}", flush=True)
        if hf_ids == cr.get("toks_3seg_fix"):
            tok_3fix += 1
        else:
            print(f"  JNI_3SEG_FIX_DIFF [{r['id']}]: hf={hf_ids[:14]} fix={cr.get('toks_3seg_fix', [])[:14]}", flush=True)
    print(f"\nTOKENIZER_PARITY_EXACT: whole={tok_exact}/{len(all_items)} | jni_3seg_old={tok_3old}/{len(all_items)} | jni_3seg_fix={tok_3fix}/{len(all_items)}", flush=True)

    # Run rambler_g3_cli on f32, bf16, f16 and compare against PT BF16 and PT FP32
    for outtype in ("f32", "bf16", "f16"):
        out_p = args.out_dir / f"preds_{outtype}.jsonl"
        run(f"{HOST_CLI} {ggufs[outtype]} {diag_in} {out_p} 8")
        preds = {r["id"]: r["output"].strip() for r in map(json.loads, out_p.read_text(encoding="utf-8").splitlines()) if r}
        m_bf16 = sum(1 for r in all_items if preds.get(r["id"]) == pt_bf16[r["id"]])
        m_fp32 = sum(1 for r in all_items if preds.get(r["id"]) == pt_fp32[r["id"]])
        spot_ok = sum(1 for r in SPOT8 if preds.get(r["id"]) == r["target"])
        print(f"\n=== [H1] GGUF {outtype}: vs_PT_BF16={m_bf16}/{len(all_items)} | vs_PT_FP32={m_fp32}/{len(all_items)} | SPOT8_GOLD={spot_ok}/8 ===", flush=True)
        for r in all_items:
            got = preds.get(r["id"], "")
            if got != pt_bf16[r["id"]] or r["id"].startswith("spot_"):
                print(f"  [{r['id']} m={r['mode']}] PT={pt_bf16[r['id']]!r} | {outtype.upper()}={got!r} | GOLD={r['target']!r}", flush=True)

    # Hypothesis 2: 1-item isolated vs after-100-items sequential KV cache check on f32 & bf16
    print("\n=== [H2] SEQUENTIAL KV-CACHE BLEED CHECK (1-item vs position 101) ===", flush=True)
    one_in = args.out_dir / "one_item.jsonl"
    seq101_in = args.out_dir / "seq101.jsonl"
    target_item = SPOT8[0]  # "We made him cry."
    one_in.write_text(json.dumps(target_item, ensure_ascii=False) + "\n", encoding="utf-8")
    seq_rows = rows[:100] + [dict(target_item, id="seq_pos_101")]
    seq101_in.write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in seq_rows) + "\n", encoding="utf-8")
    for outtype in ("f32", "bf16", "f16"):
        o1 = args.out_dir / f"one_{outtype}.jsonl"
        o101 = args.out_dir / f"seq101_{outtype}.jsonl"
        run(f"{HOST_CLI} {ggufs[outtype]} {one_in} {o1} 8")
        run(f"{HOST_CLI} {ggufs[outtype]} {seq101_in} {o101} 8")
        p1 = json.loads(o1.read_text(encoding="utf-8").splitlines()[0])["output"]
        p101 = json.loads(o101.read_text(encoding="utf-8").splitlines()[-1])["output"]
        print(f"  [H2 {outtype}] 1-item={p1!r} | pos-101={p101!r} | SAME={p1 == p101}", flush=True)

    print("\nDIAGNOSE_GGUF_PARITY_DONE", flush=True)


if __name__ == "__main__":
    main()
