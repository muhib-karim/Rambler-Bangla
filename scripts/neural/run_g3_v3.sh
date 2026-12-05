#!/usr/bin/env bash
set -euo pipefail

RC_FILE="/content/g3_v3.rc"
rm -f "$RC_FILE"
trap 'ec=$?; echo "$ec" > "$RC_FILE"; echo "=== V3 PIPELINE EXITED WITH CODE $ec at $(date -u +%Y-%m-%dT%H:%M:%SZ) ===";' EXIT

echo "=== [0/3] Preserving verified arm64-v8a librambler_neural_jni.so ($(date -u +%H:%M:%S)) ==="
if [ -f /content/g3_out/librambler_neural_jni.so ]; then
  cp -f /content/g3_out/librambler_neural_jni.so /content/librambler_neural_jni.so
  cp -f /content/g3_out/librambler_neural_jni.so.sha256 /content/librambler_neural_jni.so.sha256 || true
fi
ls -lh /content/librambler_neural_jni.so

echo "=== [1/3] Building v3 Gemma-3 dataset (fixed -ে bug, strict EN preserve, cer<=0.22 ASR) ($(date -u +%H:%M:%S)) ==="
rm -rf /content/data_g3
python3 -u /content/build_dataset_p2.py \
  --stage assemble \
  --for-gemma3 \
  --no-teacher \
  --target-train 420000 \
  --holdout-in /content/eval_holdout.jsonl

echo "=== Dataset summary ==="
cat /content/data_g3/p2_stats.json

echo "=== [2/3] Fine-tuning Gemma-3-270M-IT v3 on A100 BF16 (lr=4e-5, 2 epochs) ($(date -u +%H:%M:%S)) ==="
python3 -u /content/train_gemma3.py \
  --epochs 2 \
  --micro-bs 64 \
  --eff-bs 256 \
  --lr 4e-5 \
  --eval-every 600

echo "=== [3/3] Exporting GGUFs (embq5_0 / embq8_0 / q8_0), 20/20 parity & 1,516-item holdout gates ($(date -u +%H:%M:%S)) ==="
python3 -u /content/export_and_eval_g3.py
cp -f /content/librambler_neural_jni.so /content/g3_out/librambler_neural_jni.so
cp -f /content/librambler_neural_jni.so.sha256 /content/g3_out/librambler_neural_jni.so.sha256 || true

echo "=== ALL_V3_DONE at $(date -u +%Y-%m-%dT%H:%M:%SZ) ==="
