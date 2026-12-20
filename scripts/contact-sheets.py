#!/usr/bin/env python3
"""エミュレータの画面写真を縮小して一覧（コンタクトシート）にまとめ、記録に base64 で書き出す。

成果物（artifact）を取りに行けない環境でも、ジョブの記録から画面を確かめられるようにするため。
使い方: contact-sheets.py <写真のフォルダ> <出力フォルダ>
"""
import base64
import os
import sys
from collections import defaultdict

from PIL import Image, ImageDraw

src, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
groups = defaultdict(list)
for name in sorted(os.listdir(src)):
    if name.endswith(".png"):
        groups[name.rsplit("-", 1)[0] if name[-6:-4].isdigit() else name[:-4]].append(name)

THUMB_W = 300
for key, names in groups.items():
    for part in range(0, len(names), 8):
        chunk = names[part:part + 8]
        thumbs = []
        for n in chunk:
            im = Image.open(os.path.join(src, n)).convert("RGB")
            im = im.resize((THUMB_W, int(im.height * THUMB_W / im.width)))
            ImageDraw.Draw(im).text((4, 4), n, fill=(255, 0, 255))
            thumbs.append(im)
        cols = 4
        rows = (len(thumbs) + cols - 1) // cols
        h = max(t.height for t in thumbs)
        sheet = Image.new("RGB", (cols * THUMB_W, rows * h), (128, 128, 128))
        for i, t in enumerate(thumbs):
            sheet.paste(t, ((i % cols) * THUMB_W, (i // cols) * h))
        path = os.path.join(out, f"{key}-{part // 8}.jpg")
        sheet.save(path, quality=72)
        data = base64.b64encode(open(path, "rb").read()).decode()
        print(f"=====SHEET {os.path.basename(path)} {len(data)}")
        for i in range(0, len(data), 8000):
            print(f"=====B64 {data[i:i + 8000]}")
        print(f"=====END {os.path.basename(path)}")
