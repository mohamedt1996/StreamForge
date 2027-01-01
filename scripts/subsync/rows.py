# As in the apps: pieces of 20 s one after the other, the last 300 s count. Prints every look's numbers, to choose the limits from.
# python3 rows.py data voice.npz truth.json net.json
import base64,glob,json,os,re,sys,time,zlib,numpy as np; from multiprocessing import Pool
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import align
title=lambda n:re.sub(r'\W|_','',re.sub(r'_(\d|ipod)$','',n)).lower()
FPS=50; D={os.path.basename(p)[:-4]:np.load(p) for p in sorted(glob.glob(sys.argv[1]+'/*.npz'))}; V=np.load(sys.argv[2]); V={k:1/(1+np.exp(-np.clip(V[k].astype(float),-20,20))) for k in V.files}
subs={(n,l):(align.merge(json.loads(str(D[n]['cues']))[l]),d,r) for n,l,d,r in json.load(open(sys.argv[3]))}; held=json.load(open(sys.argv[4]))['held']
keys=list(subs); films=sorted({n for n,_ in keys if n in held})
def look(h,cues,reach=60,step=.1):
    d=np.arange(-int(reach/step),int(reach/step)+1)*step; mid=h.t0+h.n/h.fps/2; q=[h.score(cues,r,d) for r in align.RATES]
    i,j=max(((i,int(np.argmax(x))) for i,x in enumerate(q)),key=lambda p:q[p[0]][p[1]]-(0 if p[0]==0 else .02)); best=q[i][j]; here=(mid-d[j])/align.RATES[i]
    far=[x[np.abs((mid-d)/r-here)>1] for x,r in zip(q,align.RATES)]; second=max(x.max(initial=-1) for x in far); f=far[0]; f=f[f>-1]
    w=d[j]+np.arange(-10,11)*.02; x=h.score(cues,align.RATES[i],w); k=int(np.argmax(x)); near=cues[(cues[:,1]>h.t0)&(cues[:,0]<h.t0+h.n/h.fps)]
    return w[k],align.RATES[i],max(best,x[k]),second,f.std() if len(f) else 9,f.mean() if len(f) else 0,len(near),h.sd
def one(k):
    g=np.random.default_rng(5000+k); n=films[k%len(films)]; mine=[x for x in keys if x[0]==n]; key=mine[g.integers(len(mine))]; c,d,r=subs[key]; end=len(V[n])/FPS
    a=g.uniform(0,max(1,end*.95-600)) if g.random()<.7 else g.uniform(0,min(600,end*.4)); sh=0 if g.random()<.2 else g.uniform(-30,30); pal=g.random()<.2; r2=[25/23.976,23.976/25][g.integers(2)] if pal else 1; wrong=g.random()<.4
    if wrong:
        o=[x for x in keys if title(x[0])!=title(n)]; t=sorted({title(x[0]) for x in o}); t=t[g.integers(len(t))]; o=[x for x in o if title(x[0])==t]; c=subs[o[g.integers(len(o))]][0]; cc=c+g.uniform(-60,60)
    else: cc=(c*r+d-sh)/r2
    out=[]
    for s in range(2,31):
        b=a+s*20; f=max(a,b-300); w=V[n][int(f*FPS):int(b*FPS)]
        if b>end: break
        mid=(f+b)/2; dd,rr,sc,s2,sd,mean,cues,vsd=look(align.Heard(w,np.ones(len(w),bool),f),cc); out.append((k,films.index(n),wrong,pal,sh,s*20,9 if wrong else (mid-dd)/rr-(mid-sh)/r2,sc,s2,sd,mean,cues,vsd,rr))
    return out
if __name__=='__main__':
    t=time.time()
    with Pool(4) as p: R=np.array([x for o in p.imap_unordered(one,range(int(os.environ.get('TRIES',900))),4) for x in o],np.float32)
    R=R[np.lexsort((R[:,5],R[:,0]))]; print('FILMS',json.dumps(films)); print('ROWS',R.shape,round(time.time()-t),'s')
    b=base64.b64encode(zlib.compress(R.tobytes(),9)).decode()
    for i in range(0,len(b),4000): print('@@R',b[i:i+4000])
