package app

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func TestPlaylistHeaders(t *testing.T) {
	const url = "\nhttps://tv.example/1.m3u8"
	for name, c := range map[string]struct {
		lines string
		want  headers
	}{
		"behind the address": {"#EXTINF:-1,A" + url + "|User-Agent=Box%2F1.0%20(TV)&Referer=https%3A%2F%2Fa.example%2F&seekable=0&!token=abc", headers{"User-Agent": "Box/1.0 (TV)", "Referer": "https://a.example/", "Token": "abc"}},
		"not encoded":        {"#EXTINF:-1,A" + url + "|user-agent=Box/1.0 (TV; +https://a.example)&referer=https://a.example/?x=1&y=2&origin=https://a.example", headers{"User-Agent": "Box/1.0 (TV; +https://a.example)", "Referer": "https://a.example/?x=1&y=2", "Origin": "https://a.example"}},
		"form encoded":       {"#EXTINF:-1,A" + url + "|User-Agent=Box%2F1.0+(TV)&Cookie=a%3Db%3B c", headers{"User-Agent": "Box/1.0 (TV)", "Cookie": "a=b; c"}},
		"vlc":                {"#EXTINF:-1,A\n#EXTVLCOPT:http-user-agent=Box/1.0\n#extvlcopt:http-referrer=\"https://a.example/\"\n#EXTVLCOPT:network-caching=1000" + url, headers{"User-Agent": "Box/1.0", "Referer": "https://a.example/"}},
		"json":               {`#EXTINF:-1,A` + "\n" + `#EXTHTTP:{"User-Agent":"Box/1.0","x-key":"k","n":1}` + url, headers{"User-Agent": "Box/1.0", "X-Key": "k"}},
		"kodi, in front":     {"#KODIPROP:inputstream.adaptive.stream_headers=User-Agent=Box%2F1.0&Referer=https%3A%2F%2Fa.example\n#KODIPROP:inputstream.adaptive.license_key=https://drm.example\n#EXTINF:-1,A" + url, headers{"User-Agent": "Box/1.0", "Referer": "https://a.example"}},
		"attributes":         {`#EXTINF:-1 tvg-id="a" http-user-agent="Box/1.0, TV" http-referrer="https://a.example/",A` + url, headers{"User-Agent": "Box/1.0, TV", "Referer": "https://a.example/"}},
		"the nearest wins":   {`#EXTINF:-1 user-agent="1",A` + "\n#EXTVLCOPT:http-user-agent=2\n#EXTVLCOPT:http-referrer=https://a.example/" + url + "|user-agent=3", headers{"User-Agent": "3", "Referer": "https://a.example/"}},
		"not ours to send":   {"#EXTINF:-1,A" + url + "|Host=a.example&Range=bytes%3D0-&X-Forwarded-For=1.2.3.4&X-Real-IP=1.2.3.4&Proxy-Authorization=x&User-Agent=a%0D%0AX-Evil%3A%201", nil},
		"none":               {"#EXTINF:-1,A" + url, nil},
	} {
		p, err := parseM3U(strings.NewReader("#EXTM3U\n"+c.lines+"\n#EXTINF:-1,Next\nhttps://tv.example/next.ts\n"), "")
		if err != nil || len(p.Channels) != 2 {
			t.Fatalf("%s: %v %+v", name, err, p)
		}
		if got := p.Channels[0]; mustJSON(got.Headers) != mustJSON(c.want) || got.URL != "https://tv.example/1.m3u8" {
			t.Errorf("%s: %s %v", name, got.URL, got.Headers)
		}
		if got := p.Channels[1].Headers; got != nil {
			t.Errorf("%s: the next channel got %v", name, got)
		}
	}
	p, _ := parseM3U(strings.NewReader("#EXTM3U user-agent=\"All/1\"\n#EXTINF:-1,A\n#EXTVLCOPT:http-user-agent=Lost/1\n#EXTINF:-1,B\nhttps://tv.example/b\n#EXTINF:-1,C\nhttps://tv.example/c|User-Agent=C/1\n"), "")
	if p.Channels[0].Headers["User-Agent"] != "All/1" || p.Channels[1].Headers["User-Agent"] != "C/1" {
		t.Errorf("for the whole playlist: %+v", p.Channels)
	}
}

func TestConnectionSettings(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	// The list wants an agent too; each channel answers only to its own settings, on every step.
	src := httptest.NewServer(nil)
	defer src.Close()
	wants := map[string]headers{
		"/list": {"User-Agent": "Typed/1"}, "/own": {"User-Agent": "Own/1", "Referer": "https://a.example/"}, "/typed": {"User-Agent": "Typed/1"},
		"/edited": {"User-Agent": "Typed/1", "Cookie": "pass=1"}, "/moved": {"User-Agent": "Typed/1", "Cookie": "pass=1"},
	}
	src.Config.Handler = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		for k, v := range wants[strings.TrimSuffix(r.URL.Path, "/seg.ts")] {
			if r.Header.Get(k) != v {
				w.WriteHeader(403)
				return
			}
		}
		switch r.URL.Path {
		case "/list":
			fmt.Fprintf(w, "#EXTM3U\n#EXTINF:-1,Own\n#EXTVLCOPT:http-referrer=https://a.example/\n%[1]s/own|User-Agent=Own/1\n#EXTINF:-1,Typed\n%[1]s/typed\n#EXTINF:-1,Edited\n%[1]s/edited\n", src.URL)
		case "/edited":
			http.Redirect(w, r, "/moved", 302)
		case "/own":
			fmt.Fprint(w, "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\nown/seg.ts\n")
		default:
			fmt.Fprint(w, "Gvideo..")
		}
	})
	var v playlistView
	body := map[string]any{"label": "TV", "url": src.URL + "/list", "address": e.srv.URL, "connection": map[string]any{"useOwn": true, "headers": rec{"user-agent": "Typed/1"}}}
	e.expect(e.do("POST", "/api/playlists", admin.Token, body), 200).json(t, &v)
	v = e.waitPlaylist(admin.Token, v.ID)
	if v.Error != "" || v.Channels != 3 || v.OwnSettings != 1 || v.Connection == nil || !v.Connection.UseOwn || v.Connection.Headers["User-Agent"] != "Typed/1" {
		t.Fatalf("view: %+v %+v", v, v.Connection)
	}
	path := "/api/playlists/" + v.ID
	var l struct {
		Channels []struct {
			ID, State string
			Headers   headers
		}
		Edits playlistEdits
	}
	e.expect(e.do("GET", path+"/channels", admin.Token, nil), 200).json(t, &l)
	if l.Channels[0].Headers["User-Agent"] != "Own/1" || l.Channels[1].Headers["User-Agent"] != "Typed/1" || l.Channels[1].Headers["Referer"] != "" {
		t.Fatalf("channels: %+v", l.Channels)
	}
	edited := l.Channels[2].ID
	for _, bad := range []rec{{"Host": "x"}, {"X-Forwarded-For": "1.2.3.4"}, {"A b": "x"}, {"Cookie": "a\r\nb: c"}, {"Cookie": ""}} {
		e.expect(e.do("PUT", path+"/edits", admin.Token, rec{"channels": rec{edited: rec{"headers": bad}}}), 400)
		e.expect(e.do("PATCH", path, admin.Token, rec{"connection": rec{"useOwn": true, "headers": bad}}), 400)
	}
	edits := rec{"channels": rec{edited: rec{"num": 9, "headers": rec{"cookie": "pass=1"}}}}
	if got := e.changed(admin.Token, func() { e.expect(e.do("PUT", path+"/edits", admin.Token, edits), 200) }); len(got) == 0 {
		t.Fatal("the apps aren't told")
	}

	// What the apps get, and the check with the same settings.
	call := e.xc(admin.Token, v.ID)
	if got := column(call("get_live_streams"), "sf_headers"); got != "map[Referer:https://a.example/ User-Agent:Own/1],map[User-Agent:Typed/1],map[Cookie:pass=1 User-Agent:Typed/1]" {
		t.Fatalf("for the apps: %s", got)
	}
	e.expect(e.do("POST", path+"/check", admin.Token, nil), 200)
	for i := 0; e.app.playlists.loading()["check "+v.ID] && i < 500; i++ {
		time.Sleep(10 * time.Millisecond)
	}
	if got := column(call("get_live_streams"), "sf_state"); got != "ok,ok,ok" {
		t.Fatalf("check: %s", got)
	}

	// Recordings ask the same way, for the list and for its pieces.
	for _, c := range l.Channels[:1] {
		var r recording
		now := e.app.now()
		e.expect(e.do("POST", "/api/recordings", admin.Token, rec{"serverId": v.ID, "channelId": int64(call("get_live_streams")[0]["stream_id"].(float64)), "channel": c.ID, "title": "News",
			"startAt": now.UnixMilli(), "stopAt": now.Add(time.Second).UnixMilli()}), 200).json(t, &r)
		if r = e.endRecording(admin.Token, r.ID); r.Bytes == 0 {
			t.Fatalf("recording: %+v", r)
		}
	}

	// Kept encrypted, and only for devices that may see secrets.
	var saved, plain string
	if err := e.app.db.QueryRow(`SELECT connection, edits FROM playlists`).Scan(&saved, &plain); err != nil || !strings.HasPrefix(saved, encPrefix) || strings.Contains(plain, "pass=1") {
		t.Fatalf("saved: %q %q %v", saved, plain, err)
	}
	if b, _ := os.ReadFile(e.app.playlistFile(v.ID, "channels")); len(b) == 0 || strings.Contains(string(b), "Own/1") {
		t.Fatal("the channel list isn't encrypted")
	}
	tv, _ := e.pairTV(admin.Token, []string{"read", "write"})
	for _, p := range []string{"/api/playlists", path + "/channels"} {
		if b := string(e.expect(e.do("GET", p, tv, nil), 200).body); strings.Contains(b, "pass=1") || strings.Contains(b, "Typed/1") || strings.Contains(b, "Own/1") {
			t.Fatalf("%s tells a device without the secrets scope: %s", p, b)
		}
	}
	e.expect(e.do("PUT", path+"/edits", tv, rec{"channels": rec{edited: rec{"num": 8}}}), 200)
	if got := call("get_live_streams"); !strings.Contains(fmt.Sprint(got), "pass=1") || !strings.Contains(fmt.Sprint(got), "num:8") {
		t.Fatalf("a device that can't see them removed them: %v", got)
	}

	// Without the playlist's own, what was entered is for every channel.
	e.expect(e.do("PATCH", path, admin.Token, rec{"connection": rec{"useOwn": false, "headers": rec{"User-Agent": "Typed/1"}}}), 200)
	if got := column(call("get_live_streams")[:1], "sf_headers"); got != "map[User-Agent:Typed/1]" {
		t.Fatalf("without the playlist's own: %s", got)
	}
	e.expect(e.do("PATCH", path, admin.Token, rec{"label": "Other"}), 200)
	if v = e.waitPlaylist(admin.Token, v.ID); v.Connection.UseOwn || v.Connection.Headers["User-Agent"] != "Typed/1" {
		t.Fatalf("a new label changed them: %+v", v.Connection)
	}
}
