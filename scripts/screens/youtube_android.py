#!/usr/bin/env python3
"""Bench only: follows real YouTube channels in the Android apps and looks at the player. Uses android.py's helpers."""
import importlib.util, json, pathlib, re, sys, time, uuid
src = (pathlib.Path(__file__).parent / "android.py").read_text().split("OUT.mkdir(parents=True")[0]
g = {"__file__": str(pathlib.Path(__file__).parent / "android.py"), "__name__": "tour"}
exec(compile(src, "android.py", "exec"), g)
globals().update({k: v for k, v in g.items() if not k.startswith("__")})
import base64, subprocess
NASA, AJ = "UCLA_DiR1FfKNvjuUpBHmylQ", "UCfiwzLy-8yKzIbsmZTzxDgw"

def records(token): return [r for r in api("GET", "/api/sync?since=0", None, token)["records"] if r["collection"] == "youtube"]

def login(name):
    device = {"id": str(uuid.uuid4()), "name": name, "platform": "web", "model": "", "appVersion": ""}
    return api("POST", "/api/auth/login", {"username": "sample", "password": "sample-password", "device": device})["token"]

def texts(): return [t for n in nodes() for t in (n.get("text"), n.get("content-desc")) if t]
def web(): return [n.get("text") for n in nodes() if "webkit" in (n.get("class") or "") or n.get("package", "").endswith("webview")]
def typed(text): adb("shell", "input", "text", "'" + text.replace("&", "\\&") + "'"); time.sleep(1)
def js_log(): 
    log = adb("logcat", "-d", "-s", "chromium:*", "cr_*:*", check=False).decode(errors="replace").splitlines()
    print("WEB LOG", *log[-15:], sep="\n  ")

def phone(id, token):
    install("mobile", id); start("1080x2280", 420, False)
    tap("Live TV", wait=5)
    n = find("YouTube")
    for _ in range(4):
        if n is not None: break
        adb("shell", "input", "swipe", "900", "640", "200", "640"); time.sleep(1); n = find("YouTube")
    shoot("phone-1-live"); tap("YouTube", wait=2); shoot("phone-2-empty")
    tap("Follow a channel", wait=2)
    tap("Link, @name or channel ID", wait=1); typed("https://www.youtube.com/@NASA"); key("BACK", wait=1); tap("Follow", wait=4); shoot("phone-3-name")
    expect(find("YouTube tells apps which", exact=False) is not None, "phone: a name without a key is explained")
    tap("Close", wait=1); tap("Follow a channel", wait=2); tap("Link, @name or channel ID", wait=1)
    typed("https://www.youtube.com/channel/" + NASA); key("BACK", wait=1); tap("Follow", wait=5); shoot("phone-4-followed")
    expect(find("NASA") is not None, "phone: the followed channel shows with YouTube's name")
    time.sleep(6); got = records(token); print("SYNC", got)
    expect(any(r["id"] == "default|" + NASA and not r["deleted"] for r in got), "phone: the follow reached the sync server")
    now = int(time.time() * 1000)
    api("POST", "/api/sync", {"records": [{"collection": "youtube", "id": "default|" + AJ, "data": {"profile": "default", "id": AJ, "name": "Al Jazeera"}, "deleted": False, "updatedAt": now}]}, token)
    time.sleep(5); shoot("phone-5-synced")
    expect(find("الجزيرة", exact=False) is not None or find("Al Jazeera", exact=False) is not None, "phone: a channel followed elsewhere arrives")
    tap("NASA", wait=14); shoot("phone-6-channel"); js_log()
    rows = [t for t in texts()]; print("PAGE", rows[:40])
    w = [center(n) for n in nodes() if "android.webkit.WebView" == n.get("class")]
    adb("shell", "input", "tap", "540", "1300"); time.sleep(12); shoot("phone-7-playing"); print("PAGE", texts()[:40])
    tap("Live streams", wait=8); shoot("phone-8-live"); print("PAGE", texts()[:40])
    adb("shell", "settings", "put", "system", "user_rotation", "1"); time.sleep(4); shoot("phone-9-turned")
    adb("shell", "settings", "put", "system", "user_rotation", "0"); time.sleep(3)
    tap("Unfollow", wait=6); got = records(token)
    expect(any(r["id"] == "default|" + NASA and r["deleted"] for r in got), "phone: unfollowing reached the sync server")
    key("BACK", wait=3); shoot("phone-10-back"); expect(find("NASA") is None, "phone: gone from the list")

def tv(id, token):
    now = int(time.time() * 1000)
    api("POST", "/api/sync", {"records": [{"collection": "youtube", "id": "default|" + i, "data": {"profile": "default", "id": i, "name": n}, "deleted": False, "updatedAt": now} for i, n in ((NASA, "NASA"), (AJ, "Al Jazeera"))]}, token)
    install("tv", id); start("1920x1080", 320, True)
    menu = ("Home", "Search", "Live TV", "Settings")
    go("DPAD_LEFT", *menu); go("DPAD_UP", "Search"); go("DPAD_DOWN", "Live TV"); key("DPAD_CENTER", wait=6)
    if (focused() or "").startswith(menu): key("DPAD_RIGHT")
    go("DPAD_LEFT", "All Channels", "Filter", "News", "Movies"); go("DPAD_UP", "Filter"); go("DPAD_DOWN", "YouTube"); key("DPAD_CENTER", wait=4); shoot("tv-1-group")
    key("DPAD_RIGHT", wait=1); shoot("tv-2-row"); expect("NASA" in (focused() or ""), "tv: the remote reaches the synced channel")
    key("DPAD_CENTER", wait=14); shoot("tv-3-channel"); print("PAGE", texts()[:40]); js_log()
    key("DPAD_DOWN", wait=1); shoot("tv-4-second")
    key("DPAD_CENTER", wait=14); shoot("tv-5-full")
    key("DPAD_CENTER", wait=2); shoot("tv-6-paused"); key("DPAD_CENTER", wait=2)
    key("DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", wait=1); time.sleep(3); shoot("tv-7-skipped")
    key("DPAD_UP", wait=2); shoot("tv-8-buttons"); key("DPAD_DOWN", wait=1); shoot("tv-8b-buttons"); key("DPAD_DOWN", wait=1); shoot("tv-8c-buttons")
    key("BACK", wait=2); shoot("tv-9-left-buttons")
    key("BACK", wait=2); shoot("tv-10-small"); print("PAGE", texts()[:40])
    key("DPAD_UP", "DPAD_UP", "DPAD_UP", wait=1); print("on", focused()); go("DPAD_RIGHT", "Live streams"); key("DPAD_CENTER", wait=8); shoot("tv-11-live")
    key("DPAD_DOWN", "DPAD_CENTER", wait=1); time.sleep(12); shoot("tv-12-live-full")
    adb("shell", "input", "keyevent", "KEYCODE_HOME"); time.sleep(4)
    audio = adb("shell", "dumpsys", "audio", check=False).decode(errors="replace")
    print("AUDIO", *[l.strip() for l in audio.splitlines() if "state:started" in l and "package" not in l][:6], sep="\n  ")
    adb("shell", "am", "start", "-n", f"{PKG}/com.mohamedt.streamforge.MainActivity"); time.sleep(3)
    shoot("tv-13-returned")

OUT.mkdir(parents=True, exist_ok=True)
id = playlist(); token = login("Checker"); failed = False
for run in [{"phone": phone, "tv": tv}[a] for a in sys.argv[1:]]:
    for last in (False, True):
        try:
            del wrong[:]
            run(id, token); failed = failed or bool(wrong); break
        except Exception as e:
            failed = failed or last; print("FAILED", run.__name__, repr(e), getattr(e, "stderr", b""))
for png in sorted(OUT.glob("*.png")):
    jpg = png.with_suffix(".jpg")
    subprocess.run(["convert", str(png), "-resize", "1000x1000>", "-quality", "75", str(jpg)], check=True)
    data = base64.b64encode(jpg.read_bytes()).decode()
    for i in range(0, len(data), 3000): print(f"@@{png.stem} {data[i:i + 3000]}")
sys.exit(failed)
