#!/usr/bin/env python3
"""On an emulator that runs: plays films whose subtitle is shifted on purpose, in the real app, and reads what it does.
Arguments: the debug APK's flavor. The app is patched by the workflow to log each step (tag SUBSYNC)."""
import base64, glob, http.server, os, pathlib, re, subprocess, sys, threading, time
import xml.etree.ElementTree as ET
ROOT=pathlib.Path(os.environ["APP"]); PKG="com.mohamedt.streamforge.debug"; DIR=pathlib.Path("/tmp/films"); flavor=sys.argv[1]
def adb(*a,**k): return subprocess.run(["adb",*a],check=k.pop("check",True),capture_output=True,**k).stdout
sys.path.insert(0,str(pathlib.Path(__file__).parent)); import serve; fetched=serve.start("/tmp/films",8486)
adb("root",check=False); time.sleep(2); adb("wait-for-device"); adb("shell","settings","put","secure","immersive_mode_confirmations","confirmed")
adb("uninstall",PKG,check=False); apk=sorted(glob.glob(str(ROOT/f"android/app/build/outputs/apk/{flavor}/debug/*universal*.apk")))[0]; print(adb("install","-g",apk).decode().strip())
adb("reverse","tcp:8486","tcp:8486"); adb("shell","wm","size","1080x2280" if flavor=="mobile" else "1920x1080"); adb("shell","wm","density","420" if flavor=="mobile" else "320")
def nodes():
    t=adb("exec-out","uiautomator","dump","/dev/tty",check=False).decode(errors="replace"); m=re.search(r"<\?xml.*</hierarchy>",t,re.S)
    return list(ET.fromstring(m[0]).iter("node")) if m else []
def tap(label):
    for _ in range(6):
        for n in nodes():
            if label in (n.get("text"),n.get("content-desc")):
                x0,y0,x1,y1=map(int,re.findall(r"\d+",n.get("bounds"))); adb("shell","input","tap",str((x0+x1)//2),str((y0+y1)//2)); return True
        time.sleep(.5)
def shot(name):
    png=f"/tmp/{name}.png"; open(png,"wb").write(adb("exec-out","screencap","-p")); subprocess.run(["convert",png,"-resize","900x900","-quality","70",f"/tmp/{name}.jpg"],check=False)
    d=base64.b64encode(open(f"/tmp/{name}.jpg","rb").read()).decode()
    for i in range(0,len(d),3000): print("@@"+name,d[i:i+3000])
    print("TEXTS",name,[n.get("text") for n in nodes() if n.get("text")])
def play(film,sub,start,seconds,name):
    adb("logcat","-c"); fetched[0]=0; adb("shell","am","force-stop",PKG)
    adb("shell","am","start","-n",f"{PKG}/com.mohamedt.streamforge.BenchActivity","--es","film",f"http://127.0.0.1:8486/{film}","--es","sub",f"http://127.0.0.1:8486/{sub}","--el","at",str(start*1000))
    t=time.time(); print("==",name,film,sub,"from",start)
    while time.time()-t<seconds:
        time.sleep(5); crash=adb("logcat","-d","-s","AndroidRuntime:E").decode(errors="replace")
        if "FATAL" in crash: print(crash[:6000]); shot(name); sys.exit("the app stopped")
    log=adb("logcat","-d","-s","SUBSYNC:*","AndroidRuntime:E","DEBUG:*").decode(errors="replace")
    for l in log.splitlines():
        if "SUBSYNC" in l or "FATAL" in l or "signal" in l: print("  "+re.sub(r"^\S+ (\S+)\s+\d+\s+\d+ . ",r"\1 ",l)[:260])
    print("  sent to the app:",round(fetched[0]/1e6,1),"MB",flush=True)
for i,(film,sub,start,seconds) in enumerate([("a.mkv","late.srt",60,60),("a.mkv","right.srt",200,50),("a.mkv","pal.srt",120,60),("b.mp4","late.srt",60,50),("c.ts","late.srt",60,50),("a.mkv","wrong.srt",30,60)]):
    play(film,sub,start,seconds*(2 if flavor=="tv" else 1),f"{flavor}-{i}")
    if i in (0,1,5):
        if flavor=="mobile":
            adb("shell","input","tap","1100","500"); time.sleep(1); tap("Subtitles"); time.sleep(1); adb("shell","input","swipe","1900","900","1900","200"); time.sleep(1)
        else:
            adb("shell","input","keyevent","KEYCODE_DPAD_CENTER"); time.sleep(1); tap("Subtitles"); time.sleep(1)
            for _ in range(14): adb("shell","input","keyevent","KEYCODE_DPAD_DOWN")
            time.sleep(1)
        shot(f"{flavor}-{i}")
        if flavor=="tv" and i==0:
            def says(): print("  ",[l.split("SUBSYNC")[1][:110] for l in adb("logcat","-d","-s","SUBSYNC:*").decode().splitlines() if " state " in l][-1:],[n.get("text") for n in nodes() if n.get("text")][-5:])
            def press(what,*keys,wait=4):
                for k in keys: adb("shell","input","keyevent","KEYCODE_DPAD_"+k); time.sleep(.6)
                time.sleep(wait); print("==",what); says()
            press("Undo","CENTER"); press("Line up","CENTER",wait=10); press("0.25 by hand, four times","UP","CENTER","CENTER","CENTER","CENTER"); shot("tv-hand")
            press("Undo","DOWN","CENTER"); press("Line up","CENTER",wait=10); shot("tv-again"); break
