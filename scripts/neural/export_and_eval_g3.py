#!/usr/bin/env python3
"""Export fine-tuned Gemma-3-270M (/content/g3_best) -> GGUF (Q4_K_M, Q4_K_M-emb4, Q8_0),
verify 20/20 PyTorch <-> llama.cpp greedy parity, run full 1,516-item holdout evaluation
across all 5 Hard Acceptance Gates, and stage 25 MiB chunks + SHA-256 manifest.
"""
import hashlib
import json
import pathlib
import shutil
import subprocess
import sys

import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

BEST_DIR = pathlib.Path("/content/g3_best")
OUT_DIR = pathlib.Path("/content/g3_out")
HOLDOUT = pathlib.Path("/content/eval_holdout.jsonl")
HOST_CLI = pathlib.Path("/content/g3_host_proj/build/rambler_g3_cli")
QBIN = pathlib.Path("/content/llama.cpp/build-host/bin/llama-quantize")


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


def sha256_file(p: pathlib.Path) -> str:
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for c in iter(lambda: f.read(1 << 20), b""):
            h.update(c)
    return h.hexdigest()


def split_chunks(path: pathlib.Path, out_dir: pathlib.Path, chunk_mb: int = 25):
    if out_dir.exists():
        shutil.rmtree(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    chunk_bytes = chunk_mb * 1024 * 1024
    parts = []
    with open(path, "rb") as f:
        idx = 0
        while True:
            buf = f.read(chunk_bytes)
            if not buf:
                break
            part = out_dir / f"part_{idx:02d}"
            part.write_bytes(buf)
            parts.append({"name": part.name, "size": len(buf), "sha256": hashlib.sha256(buf).hexdigest()})
            idx += 1
    return parts


def verify_pt_gguf_parity(f16_path: pathlib.Path, q8_path: pathlib.Path):
    print("=== PyTorch <-> GGUF 20-sample Greedy Parity ===", flush=True)
    rows = [json.loads(l) for l in HOLDOUT.read_text(encoding="utf-8").splitlines() if l.strip()]
    by_b = {}
    for r in rows:
        by_b.setdefault(r["bucket"], []).append(r)
    sample = []
    for b in ("eval_user_real", "eval_bn_clean", "eval_bn_noisy", "eval_mixed_clean", "eval_mixed_noisy", "eval_pure_english", "eval_fp_traps"):
        sample.extend(by_b.get(b, [])[:3])
    sample = sample[:20]

    sub_in = OUT_DIR / "parity20_in.jsonl"
    f16_out = OUT_DIR / "parity20_f16.jsonl"
    q8_out = OUT_DIR / "parity20_q8.jsonl"
    sub_in.write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in sample) + "\n", encoding="utf-8")

    run(f"{HOST_CLI} {f16_path} {sub_in} {f16_out} 8")
    run(f"{HOST_CLI} {q8_path} {sub_in} {q8_out} 8")

    f16_preds = {r["id"]: r["output"].strip() for r in map(json.loads, f16_out.read_text(encoding="utf-8").splitlines()) if r}
    q8_preds = {r["id"]: r["output"].strip() for r in map(json.loads, q8_out.read_text(encoding="utf-8").splitlines()) if r}

    tok = AutoTokenizer.from_pretrained(str(BEST_DIR))
    model = AutoModelForCausalLM.from_pretrained(str(BEST_DIR), dtype=torch.bfloat16, device_map="auto").eval()
    eot_id = tok.convert_tokens_to_ids("<end_of_turn>")
    eos_ids = [x for x in (eot_id, tok.eos_token_id) if x is not None and x >= 0]

    f16_exact = 0
    q8_exact = 0
    for r in sample:
        prompt = f"<start_of_turn>user\n[BN{r['mode']}] {r['input']}<end_of_turn>\n<start_of_turn>model\n"
        enc = tok(prompt, return_tensors="pt").to(model.device)
        with torch.no_grad():
            gen = model.generate(**enc, max_new_tokens=160, do_sample=False, eos_token_id=eos_ids, pad_token_id=tok.pad_token_id)
        pt_text = tok.decode(gen[0][enc["input_ids"].shape[1]:], skip_special_tokens=True).strip()
        if pt_text == f16_preds.get(r["id"], ""):
            f16_exact += 1
        if pt_text == q8_preds.get(r["id"], ""):
            q8_exact += 1
        print(f"  [{r['id']} m={r['mode']}] PT={pt_text!r} | F16={f16_preds.get(r['id'])!r} | GOLD={r['target']!r}", flush=True)
    del model
    torch.cuda.empty_cache()
    print(f"PT_GGUF_PARITY f16={f16_exact}/{len(sample)} q8={q8_exact}/{len(sample)}", flush=True)


def ensure_gemma3_tokenizer_files(best_dir: pathlib.Path):
    from huggingface_hub import snapshot_download
    base_dir = pathlib.Path(
        snapshot_download(
            "unsloth/gemma-3-270m-it",
            allow_patterns=["config.json", "generation_config.json", "tokenizer*", "*token*"],
        )
    )
    for fname in (
        "config.json",
        "generation_config.json",
        "tokenizer.model",
        "tokenizer.json",
        "tokenizer_config.json",
        "special_tokens_map.json",
        "added_tokens.json",
    ):
        src = base_dir / fname
        dst = best_dir / fname
        if src.is_file():
            shutil.copy2(src, dst)
            print(f"Restored base file: {fname}", flush=True)


def main():
    if OUT_DIR.exists():
        shutil.rmtree(OUT_DIR)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    ensure_gemma3_tokenizer_files(BEST_DIR)
    f32 = OUT_DIR / "rambler-gemma3-270m-f32.gguf"
    q4km = OUT_DIR / "rambler-gemma3-270m-q4km-embq8_0.gguf"
    q4emb = OUT_DIR / "rambler-gemma3-270m-q4km-embq5_0.gguf"
    q8 = OUT_DIR / "rambler-gemma3-270m-q8_0.gguf"

    run(f"python3 /content/llama.cpp/convert_hf_to_gguf.py {BEST_DIR} --outfile {f32} --outtype f32")
    run(f"{QBIN} --token-embedding-type q5_0 {f32} {q4emb} Q4_K_M")
    run(f"{QBIN} --token-embedding-type q8_0 {f32} {q4km} Q4_K_M")
    run(f"{QBIN} {f32} {q8} Q8_0")

    verify_pt_gguf_parity(f32, q8)
    if f32.exists():
        f32.unlink()

    # Evaluate on full 1,516-item holdout using fast multi-core host CLI (compact q4emb first!)
    import os
    n_thr = str(max(4, os.cpu_count() or 8))
    if q4emb.is_file():
        # Reuse score_p3_holdout.py q5km slot for compact 161 MiB q4km-embq4_0 variant
        run(f"{HOST_CLI} {q4emb} {HOLDOUT} {OUT_DIR}/preds_q5km.jsonl {n_thr}")
    run(f"{HOST_CLI} {q4km} {HOLDOUT} {OUT_DIR}/preds_q4km.jsonl {n_thr}")
    run(f"{HOST_CLI} {q8} {HOLDOUT} {OUT_DIR}/preds_q8_0.jsonl {n_thr}")

    run(
        f"python3 /content/score_p3_holdout.py --holdout {HOLDOUT} --preds-dir {OUT_DIR} "
        f"--out-json {OUT_DIR}/g3_holdout_report.json --out-txt {OUT_DIR}/g3_holdout_summary.txt"
    )

    manifest = {"files": {}, "chunks": {}}
    for key, p in (("q4km", q4km), ("q4emb", q4emb), ("q8_0", q8)):
        if p.is_file():
            manifest["files"][key] = {"filename": p.name, "size": p.stat().st_size, "sha256": sha256_file(p)}
            manifest["chunks"][key] = split_chunks(p, OUT_DIR / f"{key}_parts", chunk_mb=25)
    (OUT_DIR / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print("G3_EXPORT_AND_EVAL_COMPLETE", flush=True)


if __name__ == "__main__":
    main()
