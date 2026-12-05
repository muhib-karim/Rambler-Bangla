#!/usr/bin/env python3
"""Step 1 on fast cloud GPU (A100/L4):
1. Build host llama.cpp (llama-quantize + rambler_g3_cli)
2. Convert & quantize unsloth/gemma-3-270m-it -> Q4_K_M & Q4_0 (and check sizes)
3. Verify 100% HF <-> llama.cpp tokenizer parity on Bangla + Mixed + English + Sentinels
4. Cross-compile universal arm64-v8a (-march=armv8-a) rambler_g3_cli_arm64 via Android NDK r27c
5. Stage 25 MiB chunks for instant local phone speed/RAM verification
"""
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import sys
import time

WORK = pathlib.Path("/content")
OUT = WORK / "g3_step1"
OUT.mkdir(parents=True, exist_ok=True)


def run(cmd: str, cwd=None, check: bool = True) -> str:
    print(f"+ {cmd}", flush=True)
    proc = subprocess.Popen(
        cmd, shell=True, cwd=cwd,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, errors="replace", bufsize=1,
    )
    lines = []
    for line in proc.stdout:
        print(line, end="", flush=True)
        lines.append(line)
    rc = proc.wait()
    if check and rc != 0:
        raise RuntimeError(f"Command failed ({rc}): {cmd}")
    return "".join(lines)


def sha256_file(p: pathlib.Path) -> str:
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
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


def main():
    t0 = time.time()
    print("=== 0. GPU & CPU INFO ===", flush=True)
    run("nvidia-smi --query-gpu=name,memory.total,compute_cap --format=csv,noheader")
    run("nproc && free -h")

    print("=== 1. Install deps & clone/build host llama.cpp ===", flush=True)
    run("pip install -q --upgrade gguf sentencepiece protobuf accelerate datasets soundfile librosa")
    llama_dir = WORK / "llama.cpp"
    if not llama_dir.is_dir():
        run("git clone --depth 1 https://github.com/ggml-org/llama.cpp /content/llama.cpp")
    run("git -C /content/llama.cpp log -1 --oneline")

    host_build = llama_dir / "build-host"
    if not (host_build / "bin/llama-quantize").is_file():
        run(
            "cmake -S /content/llama.cpp -B /content/llama.cpp/build-host "
            "-DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DLLAMA_CURL=OFF -DGGML_NATIVE=ON"
        )
        run("cmake --build /content/llama.cpp/build-host --target llama-quantize -j$(nproc)")

    host_proj = WORK / "g3_host_proj"
    host_proj.mkdir(parents=True, exist_ok=True)
    shutil.copy2("/content/rambler_g3_cli.cpp", host_proj / "rambler_g3_cli.cpp")
    (host_proj / "CMakeLists.txt").write_text("""cmake_minimum_required(VERSION 3.16)
project(rambler_g3_cli LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
add_subdirectory(/content/llama.cpp llama_build EXCLUDE_FROM_ALL)
add_executable(rambler_g3_cli rambler_g3_cli.cpp)
target_link_libraries(rambler_g3_cli PRIVATE llama)
""", encoding="utf-8")
    run(f"cmake -S {host_proj} -B {host_proj}/build -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DLLAMA_CURL=OFF")
    run(f"cmake --build {host_proj}/build --target rambler_g3_cli -j$(nproc)")

    print("=== 2. Download & Convert unsloth/gemma-3-270m-it -> GGUF ===", flush=True)
    from huggingface_hub import snapshot_download
    g3_dir = snapshot_download("unsloth/gemma-3-270m-it")
    f16_gguf = OUT / "gemma3-270m-f16.gguf"
    q4km_gguf = OUT / "gemma3-270m-q4km.gguf"
    q4_0_gguf = OUT / "gemma3-270m-q4_0.gguf"
    q4km_emb4_gguf = OUT / "gemma3-270m-q4km-embq4k.gguf"

    run(f"python3 /content/llama.cpp/convert_hf_to_gguf.py {g3_dir} --outfile {f16_gguf} --outtype f16")
    qbin = str(host_build / "bin/llama-quantize")
    run(f"{qbin} {f16_gguf} {q4km_gguf} Q4_K_M")
    run(f"{qbin} --token-embedding-type q4_k --output-tensor-type q4_k {f16_gguf} {q4km_emb4_gguf} Q4_K_M", check=False)
    run(f"{qbin} {f16_gguf} {q4_0_gguf} Q4_0", check=False)
    run(f"ls -lh {OUT}/*.gguf")
    if f16_gguf.exists():
        f16_gguf.unlink()

    print("=== 3. Verify 100% HF <-> llama.cpp Tokenizer Parity ===", flush=True)
    from transformers import AutoTokenizer
    tok = AutoTokenizer.from_pretrained("unsloth/gemma-3-270m-it")
    test_cases = [
        {"id": f"p{i}", "mode": i % 3, "input": s}
        for i, s in enumerate([
            "পৌষ মাজ, ফাল্গুন মাজ, চৈত্র মাজ।",
            "তোমার নাম কী? আমার শার্ট ইস্তিরি করে দিতে পারবে?",
            "তুমি grocery list টা WhatsApp এ পাঠিয়ে দাও।",
            "আমার CV টা update করতে হবে, PDF করে পাঠাও।",
            "So the last one was mixed. To mixed বললাম। To choitro mas, eta na এসে English-এ আসলো ken?",
            "Why isn't there like a foolproof method?",
            "হোয়াই ইজন্ট দেয়ার লাইক আ ফুলপ্রুফ মেথড?",
            "র\u200c্যাবের গাড়িতে করে ‘এককাট্টা শ্রেণি’ মা’র বয়সী একজন।",
            "link-টা __P0__-এ পাঠিয়ে দাও এবং __P1__ check করো।",
            "আজকে ২৫ মিনিট পর ৫০০ টাকা পাঠাব। 100% ঠিক আছে!",
        ])
    ]
    in_p = OUT / "parity_in.jsonl"
    out_p = OUT / "parity_out.jsonl"
    in_p.write_text("\n".join(json.dumps(x, ensure_ascii=False) for x in test_cases) + "\n", encoding="utf-8")
    run(f"{host_proj}/build/rambler_g3_cli --parity-check {q4km_gguf} {in_p} {out_p}")
    cpp_rows = {r["id"]: r for r in map(json.loads, out_p.read_text(encoding="utf-8").splitlines()) if r}
    exact = 0
    for c in test_cases:
        prompt = f"<start_of_turn>user\n[BN{c['mode']}] {c['input']}<end_of_turn>\n<start_of_turn>model\n"
        hf_ids = tok.encode(prompt, add_special_tokens=True)
        cpp_ids = cpp_rows[c["id"]]["toks"]
        if hf_ids == cpp_ids:
            exact += 1
        else:
            print(f"  MISMATCH {c['id']}: hf={hf_ids[:15]} cpp={cpp_ids[:15]}", flush=True)
    print(f"PARITY_EXACT={exact}/{len(test_cases)}", flush=True)

    print("=== 4. Cross-compile UNIVERSAL arm64-v8a (-march=armv8-a) CLI via Android NDK r27c ===", flush=True)
    ndk_dir = WORK / "android-ndk-r27c"
    if not (ndk_dir / "build/cmake/android.toolchain.cmake").is_file():
        ndk_zip = WORK / "android-ndk-r27c-linux.zip"
        if not ndk_zip.is_file():
            run("curl -fL --retry 2 -o /content/android-ndk-r27c-linux.zip https://dl.google.com/android/repository/android-ndk-r27c-linux.zip")
        run("unzip -q -n /content/android-ndk-r27c-linux.zip -d /content")
        if ndk_zip.exists():
            ndk_zip.unlink()

    arm_proj = WORK / "g3_arm64_proj"
    arm_proj.mkdir(parents=True, exist_ok=True)
    shutil.copy2("/content/rambler_g3_cli.cpp", arm_proj / "rambler_g3_cli.cpp")
    (arm_proj / "CMakeLists.txt").write_text("""cmake_minimum_required(VERSION 3.16)
project(rambler_g3_cli LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
add_subdirectory(/content/llama.cpp llama_build EXCLUDE_FROM_ALL)
add_executable(rambler_g3_cli rambler_g3_cli.cpp)
target_link_libraries(rambler_g3_cli PRIVATE llama)
if(ANDROID)
  target_link_libraries(rambler_g3_cli PRIVATE log)
endif()
""", encoding="utf-8")

    # Universal arm64-v8a baseline (-march=armv8-a) so ZERO SIGILL crashes on ANY 64-bit Android phone!
    run(
        f"cmake -S {arm_proj} -B {arm_proj}/build-arm64 "
        f"-DCMAKE_TOOLCHAIN_FILE=/content/android-ndk-r27c/build/cmake/android.toolchain.cmake "
        f"-DANDROID_ABI=arm64-v8a "
        f"-DANDROID_PLATFORM=android-29 "
        f"-DANDROID_STL=c++_static "
        f"-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON "
        f"-DCMAKE_BUILD_TYPE=Release "
        f"-DBUILD_SHARED_LIBS=OFF "
        f"-DLLAMA_CURL=OFF "
        f"-DGGML_OPENMP=OFF "
        f"-DGGML_LLAMAFILE=OFF "
        f"-DGGML_NATIVE=OFF "
        f"-DGGML_CPU_KLEIDIAI=OFF "
        f'-DCMAKE_C_FLAGS="-march=armv8-a" '
        f'-DCMAKE_CXX_FLAGS="-march=armv8-a"'
    )
    run(f"cmake --build {arm_proj}/build-arm64 --target rambler_g3_cli -j$(nproc)")
    arm_bin = OUT / "rambler_g3_cli_arm64"
    shutil.copy2(arm_proj / "build-arm64/rambler_g3_cli", arm_bin)
    run(f"/content/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip -s {arm_bin}")
    run(f"file {arm_bin} && ls -lh {arm_bin}")

    # Pick smallest working Q4 model to stage for phone speed check
    bench_gguf = q4km_emb4_gguf if q4km_emb4_gguf.is_file() else q4km_gguf
    manifest = {
        "parity_exact": f"{exact}/{len(test_cases)}",
        "sizes_bytes": {p.name: p.stat().st_size for p in sorted(OUT.glob("*.gguf"))},
        "arm_bin": {"filename": arm_bin.name, "size": arm_bin.stat().st_size, "sha256": sha256_file(arm_bin)},
        "bench_model": {"filename": bench_gguf.name, "size": bench_gguf.stat().st_size, "sha256": sha256_file(bench_gguf)},
        "bench_parts": split_chunks(bench_gguf, OUT / "bench_parts", chunk_mb=25),
        "elapsed_sec": round(time.time() - t0, 1),
    }
    (OUT / "step1_manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print("STEP1_MANIFEST=" + json.dumps(manifest, indent=2), flush=True)
    print("STEP1_COMPLETE", flush=True)


if __name__ == "__main__":
    main()
