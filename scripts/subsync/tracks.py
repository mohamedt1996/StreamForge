# What the detector heard in the films it never learned from, and when their subtitles show: numbers only, for choosing limits offline.
import base64,json,os,sys,zlib,numpy as np
V=np.load(sys.argv[2]); held=json.load(open(sys.argv[4]))['held']; T=json.load(open(sys.argv[3])); pack=lambda b: base64.b64encode(zlib.compress(b,9)).decode()
def put(tag,name,s):
    for i in range(0,len(s),8000): print('@@'+tag,name,s[i:i+8000])
for n in sorted({t[0] for t in T if t[0] in held}):
    v=1/(1+np.exp(-np.clip(V[n].astype(float),-20,20))); put('V',n,pack(np.round(v*255).astype(np.uint8).tobytes())); c=json.loads(str(np.load(f'{sys.argv[1]}/{n}.npz')['cues']))
    for m,l,d,r in T:
        if m==n: print('@@T',n,l,d,r); put('C',n+'/'+l,pack(np.array(c[l],np.float32).tobytes()))
