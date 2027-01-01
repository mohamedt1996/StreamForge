# Shifts real subtitles on purpose and checks whether they're brought back.
import glob,json,os,sys,numpy as np; sys.path.insert(0,os.path.dirname(__file__)); import align
g=np.random.default_rng(5); FPS=50
D={os.path.basename(p)[:-4]:np.load(p) for p in sorted(glob.glob(sys.argv[1]+'/*.npz'))}; V=np.load(sys.argv[2]); sig=lambda x:1/(1+np.exp(-np.clip(x,-20,20)))
tr={'reference':lambda n:D[n]['sv'].astype(float),'small':lambda n:sig(V[n].astype(float)),'small logit':lambda n:np.clip(V[n].astype(float),-4,4),'loudness':lambda n:D[n]['lm'].astype(float)[:,4:14].mean(1)}
subs={}
for n in D:
    for l,c in json.loads(str(D[n]['cues'])).items():
        if len(c)<40: continue
        v=tr['reference'](n); d,r,s,s2,s0=align.align(v,np.ones(len(v),bool),0,c,reach=90); ok=s>.35 and s-s2>.1
        print(f'{n:40s} {l:12s} {len(c):5d} lines: whole film {d:+6.2f} s rate {r:.4f} score {s:.2f} next {s2:.2f} {"" if ok else "  NOT USED"}')
        if ok: subs[n,l]=(c,d,r)
print(len(subs),'usable'); json.dump([[n,l,d,r] for (n,l),(c,d,r) in subs.items()],open('truth.json','w'))
