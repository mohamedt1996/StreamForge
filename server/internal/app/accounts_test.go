package app

import (
	"testing"
	"time"
)

func TestTwoStepSignIn(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	mo := e.createUser(admin.Token, "mo", nil)
	s := e.login("mo", "password-mo", "ios")
	e.expect(e.do("POST", "/api/me/twostep", s.Token, map[string]any{"password": "nope"}), 403)
	var start struct{ Secret, Link string }
	e.expect(e.do("POST", "/api/me/twostep", s.Token, map[string]any{"password": "password-mo"}), 200).json(t, &start)
	key, err := totpEncoding.DecodeString(start.Secret)
	if err != nil {
		t.Fatal(err)
	}
	code := func() string { return totpCode(key, e.app.now().Unix()/30) }
	in := func(password, code string) resp {
		return e.do("POST", "/api/auth/login", "", map[string]any{"username": "mo", "password": password, "code": code, "device": map[string]any{"name": "x", "platform": "ios"}})
	}
	e.expect(in("password-mo", ""), 200) // not on until a code was confirmed
	var on struct{ RecoveryCodes []string }
	e.expect(e.do("POST", "/api/me/twostep/enable", s.Token, map[string]any{"code": code()}), 200).json(t, &on)
	if len(on.RecoveryCodes) != 8 {
		t.Fatalf("recovery codes: %v", on.RecoveryCodes)
	}
	if r := e.expect(in("password-mo", ""), 401); r.code(t) != "code_required" {
		t.Fatalf("%s", r.body)
	}
	e.expect(in("password-mo", code()), 401) // each code works once
	e.clock.Advance(time.Minute)
	e.expect(in("password-mo", code()), 200)
	e.clock.Advance(time.Minute)
	e.expect(in("password-mo"+code(), ""), 200) // apps without a code field
	if r := e.expect(in("wrong", code()), 401); r.code(t) != "invalid_credentials" {
		t.Fatalf("%s", r.body)
	}
	e.expect(in("password-mo", on.RecoveryCodes[2]), 200)
	e.expect(in("password-mo", on.RecoveryCodes[2]), 401)
	e.expect(e.do("PATCH", "/api/users/"+mo.ID, admin.Token, map[string]any{"resetTwoStep": true}), 200)
	e.expect(in("password-mo", ""), 200)
	// RFC 6238 test vector (SHA-1, 59 s).
	if c := totpCode([]byte("12345678901234567890"), 1); c != "287082" {
		t.Fatalf("totp: %s", c)
	}
}

func TestInvitesAndGuests(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	conn := e.createConnection(admin.Token, "Home", "http://dispatcharr.lan")
	var pl playlistView
	e.expect(e.do("POST", "/api/playlists", admin.Token, map[string]any{"label": "TV", "address": e.srv.URL, "content": "#EXTM3U\n#EXTINF:-1,A\nhttps://a.example/a\n"}), 200).json(t, &pl)
	e.waitPlaylist(admin.Token, pl.ID)
	until := e.app.now().Add(48 * time.Hour).UnixMilli()
	var inv struct{ ID, Token string }
	e.expect(e.do("POST", "/api/admin/invites", admin.Token, map[string]any{"note": "Sara", "guestUntil": until, "playlists": []string{pl.ID},
		"dispatcharr": []any{map[string]any{"serverId": conn.ID, "authMode": "xc", "username": "u", "xcPassword": "p"}}}), 200).json(t, &inv)
	link := "/api/invite/" + inv.Token
	e.expect(e.do("GET", link, "", nil), 200)
	e.expect(e.do("GET", link+"x", "", nil), 404)
	body := func(name string) map[string]any { return map[string]any{"username": name, "password": "password-1"} }
	e.expect(e.do("POST", link, "", body("admin")), 409) // taken: the invite stays usable
	var s loginResponse
	e.expect(e.do("POST", link, "", body("sara")), 200).json(t, &s)
	e.expect(e.do("POST", link, "", body("tom")), 404)
	pull := e.pullAll(s.Token)
	if s.User.Role != "member" || findRec(pull, "servers", conn.ID) == nil || findRec(pull, "servers", pl.ID) == nil {
		t.Fatalf("invited account: %+v %+v", s.User, pull)
	}
	// The guest account ends on its date, even before the server gets round to disabling it.
	e.clock.Advance(49 * time.Hour)
	e.expect(e.do("GET", "/api/me", s.Token, nil), 401)
	e.expect(e.do("POST", "/api/auth/login", "", body("sara")), 403)
	e.app.expireUsers()
	if u, _ := e.app.getUser(s.User.ID); !u.Disabled {
		t.Fatal("guest not disabled")
	}
	e.expect(e.do("PATCH", "/api/users/"+s.User.ID, admin.Token, map[string]any{"disabled": false}), 200)
	e.expect(e.do("POST", "/api/auth/login", "", body("sara")), 200)

	e.expect(e.do("POST", "/api/admin/invites", admin.Token, map[string]any{"days": 1}), 200).json(t, &inv)
	e.clock.Advance(25 * time.Hour)
	e.expect(e.do("GET", "/api/invite/"+inv.Token, "", nil), 404)
}
