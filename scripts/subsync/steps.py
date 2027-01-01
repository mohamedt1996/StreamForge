# As in the apps: pieces of 20 s come one after the other, and after each one the question is whether it's clear enough.
# Prints how soon and how well for many limits. python3 steps.py data voice.npz truth.json
import glob,json,os,re,sys,time,numpy as np; from multiprocessing import Pool
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import align
title=lambda n:re.sub(r'\W|_','',re.sub(r'_(\d|ipod)$','',n)).lower()
FPS=50; D={os.path.basename(p)[:-4]:np.load(p) for p in sorted(glob.glob(sys.argv[1]+'/*.npz'))}; V=np.load(sys.argv[2]); V={k:1/(1+np.exp(-np.clip(V[k].astype(float),-20,20))) for k in V.files}
subs={(n,l):(align.merge(json.loads(str(D[n]['cues']))[l]),d,r) for n,l,d,r in json.load(open(sys.argv[3]))}
keys=list(subs); films=sorted({n for n,_ in keys}); print('films',films)
if os.environ.get('HELD'): films=[n for n in films if n in json.load(open('net.json'))['held']]; print('only films the detector never heard:',films); STEPS=range(2,16)
def one(k):
    g=np.random.default_rng(1000+k); n=films[k%len(films)]; mine=[x for x in keys if x[0]==n]; key=mine[g.integers(len(mine))]; c,d,r=subs[key]; end=len(V[n])/FPS
    a=g.uniform(0,max(1,end*.95-300)) if g.random()<.7 else g.uniform(0,min(600,end*.5)); sh=0 if g.random()<.2 else g.uniform(-30,30); pal=g.random()<.2; r2=[25/23.976,23.976/25][g.integers(2)] if pal else 1; wrong=g.random()<.35
    if wrong:
        o=[x for x in keys if title(x[0])!=title(n)]; c=subs[o[g.integers(len(o))]][0]; cc=c+g.uniform(-60,60)
    else: cc=(c*r+d-sh)/r2
    out=[]
    for s in STEPS:
        L=s*20; w=V[n][int(a*FPS):int((a+L)*FPS)]
        if len(w)<L*FPS-5: break
        mid=a+L/2; dd,rr,sc,s2,s0=align.align(align.Heard(w,np.ones(len(w),bool),a),cc); out.append((k,films.index(n),wrong,pal,sh,L,9 if wrong else (mid-dd)/rr-(mid-sh)/r2,sc,sc-s2,rr!=1))
    return out
if __name__=='__main__':
    t=time.time()
    with Pool(4) as p: R=np.array([x for o in p.imap_unordered(one,range(int(os.environ.get('TRIES',1200))),8) for x in o],float)
    R=R[np.lexsort((R[:,5],R[:,0]))]; np.save('steps.npy',R); print(len(R),'looks',round(time.time()-t),'s'); ids=np.unique(R[:,0]); tries=[R[R[:,0]==i] for i in ids]; T=sum(x[0,2]==0 for x in tries); W=len(tries)-T
    def rule(f,name,show=False):
        good=bad=lied=0; when=[]; errs=[]; where={}
        for x in tries:
            q=np.where(f(x))[0]
            if len(q)==0: continue
            y=x[q[0]]
            if y[2]: lied+=1
            elif abs(y[6])<.6: good+=1; when.append(y[5]); errs.append(y[6])
            else: bad+=1
            if show and (y[2] or abs(y[6])>=.6): print('   ',films[int(y[1])],'wrong subtitle' if y[2] else 'right subtitle',[round(float(v),2) for v in y[4:]])
        if not when: print(f'{name:44s} found nothing'); return
        print(f'{name:44s} found {good/T*100:5.1f}%, misplaced {bad/T*100:5.2f}%, another film\'s taken {lied/W*100:5.2f}%; after {np.median(when):.0f} s (9 in 10 within {np.percentile(when,90):.0f} s), {np.mean(np.array(when)<=60)*100:.0f}% by 60 s; off by {np.median(errs):+.2f} s, 9 in 10 within {np.percentile(np.abs(errs),90):.2f} s',flush=True)
    for m in (40,60,80):
        for a in (.15,.2,.25,.3):
            for b in (.06,.08,.1,.12,.15): rule(lambda x:(x[:,5]>=m)&(x[:,7]>=a)&(x[:,8]>=b),f'{m} s, score {a}, lead {b}')
    # the noise of a score falls with the root of the time heard
    for a in (1.5,2,2.5,3):
        for b in (.8,1,1.2,1.5): rule(lambda x:(x[:,7]>=np.maximum(.12,a/np.sqrt(x[:,5])))&(x[:,8]>=np.maximum(.05,b/np.sqrt(x[:,5]))),f'by time: score {a}/root, lead {b}/root')
    # twice the same answer
    def twice(a,b):
        def f(x):
            e=(x[:,7]>=a)&(x[:,8]>=b); p=np.r_[False,e[:-1]&(np.abs(np.diff(x[:,6]))<.4)]; return e&p if not x[0,2] else e&np.r_[False,e[:-1]]
        return f
    for a in (.15,.2,.25): 
        for b in (.05,.07,.09): rule(twice(a,b),f'twice, score {a}, lead {b}')
    rule(lambda x:(x[:,5]>=60)&(x[:,7]>=.2)&(x[:,8]>=.1),'in detail: 60 s, .2, .1',True)
    for i,n in enumerate(films):
        q=R[(R[:,1]==i)&(R[:,2]==0)&(R[:,5]==120)]
        if len(q): print(f'{n:40s} after 120 s: score {np.median(q[:,7]):.2f}, lead {np.median(q[:,8]):.2f}, right {np.mean(np.abs(q[:,6])<.6)*100:3.0f}%, off by {np.median(q[:,6][np.abs(q[:,6])<.6]):+.2f} s')
