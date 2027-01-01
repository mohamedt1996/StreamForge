"""Pictures of a film around given moments, to look at what was found: 4 in a row, half a second apart."""
import base64,json,subprocess,sys,urllib.request,urllib.parse
spec=json.load(open("scripts/shakebench/sheets.json"))[sys.argv[1]]
def get(u): return urllib.request.urlopen(urllib.request.Request(u,headers={"User-Agent":"filmbench"}),timeout=60).read()
src=spec["src"]
if not src.startswith("http"):
    files=json.loads(get("https://archive.org/metadata/"+src))["files"]
    ok=[(int(f.get("size",0)),f["name"]) for f in files if f["name"].lower().rsplit(".",1)[-1] in("mp4","m4v","mkv","avi","ogv","mpg","mpeg","mov","webm")]
    fit=[x for x in ok if x[0]<1_600_000_000] or ok
    src="https://archive.org/download/%s/%s"%(src,urllib.parse.quote(max(fit)[1]))
print("using",src); subprocess.run(["curl","-sSLf","--retry","3","-o","film",src],check=True)
tiles=[]
for k,t in enumerate(spec["at"]):
    f="t%04d.jpg"%k
    subprocess.run(["ffmpeg","-v","error","-y","-ss","%.2f"%max(0,t-0.3),"-i","film","-frames:v","1","-vf","fps=2,scale=150:-2,setsar=1,tile=4x1,drawtext=text='%d %d\\:%04.1f':fontsize=13:fontcolor=yellow:box=1:boxcolor=black:x=2:y=2"%(k,t//60,t%60),f])
    tiles.append(f)
n=0
for i in range(0,len(tiles),24):
    part=tiles[i:i+24]; open("l.txt","w").write("".join("file '%s'\nduration 1\n"%p for p in part))
    subprocess.run(["ffmpeg","-v","error","-y","-f","concat","-i","l.txt","-vf","scale=600:84:force_original_aspect_ratio=decrease,pad=600:84,tile=2x12","-frames:v","1","-q:v","6","s%02d.jpg"%n],check=True)
    b=open("s%02d.jpg"%n,"rb").read(); print("@@sheet%02d %d"%(n,len(b))); s=base64.b64encode(b).decode(); [print("@"+s[j:j+4000]) for j in range(0,len(s),4000)]; print("@@end"); n+=1
