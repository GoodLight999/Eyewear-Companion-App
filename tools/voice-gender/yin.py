# Kotlin の VoicePitch.medianHz をそのまま移したもの（差分関数だけ numpy でまとめて計算）
import numpy as np
from numpy.lib.stride_tricks import sliding_window_view as swv
FRAME_MS=40; HOP_MS=20; MIN_HZ=60; MAX_HZ=400; MAXV=150; MINV=5
def frames_f0(x, rate=16000, th=0.15, cap=MAXV):
    frame=rate*FRAME_MS//1000; hop=rate*HOP_MS//1000
    if len(x)<frame: return []
    tmin=rate//MAX_HZ; tmax=rate//MIN_HZ; w=frame-tmax
    starts=range(0,len(x)-frame+1,hop)
    rms=np.array([np.sqrt(np.mean(x[s:s+frame].astype(np.float64)**2)) for s in starts])
    if len(rms)==0 or rms.max()<0.005: return []
    peak=rms.max(); out=[]
    taus=np.arange(1,tmax+1)
    for s,r in zip(starts,rms):
        if cap and len(out)>=cap: break
        if r<peak/4: continue
        seg=x[s:s+frame].astype(np.float32); a=seg[:w]
        M=swv(seg,w)[1:tmax+1]
        d=np.empty(tmax+1,np.float32); d[1:]=((a-M)**2).sum(1)
        run=np.cumsum(d[1:]); dn=np.ones(tmax+1,np.float32)
        dn[1:]=np.where(run==0,1,d[1:]*taus/np.where(run==0,1,run))
        idx=np.nonzero(dn[tmin:]<th)[0]
        if len(idx)==0: continue
        tau=tmin+idx[0]
        while tau+1<=tmax and dn[tau+1]<dn[tau]: tau+=1
        prev=dn[max(tau-1,1)]; nxt=dn[min(tau+1,tmax)]
        den=prev+nxt-2*dn[tau]; sh=(prev-nxt)/(2*den) if den!=0 else 0
        out.append(rate/(tau+max(-1,min(1,sh))))
    return out
def median_hz(x):
    f=frames_f0(x)
    if len(f)<MINV: return None
    f=sorted(f); return f[len(f)//2]
