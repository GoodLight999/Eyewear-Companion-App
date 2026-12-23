from eval import *
import pickle
pr=pickle.load(open('/tmp/gender/cv_campp_1.pkl','rb'))
E={c:emb_matrix('campp',c)[0] for c in CONDS}
HZ={c:[r[c]['hz'] for _,r in res] for c in CONDS}
bys=collections.defaultdict(list)
for i,s in enumerate(spk): bys[s].append(i)
spks=list(bys)
rng=np.random.default_rng(1)
def conv(nseg=12):
    corpus=rng.choice(['crema','amnist'])
    pool=[s for s in spks if corp[bys[s][0]]==corpus]
    a,b=rng.choice(pool,2,replace=False)
    channel=rng.choice(['clean','bt','quiet'],p=[0.4,0.4,0.2])
    seq=[]; cur=rng.choice([a,b])
    while len(seq)<nseg:
        for _ in range(rng.integers(1,4)):
            dur=rng.choice(['clean','short1','short06'],p=[0.5,0.3,0.2])
            c=channel if dur=='clean' else dur  # 長い発話は通り道の条件、短い発話は短さの条件
            seq.append((rng.choice(bys[cur]),c))
        cur=b if cur==a else a
    return seq[:nseg]
convs=[conv() for _ in range(3000)]
def run(strategy, **kw):
    ok=0;n=0; okm=0;nm=0; okf=0;nf=0
    for seq in convs:
        cur=None; prev=None
        for i,c in seq:
            g=strategy(i,c,cur,prev,**kw); prev=(i,c)
            if g is not None: cur=g
            out = cur if cur is not None else 1  # 決まらなければ端末の既定（女性の声が多い）
            n+=1; ok+=out==y[i]
            if y[i]==0: nm+=1; okm+=out==0
            else: nf+=1; okf+=out==1
    return f'正解 {ok/n*100:5.1f}%（男性の発話 {okm/nm*100:5.1f}%・女性の発話 {okf/nf*100:5.1f}%）'
def s_now(i,c,cur,prev):
    hz=HZ[c][i]
    if hz is None: return None
    if hz<=155: return 0
    if hz>=170: return 1
    return None
def s_emb(i,c,cur,prev,lo=0.5,hi=0.5):
    p=pr[c][i]
    if np.isnan(p): return None
    if p>=hi: return 1
    if p<lo: return 0
    return None
def s_smooth(i,c,cur,prev,lo=0.5,hi=0.5,tau=0.5):
    p=pr[c][i]
    if np.isnan(p): return None
    if prev is not None and not np.isnan(pr[prev[1]][prev[0]]) and float(E[c][i]@E[prev[1]][prev[0]])>=tau:
        l=np.log(p/(1-p))+np.log(pr[prev[1]][prev[0]]/(1-pr[prev[1]][prev[0]])); p=1/(1+np.exp(-l/1.0))
    if p>=hi: return 1
    if p<lo: return 0
    return None
print('いまの方法（高さ 155/170、決まらなければ前を引き継ぐ）', run(s_now))
print('新: 毎回 0.5 で決める', run(s_emb))
for lo,hi in [(0.4,0.6),(0.3,0.7),(0.2,0.8),(0.1,0.9)]:
    print(f'新: 自信が {lo}〜{hi} のときは前を引き継ぐ', run(s_emb,lo=lo,hi=hi))
for tau in (0.4,0.5,0.6):
    for lo,hi in [(0.5,0.5),(0.3,0.7)]:
        print(f'新: 直前と似ていれば（{tau}以上）合わせて判断、{lo}〜{hi}は引き継ぐ', run(s_smooth,lo=lo,hi=hi,tau=tau))
