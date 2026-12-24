from eval import *
def feat(model,c,with_pitch):
    X,ok=emb_matrix(model,c)
    if not with_pitch: return X,ok
    hz=np.array([pitch_med(r[c]['f30']) or np.nan for _,r in res],dtype=float)
    has=~np.isnan(hz)
    lp=np.where(has,(np.log(np.where(has,hz,165))-np.log(165))*4,0.0)
    return np.hstack([X,lp[:,None],has[:,None].astype(float)]),ok
def cv(model, with_pitch, conds_train=('clean','short1','bt','quiet'), C=1.0):
    gkf=GroupKFold(5); idx=np.arange(len(y))
    F={c:feat(model,c,with_pitch) for c in CONDS}
    probs={c:np.full(len(y),np.nan) for c in CONDS}
    for tr,te in gkf.split(idx,groups=spk):
        trm=np.zeros(len(y),bool); trm[tr]=True; tem=~trm
        Xtr=np.concatenate([F[c][0][trm&F[c][1]] for c in conds_train]); ytr=np.concatenate([y[trm&F[c][1]] for c in conds_train])
        clf=LogisticRegression(C=C,max_iter=3000,class_weight='balanced').fit(Xtr,ytr)
        for c in CONDS:
            m=tem&F[c][1]; probs[c][m]=clf.predict_proba(F[c][0][m])[:,1]
    return probs
for model in ['campp','eres2net']:
    for wp in (False,True):
        pr=cv(model,wp)
        for c in CONDS:
            for corpus in ['crema','amnist']:
                pred=[None if np.isnan(v) else int(v>=0.5) for v in pr[c]]
                print(f'両方で学習 {model}{"+高さ" if wp else ""}', c, corpus, report('',pred,corp==corpus))
        import pickle; pickle.dump(pr,open(f'/tmp/gender/cv_{model}_{int(wp)}.pkl','wb'))
