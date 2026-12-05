#!/usr/bin/env python3
"""Fast A100/L4 BF16 Full Fine-Tuning of unsloth/gemma-3-270m-it for Rambler Bangla (3-Mode).
- FP32 master weights + amp_bf16 forward/backward (zero bf16 weight-update underflow)
- Prompt-masked Causal LM loss (gradients ONLY on target + <end_of_turn>)
- Length-bucketed dynamic padding for maximum GPU utilization
- Periodic stratified greedy validation (EM + CER across Modes 0, 1, 2)
"""
import argparse
import collections
import json
import math
import pathlib
import random
import shutil
import time

import torch
import torch.nn.functional as F
from torch.utils.data import Dataset, DataLoader
from transformers import AutoModelForCausalLM, AutoTokenizer

MODEL_ID = "unsloth/gemma-3-270m-it"
DATA_DIR = pathlib.Path("/content/data_g3")
BEST_DIR = pathlib.Path("/content/g3_best")
STATUS_PATH = pathlib.Path("/content/g3_train_status.json")


def write_status(info: dict):
    STATUS_PATH.write_text(json.dumps(info, ensure_ascii=False, indent=2), encoding="utf-8")


def edit_dist(a: str, b: str) -> int:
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


def build_prompt(mode: int, inp: str) -> str:
    return f"<start_of_turn>user\n[BN{mode}] {inp}<end_of_turn>\n<start_of_turn>model\n"


class Gemma3PairDataset(Dataset):
    def __init__(self, jsonl_path: pathlib.Path, tok, max_len: int = 256):
        self.samples = []
        eot_id = tok.convert_tokens_to_ids("<end_of_turn>")
        assert eot_id is not None and eot_id >= 0, "Missing <end_of_turn> token id"
        t0 = time.time()
        skipped = 0
        with open(jsonl_path, "r", encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                r = json.loads(line)
                prompt = build_prompt(int(r["mode"]), r["input"])
                p_ids = tok.encode(prompt, add_special_tokens=True)
                t_ids = tok.encode(r["target"], add_special_tokens=False) + [eot_id]
                if len(p_ids) + len(t_ids) > max_len or not t_ids:
                    skipped += 1
                    continue
                self.samples.append((p_ids, t_ids))
        print(f"Loaded {jsonl_path.name}: n={len(self.samples)} skipped={skipped} in {time.time()-t0:.1f}s", flush=True)

    def __len__(self):
        return len(self.samples)

    def __getitem__(self, idx):
        return self.samples[idx]


def make_collate_fn(pad_id: int):
    def collate(batch):
        max_l = max(len(p) + len(t) for p, t in batch)
        # Pad to multiple of 8 for Tensor Core efficiency
        max_l = ((max_l + 7) // 8) * 8
        bs = len(batch)
        input_ids = torch.full((bs, max_l), pad_id, dtype=torch.long)
        attention_mask = torch.zeros((bs, max_l), dtype=torch.long)
        labels = torch.full((bs, max_l), -100, dtype=torch.long)
        for i, (p, t) in enumerate(batch):
            seq = p + t
            L = len(seq)
            input_ids[i, :L] = torch.tensor(seq, dtype=torch.long)
            attention_mask[i, :L] = 1
            labels[i, len(p):L] = torch.tensor(t, dtype=torch.long)
        return input_ids, attention_mask, labels
    return collate


class BucketBatchSampler:
    """Length-grouped mini-batches with per-epoch randomization for 3x faster training."""
    def __init__(self, dataset: Gemma3PairDataset, batch_size: int, seed: int = 42):
        self.lengths = [len(p) + len(t) for p, t in dataset.samples]
        self.batch_size = batch_size
        self.seed = seed
        self.epoch = 0

    def set_epoch(self, ep: int):
        self.epoch = ep

    def __iter__(self):
        rng = random.Random(self.seed + self.epoch * 997)
        indices = list(range(len(self.lengths)))
        rng.shuffle(indices)
        # Sort within mega-batches of 64 * batch_size
        mega = self.batch_size * 64
        batches = []
        for i in range(0, len(indices), mega):
            chunk = indices[i:i + mega]
            chunk.sort(key=lambda idx: self.lengths[idx])
            for j in range(0, len(chunk), self.batch_size):
                batches.append(chunk[j:j + self.batch_size])
        rng.shuffle(batches)
        yield from batches

    def __len__(self):
        return math.ceil(len(self.lengths) / self.batch_size)


def masked_lm_loss(model, shift_hidden, shift_labels, label_smoothing: float = 0.0, chunk_size: int = 1024):
    """Checkpointed chunked masked lm_head cross-entropy over valid target tokens only (caps peak VRAM <12 GiB at bs=64)."""
    valid_mask = shift_labels != -100
    h_val = shift_hidden[valid_mask]
    y_val = shift_labels[valid_mask]
    n_valid = y_val.numel()
    if n_valid == 0:
        return h_val.sum() * 0.0, 0
    cap = getattr(model.config, "final_logit_softcapping", None)

    def _chunk_ce(h_c, y_c):
        logits = model.lm_head(h_c)
        if cap is not None:
            logits = torch.tanh(logits / cap) * cap
        return F.cross_entropy(logits.float(), y_c, label_smoothing=label_smoothing, reduction="sum")

    loss_sum = None
    use_ckpt = torch.is_grad_enabled() and h_val.requires_grad
    for i in range(0, n_valid, chunk_size):
        h_c = h_val[i:i + chunk_size]
        y_c = y_val[i:i + chunk_size]
        if use_ckpt:
            part = torch.utils.checkpoint.checkpoint(_chunk_ce, h_c, y_c, use_reentrant=False)
        else:
            part = _chunk_ce(h_c, y_c)
        loss_sum = part if loss_sum is None else (loss_sum + part)
    return loss_sum / float(n_valid), n_valid


def save_best_with_tokenizer(model, tok, best_dir: pathlib.Path):
    from huggingface_hub import snapshot_download
    if best_dir.exists():
        shutil.rmtree(best_dir)
    model.config.use_cache = True
    model.save_pretrained(best_dir, safe_serialization=True)
    tok.save_pretrained(best_dir)
    model.config.use_cache = False
    # Unconditionally restore base Gemma-3 config & tokenizer metadata files so
    # transformers 5.x save_pretrained() never strips <start_of_turn>/<end_of_turn>
    # special-token flags or moves rope_theta/rope_local_base_freq out of top-level
    # config.json (which breaks llama.cpp convert_hf_to_gguf.py token parity).
    base_dir = pathlib.Path(
        snapshot_download(
            MODEL_ID,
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


@torch.no_grad()
def evaluate(model, val_loader, val_raw_sub, tok, device: str):
    model.eval()
    tot_loss = 0.0
    tot_tok = 0
    for input_ids, attention_mask, labels in val_loader:
        input_ids = input_ids.to(device, non_blocking=True)
        attention_mask = attention_mask.to(device, non_blocking=True)
        labels = labels.to(device, non_blocking=True)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16):
            hidden = model.model(input_ids=input_ids, attention_mask=attention_mask).last_hidden_state
            mean_loss, n_valid = masked_lm_loss(model, hidden[:, :-1, :], labels[:, 1:], label_smoothing=0.0)
            if n_valid > 0:
                tot_loss += mean_loss.item() * n_valid
                tot_tok += n_valid
    val_loss = tot_loss / max(1, tot_tok)

    # Greedy generation on stratified val subset (batched with left padding)
    eot_id = tok.convert_tokens_to_ids("<end_of_turn>")
    eos_ids = [x for x in (eot_id, tok.eos_token_id) if x is not None and x >= 0]
    orig_side = tok.padding_side
    tok.padding_side = "left"
    exact = 0
    cer_err = 0
    cer_den = 0
    bs = 64
    for i in range(0, len(val_raw_sub), bs):
        chunk = val_raw_sub[i:i + bs]
        prompts = [build_prompt(m, s) for m, s, _ in chunk]
        enc = tok(prompts, return_tensors="pt", padding=True, truncation=True, max_length=224).to(device)
        prompt_len = enc["input_ids"].shape[1]
        with torch.amp.autocast("cuda", dtype=torch.bfloat16):
            gen = model.generate(
                **enc,
                max_new_tokens=160,
                do_sample=False,
                eos_token_id=eos_ids,
                pad_token_id=tok.pad_token_id,
            )
        for j, (_, _, tgt) in enumerate(chunk):
            pred = tok.decode(gen[j][prompt_len:], skip_special_tokens=True).strip()
            pred_n = " ".join(pred.split())
            tgt_n = " ".join(tgt.split())
            if pred_n == tgt_n:
                exact += 1
            cer_err += edit_dist(pred_n, tgt_n)
            cer_den += max(1, len(tgt_n))
    tok.padding_side = orig_side
    model.train()
    val_em = 100.0 * exact / max(1, len(val_raw_sub))
    val_cer = 100.0 * cer_err / max(1, cer_den)
    return val_loss, val_em, val_cer


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--epochs", type=int, default=3)
    ap.add_argument("--micro-bs", type=int, default=64)
    ap.add_argument("--eff-bs", type=int, default=256)
    ap.add_argument("--lr", type=float, default=1.2e-4)
    ap.add_argument("--eval-every", type=int, default=500)
    ap.add_argument("--label-smoothing", type=float, default=0.0)
    args = ap.parse_args()

    device = "cuda"
    assert torch.cuda.is_bf16_supported(), "Requires BF16 GPU (A100/L4/H100)"
    torch.backends.cuda.matmul.allow_tf32 = True
    torch.backends.cudnn.allow_tf32 = True

    tok = AutoTokenizer.from_pretrained(MODEL_ID)
    if tok.pad_token_id is None:
        tok.pad_token_id = tok.eos_token_id

    train_ds = Gemma3PairDataset(DATA_DIR / "train.jsonl", tok, max_len=256)
    val_ds = Gemma3PairDataset(DATA_DIR / "val.jsonl", tok, max_len=256)

    # Build stratified 600-item val subset across Modes 0, 1, 2
    by_mode = collections.defaultdict(list)
    with open(DATA_DIR / "val.jsonl", "r", encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            r = json.loads(line)
            by_mode[int(r["mode"])].append((int(r["mode"]), r["input"], r["target"]))
    rng = random.Random(42)
    val_raw_sub = []
    for m, cap in ((0, 240), (1, 240), (2, 120)):
        lst = by_mode[m]
        rng.shuffle(lst)
        val_raw_sub.extend(lst[:cap])
    print(f"Stratified val_sub={len(val_raw_sub)} (m0={len(by_mode[0])}, m1={len(by_mode[1])}, m2={len(by_mode[2])})", flush=True)

    collate = make_collate_fn(tok.pad_token_id)
    sampler = BucketBatchSampler(train_ds, args.micro_bs, seed=42)
    train_loader = DataLoader(train_ds, batch_sampler=sampler, collate_fn=collate, num_workers=4, pin_memory=True)
    val_loader = DataLoader(val_ds, batch_size=64, shuffle=False, collate_fn=collate, num_workers=2, pin_memory=True)

    print(f"Loading {MODEL_ID} in FP32 master weights (amp_bf16)...", flush=True)
    model = AutoModelForCausalLM.from_pretrained(
        MODEL_ID,
        dtype=torch.float32,
        attn_implementation="sdpa",
    ).to(device)
    model.config.use_cache = False
    model.train()

    grad_accum = max(1, args.eff_bs // args.micro_bs)
    steps_per_epoch = math.ceil(len(train_loader) / grad_accum)
    total_steps = steps_per_epoch * args.epochs
    warmup_steps = max(50, int(total_steps * 0.05))
    print(
        f"Training config: train_n={len(train_ds)} micro_bs={args.micro_bs} grad_accum={grad_accum} "
        f"eff_bs={args.micro_bs * grad_accum} epochs={args.epochs} total_opt_steps={total_steps} lr={args.lr}",
        flush=True,
    )

    no_decay = ("bias", "norm", "Norm")
    param_groups = [
        {"params": [p for n, p in model.named_parameters() if p.requires_grad and not any(nd in n for nd in no_decay)], "weight_decay": 0.01},
        {"params": [p for n, p in model.named_parameters() if p.requires_grad and any(nd in n for nd in no_decay)], "weight_decay": 0.0},
    ]
    opt = torch.optim.AdamW(param_groups, lr=args.lr, betas=(0.9, 0.95), eps=1e-8, fused=True)

    def lr_lambda(step: int) -> float:
        if step < warmup_steps:
            return float(step + 1) / float(warmup_steps)
        prog = float(step - warmup_steps) / float(max(1, total_steps - warmup_steps))
        return 0.05 + 0.95 * 0.5 * (1.0 + math.cos(math.pi * min(1.0, prog)))

    sched = torch.optim.lr_scheduler.LambdaLR(opt, lr_lambda)

    if BEST_DIR.exists():
        shutil.rmtree(BEST_DIR)

    t_start = time.time()
    opt_step = 0
    best_cer = 999.0
    best_em = 0.0
    seen_ex = 0
    running_loss = 0.0
    running_cnt = 0

    for ep in range(1, args.epochs + 1):
        sampler.set_epoch(ep)
        opt.zero_grad(set_to_none=True)
        accum_i = 0
        for input_ids, attention_mask, labels in train_loader:
            input_ids = input_ids.to(device, non_blocking=True)
            attention_mask = attention_mask.to(device, non_blocking=True)
            labels = labels.to(device, non_blocking=True)

            with torch.amp.autocast("cuda", dtype=torch.bfloat16):
                hidden = model.model(input_ids=input_ids, attention_mask=attention_mask).last_hidden_state
                mean_loss, _ = masked_lm_loss(model, hidden[:, :-1, :], labels[:, 1:], label_smoothing=args.label_smoothing)
                loss = mean_loss / grad_accum

            loss.backward()
            running_loss += loss.item() * grad_accum
            running_cnt += 1
            seen_ex += input_ids.size(0)
            accum_i += 1

            if accum_i >= grad_accum:
                torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                opt.step()
                sched.step()
                opt.zero_grad(set_to_none=True)
                accum_i = 0
                opt_step += 1

                if opt_step in (10, 50) or opt_step % 100 == 0:
                    elapsed = time.time() - t_start
                    ex_s = seen_ex / max(1e-3, elapsed)
                    rem_min = ((total_steps - opt_step) * (args.micro_bs * grad_accum) / max(1.0, ex_s)) / 60.0
                    avg_l = running_loss / max(1, running_cnt)
                    running_loss = 0.0
                    running_cnt = 0
                    cur_lr = sched.get_last_lr()[0]
                    print(
                        f"ep={ep}/{args.epochs} step={opt_step}/{total_steps} loss={avg_l:.4f} "
                        f"lr={cur_lr:.2e} ex/s={ex_s:.1f} eta={rem_min:.1f}m",
                        flush=True,
                    )
                    write_status({
                        "state": "training",
                        "epoch": ep,
                        "opt_step": opt_step,
                        "total_opt_steps": total_steps,
                        "train_loss": round(avg_l, 4),
                        "lr": cur_lr,
                        "ex_per_sec": round(ex_s, 1),
                        "eta_min": round(rem_min, 1),
                        "best_val_cer": round(best_cer, 3),
                        "best_val_em": round(best_em, 2),
                        "elapsed_min": round(elapsed / 60.0, 1),
                    })

                if opt_step % args.eval_every == 0:
                    v_loss, v_em, v_cer = evaluate(model, val_loader, val_raw_sub, tok, device)
                    improved = (v_cer < best_cer) or (abs(v_cer - best_cer) < 0.02 and v_em > best_em)
                    print(
                        f"[VAL step={opt_step}] val_loss={v_loss:.4f} val_EM={v_em:.2f}% val_CER={v_cer:.3f}% improved={improved}",
                        flush=True,
                    )
                    if improved:
                        best_cer = v_cer
                        best_em = v_em
                        save_best_with_tokenizer(model, tok, BEST_DIR)

        if accum_i > 0:
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            sched.step()
            opt.zero_grad(set_to_none=True)
            opt_step += 1

    v_loss, v_em, v_cer = evaluate(model, val_loader, val_raw_sub, tok, device)
    improved = (v_cer < best_cer) or (abs(v_cer - best_cer) < 0.02 and v_em > best_em)
    if improved or not BEST_DIR.exists():
        best_cer = v_cer
        best_em = v_em
        save_best_with_tokenizer(model, tok, BEST_DIR)
    elapsed_min = round((time.time() - t_start) / 60.0, 1)
    print(
        f"[FINAL] val_loss={v_loss:.4f} val_EM={v_em:.2f}% val_CER={v_cer:.3f}% "
        f"best_CER={best_cer:.3f}% best_EM={best_em:.2f}% elapsed={elapsed_min}m",
        flush=True,
    )
    write_status({
        "state": "TRAIN_DONE",
        "opt_step": opt_step,
        "total_opt_steps": total_steps,
        "val_loss": round(v_loss, 4),
        "val_em": round(v_em, 2),
        "val_cer": round(v_cer, 3),
        "best_val_cer": round(best_cer, 3),
        "best_val_em": round(best_em, 2),
        "elapsed_min": elapsed_min,
    })


if __name__ == "__main__":
    main()
