# Shifts real subtitles on purpose and checks whether they're brought back, and that a wrong subtitle is left alone.
import glob,json,os,re,sys,numpy as np; sys.path.insert(0,os.path.dirname(__file__)); import align
title=lambda n:re.sub(r'\W|_','',re.sub(r'_(\d|ipod)$','',n)).lower()
g=np.random.default_rng(5); FPS=50
D={os.path.basename(p)[:-4]:np.load(p) for p in sorted(glob.glob(sys.argv[1]+'/*.npz'))}; V=np.load(sys.argv[2]); sig=lambda x:1/(1+np.exp(-np.clip(x,-20,20)))
tr={'reference':lambda n:D[n]['sv'].astype(float),'small':lambda n:sig(V[n].astype(float)),'small logit':lambda n:np.clip(V[n].astype(float),-4,4),'loudness':lambda n:D[n]['lm'].astype(float)[:,4:14].mean(1)}
T={k:{n:f(n) for n in D} for k,f in tr.items()}
subs={}
for n in D:
    for l,c in json.loads(str(D[n]['cues'])).items():
        if len(c)<40: continue
        c=align.merge(c); v=T['reference'][n]; h=align.Heard(v,np.ones(len(v),bool),0); d,r,s,s2,s0=align.align(h,c,reach=120)
        # the same over the film's thirds: a subtitle for another cut doesn't count
        k=len(v)//3; loc=[]
        for i in range(3):
            w=v[i*k:(i+1)*k]; hh=align.Heard(w,np.ones(len(w),bool),i*k/FPS); a=align.align(hh,c,reach=120); m=(i+.5)*k/FPS; loc.append(m-(m-a[0])/a[1]-(m-(m-d)/r))
        ok=s>.3 and s-s2>.03 and max(map(abs,loc))<.35
        print(f'{n:30s} {l:12s} {len(c):5d} lines: whole film {d:+6.2f} s, rate {r:.4f}, score {s:.2f}, next {s2:.2f}, thirds {[round(x,2) for x in loc]} {"" if ok else "  NOT USED"}',flush=True)
        if ok: subs[n,l]=(c,d,r)
print(len(subs),'usable in',len({n for n,_ in subs}),'films'); json.dump([[n,l,d,r] for (n,l),(c,d,r) in subs.items()],open('truth.json','w'))
keys=list(subs); films=sorted({n for n,_ in keys}); rows=[]
for k in range(int(os.environ.get('TRIES',2500))):
    n=films[g.integers(len(films))]; mine=[x for x in keys if x[0]==n]; key=mine[g.integers(len(mine))]; c,d,r=subs[key]; L=int(g.choice([60,90,120,180,240,300])); end=len(D[n]['sv'])/FPS
    a=g.uniform(0,max(1,end*.93-L)); sh=g.uniform(-30,30); pal=g.random()<.25; r2=[25/23.976,23.976/25][g.integers(2)] if pal else 1
    # the subtitle as it would come: true time t is shown at (t-sh)/r2
    wrong=g.random()<.3
    if wrong:
        o=[x for x in keys if title(x[0])!=title(n)]; c,_,_=subs[o[g.integers(len(o))]]; cc=c+g.uniform(-60,60)
    else: cc=(c*r+d-sh)/r2
    i,j=int(a*FPS),int((a+L)*FPS); mid=a+L/2
    for t in tr:
        w=T[t][n][i:j]; h=align.Heard(w,np.ones(len(w),bool),a); dd,rr,s,s2,s0=align.align(h,cc); want=(mid-sh)/r2
        rows.append((t,L,wrong,pal,0 if wrong else (mid-dd)/rr-want,s,s2))
R=np.array([(list(tr).index(x[0]),*x[1:]) for x in rows],float)
for ti,t in enumerate(tr):
    for L in (60,120,180,300):
        q=R[(R[:,0]==ti)&(R[:,1]==L)]; ok=q[q[:,2]==0]; e=np.abs(ok[:,4]); print(f'{t:12s} {L:4d} s heard: right within 0.3 s {np.mean(e<.3)*100:3.0f}%, within 0.5 s {np.mean(e<.5)*100:3.0f}%, middle {np.median(ok[:,4][e<.5]):+.2f} s, spread {np.std(ok[:,4][e<.5]):.2f} s')
for ti in range(3):
    print(list(tr)[ti]); q=R[R[:,0]==ti]; bad=(q[:,2]==1)|(np.abs(q[:,4])>.6)
    for a in (.15,.2,.25,.3):
        for b in (.04,.06,.08,.1,.13):
            acc=(q[:,5]>=a)&(q[:,5]-q[:,6]>=b); print(f'  score {a} lead {b}: taken '+' '.join(f'{L}s {np.mean(acc[(q[:,2]==0)&(q[:,1]==L)])*100:3.0f}%' for L in (60,90,120,180,240,300))+f' | wrong among taken {np.sum(acc&bad)}/{acc.sum()} | wrong subtitle taken {np.sum(acc&(q[:,2]==1))}/{np.sum(q[:,2]==1)}')
np.save('rows.npy',R)
