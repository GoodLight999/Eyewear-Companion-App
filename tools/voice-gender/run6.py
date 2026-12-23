from eval import *
import glob, os, feats, pickle
from load import read16
feats.init()
# 全員で学んだ最終の分類器（campp＋高さ）
def feat_row(e, f30):
    hz=pitch_med(f30); has=hz is not None
    lp=(np.log(hz)-np.log(165))*4 if has else 0.0
    return np.concatenate([e/np.linalg.norm(e),[lp,float(has)]])
Xtr=[];ytr=[]
for c in ('clean','short1','bt','quiet'):
    for k,(_,r) in enumerate(res):
        e=r[c]['campp']
        if e is None: continue
        Xtr.append(feat_row(e,r[c]['f30'])); ytr.append(y[k])
clf=LogisticRegression(C=1.0,max_iter=3000,class_weight='balanced').fit(np.array(Xtr),np.array(ytr))
pickle.dump(clf,open('/tmp/gender/final_clf.pkl','wb'))
import yin
ok_now=0;ok_new=0;n=0;und=0
for f in sorted(glob.glob('/tmp/gender/fsdd/*.wav')):
    x=read16(f); e=feats.emb('campp',x)
    hz=yin.median_hz(x); now=pitch_rule(hz)
    und+= now is None
    ok_now+= (now if now is not None else 1)==0
    if e is not None:
        p=clf.predict_proba([feat_row(e,yin.frames_f0(x,th=0.30,cap=0))])[0,1]; ok_new+= p<0.5
    n+=1
print(f'別のデータ（FSDD、男性6人・8kHz・数字の短い発話 {n}件）: いまの方法 {ok_now/n*100:.1f}%（決められない {und/n*100:.0f}%）、新しい方法 {ok_new/n*100:.1f}%')
# 声の高さが重なる人（高めの男性・低めの女性）
med={}
for s in set(spk):
    hs=[pitch_med(res[i][1]['clean']['f30']) for i in np.where(spk==s)[0]]
    hs=[h for h in hs if h]; med[s]=np.median(hs) if hs else None
pr=pickle.load(open('/tmp/gender/cv_campp_1.pkl','rb'))
for label,cond in [('高めの男性（中央値150Hz以上）',lambda s,g: g==0 and med[s] and med[s]>=150),('低めの女性（中央値180Hz以下）',lambda s,g: g==1 and med[s] and med[s]<=180)]:
    sel=[s for s in set(spk) if cond(s, y[np.where(spk==s)[0][0]])]
    m=np.isin(spk,sel)
    for c in ('clean','short1','bt'):
        now=[pitch_rule(r[c]['hz']) for _,r in res]
        new=[None if np.isnan(v) else int(v>=0.5) for v in pr[c]]
        print(label, f'{len(sel)}人', c, 'いま', report('',now,m).split('全体')[1][:30], '/ 新', report('',new,m).split('全体')[1][:30])
