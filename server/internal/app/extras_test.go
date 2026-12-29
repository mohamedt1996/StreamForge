package app

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// fakeTelegram answers the bot calls and collects what was sent.
type fakeTelegram struct {
	*httptest.Server
	mu    sync.Mutex
	sent  []string
	start string
	fail  bool
}

func newFakeTelegram(t *testing.T) *fakeTelegram {
	f := &fakeTelegram{}
	f.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		if !strings.HasPrefix(r.URL.Path, "/botT0KEN/") || f.fail {
			fmt.Fprint(w, `{"ok":false,"description":"Unauthorized"}`)
			return
		}
		switch strings.TrimPrefix(r.URL.Path, "/botT0KEN/") {
		case "getMe":
			fmt.Fprint(w, `{"ok":true,"result":{"username":"sf_bot"}}`)
		case "getUpdates":
			fmt.Fprintf(w, `{"ok":true,"result":[{"message":{"text":"hi","chat":{"id":1}}},{"message":{"text":%q,"chat":{"id":42,"username":"mo_tg"}}}]}`, f.start)
		case "sendMessage":
			var m struct {
				Text string `json:"text"`
				Chat int64  `json:"chat_id"`
			}
			_ = json.NewDecoder(r.Body).Decode(&m)
			f.sent = append(f.sent, fmt.Sprintf("%d %s", m.Chat, m.Text))
			fmt.Fprint(w, `{"ok":true,"result":{}}`)
		}
	}))
	t.Cleanup(f.Close)
	return f
}

func (f *fakeTelegram) take() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	out := f.sent
	f.sent = nil
	return out
}

func TestMessages(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	tg := newFakeTelegram(t)
	e.app.notify.telegramAPI = tg.URL
	ctx := context.Background()
	if r := e.expect(e.do("PUT", "/api/admin/notify", admin.Token, map[string]any{"telegramToken": "bad"}), 400); strings.Contains(string(r.body), "bad") {
		t.Fatalf("token in answer: %s", r.body)
	}
	if r := e.expect(e.do("PUT", "/api/admin/notify", admin.Token, map[string]any{"telegramToken": "T0KEN"}), 200); strings.Contains(string(r.body), "T0KEN") || !strings.Contains(string(r.body), "sf_bot") {
		t.Fatalf("%s", r.body)
	}
	e.expect(e.do("POST", "/api/me/notify/telegram", admin.Token, map[string]any{"confirm": true}), 409)
	var link struct{ Link string }
	e.expect(e.do("POST", "/api/me/notify/telegram", admin.Token, map[string]any{}), 200).json(t, &link)
	e.expect(e.do("POST", "/api/me/notify/telegram", admin.Token, map[string]any{"confirm": true}), 404)
	tg.start = "/start " + strings.TrimPrefix(link.Link, "https://t.me/sf_bot?start=")
	e.expect(e.do("POST", "/api/me/notify/telegram", admin.Token, map[string]any{"confirm": true}), 200)
	e.expect(e.do("POST", "/api/me/notify/test", admin.Token, map[string]any{}), 204)
	if s := tg.take(); len(s) != 1 || !strings.HasPrefix(s[0], "42 ") {
		t.Fatalf("test message: %q", s)
	}

	// A provider that goes down is reported once, and once more when it is back.
	up := true
	var mu sync.Mutex
	d := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		if !up {
			w.WriteHeader(502)
		}
	}))
	defer d.Close()
	e.createConnection(admin.Token, "Home", d.URL)
	set := func(v bool) { mu.Lock(); up = v; mu.Unlock() }
	e.app.checkProviders(ctx)
	set(false)
	for range 5 {
		e.app.checkProviders(ctx)
	}
	set(true)
	e.app.checkProviders(ctx)
	tg.fail = true
	e.app.sendOutbox(ctx)
	tg.fail = false
	e.app.sendOutbox(ctx)
	if s := tg.take(); len(s) != 0 {
		t.Fatalf("no waiting after a failure: %q", s)
	}
	e.clock.Advance(2 * time.Minute)
	e.app.sendOutbox(ctx)
	if s := tg.take(); len(s) != 2 || !strings.Contains(s[0], "stopped") || !strings.Contains(s[1], "works again") {
		t.Fatalf("provider messages: %q", s)
	}

	// New episodes of a followed series, each once.
	now := e.app.now()
	meta := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/meta/series/tt0944947.json" {
			w.WriteHeader(404)
			return
		}
		ep := func(n int, at time.Time) string {
			return fmt.Sprintf(`{"season":1,"episode":%d,"name":"Part %d","released":%q}`, n, n, at.UTC().Format(time.RFC3339))
		}
		fmt.Fprintf(w, `{"meta":{"name":"Thrones","videos":[%s,{"season":"odd"},%s,%s]}}`, ep(1, now.Add(-time.Hour)), ep(2, now.Add(24*time.Hour)), ep(3, now.Add(90*24*time.Hour)))
	}))
	defer meta.Close()
	e.app.notify.metaAPI = meta.URL
	e.expect(e.do("PUT", "/api/me/notify", admin.Token, map[string]any{"episodes": true}), 200)
	e.push(admin.Token, rec{"collection": "favorites", "id": "default|series:tt0944947", "updatedAt": now.UnixMilli(), "data": map[string]any{"item": map[string]any{"type": "series", "imdbId": "tt0944947"}}})
	e.app.checkEpisodes(ctx)
	e.clock.Advance(25 * time.Hour)
	e.app.checkEpisodes(ctx)
	e.app.checkEpisodes(ctx)
	e.app.sendOutbox(ctx)
	if s := tg.take(); len(s) != 1 || !strings.Contains(s[0], "Thrones: season 1, episode 2 (Part 2)") {
		t.Fatalf("episodes: %q", s)
	}
}

// fakeSMTP accepts one mail per connection and returns it on the channel.
func fakeSMTP(t *testing.T) (int, chan string) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	got := make(chan string, 10)
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				in := bufio.NewScanner(c)
				fmt.Fprint(c, "220 hi\r\n")
				data, body := false, ""
				for in.Scan() {
					line := in.Text()
					switch {
					case data && line == ".":
						data = false
						got <- body
						fmt.Fprint(c, "250 ok\r\n")
					case data:
						body += line + "\n"
					case strings.HasPrefix(line, "EHLO"):
						fmt.Fprint(c, "250-x\r\n250 AUTH PLAIN\r\n")
					case strings.HasPrefix(line, "AUTH"):
						fmt.Fprint(c, "235 ok\r\n")
					case line == "DATA":
						data, body = true, ""
						fmt.Fprint(c, "354 go\r\n")
					case line == "QUIT":
						fmt.Fprint(c, "221 bye\r\n")
						return
					default:
						fmt.Fprint(c, "250 ok\r\n")
					}
				}
			}()
		}
	}()
	return l.Addr().(*net.TCPAddr).Port, got
}

func TestEmailNeedsConfirming(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	port, mails := fakeSMTP(t)
	e.expect(e.do("PUT", "/api/admin/notify", admin.Token, map[string]any{"smtpHost": "127.0.0.1", "smtpPort": port, "smtpUser": "u", "smtpPassword": "p", "smtpFrom": "StreamForge <sf@example.com>"}), 200)
	e.expect(e.do("POST", "/api/me/notify/email", admin.Token, map[string]any{"email": "x\r\nBcc: y@example.com"}), 400)
	e.expect(e.do("POST", "/api/me/notify/email", admin.Token, map[string]any{"email": "mo@example.com"}), 204)
	m := <-mails
	_, after, _ := strings.Cut(m, "code is ")
	if _, enc, ok := strings.Cut(m, "Subject: =?utf-8?q?"); ok {
		_, after, _ = strings.Cut(enc, "code_is_")
	}
	e.expect(e.do("POST", "/api/me/notify/email", admin.Token, map[string]any{"code": "1"}), 400)
	e.expect(e.do("POST", "/api/me/notify/email", admin.Token, map[string]any{"code": after[:6]}), 200)
	e.app.tell(admin.User.ID, "problems", "Ünicode\r\nBcc: x", "Körper")
	e.app.sendOutbox(context.Background())
	m = <-mails
	head, body, _ := strings.Cut(m, "\n\n")
	plain, _ := base64.StdEncoding.DecodeString(strings.ReplaceAll(body, "\n", ""))
	if strings.Contains(head, "\nBcc") || string(plain) != "Körper" || !strings.Contains(head, "To: <mo@example.com>") {
		t.Fatalf("mail: %s", m)
	}
}

func TestSealedFile(t *testing.T) {
	for _, n := range []int{0, 1, sealChunk - 1, sealChunk, sealChunk + 1, 3 * sealChunk} {
		plain := randBytes(n)
		var sealed, out bytes.Buffer
		if err := sealFile(&sealed, bytes.NewReader(plain), "correct horse"); err != nil {
			t.Fatal(err)
		}
		if err := openSealed(&out, bytes.NewReader(sealed.Bytes()), "correct horse"); err != nil || !bytes.Equal(out.Bytes(), plain) {
			t.Fatalf("%d bytes: %v", n, err)
		}
		if n == 3*sealChunk {
			cut := sealed.Bytes()[:len(sealMagic)+16+2*(sealChunk+16)]
			if err := openSealed(io.Discard, bytes.NewReader(cut), "correct horse"); !errors.Is(err, errPassphrase) {
				t.Fatalf("shortened file accepted: %v", err)
			}
			if err := openSealed(io.Discard, bytes.NewReader(sealed.Bytes()), "wrong"); !errors.Is(err, errPassphrase) {
				t.Fatalf("wrong passphrase accepted: %v", err)
			}
		}
	}
}

func TestOffsiteAndRestore(t *testing.T) {
	e := newTestEnv(t)
	admin := e.setupAdmin()
	var mu sync.Mutex
	files := map[string][]byte{}
	dav := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		if u, p, _ := r.BasicAuth(); u != "nas" || p != "secret" {
			w.WriteHeader(401)
			return
		}
		if r.Method == "PUT" {
			files[r.URL.Path], _ = io.ReadAll(r.Body)
			w.WriteHeader(201)
		} else {
			delete(files, r.URL.Path)
		}
	}))
	defer dav.Close()
	conf := func(pw string) map[string]any {
		return map[string]any{"kind": "webdav", "url": dav.URL + "/sf/", "user": "nas", "password": pw, "passphrase": "correct horse"}
	}
	e.expect(e.do("PUT", "/api/admin/backups/offsite", admin.Token, conf("nope")), 502)
	if r := e.expect(e.do("PUT", "/api/admin/backups/offsite", admin.Token, conf("secret")), 200); strings.Contains(string(r.body), "secret") || strings.Contains(string(r.body), "horse") {
		t.Fatalf("secrets returned: %s", r.body)
	}
	e.createUser(admin.Token, "before", nil)
	for range 9 {
		if _, err := e.app.createBackup(context.Background()); err != nil {
			t.Fatal(err)
		}
		e.app.offsiteMu.Lock() // wait for the copy started by saving
		e.app.offsiteMu.Unlock()
		e.app.copyBackups(context.Background())
	}
	st := e.app.offsiteStatus()
	mu.Lock()
	if len(files) != offsiteKeep || st.Error != "" {
		t.Fatalf("copies: %d %+v", len(files), st)
	}
	var sealed []byte
	for _, b := range files {
		sealed = b
	}
	mu.Unlock()
	e.createUser(admin.Token, "after", nil)

	restore := func(path string, body []byte, h map[string]string, token string) int {
		req, _ := http.NewRequest("POST", e.srv.URL+path, bytes.NewReader(body))
		b, _ := json.Marshal(h)
		req.Header.Set("X-Restore", base64.StdEncoding.EncodeToString(b))
		req.Header.Set("Authorization", "Bearer "+token)
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		res.Body.Close()
		return res.StatusCode
	}
	pw := "correct horse"
	for i, c := range []struct {
		body []byte
		h    map[string]string
		want int
	}{
		{sealed, map[string]string{"password": "x", "passphrase": "correct horse"}, 403},
		{sealed, map[string]string{"password": pw}, 400},
		{sealed, map[string]string{"password": pw, "passphrase": "wrong"}, 400},
		{[]byte("not a zip"), map[string]string{"password": pw}, 400},
		{sealed, map[string]string{"password": pw, "passphrase": "correct horse"}, 200},
	} {
		if got := restore("/api/admin/restore", c.body, c.h, admin.Token); got != c.want {
			t.Fatalf("restore %d: %d, want %d", i, got, c.want)
		}
	}
	if got := restore("/api/setup/restore", sealed, map[string]string{"passphrase": "correct horse"}, ""); got != 409 {
		t.Fatalf("setup restore on a used server: %d", got)
	}
	select {
	case <-e.app.Restart():
	default:
		t.Fatal("no restart asked for")
	}
	cfg := e.app.cfg
	e.app.Close()
	b, err := New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	if _, _, err := b.userByName("before"); err != nil {
		t.Fatal("restored user missing")
	}
	if _, _, err := b.userByName("after"); err == nil {
		t.Fatal("not restored")
	}
	if _, on := b.offsite(); !on {
		t.Fatal("the restored key doesn't fit")
	}
	if _, err := os.Stat(filepath.Join(cfg.DataDir, "before-restore", "streamforge.db")); err != nil {
		t.Fatal(err)
	}
}

func TestUpdateNotice(t *testing.T) {
	for _, c := range []struct {
		a, b string
		want bool
	}{{"0.1.58", "0.1.57", true}, {"0.1.9", "0.1.57", false}, {"v1.0.0", "0.9.9", true}, {"0.1.57", "0.1.57", false}, {"0.1.58", "dev", false}, {"", "0.1.1", false}} {
		if newerVersion(c.a, c.b) != c.want {
			t.Errorf("newer %q than %q", c.a, c.b)
		}
	}
	e := newTestEnv(t)
	admin := e.setupAdmin()
	gh := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, "/latest") {
			fmt.Fprint(w, `{"tag_name":"v0.1.60","html_url":"https://github.com/x"}`)
			return
		}
		fmt.Fprint(w, `{"commits":[{"commit":{"message":"Old thing\n\nbody"}},{"commit":{"message":"Merge x"}},{"commit":{"message":"New thing"}}]}`)
	}))
	defer gh.Close()
	e.app.releases, e.app.cfg.Version = gh.URL, "0.1.57"
	e.app.checkUpdate(context.Background())
	r := e.expect(e.do("GET", "/api/admin/update", admin.Token, nil), 200)
	if !strings.Contains(string(r.body), `"available":true`) || !strings.Contains(string(r.body), `["New thing","Old thing"]`) {
		t.Fatalf("%s", r.body)
	}
}

func TestS3Signature(t *testing.T) {
	// Checked against an independent implementation of Signature v4 (botocore).
	req, _ := http.NewRequest("PUT", "https://s3.example.com/bucket/a%20b.sfbackup", nil)
	signS3(req, "AKID", "SECRET", "eu-central-1", time.Date(2026, 1, 2, 3, 4, 5, 0, time.UTC))
	if got := req.Header.Get("Authorization"); !strings.HasSuffix(got, "Signature="+"4eed9d57938de7de09eb38e854a97ead3221cb5f7b9ee4e51b8a1bd989a326b6") {
		t.Fatal(got)
	}
}
