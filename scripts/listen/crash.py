"""The newest crash reports of the app, in short."""
import glob, json, os
for p in sorted(glob.glob(os.path.expanduser("~/Library/Logs/DiagnosticReports/**/*.ips"), recursive=True), key=os.path.getmtime)[-3:]:
    head, _, body = open(p, errors="replace").read().partition("\n")
    try: d = json.loads(body)
    except ValueError: print("CRASH?", p, head[:200]); continue
    img = [i.get("name", "?") for i in d.get("usedImages", [])]
    line = lambda f: "    %s %s %s" % (img[f["imageIndex"]] if f.get("imageIndex", -1) < len(img) else "?", f.get("symbol", hex(f.get("imageOffset", 0))), ("%s:%s" % (f["sourceFile"], f.get("sourceLine"))) if "sourceFile" in f else "")
    print("CRASH", os.path.basename(p), d.get("procName"), json.dumps(d.get("exception")), json.dumps(d.get("termination")), json.dumps(d.get("asi"))[:900])
    for f in d.get("lastExceptionBacktrace", [])[:18]: print(line(f))
    t = d.get("faultingThread"); print("  thread", t, d["threads"][t].get("queue") if t is not None else "")
    for f in (d["threads"][t]["frames"] if t is not None else [])[:22]: print(line(f))
