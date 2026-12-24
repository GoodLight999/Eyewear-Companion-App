import sys, numpy as np, sherpa_onnx, time, librosa, scipy.signal as ss
from multiprocessing import Pool
from load import *
import yin
MODELS={'campp':'3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx','eres2net':'3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx','wespeaker':'wespeaker_en_voxceleb_resnet34_LM.onnx','titanet':'nemo_en_titanet_small.onnx'}
ext={}
def init():
    for k,f in MODELS.items():
        cfg=sherpa_onnx.SpeakerEmbeddingExtractorConfig(model='/tmp/gender/models/'+f, num_threads=1)
        ext[k]=sherpa_onnx.SpeakerEmbeddingExtractor(cfg)
rng=np.random.default_rng(0)
def cond(x, c):
    if c=='clean': return x
    if c in ('short1','short06'):
        y,_=librosa.effects.trim(x, top_db=30)
        return y[:int(16000*(1.0 if c=='short1' else 0.6))]
    if c=='bt':
        y=librosa.resample(librosa.resample(x,orig_sr=16000,target_sr=8000),orig_sr=8000,target_sr=16000)
        b,a=ss.butter(4,300/8000,'high'); return ss.lfilter(b,a,y).astype(np.float32)
    if c=='quiet':
        y=x*0.1; p=np.mean(y**2); n=np.random.default_rng(len(x)).normal(0,np.sqrt(p/10**(15/10)),len(y))
        return (y+n).astype(np.float32)
def emb(k,x):
    e=ext[k]; s=e.create_stream(); s.accept_waveform(16000,x); s.input_finished()
    if not e.is_ready(s): return None
    return np.array(e.compute(s),dtype=np.float32)
def work(d):
    x0=read16(d['path']); out={}
    for c in ['clean','short1','short06','bt','quiet']:
        x=cond(x0,c)
        r={'hz':yin.median_hz(x), 'dur':len(x)/16000, 'f15':yin.frames_f0(x,th=0.15,cap=0), 'f30':yin.frames_f0(x,th=0.30,cap=0)}
        for k in MODELS: r[k]=emb(k,x)
        out[c]=r
    return d, out
if __name__=='__main__':
    data=crema()+amnist()
    t=time.time()
    with Pool(4, initializer=init) as p:
        res=p.map(work, data, chunksize=8)
    import pickle; pickle.dump(res, open('/tmp/gender/feats.pkl','wb'))
    print('done', len(res), time.time()-t)
