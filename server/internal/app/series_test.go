package app

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestRecordSeries(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	at := func(h float64) string {
		return e.app.now().Truncate(time.Minute).Add(time.Duration(h * float64(time.Hour))).Format("20060102150405 -0700")
	}
	var guide atomic.Value
	prog := func(h float64, title, episode string) string {
		sub := ""
		if episode != "" {
			sub = "<sub-title>" + episode + "</sub-title>"
		}
		return fmt.Sprintf(`<programme start="%s" stop="%s" channel="1"><title>%s</title>%s</programme>`, at(h), at(h+0.5), title, sub)
	}
	guide.Store(prog(2, "Show", "One") + prog(3, "News", "") + prog(4, "Show (New)", "Two") + prog(26, "Show", "One") + prog(27, "News", ""))
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/g" {
			fmt.Fprint(w, "<tv>"+guide.Load().(string)+"</tv>")
			return
		}
		fmt.Fprint(w, "#EXTM3U url-tvg=\"http://"+r.Host+"/g\"\n#EXTINF:-1 tvg-id=\"1\",One\nhttp://cdn.example/1.ts\n")
	}))
	defer src.Close()
	var v playlistView
	e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "TV", "url": src.URL, "address": e.srv.URL}), 200).json(t, &v)
	e.waitPlaylist(admin.Token, v.ID)
	p, _ := e.app.loadPlaylist(v.ID)
	list, _ := e.app.playlistChannels(p)
	planned := func() string {
		t.Helper()
		l, err := e.app.loadRecordings(`1 = 1 ORDER BY start_at`)
		if err != nil {
			t.Fatal(err)
		}
		var out []string
		for _, r := range l {
			out = append(out, fmt.Sprintf("%s %s %.1f", r.Title, r.episode, time.UnixMilli(r.guideStart()).Sub(e.app.now().Truncate(time.Minute)).Hours()))
		}
		return strings.Join(out, "; ")
	}
	rule := func(title string, keep int) recordRule {
		t.Helper()
		var x recordRule
		e.expect(e.do("POST", "/api/record/rules", admin.Token, map[string]any{"serverId": v.ID, "channelId": list[0].ID, "channel": "One", "title": title, "keep": keep}), 200).json(t, &x)
		return x
	}
	x := rule("Show", 0)
	if x.Planned != 2 || planned() != "Show One 2.0; Show (New) Two 4.0" { // the repeat a day later isn't needed
		t.Fatal(x, planned())
	}
	if y := rule("show", 3); y.ID != x.ID || y.Keep != 3 || y.Planned != 2 {
		t.Fatal("asked twice:", y)
	}
	news := rule("News", 0) // no episode names: every airing
	if news.Planned != 2 {
		t.Fatal(news, planned())
	}
	e.expect(e.do("DELETE", "/api/record/rules/"+news.ID, admin.Token, nil), 204)

	// The guide moves one airing and adds another; a cancelled one stays cancelled.
	l, _ := e.app.loadRecordings(`episode = 'Two'`)
	e.expect(e.do("DELETE", "/api/recordings/"+l[0].ID, admin.Token, nil), 204)
	guide.Store(prog(2.5, "Show", "One") + prog(4, "Show", "Two") + prog(26, "Show", "One") + prog(50, "Show", "Three"))
	e.expect(e.do("POST", "/api/playlists/"+v.ID+"/refresh", admin.Token, map[string]any{}), 200)
	e.waitPlaylist(admin.Token, v.ID)
	e.app.checkRules(context.Background())
	e.app.checkRules(context.Background())
	if got := planned(); got != "Show One 2.5; Show Three 50.0" {
		t.Fatal(got)
	}

	// A failed one is planned again at its next airing, and only the newest are kept.
	l, _ = e.app.loadRecordings(`episode = 'One'`)
	e.app.finishRecording(l[0], "", fmt.Errorf("off air"))
	e.app.checkRules(context.Background())
	if got := planned(); got != "Show One 2.5; Show One 26.0; Show Three 50.0" {
		t.Fatal(got)
	}
	rule("Show", 1)
	if _, err := e.app.db.Exec(`UPDATE recordings SET status = 'done'`); err != nil {
		t.Fatal(err)
	}
	l, _ = e.app.loadRecordings(`episode = 'Three'`)
	e.app.ruleRecorded(l[0], true)
	if got := planned(); got != "Show Three 50.0" {
		t.Fatal(got)
	}

	// Others neither see nor change it.
	e.createUser(admin.Token, "mo", nil)
	mo := e.login("mo", "password-mo", "ios")
	if r := e.expect(e.do("GET", "/api/record/rules", mo.Token, nil), 200); !strings.Contains(string(r.body), `"rules":[]`) {
		t.Fatal(string(r.body))
	}
	e.expect(e.do("DELETE", "/api/record/rules/"+x.ID, mo.Token, nil), 404)
	e.expect(e.do("POST", "/api/record/rules", mo.Token, map[string]any{"serverId": v.ID, "channelId": list[0].ID, "title": "Show"}), 403)
}

func TestGuideByHand(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	at := func(d time.Duration) string {
		return e.app.now().UTC().Truncate(time.Hour).Add(d).Format("20060102150405 +0000")
	}
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n := strings.Trim(r.URL.Path, "/")
		if strings.HasPrefix(n, "g") {
			fmt.Fprintf(w, `<tv><channel id="one"><display-name>One</display-name><icon src="https://img.example/one.png"/></channel><channel id="far"><display-name>Far away HD</display-name></channel>`)
			fmt.Fprintf(w, `<programme start="%s" stop="%s" channel="one"><title>One %s</title></programme>`, at(0), at(time.Hour), n)
			fmt.Fprintf(w, `<programme start="%s" stop="%s" channel="far"><title>Far %s</title></programme></tv>`, at(0), at(time.Hour), n)
			return
		}
		fmt.Fprint(w, "#EXTM3U\n#EXTINF:-1 tvg-id=\"one\",First\nhttp://cdn.example/1\n#EXTINF:-1,Second\nhttp://cdn.example/2\n#EXTINF:-1 tvg-id=\"one\" tvg-logo=\"https://img.example/own.png\",Third\nhttp://cdn.example/3\n")
	}))
	defer src.Close()
	var v playlistView
	e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "TV", "url": src.URL + "/m", "guide": src.URL + "/g1", "address": e.srv.URL}), 200).json(t, &v)
	path := "/api/playlists/" + v.ID
	e.expect(e.do("PATCH", path, admin.Token, map[string]any{"addGuide": src.URL + "/g2"}), 200)
	e.expect(e.do("PATCH", path, admin.Token, map[string]any{"addGuide": src.URL + "/g2"}), 400)
	if v = e.waitPlaylist(admin.Token, v.ID); len(v.Guides) != 2 || v.GuideChannels != 2 {
		t.Fatalf("%+v", v)
	}
	show := func(i int) string {
		t.Helper()
		e.waitPlaylist(admin.Token, v.ID)
		p, _ := e.app.loadPlaylist(v.ID)
		list, _ := e.app.playlistChannels(p)
		for _, line := range strings.Split(string(e.guide(p)), "\n") {
			if list[i].Guide != "" && strings.Contains(line, `channel="`+list[i].Guide+`"`) {
				return line
			}
		}
		return ""
	}
	want := func(i int, title string, start time.Duration) {
		t.Helper()
		if got := show(i); !strings.Contains(got, "<title>"+title+"<") || !strings.Contains(got, `start="`+at(start)+`"`) {
			t.Errorf("channel %d: want %s at %s, got %q", i, title, at(start), got)
		}
	}
	want(0, "One g1", 0)
	if got := column(e.xc(admin.Token, v.ID)("get_live_streams"), "stream_icon"); got != "https://img.example/one.png,,https://img.example/own.png" {
		t.Error("logos:", got)
	}
	e.expect(e.do("PATCH", path, admin.Token, map[string]any{"guideOrder": []string{v.Guides[1].ID, v.Guides[0].ID}}), 200)
	want(0, "One g2", 0)

	var found struct {
		Channels []struct{ Ref, Name, Host string }
		Total    int
	}
	e.expect(e.do("GET", path+"/guide-channels?q=hd%20far", admin.Token, nil), 200).json(t, &found)
	if len(found.Channels) != 2 || found.Total != 4 || found.Channels[0].Name != "Far away HD" {
		t.Fatalf("%+v", found)
	}
	var l channelList
	e.expect(e.do("GET", path+"/channels", admin.Token, nil), 200).json(t, &l)
	edits := map[string]any{"shift": 60, "channels": map[string]any{
		l.Channels[0].ID: map[string]any{"shift": -90},
		l.Channels[1].ID: map[string]any{"guide": found.Channels[1].Ref, "logo": "https://img.example/new.png"},
		l.Channels[2].ID: map[string]any{"guide": "-"},
	}}
	e.expect(e.do("PUT", path+"/edits", admin.Token, edits), 200)
	want(0, "One g2", -30*time.Minute)
	want(1, "Far g1", time.Hour)
	if got := show(2); got != "" {
		t.Error("a channel without a guide shows", got)
	}
	if got := column(e.xc(admin.Token, v.ID)("get_live_streams"), "stream_icon"); !strings.Contains(got, "new.png") {
		t.Error("logos:", got)
	}
	// Its guide link is gone: the same id in another guide will do.
	e.expect(e.do("PATCH", path, admin.Token, map[string]any{"removeGuide": v.Guides[0].ID}), 200)
	want(1, "Far g2", time.Hour)
	for _, bad := range []map[string]any{{"shift": 721}, {"channels": map[string]any{"1": map[string]any{"logo": "javascript:x"}}}, {"channels": map[string]any{"1": map[string]any{"guide": "x"}}}} {
		e.expect(e.do("PUT", path+"/edits", admin.Token, bad), 400)
	}
}
