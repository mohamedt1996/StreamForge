"""Somebody starts a film somewhere, with a subtitle that is early or late, made for another speed, or of another film. As in the
apps, pieces of 20 s come one after the other. Prints how often, how soon and how well the subtitle is lined up.
python3 steps.py data voice.npz truth.json net.json"""
import glob,json,os,re,sys,numpy as np; from multiprocessing import Pool
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import align
title=lambda n:re.sub(r'\W|_','',re.sub(r'_(\d|ipod)$','',n)).lower()
D={os.path.basename(p)[:-4]:json.loads(str(np.load(p)['cues'])) for p in glob.glob(sys.argv[1]+'/*.npz')}; V=np.load(sys.argv[2]); V={k:1/(1+np.exp(-np.clip(V[k].astype(float),-20,20))) for k in V.files}
subs={(n,l):(align.merge(D[n][l]),d,r) for n,l,d,r in json.load(open(sys.argv[3]))}
# Only films the detector never heard while it learned.
held=json.load(open(sys.argv[4]))['held']; films=sorted({n for n,_ in subs if n in held})
def one(k):
    g=np.random.default_rng(k); n=films[k%len(films)]; own=[x for x in subs if x[0]==n]; c,d,r=subs[own[g.integers(len(own))]]; end=len(V[n])/50
    a=g.uniform(0,max(1,end*.95-600)) if g.random()<.5 else g.uniform(0,min(300,end*.4)); sh=0 if g.random()<.2 else g.uniform(-30,30); r2=[25/23.976,23.976/25][g.integers(2)] if g.random()<.2 else 1; wrong=g.random()<.45
    if wrong: o=[x for x in subs if title(x[0])!=title(n)]; c=subs[o[g.integers(len(o))]][0]+g.uniform(-60,60)
    else: c=(c*r+d-sh)/r2
    for s in range(20,601,20):
        if a+s>end: break
        f=max(a,a+s-300); fit=align.align(align.Heard(V[n][int(f*50):int((a+s)*50)],f),c)
        if align.sure(fit,a+s-f): off=lambda t:(t-sh)/r2*fit.rate+fit.shift-t; return n,wrong,s,off((f+a+s)/2),off(a+s+480)
    return n,wrong,None,0,0
if __name__=='__main__':
    with Pool() as p: R=p.map(one,range(int(os.environ.get('TRIES',1500))),8)
    right=[x for x in R if not x[1]]; good=[x for x in right if x[2] and abs(x[3])<.6 and abs(x[4])<1.2]; bad=[x for x in right if x[2] and x not in good]; w=[x for x in R if x[1]]; t=np.array([x[2] for x in good]); e=np.abs([x[3] for x in good])
    print(f'{len(films)} films the detector never heard: {len(right)} right subtitles, {len(good)/len(right)*100:.1f}% lined up, {len(bad)} put wrong {[round(x[3],2) for x in bad]}; {len(w)} of other films, {sum(x[2] is not None for x in w)} taken')
    print(f'within 0.2 s {np.mean(e<.2)*100:.0f}%, within 0.3 s {np.mean(e<.3)*100:.0f}%; sound needed: half within {np.median(t):.0f} s, 9 in 10 within {np.percentile(t,90):.0f} s')
    for n in films: r=[x for x in right if x[0]==n]; print(f'  {n:30s} {sum(x in good for x in r)} of {len(r)}')
