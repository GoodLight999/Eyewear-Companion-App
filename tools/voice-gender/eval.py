import pickle, numpy as np, collections
from sklearn.linear_model import LogisticRegression
from sklearn.model_selection import GroupKFold
res=pickle.load(open('/tmp/gender/feats.pkl','rb'))
CONDS=['clean','short1','short06','bt','quiet']; MODELS=['campp','eres2net','wespeaker','titanet']
y=np.array([1 if d['gender']=='female' else 0 for d,_ in res]); spk=np.array([d['spk'] for d,_ in res]); corp=np.array([d['corpus'] for d,_ in res])
def pitch_rule(hz, lo=155, hi=170):
    if hz is None: return None
    if hz<=lo: return 0
    if hz>=hi: return 1
    return None
def report(name, pred, mask=None):
    # pred: list of 0/1/None
    m=np.ones(len(y),bool) if mask is None else mask
    p=[pred[i] for i in range(len(y)) if m[i]]; t=y[m]
    dec=[(a,b) for a,b in zip(p,t) if a is not None]
    abst=1-len(dec)/len(p)
    acc=np.mean([a==b for a,b in dec]) if dec else float('nan')
    # 決められないときを女性（既定）に倒したときの正解率
    acc_def=np.mean([(a if a is not None else 1)==b for a,b in zip(p,t)])
    # 男女別の誤り
    em=np.mean([(a if a is not None else 1)!=b for a,b in zip(p,t) if b==0]); ef=np.mean([(a if a is not None else 1)!=b for a,b in zip(p,t) if b==1])
    return f'{name:28s} 決めた中の正解{acc*100:5.1f}% 決められない{abst*100:5.1f}% 全体（決められない→女性）{acc_def*100:5.1f}% 男性の誤り{em*100:5.1f}% 女性の誤り{ef*100:5.1f}%'
def balanced(mask):
    return mask
if __name__=='__main__':
    for c in CONDS:
        print('==',c)
        for corpus in ['crema','amnist']:
            m=corp==corpus
            print(' ',corpus, report('いまの方法 YIN 155/170',[pitch_rule(r[c]['hz']) for _,r in res],m))
            print(' ',corpus, report('pYIN 165 一本',[pitch_rule(r[c]['pyin'],165,165.0001) for _,r in res],m))

def pitch_med(fr, minv=5):
    if fr is None or len(fr)<minv: return None
    return float(np.median(fr))
def emb_matrix(model, c):
    X=[]; ok=[]
    for _,r in res:
        e=r[c][model]
        if e is None: X.append(np.zeros(DIM[model],np.float32)); ok.append(False)
        else: X.append(e/np.linalg.norm(e)); ok.append(True)
    return np.array(X), np.array(ok)
DIM={'campp':192,'eres2net':512,'wespeaker':256,'titanet':192}
def emb_eval(model, train_mask_fn, test_mask, conds_train=('clean','short1','bt','quiet'), C=1.0):
    """train_mask_fn: 発話ごとの学習可否。返り値: 条件ごとの確率（テスト以外は nan）"""
    Xs={c:emb_matrix(model,c) for c in CONDS}
    Xtr=np.concatenate([Xs[c][0][train_mask_fn & Xs[c][1]] for c in conds_train]); ytr=np.concatenate([y[train_mask_fn & Xs[c][1]] for c in conds_train])
    clf=LogisticRegression(C=C,max_iter=2000,class_weight='balanced').fit(Xtr,ytr)
    out={}
    for c in CONDS:
        X,ok=Xs[c]; p=np.full(len(y),np.nan); m=test_mask&ok; p[m]=clf.predict_proba(X[m])[:,1]; out[c]=p
    return out, clf
