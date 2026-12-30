package app

import (
	"bytes"
	"compress/gzip"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

const testM3U = "\ufeff#EXTM3U url-tvg=\"%s\"\r\n" +
	"#EXTINF:-1 tvg-id=\"One.tv@HD\" tvg-logo=\"https://img.example/1.png\" group-title=\"News, World\",One, the channel\r\n" +
	"/live/one.m3u8?token=a\r\n" +
	"#EXTINF:-1 tvg-id=\"\" tvg-name=\"Two\" tvg-chno=\"7\",Two\r\n#EXTVLCOPT:http-user-agent=X\r\nhttps://cdn.example/two.ts|User-Agent=X\r\n" +
	"#EXTINF:-1 radio=\"true\",Three\n#EXTGRP:Radio\nhttp://cdn.example/three\n" +
	"#EXTINF:-1 group-title=\"Films\",A film\nhttp://cdn.example/movie/u/p/1.mkv\n" +
	"#EXTINF:-1,Weird\nrtp://239.0.0.1:5000\n"

func gz(s string) []byte {
	var b bytes.Buffer
	w := gzip.NewWriter(&b)
	_, _ = w.Write([]byte(s))
	_ = w.Close()
	return b.Bytes()
}

func testGuide(now time.Time) string {
	at := func(d time.Duration) string { return now.Add(d).Format("20060102150405 -0700") }
	return `<?xml version="1.0" encoding="ISO-8859-1"?><!DOCTYPE tv SYSTEM "xmltv.dtd"><tv>
<channel id="one.tv"><display-name>One</display-name></channel><channel id="7"><display-name lang="en"> TWO </display-name></channel><channel id="x"><display-name>Other</display-name></channel>
<programme start="` + at(-10*time.Minute) + `" stop="` + at(time.Hour) + `" channel="one.tv"><title>Caf` + "\xe9" + ` &amp; news</title><category>News</category><episode-num system="onscreen">S1E2</episode-num><live/></programme>
<programme start="` + at(-80*time.Hour) + `" stop="` + at(-79*time.Hour) + `" channel="one.tv"><title>Old</title></programme>
<programme start="` + at(time.Hour) + `" channel="7"><title>Two show</title><desc>d</desc></programme>
<programme start="` + at(time.Hour) + `" stop="` + at(2*time.Hour) + `" channel="x"><title>Unwanted</title></programme></tv>`
}

func (e *testEnv) waitPlaylist(token, id string) playlistView {
	e.t.Helper()
	for i := 0; i < 500; i++ {
		var l struct{ Playlists []playlistView }
		e.expect(e.do("GET", "/api/playlists", token, nil), 200).json(e.t, &l)
		for _, p := range l.Playlists {
			if p.ID == id && !p.Loading {
				return p
			}
		}
		time.Sleep(10 * time.Millisecond)
	}
	e.t.Fatal("playlist still loading")
	return playlistView{}
}

func (e *testEnv) pullAll(token string) pullResponse {
	e.t.Helper()
	var p pullResponse
	e.expect(e.do("GET", "/api/sync?since=0", token, nil), 200).json(e.t, &p)
	return p
}

func TestPlaylistEndToEnd(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	var broken atomic.Bool
	mux := http.NewServeMux()
	src := httptest.NewServer(mux)
	defer src.Close()
	mux.HandleFunc("/list", func(w http.ResponseWriter, r *http.Request) {
		if broken.Load() {
			http.Error(w, "secret-token", 500)
			return
		}
		fmt.Fprintf(w, testM3U, src.URL+"/guide.gz")
	})
	mux.HandleFunc("/guide.gz", func(w http.ResponseWriter, r *http.Request) { _, _ = w.Write(gz(testGuide(e.app.now()))) })
	mux.HandleFunc("/other", func(w http.ResponseWriter, r *http.Request) {
		_, _ = io.WriteString(w, strings.ReplaceAll(testGuide(e.app.now()), "Two show", "From my link"))
	})

	r := e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "My TV", "url": src.URL + "/list?password=hunter2", "address": e.srv.URL}), 200)
	var v playlistView
	r.json(t, &v)
	v = e.waitPlaylist(admin.Token, v.ID)
	if v.Error != "" || v.GuideError != "" || v.Channels != 3 || v.Skipped != 2 || v.GuideChannels != 2 || v.GuideSource != "playlist" {
		t.Fatalf("view: %+v", v)
	}
	if b := e.do("GET", "/api/playlists", admin.Token, nil).body; bytes.Contains(b, []byte("hunter2")) {
		t.Fatal("the link was sent back")
	}

	// The apps get an ordinary server named after the label, with its sign-in.
	pull := e.pullAll(admin.Token)
	srv, sec := findRec(pull, "servers", v.ID), findRec(pull, "secrets", "server:"+v.ID)
	if srv == nil || sec == nil {
		t.Fatal("records missing")
	}
	d := dataMap(t, srv)
	if d["name"] != "My TV" || d["authMode"] != "xc" {
		t.Fatalf("server record: %v", d)
	}
	base := strings.TrimPrefix(d["url"].(string), e.srv.URL)
	auth := "?username=" + d["username"].(string) + "&password=" + dataMap(t, sec)["xcPassword"].(string)
	if s := e.do("GET", base+"/player_api.php?username=x&password=wrong", "", nil).status; s != 401 {
		t.Fatalf("wrong password: %d", s)
	}
	var streams []map[string]any
	e.expect(e.do("GET", base+"/player_api.php"+auth+"&action=get_live_streams", "", nil), 200).json(t, &streams)
	var cats []map[string]any
	e.expect(e.do("GET", base+"/player_api.php"+auth+"&action=get_live_categories", "", nil), 200).json(t, &cats)
	if len(streams) != 3 || len(cats) != 3 || cats[0]["category_name"] != "News, World" || cats[1]["category_name"] != "My TV" {
		t.Fatalf("streams %v\ncats %v", streams, cats)
	}
	one := streams[0]
	if one["name"] != "One, the channel" || one["epg_channel_id"] != "g1:one.tv" {
		t.Fatalf("first channel: %v", one)
	}
	guide := string(e.expect(e.do("GET", base+"/xmltv.php"+auth, "", nil), 200).body)
	for _, want := range []string{"Café &amp; news", `channel="g1:one.tv"`, `channel="g1:7"`, "Two show", "<live/>", `system="onscreen"`} {
		if !strings.Contains(guide, want) {
			t.Errorf("guide lacks %q:\n%s", want, guide)
		}
	}
	if strings.Contains(guide, "Old") || strings.Contains(guide, "Unwanted") {
		t.Errorf("guide holds too much:\n%s", guide)
	}

	// Playing redirects to the stream's own address.
	noFollow := &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	pw := dataMap(t, sec)["xcPassword"].(string)
	res, err := noFollow.Get(fmt.Sprintf("%s%s/live/u/%s/%.0f", e.srv.URL, base, pw, one["stream_id"].(float64)))
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if loc := res.Header.Get("Location"); res.StatusCode != 302 || loc != src.URL+"/live/one.m3u8?token=a" {
		t.Fatalf("live: %d %s", res.StatusCode, loc)
	}

	// The apps can have every address at once, with the same sign-in and only for channels they see.
	var all struct{ Addresses map[string]string }
	e.expect(e.do("GET", base+"/player_api.php"+auth+"&action=get_live_addresses", "", nil), 200).json(t, &all)
	if id := fmt.Sprintf("%.0f", one["stream_id"].(float64)); len(all.Addresses) != 3 || all.Addresses[id] != src.URL+"/live/one.m3u8?token=a" {
		t.Fatalf("addresses: %v", all.Addresses)
	}
	if r := e.do("GET", base+"/player_api.php?username=x&password=wrong&action=get_live_addresses", "", nil); r.status != 401 || bytes.Contains(r.body, []byte("token=a")) {
		t.Fatalf("addresses with a wrong password: %d %s", r.status, r.body)
	}

	// Nothing readable on disk.
	for _, kind := range []string{"channels", "guide"} {
		if b, err := os.ReadFile(e.app.playlistFile(v.ID, kind)); err != nil || !bytes.HasPrefix(b, []byte(encPrefix)) {
			t.Fatalf("%s file: %v", kind, err)
		}
	}

	// A guide link the user enters wins over the playlist's own.
	e.expect(e.do("PATCH", "/api/playlists/"+v.ID, admin.Token, map[string]any{"guide": src.URL + "/other", "label": "Renamed"}), 200)
	if v = e.waitPlaylist(admin.Token, v.ID); v.GuideSource != "link" || v.GuideChannels != 2 {
		t.Fatalf("view: %+v", v)
	}
	if g := string(e.do("GET", base+"/xmltv.php"+auth, "", nil).body); !strings.Contains(g, "From my link") {
		t.Fatal("the entered guide wasn't used")
	}
	if d := dataMap(t, findRec(e.pullAll(admin.Token), "servers", v.ID)); d["name"] != "Renamed" {
		t.Fatalf("label not synced: %v", d)
	}

	// Trouble at the source keeps what was loaded, and leaks nothing.
	broken.Store(true)
	e.expect(e.do("POST", "/api/playlists/"+v.ID+"/refresh", admin.Token, nil), 200)
	if v = e.waitPlaylist(admin.Token, v.ID); v.Error == "" || strings.Contains(v.Error, "secret") || v.Channels != 3 {
		t.Fatalf("view: %+v", v)
	}
	if got := e.do("GET", base+"/player_api.php"+auth+"&action=get_live_streams", "", nil); got.status != 200 {
		t.Fatal("channels lost")
	}

	// Another user can't see or change it, and copying from the owner leaves it out.
	mo := e.createUser(admin.Token, "mo", nil)
	other := e.login("mo", "password-mo", "ios")
	e.expect(e.do("DELETE", "/api/playlists/"+v.ID, other.Token, nil), 404)
	e.expect(e.do("POST", "/api/admin/users/"+mo.ID+"/copy", admin.Token, map[string]any{"from": admin.User.ID}), 200)
	if findRec(e.pullAll(other.Token), "servers", v.ID) != nil {
		t.Fatal("playlist was copied to another user")
	}

	e.expect(e.do("DELETE", "/api/playlists/"+v.ID, admin.Token, nil), 204)
	if rec := findRec(e.pullAll(admin.Token), "servers", v.ID); rec == nil || !rec.Deleted {
		t.Fatalf("record after delete: %+v", rec)
	}
	if e.do("GET", base+"/player_api.php"+auth, "", nil).status != 401 {
		t.Fatal("deleted playlist still answers")
	}
}

func TestPlaylistFileAndRemovalInApp(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	e.createUser(admin.Token, "mo", nil)
	mo := e.login("mo", "password-mo", "ios")
	body := map[string]any{"label": "File", "content": "#EXTM3U\n#EXTINF:-1,A\nhttps://a.example/a.m3u8\n", "address": e.srv.URL}
	var v playlistView
	e.expect(e.do("POST", "/api/playlists", mo.Token, body), 200).json(t, &v)
	if v = e.waitPlaylist(mo.Token, v.ID); v.Channels != 1 || v.Source != "file" || v.GuideSource != "" {
		t.Fatalf("view: %+v", v)
	}
	// The user removes it in an app; saving it here brings it back.
	now := e.app.nowMs() + 1000
	e.expect(e.do("POST", "/api/sync", mo.Token, map[string]any{"records": []any{
		map[string]any{"collection": "dismissed", "id": "servers|" + v.ID, "updatedAt": now, "data": map[string]any{"collection": "servers", "id": v.ID, "dismissedAt": now}},
		map[string]any{"collection": "servers", "id": v.ID, "updatedAt": now, "deleted": true},
	}}), 200)
	if v = e.waitPlaylist(mo.Token, v.ID); !v.Removed {
		t.Fatal("not marked as removed")
	}
	e.expect(e.do("PATCH", "/api/playlists/"+v.ID, mo.Token, map[string]any{}), 200)
	if rec := findRec(e.pullAll(mo.Token), "servers", v.ID); rec == nil || rec.Deleted {
		t.Fatal("saving didn't bring it back")
	}
	for _, bad := range []map[string]any{
		{"label": "", "url": "https://a.example/x", "address": e.srv.URL},
		{"label": "x", "url": "file:///etc/passwd", "address": e.srv.URL},
		{"label": "x", "content": "<html>", "address": e.srv.URL},
		{"label": "x", "url": "https://a.example/x", "guide": "nope", "address": e.srv.URL},
		{"label": "x", "url": "https://a.example/x"},
	} {
		if r := e.do("POST", "/api/playlists", mo.Token, bad); r.status != 400 {
			t.Errorf("%v: %d %s", bad, r.status, r.body)
		}
	}
}

func TestPlaylistPrivateAddresses(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	e.createUser(admin.Token, "mo", nil)
	mo := e.login("mo", "password-mo", "ios")
	var hits atomic.Int32
	inside := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		fmt.Fprintf(w, testM3U, "")
	}))
	defer inside.Close()
	add := func(token, link string) playlistView {
		var v playlistView
		e.expect(e.do("POST", "/api/playlists", token, map[string]any{"label": "x", "url": link, "address": e.srv.URL}), 200).json(t, &v)
		return e.waitPlaylist(token, v.ID)
	}
	if v := add(mo.Token, inside.URL); v.Error == "" || hits.Load() != 0 {
		t.Fatalf("a member reached a private address: %+v", v)
	}
	if rec := findRec(e.pullAll(mo.Token), "servers", ""); rec != nil {
		t.Fatal("a playlist without channels reached the apps")
	}
	// An admin may use their own network, but only the host they typed, not one it points to.
	if v := add(admin.Token, inside.URL); v.Channels != 3 {
		t.Fatalf("admin: %+v", v)
	}
	hits.Store(0)
	outside := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if ref := r.Header.Get("Referer"); ref != "" {
			t.Errorf("Referer sent: %s", ref)
		}
		if r.URL.Path == "/redirect" {
			http.Redirect(w, r, inside.URL, http.StatusFound)
			return
		}
		fmt.Fprintf(w, testM3U, inside.URL)
	}))
	defer outside.Close()
	byName := strings.Replace(outside.URL, "127.0.0.1", "localhost", 1)
	if v := add(admin.Token, byName+"/redirect"); v.Error == "" || hits.Load() != 0 {
		t.Fatalf("redirect reached a private address: %+v", v)
	}
	if v := add(admin.Token, byName+"/list"); v.GuideError == "" || v.Channels != 3 || hits.Load() != 0 {
		t.Fatalf("a guide link inside the playlist reached a private address: %+v", v)
	}
	for ip, want := range map[string][2]bool{ // blocked for members, for admins' own links
		"8.8.8.8": {false, false}, "192.168.1.4": {true, false}, "127.0.0.1": {true, false}, "::1": {true, false}, "fd00::1": {true, false},
		"169.254.169.254": {true, true}, "::ffff:169.254.169.254": {true, true}, "fe80::1": {true, true}, "0.0.0.0": {true, true}, "100.64.1.1": {true, false},
		"2606:4700::1": {false, false}, "64:ff9b::a00:1": {true, false},
	} {
		if got := [2]bool{blockedAddress(net.ParseIP(ip), false), blockedAddress(net.ParseIP(ip), true)}; got != want {
			t.Errorf("%s: %v, want %v", ip, got, want)
		}
	}
}

func TestParseM3UErrorsAndIDs(t *testing.T) {
	for _, bad := range []string{"", "<html></html>", "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg.ts\n", "#EXTM3U\n#EXTINF:-1,Film\nhttp://a/b.mp4\n"} {
		if _, err := parseM3U(strings.NewReader(bad), "http://h/"); err == nil {
			t.Errorf("%q parsed", bad)
		}
	}
	a, _ := parseM3U(strings.NewReader("#EXTM3U\n#EXTINF:-1,A\nhttp://h/a?t=1\n#EXTINF:-1,A\nhttp://h/b\n"), "")
	b, _ := parseM3U(strings.NewReader("\n#EXTM3U\n#EXTINF:-1,New\nhttp://h/n\n#EXTINF:-1,A\nhttp://h/a?t=2\n"), "")
	if a.Channels[0].ID != b.Channels[1].ID || a.Channels[0].ID == a.Channels[1].ID || a.Channels[0].ID <= 0 {
		t.Fatalf("ids: %+v %+v", a.Channels, b.Channels)
	}
	if _, err := json.Marshal(a.Channels); err != nil {
		t.Fatal(err)
	}
}
