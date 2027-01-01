"""The judge, frame by frame, as FilmPulse.kt does it. Numbers in dB, frames of 20 ms."""
import math
AHEAD=20; PAST=200
class Pulse:
    # weights: see fit.py
    K=dict(loud=1.0,onset=0.15,sb=0.25,sm=0.10,rough=3.0,bias=-12.0,stay=-1.0,minloud=1.0)
    def __init__(s,**k): s.k={**s.K,**k}; s.normal=-22.0; s.seen=0; s.reset()
    def reset(s): s.L=[];s.B=[];s.M=[];s.T=[];s.E=[];s.on=False;s.len=0;s.tired=False;s.events=[] if not hasattr(s,"events") else s.events
    def feed(s,t,low,bass,mid):
        if s.T and not 0.005<t-s.T[-1]<0.1: s.reset()
        for a,x in((s.T,t),(s.L,low),(s.B,bass),(s.M,mid)): a.append(x)
        if mid>-50:
            r=0.06 if s.seen<3000 else 0.012
            s.normal+= r*0.9 if mid>s.normal else -r*0.1; s.seen+=1
        n=len(s.L)
        if n>=3: s.E.append(10*math.log10((10**(s.L[-3]/10)+10**(s.L[-2]/10)+10**(s.L[-1]/10))/3+1e-12)) # of frame n-2
        else: s.E.append(-120.0) if n==1 else None
        i=n-2-AHEAD
        if i>=1: 
            r=s.judge(i)
            if n>PAST+AHEAD+60:
                for a in(s.L,s.B,s.M,s.T,s.E): del a[:40]
            return r
    def measure(s,i):
        w=s.E[i:i+AHEAD]; hold=sorted(w)[6]
        j=range(i,i+AHEAD); back=sorted(s.E[max(0,i-PAST):max(1,i-5)]); bg=back[len(back)//2] if len(back)>=10 else -60.0
        mean=lambda f: sum(f(x) for x in j)/AHEAD
        return dict(loud=hold-s.normal,onset=min(25,hold-bg),sb=max(-10,min(10,mean(lambda x:s.L[x]-s.B[x]))),sm=max(-10,min(15,mean(lambda x:s.L[x]-s.M[x]))),top=max(w)-s.normal,rough=min(3.5,mean(lambda x:min(10,abs(s.L[x]-(s.L[x-1]+s.L[x+1])/2)))),hold=hold)
    def score(s,m): k=s.k; return k["loud"]*min(12,m["loud"])+k["onset"]*m["onset"]+k["sb"]*m["sb"]+k["sm"]*m["sm"]+k["rough"]*m["rough"]+k["bias"]
    def judge(s,i):
        hold=sorted(s.E[i:i+AHEAD])[6]; loud=hold-s.normal; e=s.E[i]
        if not s.on:
            if s.tired:
                if loud<s.k["stay"]: s.tired=False
                return 0.0
            if loud<=s.k["minloud"]: return 0.0
            m=s.measure(i)
            if s.score(m)<=0: return 0.0
            s.on=True; s.len=0; s.events.append([s.T[i],s.T[i],m,e-s.normal])
        else:
            s.len+=1
            if loud<s.k["stay"]: s.on=False; return 0.0
            if s.len>750: s.on=False; s.tired=True; return 0.0
            s.events[-1][1]=s.T[i]; s.events[-1][3]=max(s.events[-1][3],e-s.normal)
        return max(0.0,min(1.0,(e-s.normal-1)/17))*(1 if s.len<200 else max(0.35,1-(s.len-200)/400*0.65))
def run(n,**k):
    import numpy as np
    from feat import feats
    f=feats(f"films/{n}.opus"); p=Pulse(**k); low=10*np.log10(10**(np.maximum(f[:,0],-120)/10)+10**(np.maximum(f[:,3],-120)/10)+1e-12)
    out=[p.feed(i*0.02,float(l),float(max(b,-120)),float(max(m,-120))) for i,(l,b,m) in enumerate(zip(low,f[:,1],f[:,2]))]
    return p,out
if __name__=="__main__":
    import sys,time
    for n in sys.argv[1:]:
        t=time.time(); p,o=run(n); on=sum(1 for x in o if x); print(n,len(p.events),"events, shaking %.0f s of %.0f (%.1f s to compute)"%(on*.02,len(o)*.02,time.time()-t))
        for a,b,m,e in p.events: print("  %d:%04.1f %4.1fs peak+%.0f top %.0f loud %.0f onset %.0f sb %.0f sm %.0f rough %.1f"%(a//60,a%60,b-a,e,m["top"],m["loud"],m["onset"],m["sb"],m["sm"],m["rough"]))
