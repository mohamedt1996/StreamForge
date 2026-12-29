package app

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// liveServer is a Dispatcharr-like server: channel 1 streams TS and drops the line once, 2 is
// HLS, 3 is encrypted HLS, 4 is gone.
func liveServer(t *testing.T) (*httptest.Server, *atomic.Int32) {
	var opened atomic.Int32
	packet := append([]byte{0x47}, bytes.Repeat([]byte{1}, 187)...)
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/live/mo/pw/1":
			n := opened.Add(1)
			for i := 0; n > 1 || i < 5; i++ {
				if _, err := w.Write(packet); err != nil {
					return
				}
				w.(http.Flusher).Flush()
				select {
				case <-r.Context().Done():
					return
				case <-time.After(20 * time.Millisecond):
				}
			}
		case "/live/mo/pw/2":
			fmt.Fprint(w, "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"x.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=900,AUDIO=\"a\"\nsplit.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=200,CODECS=\"a,b\"\n/hls/low.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=500\n/hls/best.m3u8\n")
		case "/hls/best.m3u8":
			seq := opened.Add(1)
			fmt.Fprintf(w, "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:%d\n", seq)
			for i := range int32(5) {
				fmt.Fprintf(w, "#EXTINF:1,\nseg%d.ts\n", seq+i)
			}
		case "/live/mo/pw/3":
			fmt.Fprint(w, "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:1,\na.ts\n")
		case "/player_api.php":
			if r.URL.Query().Get("action") == "get_live_streams" {
				fmt.Fprint(w, `[{"stream_id":"1","num":7,"name":"One"}]`)
			} else {
				fmt.Fprintf(w, `{"epg_listings":[{"title":"TmV3cw==","start_timestamp":"%d","stop_timestamp":%d}]}`, time.Now().Unix(), time.Now().Add(time.Hour).Unix())
			}
		default:
			if n, ok := strings.CutPrefix(r.URL.Path, "/hls/seg"); ok {
				fmt.Fprintf(w, "G[%s]", strings.TrimSuffix(n, ".ts"))
				return
			}
			w.WriteHeader(404)
		}
	}))
	t.Cleanup(s.Close)
	return s, &opened
}

func (e *testEnv) recording(token, id string) recording {
	e.t.Helper()
	var r struct{ Recordings []recording }
	e.expect(e.do("GET", "/api/recordings", token, nil), 200).json(e.t, &r)
	for _, x := range r.Recordings {
		if x.ID == id {
			return x
		}
	}
	e.t.Fatalf("recording %s missing", id)
	return recording{}
}

func (e *testEnv) endRecording(token, id string) recording {
	e.t.Helper()
	for range 400 {
		if r := e.recording(token, id); r.Status != "scheduled" && r.Status != "recording" {
			return r
		}
		time.Sleep(25 * time.Millisecond)
	}
	e.t.Fatal("the recording never ended")
	return recording{}
}

func TestRecordings(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	live, _ := liveServer(t)
	mo := e.createUser(admin.Token, "mo", nil)
	conn := e.createConnection(admin.Token, "Home", live.URL)
	e.expect(e.do("PUT", "/api/admin/dispatcharr/"+conn.ID+"/users/"+mo.ID, admin.Token, map[string]any{"authMode": "xc", "username": "mo", "xcPassword": "pw"}), 200)
	s := e.login("mo", "password-mo", "ios")
	plan := func(channel int, length time.Duration) resp {
		now := e.app.now()
		return e.do("POST", "/api/recordings", s.Token, map[string]any{"serverId": conn.ID, "channelId": channel, "channel": "One", "title": "News", "startAt": now.UnixMilli(), "stopAt": now.Add(length).UnixMilli()})
	}
	e.expect(plan(1, time.Second), 403) // members only when the admin allows it
	e.expect(e.do("PUT", "/api/admin/recordings", s.Token, map[string]any{"members": true}), 403)
	e.expect(e.do("PUT", "/api/admin/recordings", admin.Token, map[string]any{"members": true}), 200)
	e.expect(plan(1, -time.Minute), 400)
	e.expect(plan(1, 13*time.Hour), 400)

	var ts, hls, locked recording
	e.expect(plan(1, 2500*time.Millisecond), 200).json(t, &ts)
	e.expect(plan(2, 3*time.Second), 200).json(t, &hls)
	e.expect(plan(3, 3*time.Second), 200).json(t, &locked)
	if r := e.endRecording(s.Token, locked.ID); r.Status != "failed" || !strings.Contains(r.Error, "encrypted") || r.Path != "" {
		t.Fatalf("encrypted: %+v", r)
	}
	r := e.endRecording(s.Token, ts.ID)
	if r.Status != "done" || r.Bytes <= 5*188 || r.Bytes%188 != 0 {
		t.Fatalf("a dropped line isn't picked up again: %+v", r)
	}
	req, _ := http.NewRequest("GET", e.srv.URL+r.Path, nil)
	req.Header.Set("Range", "bytes=188-191")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(res.Body)
	res.Body.Close()
	if res.StatusCode != 206 || b[0] != 0x47 || res.Header.Get("Content-Type") != "video/mp2t" {
		t.Fatalf("playing: %d %v", res.StatusCode, b)
	}
	e.expect(e.do("GET", strings.Replace(r.Path, "/recording.", "x/recording.", 1), "", nil), 404)

	r = e.endRecording(s.Token, hls.ID)
	file, _ := os.ReadFile(e.app.recordFile(hls.ID))
	want := ""
	var first int
	if _, err := fmt.Sscanf(string(file), "G[%d]", &first); err != nil {
		t.Fatalf("hls file %q", file)
	}
	for i := first; len(want) < len(file); i++ {
		want += fmt.Sprintf("G[%d]", i)
	}
	if string(file) != want || len(file) < 16 || r.Status != "done" {
		t.Fatalf("segments missing or twice: %q %+v", file, r)
	}

	// Someone else's recording and source stay theirs.
	e.expect(e.do("DELETE", "/api/recordings/"+ts.ID, admin.Token, nil), 404)
	e.expect(e.do("POST", "/api/recordings", admin.Token, map[string]any{"serverId": conn.ID, "channelId": 1, "startAt": 1, "stopAt": e.app.now().Add(time.Hour).UnixMilli()}), 404)
	e.expect(e.do("DELETE", "/api/recordings/"+ts.ID, s.Token, nil), 204)
	if _, err := os.Stat(e.app.recordFile(ts.ID)); err == nil {
		t.Fatal("file not deleted")
	}

	// The web page's pickers.
	if b := e.expect(e.do("GET", "/api/record/sources", s.Token, nil), 200).body; !strings.Contains(string(b), "Home") {
		t.Fatalf("%s", b)
	}
	base := "/api/record/sources/" + conn.ID + "/channels"
	if b := e.expect(e.do("GET", base, s.Token, nil), 200).body; !strings.Contains(string(b), `{"id":1,"num":7,"name":"One"}`) {
		t.Fatalf("%s", b)
	}
	if b := e.expect(e.do("GET", base+"/1/guide", s.Token, nil), 200).body; !strings.Contains(string(b), `"title":"News"`) {
		t.Fatalf("%s", b)
	}
}

func TestRecordingSpaceAndRestart(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	live, _ := liveServer(t)
	conn := e.createConnection(admin.Token, "Home", live.URL)
	e.expect(e.do("PUT", "/api/admin/dispatcharr/"+conn.ID+"/users/"+admin.User.ID, admin.Token, map[string]any{"authMode": "xc", "username": "mo", "xcPassword": "pw"}), 200)
	plan := func(length time.Duration) (r recording) {
		now := e.app.now()
		e.expect(e.do("POST", "/api/recordings", admin.Token, map[string]any{"serverId": conn.ID, "channelId": 1, "startAt": now.UnixMilli(), "stopAt": now.Add(length).UnixMilli()}), 200).json(t, &r)
		return r
	}
	if err := e.app.metaSet("recordings_gb", "0"); err != nil {
		t.Fatal(err)
	}
	if r := e.endRecording(admin.Token, plan(time.Minute).ID); r.Status != "failed" || !strings.Contains(r.Error, "full") {
		t.Fatalf("full: %+v", r)
	}
	_ = e.app.metaSet("recordings_gb", "1")
	a, b := plan(4*time.Second), plan(time.Hour)
	time.Sleep(300 * time.Millisecond)
	e.expect(e.do("POST", "/api/recordings/"+b.ID+"/stop", admin.Token, map[string]any{}), 204)
	if r := e.endRecording(admin.Token, b.ID); r.Status != "done" {
		t.Fatalf("stopped by hand: %+v", r)
	}
	cfg := e.app.cfg
	e.app.Close()
	before, _ := os.Stat(e.app.recordFile(a.ID))
	again, err := New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer again.Close()
	again.recordTick(context.Background())
	for range 300 {
		list, _ := again.loadRecordings(`id = ?`, a.ID)
		if list[0].Status == "done" {
			if list[0].Bytes <= before.Size() {
				t.Fatalf("nothing added after the restart: %+v", list[0])
			}
			return
		}
		time.Sleep(25 * time.Millisecond)
	}
	t.Fatal("not continued after a restart")
}

func TestLimitsAndHistory(t *testing.T) {
	cairo, _ := time.LoadLocation("Africa/Cairo")
	at := func(h, m int) time.Time { return time.Date(2026, 12, 29, h, m, 0, 0, cairo) }
	l := watchLimits{Minutes: 60, From: "07:00", To: "20:00", Zone: "Africa/Cairo"}
	for _, c := range []struct {
		now     time.Time
		watched int64
		ok      bool
		reason  string
	}{{at(6, 59), 0, false, "hours"}, {at(7, 0), 0, true, ""}, {at(19, 59), 3599, true, ""}, {at(20, 0), 0, false, "hours"}, {at(12, 0), 3600, false, "time"}} {
		if r := l.check(c.now.UTC(), c.watched); r.Allowed != c.ok || r.Reason != c.reason {
			t.Errorf("%v after %d s: %+v", c.now, c.watched, r)
		}
	}
	night := watchLimits{From: "18:00", To: "01:00", Zone: "Africa/Cairo"}
	if r := night.check(at(23, 0), 0); !r.Allowed || r.Until != at(23, 0).Add(2*time.Hour).UnixMilli() {
		t.Errorf("past midnight: %+v", r)
	}
	if night.check(at(2, 0), 0).Allowed {
		t.Error("after the end")
	}

	e := newTestEnv(t)
	admin := e.setupAdmin()
	e.createUser(admin.Token, "mo", nil)
	s := e.login("mo", "password-mo", "ios")
	play := func(secs int) (r watchAnswer) {
		e.expect(e.do("POST", "/api/playing", s.Token, map[string]any{"profile": "KID", "seconds": secs, "zone": "Africa/Cairo", "kind": "live", "title": "Cartoons"}), 200).json(t, &r)
		return r
	}
	if r := play(60); !r.Allowed || r.Remaining != nil {
		t.Fatalf("no limits yet: %+v", r)
	}
	e.expect(e.do("PUT", "/api/limits/kid", s.Token, map[string]any{"minutes": 2, "zone": "Nowhere"}), 400)
	e.expect(e.do("PUT", "/api/limits/kid", s.Token, map[string]any{"minutes": 2, "zone": "Africa/Cairo"}), 200)
	if r := play(30); !r.Allowed || *r.Remaining != 30 {
		t.Fatalf("%+v", r)
	}
	if r := play(30); r.Allowed || r.Reason != "time" {
		t.Fatalf("%+v", r)
	}
	e.expect(e.do("DELETE", "/api/history", s.Token, nil), 204)
	if play(0).Allowed {
		t.Fatal("clearing the history lifted the limit")
	}
	e.expect(e.do("PUT", "/api/limits/kid", s.Token, map[string]any{"addToday": 30}), 200)
	if r := play(60); !r.Allowed || *r.Remaining != 29*60 {
		t.Fatalf("extra time: %+v", r)
	}
	e.clock.Advance(48 * time.Hour)
	if r := play(0); *r.Remaining != 120 {
		t.Fatalf("extra time is only for one day: %+v", r)
	}
	url := "/api/history?user=" + s.User.ID
	if b := e.expect(e.do("GET", url, admin.Token, nil), 200).body; !strings.Contains(string(b), `"title":"Cartoons"`) {
		t.Fatalf("%s", b)
	}
	e.expect(e.do("GET", "/api/history?user="+admin.User.ID, s.Token, nil), 403)
}

func TestSharedListsAndRequests(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	tg := newFakeTelegram(t)
	e.app.notify.telegramAPI = tg.URL
	e.expect(e.do("PUT", "/api/admin/notify", admin.Token, map[string]any{"telegramToken": "T0KEN"}), 200)
	users := map[string]loginResponse{}
	for i, n := range []string{"mo", "sara", "tom"} {
		e.createUser(admin.Token, n, nil)
		users[n] = e.login(n, "password-"+n, "ios")
		_ = e.app.saveNotifyUser(users[n].User.ID, notifyUser{TelegramChat: int64(i + 1), Requests: true})
	}
	_ = e.app.saveNotifyUser(admin.User.ID, notifyUser{TelegramChat: 9, Requests: true})
	mo, sara, tom := users["mo"].Token, users["sara"].Token, users["tom"].Token
	var l sharedList
	e.expect(e.do("POST", "/api/lists", mo, map[string]any{"name": "Movie night", "members": []string{"nobody"}}), 400)
	e.expect(e.do("POST", "/api/lists", mo, map[string]any{"name": "Movie night", "members": []string{"Sara"}}), 200).json(t, &l)
	film := map[string]any{"type": "movie", "title": "Dune", "year": 2021, "imdbId": "tt1160419"}
	e.expect(e.do("POST", "/api/lists/"+l.ID+"/items", sara, map[string]any{"item": film}), 200)
	e.expect(e.do("POST", "/api/lists/"+l.ID+"/items", sara, map[string]any{"item": map[string]any{"type": "movie", "title": "x"}}), 400)
	e.expect(e.do("POST", "/api/lists/"+l.ID+"/items", tom, map[string]any{"item": film}), 404)
	e.expect(e.do("PATCH", "/api/lists/"+l.ID, sara, map[string]any{"name": "Mine"}), 404)
	var all struct{ Lists []sharedList }
	e.expect(e.do("GET", "/api/lists", mo, nil), 200).json(t, &all)
	if len(all.Lists) != 1 || len(all.Lists[0].Items) != 1 || all.Lists[0].Items[0].AddedBy != "sara" || strings.Join(all.Lists[0].Members, ",") != "mo,sara" {
		t.Fatalf("%+v", all)
	}
	e.expect(e.do("DELETE", "/api/lists/"+l.ID, sara, nil), 204) // leaves
	e.expect(e.do("GET", "/api/lists", mo, nil), 200).json(t, &all)
	if len(all.Lists) != 1 || len(all.Lists[0].Members) != 1 {
		t.Fatalf("leaving: %+v", all)
	}

	var q requestView
	e.expect(e.do("POST", "/api/requests", sara, map[string]any{"item": film, "note": "please"}), 200).json(t, &q)
	e.expect(e.do("POST", "/api/requests", sara, map[string]any{"item": film}), 200)
	e.expect(e.do("PATCH", "/api/requests/"+q.ID, sara, map[string]any{"status": "added"}), 403)
	e.expect(e.do("PATCH", "/api/requests/"+q.ID, admin.Token, map[string]any{"status": "added", "answer": "Enjoy"}), 200)
	var reqs struct{ Requests []requestView }
	e.expect(e.do("GET", "/api/requests", tom, nil), 200).json(t, &reqs)
	if len(reqs.Requests) != 0 {
		t.Fatal("another user's request")
	}
	e.app.sendOutbox(context.Background())
	if s := tg.take(); len(s) != 2 || !strings.HasPrefix(s[0], "9 ") || !strings.Contains(s[0], "sara asks for Dune (2021). please") || !strings.HasPrefix(s[1], "2 ") || !strings.Contains(s[1], "is ready to watch. Enjoy") {
		t.Fatalf("messages: %q", s)
	}
}
