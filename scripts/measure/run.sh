#!/usr/bin/env bash
# 端末の代わりに CI の機械で、モデルの読み込み時間・メモリ・処理時間を測る（計測専用、main には入れない）
set -euo pipefail
pip install -q sherpa-onnx==2.0.4 huggingface_hub soundfile numpy psutil
sudo apt-get -qq install -y espeak-ng >/dev/null
M=$HOME/models; mkdir -p $M
python3 - <<'PY'
from huggingface_hub import hf_hub_download
import os
M=os.path.expanduser("~/models")
for f in ["encoder.onnx","encoder.onnx.data","decoder.onnx","decoder.onnx.data","tokens.txt"]:
    hf_hub_download("Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int8", f, local_dir=f"{M}/cohere")
hf_hub_download("pfnet/plamo-3-translate-0.8b-GGUF","plamo-3-translate-0.8b-Q4_0.gguf",local_dir=f"{M}/plamo")
PY
du -sh $M/*
espeak-ng -v en-us -s 160 -w /tmp/s3.wav "Excuse me, where is the station?"
espeak-ng -v en-us -s 160 -w /tmp/s8.wav "Excuse me, could you tell me how to get to the central station from here? I think I am lost and my phone battery is almost dead."
espeak-ng -v en-us -s 160 -w /tmp/s15.wav "We have been working on this project for about three months now, and honestly the hardest part was not the engineering itself but getting everyone to agree on what we were actually trying to build in the first place. Next week we will show the first version to customers."
for w in /tmp/s3.wav /tmp/s8.wav /tmp/s15.wav; do python3 -c "import soundfile as sf;a,s=sf.read('$w');print('$w',len(a)/s,s)"; done
python3 - <<'PY'
import soundfile as sf, numpy as np, scipy.signal as ss
PY
pip install -q scipy
python3 - <<'PY'
import soundfile as sf, numpy as np
from scipy.signal import resample_poly
for n in ["s3","s8","s15"]:
    a,sr=sf.read(f"/tmp/{n}.wav",dtype="float32")
    b=resample_poly(a,16000,sr).astype("float32"); sf.write(f"/tmp/{n}_16k.wav",b,16000)
PY
echo "=== 書き起こし（ディスクから冷えた状態で読み込み）"
sync; echo 3 | sudo tee /proc/sys/vm/drop_caches >/dev/null
python3 scripts/measure/asr.py $M/cohere /tmp/s3_16k.wav /tmp/s8_16k.wav /tmp/s15_16k.wav
echo "=== 書き起こし（2回目、ページキャッシュあり）"
python3 scripts/measure/asr.py $M/cohere /tmp/s3_16k.wav
echo "=== llama.cpp b11960 をビルド"
curl -fsSL https://github.com/ggml-org/llama.cpp/archive/refs/tags/b11960.tar.gz | tar xz -C $HOME
cd $HOME/llama.cpp-b11960
cmake -B build -DCMAKE_BUILD_TYPE=Release -DLLAMA_CURL=OFF -DGGML_NATIVE=ON >/dev/null
cmake --build build -j4 --target llama-bench llama-completion llama-cli 2>&1 | tail -2 || cmake --build build -j4 --target llama-bench llama-cli 2>&1 | tail -2
ls build/bin
G=$M/plamo/plamo-3-translate-0.8b-Q4_0.gguf
echo "=== 翻訳モデルの速さ（llama-bench、4スレッド）"
build/bin/llama-bench -m $G -t 4 -p 64,256 -n 32 -r 3
P='<|plamo:tag|>dataset<|plamo:msg|>translation<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>English<|plamo:msg|>Excuse me, could you tell me how to get to the central station from here? I think I am lost and my phone battery is almost dead.<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>Japanese<|plamo:msg|>'
BIN=build/bin/llama-completion; [ -x $BIN ] || BIN=build/bin/llama-cli
echo "=== 翻訳1件（冷えた状態で読み込み）: $BIN"
sync; echo 3 | sudo tee /proc/sys/vm/drop_caches >/dev/null
/usr/bin/time -v $BIN -m $G -t 4 -c 2048 -n 96 --temp 0 -no-cnv --no-warmup -p "$P" 2>&1 | grep -E "load time|prompt eval time|eval time|total time|Maximum resident|Elapsed|output|駅|すみません" | head -20 || true
echo "=== 翻訳1件（2回目）"
/usr/bin/time -v $BIN -m $G -t 4 -c 2048 -n 96 --temp 0 -no-cnv --no-warmup -p "$P" 2>&1 | grep -E "load time|prompt eval time|eval time|total time|Maximum resident|Elapsed" | head -20 || true
echo "=== 生成結果"
$BIN -m $G -t 4 -c 2048 -n 96 --temp 0 -no-cnv --no-warmup -p "$P" 2>/dev/null | tail -c 600 || true
