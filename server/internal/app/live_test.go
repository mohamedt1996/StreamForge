package app

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func (e *testEnv) addUser(admin, name string) (id string) {
	e.t.Helper()
	var u struct{ ID string }
	e.expect(e.do("POST", "/api/users", admin, map[string]any{"username": name, "password": "battery staple", "role": "member"}), 200).json(e.t, &u)
	return u.ID
}

// changed waits in a long poll, runs change, and returns what the open app is told.
func (e *testEnv) changed(token string, change func()) []string {
	e.t.Helper()
	p := e.pull(token, "since=0&seen=-1")
	if p.Seen == nil || len(p.Changed) != 0 {
		e.t.Fatalf("fresh start: %+v", p)
	}
	since, seen := p.Rev, *p.Seen
	done := make(chan pullResponse, 1)
	go func() {
		r, err := e.doCtx(context.Background(), "GET", fmt.Sprintf("/api/sync?since=%d&seen=%d&wait=20", since, seen), token, nil)
		var p pullResponse
		if err == nil {
			err = json.Unmarshal(r.body, &p)
		}
		if err != nil {
			e.t.Error(err)
		}
		done <- p
	}()
	time.Sleep(100 * time.Millisecond)
	change()
	select {
	case p := <-done:
		return p.Changed
	case <-time.After(5 * time.Second):
		e.t.Fatal("the open app wasn't told")
		return nil
	}
}

func TestSignals(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	bob := e.addUser(admin.Token, "bob")
	tv := e.login("bob", "battery staple", "tvos")

	// Apps that don't know signals get none, and their long poll stays quiet.
	if r := e.expect(e.do("GET", "/api/sync?since=0", tv.Token, nil), 200); strings.Contains(string(r.body), "seen") {
		t.Fatalf("old app: %s", r.body)
	}

	var l sharedList
	film := map[string]any{"type": "movie", "title": "Film", "imdbId": "tt0111161"}
	steps := []struct {
		name string
		run  func()
		want string
	}{
		{"list shared with the user", func() {
			e.expect(e.do("POST", "/api/lists", admin.Token, map[string]any{"name": "Family", "members": []string{"bob"}}), 200).json(t, &l)
		}, "lists"},
		{"title added by someone else", func() {
			e.expect(e.do("POST", "/api/lists/"+l.ID+"/items", admin.Token, map[string]any{"item": film}), 200)
		}, "lists"},
		{"taken off the list", func() {
			e.expect(e.do("PATCH", "/api/lists/"+l.ID, admin.Token, map[string]any{"members": []string{}}), 200)
		}, "lists"},
		{"own request", func() {
			e.expect(e.do("POST", "/api/requests", tv.Token, map[string]any{"item": film}), 200)
		}, "requests"},
		{"limits", func() {
			e.expect(e.do("PUT", "/api/limits/default?user="+bob, admin.Token, map[string]any{"minutes": 60, "zone": "UTC"}), 200)
		}, "limits"},
	}
	for _, s := range steps {
		if got := e.changed(tv.Token, s.run); !reflect.DeepEqual(got, []string{s.want}) {
			t.Errorf("%s: %v", s.name, got)
		}
	}

	// Away for a while: everything missed comes at once; a lost database tells everything again.
	for seen, want := range map[int]int{0: 3, 3: 2, 5: 0, 99: 3} {
		if p := e.pull(tv.Token, fmt.Sprintf("since=0&seen=%d", seen)); len(p.Changed) != want || *p.Seen != 5 {
			t.Errorf("seen %d: %v %d", seen, p.Changed, *p.Seen)
		}
	}
	// Nothing about it reaches others.
	if n, topics, err := e.app.changedSince(bob+"x", 0); n != 0 || len(topics) != 0 || err != nil {
		t.Fatal(n, topics, err)
	}
}

func TestSignalPlaylistContent(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	bob := e.addUser(admin.Token, "bob")
	tv := e.login("bob", "battery staple", "androidtv")
	var more atomic.Bool
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = io.WriteString(w, "#EXTM3U\n#EXTINF:-1,One\nhttp://cdn.example/1\n")
		if more.Load() {
			_, _ = io.WriteString(w, "#EXTINF:-1,Two\nhttp://cdn.example/2\n")
		}
	}))
	defer src.Close()
	var v playlistView
	e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "Mine", "url": src.URL, "address": e.srv.URL}), 200).json(t, &v)
	v = e.waitPlaylist(admin.Token, v.ID)
	// Sharing it is a synced record, so it wakes the app without a signal.
	if got := e.changed(tv.Token, func() {
		e.expect(e.do("PUT", "/api/playlists/"+v.ID+"/shares", admin.Token, map[string]any{"users": []string{bob}}), 200)
	}); len(got) != 0 {
		t.Fatal(got)
	}
	want := []string{"channels:" + v.ID}
	more.Store(true)
	if got := e.changed(tv.Token, func() { e.expect(e.do("POST", "/api/playlists/"+v.ID+"/refresh", admin.Token, map[string]any{}), 200) }); !reflect.DeepEqual(got, want) {
		t.Fatal("new channel:", got)
	}
	if got := e.changed(tv.Token, func() {
		e.expect(e.do("PUT", "/api/playlists/"+v.ID+"/edits", admin.Token, map[string]any{"groups": map[string]any{"Mine": map[string]any{"name": "Renamed"}}}), 200)
	}); !reflect.DeepEqual(got, want) {
		t.Fatal("edit:", got)
	}
	// A refresh that brings nothing new leaves the apps alone.
	e.waitPlaylist(admin.Token, v.ID)
	before := *e.pull(tv.Token, "since=0&seen=0").Seen
	e.expect(e.do("POST", "/api/playlists/"+v.ID+"/refresh", admin.Token, map[string]any{}), 200)
	e.waitPlaylist(admin.Token, v.ID)
	if now := *e.pull(tv.Token, "since=0&seen=0").Seen; now != before {
		t.Fatal("an unchanged playlist woke the apps")
	}
}

// Two playlists under one label use the same guide id for different channels.
func TestGuidesOfMergedPlaylistsStayApart(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	at := func(d time.Duration) string { return e.app.now().Add(d).Format("20060102150405 -0700") }
	mux := http.NewServeMux()
	src := httptest.NewServer(mux)
	defer src.Close()
	for _, n := range []string{"a", "b"} {
		mux.HandleFunc("/"+n, func(w http.ResponseWriter, r *http.Request) {
			fmt.Fprintf(w, "#EXTM3U url-tvg=\"%s/%s.xml\"\n#EXTINF:-1 tvg-id=\"1\",Channel %s\nhttp://cdn.example/%s\n", src.URL, n, n, n)
			if n == "b" {
				fmt.Fprint(w, "#EXTINF:-1 tvg-id=\"only-a\",Lent\nhttp://cdn.example/lent\n")
			}
		})
		mux.HandleFunc("/"+n+".xml", func(w http.ResponseWriter, r *http.Request) {
			fmt.Fprintf(w, `<tv><programme start="%s" stop="%s" channel="1"><title>Show %s</title></programme>`, at(0), at(time.Hour), n)
			if n == "a" {
				fmt.Fprintf(w, `<programme start="%s" stop="%s" channel="only-a"><title>Lent show</title></programme>`, at(0), at(time.Hour))
			}
			fmt.Fprint(w, `</tv>`)
		})
	}
	var v playlistView
	e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "Both", "url": src.URL + "/a", "addUrl": src.URL + "/b", "address": e.srv.URL}), 200).json(t, &v)
	if v = e.waitPlaylist(admin.Token, v.ID); v.GuideChannels != 3 || v.GuideError != "" {
		t.Fatalf("%+v", v)
	}
	p, err := e.app.loadPlaylist(v.ID)
	if err != nil {
		t.Fatal(err)
	}
	list, _ := e.app.playlistChannels(p)
	guide := string(e.guide(p))
	for i, want := range []string{"Show a", "Show b", "Lent show"} {
		id := list[i].Guide
		if id == "" || !strings.Contains(guide, `channel="`+id+`"><title>`+want) {
			t.Errorf("%s: guide %q doesn't show %q\n%s", list[i].Name, id, want, guide)
		}
	}
	if strings.Count(guide, "<programme") != 3 {
		t.Errorf("programmes nobody uses:\n%s", guide)
	}
}

func (e *testEnv) guide(p playlistRow) []byte {
	e.t.Helper()
	b, err := e.app.readPlaylistFile(p, "guide")
	if err != nil {
		e.t.Fatal(err)
	}
	r, err := plainReader(strings.NewReader(string(b)))
	if err != nil {
		e.t.Fatal(err)
	}
	b, err = io.ReadAll(r)
	if err != nil {
		e.t.Fatal(err)
	}
	return b
}

func TestTidyGuide(t *testing.T) {
	m := func(start, stop int64, title uint32) guideEntry {
		return guideEntry{start: start * 60, stop: stop * 60, title: title}
	}
	for name, c := range map[string]struct{ in, want []guideEntry }{
		"order":              {[]guideEntry{m(60, 90, 2), m(0, 30, 1)}, []guideEntry{m(0, 30, 1), m(60, 90, 2)}},
		"twice":              {[]guideEntry{m(0, 30, 1), m(0, 30, 1)}, []guideEntry{m(0, 30, 1)}},
		"runs over":          {[]guideEntry{m(0, 45, 1), m(30, 60, 2)}, []guideEntry{m(0, 30, 1), m(30, 60, 2)}},
		"twice, a bit off":   {[]guideEntry{m(0, 30, 1), m(2, 32, 1), m(30, 60, 2)}, []guideEntry{m(0, 30, 1), m(30, 60, 2)}},
		"next episode":       {[]guideEntry{m(0, 31, 1), m(30, 60, 1)}, []guideEntry{m(0, 30, 1), m(30, 60, 1)}},
		"day block":          {[]guideEntry{m(0, 1440, 9), m(0, 30, 1), m(30, 60, 2)}, []guideEntry{m(0, 30, 1), m(30, 60, 2)}},
		"no end":             {[]guideEntry{m(1, 0, 1), m(50, 0, 2), m(1000, 0, 3)}, []guideEntry{m(1, 50, 1), m(50, 290, 2), m(1000, 1030, 3)}},
		"nothing left of it": {[]guideEntry{m(0, 30, 1), {start: 1799, stop: 3600, title: 2}, m(30, 60, 3)}, []guideEntry{{start: 0, stop: 1799, title: 1}, m(30, 60, 3)}},
	} {
		if got := tidyGuide(c.in); !reflect.DeepEqual(got, c.want) {
			t.Errorf("%s: %+v, want %+v", name, got, c.want)
		}
	}
}
