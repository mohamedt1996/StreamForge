package app

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strings"
	"testing"
)

func TestChannelFacts(t *testing.T) {
	for _, x := range []struct{ entry, country, languages, quality string }{
		{`tvg-id="BBCOne.uk@SD" group-title="General",BBC One (1080p) [Geo-blocked]`, "GB", "", "fhd"},
		{`tvg-id="KTV1.kw" tvg-country="KW" tvg-language="Arabic;English",KTV1`, "KW", "Arabic,English", ""},
		{`tvg-country="AE;EG;SA" tvg-language="ara" ,Wide`, "", "ara", ""},
		{`tvg-language="العربية",Local`, "", "العربية", ""},
		{`tvg-id="One.tv@HD",One`, "", "", ""},
		{`tvg-id="ESPN.HD.us2",ESPN ᴴᴰ`, "US", "", "hd"},
		{`tvg-id="I10179.labs.zap2it.com",HBO`, "", "", ""},
		{`,|FR| TF1 UHD`, "FR", "", "4k"},
		{`,[DE] ARD`, "DE", "", ""},
		{`,USA - CNN 720p`, "US", "", "hd"},
		{`,AR: MBC 1 FHD`, "", "", "fhd"},
		{`,BE-IN Sports`, "", "", ""},
		{`,IT Crowd Channel`, "", "", ""},
		{`group-title="UK | Sports",Sky Sports 576i`, "GB", "", "sd"},
		{`group-title="Italy",Rai 5 Ⓢ`, "", "", "sd"},
		{`,Radio 1080 Shd`, "", "", ""},
		{`,Rotana Full HD`, "", "", "fhd"},
	} {
		p, err := parseM3U(strings.NewReader("#EXTM3U\n#EXTINF:-1 "+x.entry+"\nhttp://cdn.example/1\n"), "")
		if err != nil {
			t.Fatal(x.entry, err)
		}
		c := p.Channels[0]
		if got := [3]string{c.country(), strings.Join(c.languages(), ","), c.quality()}; got != [3]string{x.country, x.languages, x.quality} {
			t.Errorf("%s: %q", x.entry, got)
		}
	}
}

// The apps get what the playlist says of a channel, also after the owner renamed it, and hear about a check.
func TestChannelFactsReachTheApps(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	tv := e.login("admin", "correct horse", "androidtv")
	src := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/a":
			fmt.Fprintf(w, "#EXTM3U\n#EXTINF:-1 tvg-id=\"One.eg\" tvg-language=\"Arabic\",One HD\nhttp://%s/live\n", r.Host)
		case "/b":
			fmt.Fprintf(w, "#EXTM3U\n#EXTINF:-1,Two\nhttp://%s/live\n", r.Host)
		default:
			w.WriteHeader(http.StatusForbidden)
		}
	}))
	defer src.Close()
	var v playlistView
	e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "TV", "url": src.URL + "/a", "address": e.srv.URL}), 200).json(t, &v)
	e.waitPlaylist(admin.Token, v.ID)
	path := "/api/playlists/" + v.ID
	list := func() []map[string]any {
		var l struct{ Channels []map[string]any }
		e.expect(e.do("GET", path+"/channels", admin.Token, nil), 200).json(t, &l)
		return l.Channels
	}
	if c := list()[0]; c["from"] != "" || c["country"] != "EG" || c["quality"] != "hd" || !reflect.DeepEqual(c["languages"], []any{"Arabic"}) {
		t.Fatal(c)
	}
	e.expect(e.do("PATCH", path, admin.Token, map[string]any{"addUrl": src.URL + "/b"}), 200)
	e.waitPlaylist(admin.Token, v.ID)
	l := list()
	if len(l) != 2 || l[0]["from"] == "" || l[0]["from"] == l[1]["from"] || !reflect.DeepEqual(l[1]["languages"], []any{}) {
		t.Fatal(l)
	}
	id := l[0]["id"].(string)
	e.expect(e.do("PUT", path+"/edits", admin.Token, map[string]any{"channels": map[string]any{id: map[string]any{"name": "Mine"}}}), 200)
	call := e.xc(admin.Token, v.ID)
	one := call("get_live_streams")[0]
	if one["name"] != "Mine" || one["sf_country"] != "EG" || one["sf_quality"] != "hd" || !reflect.DeepEqual(one["sf_languages"], []any{"Arabic"}) || one["sf_state"] != nil {
		t.Fatal(one)
	}
	if two := call("get_live_streams")[1]; two["sf_country"] != nil || two["sf_languages"] != nil || two["sf_quality"] != nil {
		t.Fatal(two)
	}
	if got := e.changed(tv.Token, func() { e.expect(e.do("POST", path+"/check", admin.Token, nil), 200) }); !reflect.DeepEqual(got, []string{"channels:" + v.ID}) {
		t.Fatal("check:", got)
	}
	if got := column(call("get_live_streams"), "sf_state"); got != "blocked,blocked" {
		t.Fatal(got)
	}
}
