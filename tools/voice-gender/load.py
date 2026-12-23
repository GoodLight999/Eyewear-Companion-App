import glob, json, re, os, numpy as np, soundfile as sf, librosa, csv
def crema():
    sex={}
    for r in csv.DictReader(open('/tmp/gender/crema_demo.csv')):
        sex[r['ActorID']]=r['Sex'].strip('"').lower()
    out=[]
    for f in sorted(glob.glob('/tmp/gender/crema/*.wav')):
        a=os.path.basename(f).split('_')[0]
        out.append(dict(path=f, spk='c'+a, gender=sex[a], corpus='crema', emo=os.path.basename(f).split('_')[2]))
    return out
def amnist():
    t=re.sub(r'//.*','',open('/tmp/gender/amn/data/audioMNIST_meta.txt').read()); m=json.loads(t)
    out=[]
    for f in sorted(glob.glob('/tmp/gender/amn/data/*/*.wav')):
        s=f.split('/')[-2]
        out.append(dict(path=f, spk='a'+s, gender=m[s]['gender'], corpus='amnist', emo='NEU'))
    return out
def read16(path):
    x,sr=sf.read(path, dtype='float32')
    if x.ndim>1: x=x.mean(1)
    if sr!=16000: x=librosa.resample(x, orig_sr=sr, target_sr=16000)
    return x.astype(np.float32)
