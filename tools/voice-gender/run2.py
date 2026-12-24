from eval import *
import sys
def summarize(name, p, mask, th=0.5):
    pred=[None if np.isnan(v) else int(v>=th) for v in p]
    return report(name, pred, mask)
# 1) CREMA-D の中で話者を5つに分け、別の話者で試す
gkf=GroupKFold(5)
idx_c=np.where(corp=='crema')[0]
for model in MODELS:
    probs={c:np.full(len(y),np.nan) for c in CONDS}
    for tr,te in gkf.split(idx_c,groups=spk[idx_c]):
        trm=np.zeros(len(y),bool); trm[idx_c[tr]]=True
        tem=np.zeros(len(y),bool); tem[idx_c[te]]=True
        out,_=emb_eval(model,trm,tem)
        for c in CONDS: probs[c][tem]=out[c][tem]
    for c in CONDS: print('CREMA内', c, summarize(model, probs[c], corp=='crema'))
# 2) CREMA-D 全員で学び、AudioMNIST（別の録音・別の人）で試す
for model in MODELS:
    out,_=emb_eval(model, corp=='crema', corp=='amnist')
    for c in CONDS: print('CREMA→AMNIST', c, summarize(model, out[c], corp=='amnist'))
