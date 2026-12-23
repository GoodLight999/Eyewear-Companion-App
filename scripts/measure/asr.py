# 書き起こし（Cohere Transcribe 2 Nano）の読み込み時間・メモリ・処理時間を測る。CI の計測専用。
import os, sys, time, json, subprocess
import numpy as np, soundfile as sf, psutil, sherpa_onnx

d = sys.argv[1]
wavs = sys.argv[2:]
proc = psutil.Process()
def rss(): return proc.memory_info().rss / 1e6
out = {"rss_before_mb": rss()}
t = time.time()
rec = sherpa_onnx.OfflineRecognizer.from_cohere_transcribe(
    encoder=f"{d}/encoder.onnx", decoder=f"{d}/decoder.onnx", tokens=f"{d}/tokens.txt",
    num_threads=2, language="en", use_punct=True, use_itn=True)
out["load_s"] = time.time() - t
out["rss_after_load_mb"] = rss()
res = []
for w in wavs:
    a, sr = sf.read(w, dtype="float32")
    if a.ndim > 1: a = a[:, 0]
    for rep in range(2):
        s = rec.create_stream(); s.accept_waveform(sr, a)
        t = time.time(); rec.decode_stream(s); dt = time.time() - t
        res.append({"wav": os.path.basename(w), "audio_s": len(a) / sr, "rep": rep, "decode_s": dt, "text": s.result.text[:80]})
out["decode"] = res
out["rss_after_decode_mb"] = rss()
del rec
import gc; gc.collect()
out["rss_after_release_mb"] = rss()
print(json.dumps(out, ensure_ascii=False, indent=1))
