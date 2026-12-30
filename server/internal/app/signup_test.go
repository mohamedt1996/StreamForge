package app

import (
	"net/http/httptest"
	"testing"
)

func TestSignupModes(t *testing.T) {
	e := newTestEnv(t, func(c *Config) { c.HomeSignup = true })
	body := func(name string) map[string]any {
		return map[string]any{"username": name, "password": "12345678", "device": device("p", "ios")}
	}
	if r := e.expect(e.do("POST", "/api/auth/signup", "", body("early")), 409); r.code(t) != "needs_setup" {
		t.Fatalf("before setup: %q", r.code(t))
	}
	admin := e.setupAdmin()

	// The test client is on loopback, so it counts as home.
	if r := e.expect(e.do("POST", "/api/auth/login", "", body("sara")), 401); r.code(t) != "no_account" {
		t.Fatalf("unknown name: %q", r.code(t))
	}
	var lr loginResponse
	e.expect(e.do("POST", "/api/auth/signup", "", body("sara")), 200).json(t, &lr)
	if lr.User.Role != "member" {
		t.Fatalf("role %q", lr.User.Role)
	}
	wrong := body("sara")
	wrong["password"] = "not-this-one"
	if r := e.expect(e.do("POST", "/api/auth/login", "", wrong), 401); r.code(t) != "invalid_credentials" {
		t.Fatalf("wrong password: %q", r.code(t))
	}

	e.expect(e.do("GET", "/api/admin/signup", lr.Token, nil), 403)
	e.expect(e.do("PUT", "/api/admin/signup", lr.Token, map[string]any{"mode": "anyone"}), 403)
	e.expect(e.do("PUT", "/api/admin/signup", admin.Token, map[string]any{"mode": "maybe"}), 400)
	e.expect(e.do("PUT", "/api/admin/signup", admin.Token, map[string]any{"mode": "off"}), 200)
	if r := e.expect(e.do("POST", "/api/auth/signup", "", body("tom")), 403); r.code(t) != "signup_disabled" {
		t.Fatalf("off: %q", r.code(t))
	}
	// With sign-up off, a name that exists and one that doesn't look the same.
	if r := e.expect(e.do("POST", "/api/auth/login", "", body("tom")), 401); r.code(t) != "invalid_credentials" {
		t.Fatalf("off, unknown name: %q", r.code(t))
	}
}

func TestFromHome(t *testing.T) {
	for ip, want := range map[string]bool{
		"192.168.8.20": true, "10.0.0.4": true, "172.17.0.1": true, "127.0.0.1": true, "100.101.102.103": true,
		"::1": true, "fd7a:115c:a1e0::1": true, "fe80::1%eth0": true, "::ffff:192.168.1.2": true,
		"203.0.113.9": false, "100.128.0.1": false, "2001:db8::1": false, "::ffff:8.8.8.8": false, "": false,
	} {
		if homeAddr(ip) != want {
			t.Errorf("%q: want %v", ip, want)
		}
	}
	direct, trusting := newTestEnv(t), newTestEnv(t, func(c *Config) { c.TrustProxy = true })
	r := httptest.NewRequest("GET", "/", nil)
	r.RemoteAddr = "172.17.0.1:5555"
	if !direct.app.fromHome(r) {
		t.Error("a direct connection from home")
	}
	r.Header.Set("X-Forwarded-For", "203.0.113.9")
	if direct.app.fromHome(r) || trusting.app.fromHome(r) {
		t.Error("someone on the internet, through a proxy at home")
	}
	r.Header.Set("X-Forwarded-For", "192.168.1.7")
	if direct.app.fromHome(r) || !trusting.app.fromHome(r) {
		t.Error("only a trusted proxy may say who is at home")
	}
}
