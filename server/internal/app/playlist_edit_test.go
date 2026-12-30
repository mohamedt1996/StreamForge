package app

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

type channelList struct {
	Channels []struct{ ID, Name, Group, State string }
	Groups   []string
}

// xc returns a caller for the app side of a playlist, signed in as the token's user.
func (e *testEnv) xc(token, id string) func(action string) []map[string]any {
	e.t.Helper()
	pull := e.pullAll(token)
	srv, sec := findRec(pull, "servers", id), findRec(pull, "secrets", "server:"+id)
	if srv == nil || sec == nil || srv.Deleted {
		e.t.Fatal("playlist not on this account")
	}
	pw := dataMap(e.t, sec)["xcPassword"].(string)
	return func(action string) []map[string]any {
		var out []map[string]any
		e.expect(e.do("GET", "/playlists/"+id+"/player_api.php?username=x&password="+pw+"&action="+action, "", nil), 200).json(e.t, &out)
		return out
	}
}

func column(rows []map[string]any, key string) string {
	var s []string
	for _, r := range rows {
		s = append(s, fmt.Sprint(r[key]))
	}
	return strings.Join(s, ",")
}

func TestPlaylistEditorSourcesAndSharing(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	mo := e.createUser(admin.Token, "mo", nil)
	other := e.login("mo", "password-mo", "ios")
	var v playlistView
	e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "TV", "address": e.srv.URL,
		"content": "#EXTM3U\n#EXTINF:-1 group-title=\"News\",A\nhttps://a.example/a.m3u8\n#EXTINF:-1 group-title=\"Kids\",B\nhttps://a.example/b.m3u8\n#EXTINF:-1 group-title=\"News\",C\nhttps://a.example/c.m3u8\n"}), 200).json(t, &v)
	v = e.waitPlaylist(admin.Token, v.ID)
	path := "/api/playlists/" + v.ID

	// A second source under the same label, holding a channel with the same name as the first.
	e.expect(e.do("PATCH", path, admin.Token, map[string]any{"addContent": "#EXTM3U\n#EXTINF:-1 group-title=\"More\",A\nhttps://b.example/a.m3u8\n"}), 200)
	if v = e.waitPlaylist(admin.Token, v.ID); v.Channels != 4 || len(v.Extra) != 1 || v.Error != "" {
		t.Fatalf("view: %+v", v)
	}
	call := e.xc(admin.Token, v.ID)
	if s := call("get_live_streams"); column(s, "name") != "A,B,C,A" || s[0]["stream_id"] == s[3]["stream_id"] {
		t.Fatalf("streams: %v", s)
	}

	var l channelList
	e.expect(e.do("GET", path+"/channels", admin.Token, nil), 200).json(t, &l)
	id := func(i int) string { return l.Channels[i].ID }
	e.expect(e.do("PUT", path+"/edits", admin.Token, map[string]any{
		"channels": map[string]any{id(0): map[string]any{"name": "Alpha", "num": 50}, id(1): map[string]any{"hide": true}, id(2): map[string]any{"group": "More"}},
		"groups":   map[string]any{"News": map[string]any{"name": "World"}},
		"order":    []string{"More", "World"},
	}), 200)
	if got := column(call("get_live_streams"), "name"); got != "C,A,Alpha" {
		t.Fatalf("edited streams: %s", got)
	}
	if got := column(call("get_live_categories"), "category_name"); got != "More,World" {
		t.Fatalf("edited groups: %s", got)
	}

	// Shared: own sign-in, no say in it, and gone when taken back.
	e.expect(e.do("PUT", path+"/shares", other.Token, map[string]any{"users": []string{mo.ID}}), 403)
	e.expect(e.do("PUT", path+"/shares", admin.Token, map[string]any{"users": []string{mo.ID}}), 200)
	theirs := e.xc(other.Token, v.ID)
	if got := column(theirs("get_live_streams"), "name"); got != "C,A,Alpha" {
		t.Fatalf("shared streams: %s", got)
	}
	e.expect(e.do("PUT", path+"/edits", other.Token, map[string]any{}), 404)
	pw := dataMap(t, findRec(e.pullAll(other.Token), "secrets", "server:"+v.ID))["xcPassword"].(string)
	e.expect(e.do("PATCH", path, admin.Token, map[string]any{"label": "Ours"}), 200)
	if d := dataMap(t, findRec(e.pullAll(other.Token), "servers", v.ID)); d["name"] != "Ours" {
		t.Fatalf("new label didn't reach the shared user: %v", d)
	}
	e.expect(e.do("PUT", path+"/shares", admin.Token, map[string]any{"users": []string{}}), 200)
	if rec := findRec(e.pullAll(other.Token), "servers", v.ID); !rec.Deleted {
		t.Fatal("still on the account after unsharing")
	}
	e.expect(e.do("GET", "/playlists/"+v.ID+"/player_api.php?password="+pw, "", nil), 401)
	call("get_live_streams") // the owner's sign-in still works

	e.expect(e.do("PATCH", path, admin.Token, map[string]any{"removeSource": v.Extra[0].ID}), 200)
	if v = e.waitPlaylist(admin.Token, v.ID); v.Channels != 3 {
		t.Fatalf("source not removed: %+v", v)
	}
}

func TestChannelCheck(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	var down atomic.Bool
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		host := "http://" + r.Host
		switch {
		case r.URL.Path == "/list":
			fmt.Fprintf(w, "#EXTM3U\n#EXTINF:-1,Good\n%s/good.m3u8\n#EXTINF:-1,Gone\n%s/gone\n#EXTINF:-1,Page\n%s/page.m3u8\n#EXTINF:-1,Region\n%s/region\n", host, host, host, host)
		case down.Load() || r.URL.Path == "/gone":
			http.NotFound(w, r)
		case r.URL.Path == "/good.m3u8":
			fmt.Fprint(w, "#EXTM3U\n#EXT-X-VERSION:3\n")
		case r.URL.Path == "/page.m3u8":
			fmt.Fprint(w, "<html>Sorry</html>")
		case r.URL.Path == "/region":
			w.WriteHeader(403)
		}
	}))
	defer src.Close()
	var v playlistView
	e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "TV", "url": src.URL + "/list", "address": e.srv.URL}), 200).json(t, &v)
	v = e.waitPlaylist(admin.Token, v.ID)
	path := "/api/playlists/" + v.ID
	check := func() string {
		e.expect(e.do("POST", path+"/check", admin.Token, nil), 200)
		for i := 0; e.app.playlists.loading()["check "+v.ID]; i++ {
			if i > 500 {
				t.Fatal("check didn't end")
			}
			time.Sleep(10 * time.Millisecond)
		}
		var l channelList
		e.expect(e.do("GET", path+"/channels", admin.Token, nil), 200).json(t, &l)
		var s []string
		for _, c := range l.Channels {
			s = append(s, c.State)
		}
		return strings.Join(s, ",")
	}
	if got := check(); got != "ok,failing,failing,blocked" {
		t.Fatalf("first check: %s", got)
	}
	if got := check(); got != "ok,dead,dead,blocked" {
		t.Fatalf("second check: %s", got)
	}
	call := e.xc(admin.Token, v.ID)
	if got := column(call("get_live_streams"), "sf_state"); got != "ok,dead,dead,blocked" {
		t.Fatalf("the apps don't get the results: %s", got)
	}
	if got := column(call("get_live_streams"), "name"); got != "Good,Gone,Page,Region" {
		t.Fatalf("hidden without asking: %s", got)
	}
	e.expect(e.do("PUT", path+"/edits", admin.Token, map[string]any{"hideDead": true}), 200)
	if got := column(call("get_live_streams"), "name"); got != "Good,Region" {
		t.Fatalf("dead channels still listed: %s", got)
	}
	down.Store(true) // everything failing at once is the server's problem
	if got := check(); got != "ok,dead,dead,blocked" {
		t.Fatalf("after an outage: %s", got)
	}
}
