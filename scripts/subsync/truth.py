"""Which of the films' own subtitles are right, by the teacher's opinion on the whole film: python3 truth.py data -> truth.json"""
import glob,json,os,sys,numpy as np; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import align
out=[]
for p in sorted(glob.glob(sys.argv[1]+'/*.npz')):
    D=np.load(p); name=os.path.basename(p)[:-4]; v=D['sv'].astype(float); k=len(v)//3
    for l,c in json.loads(str(D['cues'])).items():
        if len(c)<40: continue
        c=align.merge(c); f=align.align(align.Heard(v,0),c); off=[]
        # The same in each third of the film, or it was made for another cut.
        for i in range(3): a=align.align(align.Heard(v[i*k:(i+1)*k],i*k/50),c); t=(i+.5)*k/50; off.append((t-f.shift)/f.rate*a.rate+a.shift-t)
        ok=f.score>.3 and f.lead>.03 and max(map(abs,off))<.35; out+=[[name,l,f.shift,f.rate]] if ok else []
        print(f'{name:30s} {l:12s} {len(c):5d} lines: {f.shift:+6.2f} s, speed {f.rate:.4f}, match {f.score:.2f}, thirds {[round(x,2) for x in off]}{"" if ok else "  NOT USED"}',flush=True)
json.dump(out,open('truth.json','w')); print(len(out),'usable in',len({x[0] for x in out}),'films')
