# A plain file server with ranges, at 40 Mbit/s for each connection, that counts what it sends.
import http.server,pathlib,re,sys,threading,time
fetched=[0]; DIR=None
class H(http.server.BaseHTTPRequestHandler):
    protocol_version="HTTP/1.1"
    def log_message(s,*a): pass
    def do_GET(s):
        p=DIR/s.path.split("/")[-1].split("?")[0]
        if not p.exists(): s.send_response(404); s.send_header("Content-Length","0"); s.end_headers(); return
        n=p.stat().st_size; r=re.match(r"bytes=(\d+)-(\d*)",s.headers.get("Range") or ""); a=int(r[1]) if r else 0; b=int(r[2]) if r and r[2] else n-1
        s.send_response(206 if r else 200); s.send_header("Accept-Ranges","bytes"); s.send_header("Content-Length",str(b-a+1))
        if r: s.send_header("Content-Range",f"bytes {a}-{b}/{n}")
        s.end_headers()
        with open(p,"rb") as f:
            f.seek(a); left=b-a+1
            while left>0:
                d=f.read(min(65536,left)); left-=len(d); fetched[0]+=len(d)
                try: s.wfile.write(d)
                except OSError: return
                time.sleep(len(d)*8/40e6)
def start(folder,port):
    global DIR; DIR=pathlib.Path(folder); threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0",port),H).serve_forever,daemon=True).start(); return fetched
if __name__=="__main__":
    start(sys.argv[1],int(sys.argv[2]))
    while True: time.sleep(10); print(fetched[0]//1000,"kB sent",flush=True)
