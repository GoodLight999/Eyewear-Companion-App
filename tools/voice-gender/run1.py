from eval import *
print('### 高さだけの方法（発話1つずつ）')
for c in CONDS:
    for corpus in ['crema','amnist']:
        m=corp==corpus
        print(c, corpus, report('いま YIN0.15 155/170',[pitch_rule(r[c]['hz']) for _,r in res],m))
        for T in (160,165,170):
            print(c, corpus, report(f'YIN0.30 中央値 {T}一本',[pitch_rule(pitch_med(r[c]['f30']),T,T+1e-3) for _,r in res],m))
