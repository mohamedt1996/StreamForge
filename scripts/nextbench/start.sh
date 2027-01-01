#!/bin/bash
# Starts the bench: seeder with its tracker, torrent server, addon and film host. usage: start.sh <kit> <address the app reaches this computer at>
set -eu
KIT=$1; HOST=$2; HERE=$(cd "$(dirname "$0")" && pwd); OS=$(uname | tr A-Z a-z)
chmod +x "$KIT"/*-"$OS"
nohup "$KIT/seed-$OS" "$KIT/clips" 7200 3000 2s > "$KIT/hashes.txt" 2> "$KIT/seed.log" &
mkdir -p "$KIT/ts"; nohup "$KIT/torrserver-$OS" -p 8095 -d "$KIT/ts" -k > "$KIT/ts.log" 2>&1 &
for _ in $(seq 50); do curl -fs http://127.0.0.1:8095/echo >/dev/null && [ "$(wc -l < "$KIT/hashes.txt")" -ge 2 ] && break; sleep .2; done
python3 - <<'P'
import json, urllib.request
def post(b): return urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:8095/settings", json.dumps(b).encode(), {"Content-Type": "application/json"})).read()
s = json.loads(post({"action": "get"}))
# What the iPhone and Android apps set in their own engine.
s.update(CacheSize=256 << 20, ReaderReadAHead=95, PreloadCache=5, UseDisk=False, RemoveCacheOnDrop=True, ConnectionsLimit=40, TorrentDisconnectTimeout=30, EnableDLNA=False, DisableDHT=True, RetrackersMode=0)
post({"action": "set", "sets": s})
P
nohup python3 "$HERE/site.py" "$KIT/clips" 8098 "http://$HOST:8098" "$KIT/hashes.txt" > "$KIT/site.log" 2>&1 &
for _ in $(seq 30); do curl -fs -m 2 http://127.0.0.1:8098/addon/manifest.json >/dev/null && break; sleep 1; done
cat "$KIT/hashes.txt"; curl -fs -m 5 http://127.0.0.1:8098/addon/manifest.json; echo
