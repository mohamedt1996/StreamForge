# Teaches a very small network to hear voices through music, from the reference detector's opinion on these films.
import glob,json,re,sys,numpy as np,torch,torch.nn as nn,torch.nn.functional as F,base64,time,os
torch.manual_seed(1); g=np.random.default_rng(1); torch.set_num_threads(4)
D={os.path.basename(p)[:-4]:np.load(p) for p in sorted(glob.glob(sys.argv[1]+'/*.npz'))}
data={k:(d['lm'].astype(np.float32),d['sv'].astype(np.float32)) for k,d in D.items()}
# Films it never hears while it learns; copies of one film stay together.
title=lambda n:re.sub(r'\W|_','',re.sub(r'_(\d|ipod)$','',n)).lower()
names=sorted(data); own=('sintel','tears','cosmos'); titles=sorted({title(n) for n in names}-set(own)); held=[n for n in names if title(n) in own or titles.index(title(n))%3==int(os.environ.get('FOLD',1))]
trainn=[n for n in names if n not in held]; print('train',len(trainn),'held out',held)
quiet=[]
for n in trainn:
    lm,sv=data[n]; q=np.where(np.convolve(sv>.15,np.ones(150),'same')==0)[0]
    if len(q)>1500: quiet.append((lm,q))
CH=int(os.environ.get('CH',24)); DIL=[1,2,4,8]
class Net(nn.Module):
    def __init__(s):
        super().__init__(); s.c=nn.ModuleList([nn.Conv1d(20 if i==0 else CH,CH,5,dilation=d,padding=2*d) for i,d in enumerate(DIL)]); s.o=nn.Conv1d(CH,1,1)
    def forward(s,x):
        for c in s.c: x=F.relu(c(x))
        return s.o(x)[:,0]
def norm(x): return (x-x.mean(-1,keepdims=True))/3
def batch(b=24,T=1500):
    X=[];Y=[]
    for _ in range(b):
        lm,sv=data[trainn[g.integers(len(trainn))]]; a=g.integers(0,len(lm)-T); x=lm[a:a+T].copy(); y=sv[a:a+T]
        if g.random()<.6 and quiet:
            q,idx=quiet[g.integers(len(quiet))]; c=min(max(0,idx[g.integers(len(idx))]-T//2),len(q)-T); n=q[c:c+T]
            # only where the other film is without voices
            gain=g.uniform(-6,3); lv=lambda z: np.percentile(z.mean(1),80); n=n+lv(x)-lv(n)+gain
            w=np.isin(np.arange(c,c+T),idx); n=np.where(w[:,None],n,-16.); x=np.logaddexp(x,n)
        x=x+np.interp(np.arange(20),[0,7,13,19],g.normal(0,1.5,4)); x=np.logaddexp(x,g.uniform(-16,-9)); X.append(x.T); Y.append(y)
    return torch.tensor(norm(np.stack(X)),dtype=torch.float32),torch.tensor(np.stack(Y),dtype=torch.float32)
net=Net(); steps=int(os.environ.get('STEPS',2500)); opt=torch.optim.AdamW(net.parameters(),3e-3,weight_decay=1e-4); sch=torch.optim.lr_scheduler.OneCycleLR(opt,6e-3,steps); t=time.time(); run=0
for i in range(steps):
    x,y=batch(); l=F.binary_cross_entropy_with_logits(net(x),y); opt.zero_grad(); l.backward(); opt.step(); sch.step(); run+=l.item()
    if i%250==249: print(i+1,round(run/250,4),round(time.time()-t),'s',flush=True); run=0
def auc(s,y):
    o=np.argsort(s); r=np.empty(len(s)); r[o]=np.arange(len(s)); p=y>.5; return (r[p].mean()-(p.sum()-1)/2)/max(1,(~p).sum())
# 8 bit per weight, one scale per layer; what the apps hold
blob=b''; scales=[]; q=Net()
with torch.no_grad():
    for c,d in zip([*net.c,net.o],[*q.c,q.o]):
        for a,b in((c.weight,d.weight),(c.bias,d.bias)):
            s=a.abs().max().item()/127 or 1e-9; w=torch.round(a/s).clamp(-127,127); b.copy_(w*s); scales.append(s); blob+=w.numpy().astype(np.int8).tobytes()
out={}
for n in names:
    lm,sv=data[n]; o=[]
    with torch.no_grad():
        for a in range(0,len(lm),1500):
            s=lm[a:a+1500]; s=s if len(s)>=200 else lm[-1500:]; r=q(torch.tensor(norm(s.T[None]),dtype=torch.float32))[0].numpy(); o.append(r[-(len(lm)-a):] if len(lm)-a<200 else r)
    v=np.concatenate(o)[:len(lm)]; out[n]=v.astype(np.float16)
    if n in held: e=lm[:,4:14].mean(1); print(f'{n:42s} agrees with the reference: {auc(v,sv):.3f}, loudness alone {auc(e,sv):.3f}')
np.savez_compressed('voice.npz',**out); json.dump(dict(ch=CH,dil=DIL,scales=scales,blob=base64.b64encode(blob).decode(),held=held),open('net.json','w'))
print('weights',len(blob),'bytes'); print('NET '+open('net.json').read())
