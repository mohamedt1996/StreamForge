package app

import (
	"bytes"
	"context"
	"crypto/tls"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime"
	"net"
	"net/http"
	"net/mail"
	"net/smtp"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Messages by Telegram and email (PROTOCOL.md §9): server problems for admins, playlist problems,
// new episodes and requests. The admin enters the bot and mail server; each user connects themself.

func migrateNotify(db *sql.DB) error {
	for _, q := range []string{
		`CREATE TABLE IF NOT EXISTS notify (user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE, config TEXT NOT NULL)`,
		`CREATE TABLE IF NOT EXISTS outbox (
 id INTEGER PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, channel TEXT NOT NULL,
 subject TEXT NOT NULL, body TEXT NOT NULL, tries INTEGER NOT NULL DEFAULT 0, next_at INTEGER NOT NULL)`,
		`CREATE TABLE IF NOT EXISTS alert_state (
 key TEXT PRIMARY KEY, seen_ok INTEGER NOT NULL DEFAULT 0, fails INTEGER NOT NULL DEFAULT 0, told INTEGER NOT NULL DEFAULT 0)`,
		`CREATE TABLE IF NOT EXISTS episode_sent (
 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, episode TEXT NOT NULL, sent_at INTEGER NOT NULL, PRIMARY KEY(user_id, episode))`,
	} {
		if _, err := db.Exec(q); err != nil {
			return err
		}
	}
	return nil
}

type notifyServer struct {
	TelegramToken string `json:"telegramToken"`
	TelegramBot   string `json:"telegramBot"` // username, read from Telegram
	SMTPHost      string `json:"smtpHost"`
	SMTPPort      int    `json:"smtpPort"`
	SMTPUser      string `json:"smtpUser"`
	SMTPPassword  string `json:"smtpPassword"`
	SMTPFrom      string `json:"smtpFrom"`
}

type notifyUser struct {
	TelegramChat  int64  `json:"telegramChat"`
	TelegramName  string `json:"telegramName"`
	Email         string `json:"email"`
	Problems      bool   `json:"problems"`
	Episodes      bool   `json:"episodes"`
	Requests      bool   `json:"requests"`
	EpisodesSince int64  `json:"episodesSince"`
}

type notifyPending struct {
	code, email string
	expires     time.Time
}

type notifyState struct {
	mu       sync.Mutex
	telegram map[string]notifyPending // user → start code
	email    map[string]notifyPending
	sending  sync.Mutex

	telegramAPI string // tests
	metaAPI     string
}

func (a *App) notifyServer() (s notifyServer) {
	if v := a.metaGet("notify_server"); v != "" {
		plain, err := a.decrypt("", "notify", "server", v)
		if err == nil {
			err = json.Unmarshal(plain, &s)
		}
		if err != nil {
			a.log.Printf("message settings: %v", err)
		}
	}
	return s
}

func (a *App) notifyUser(userID string) (u notifyUser, err error) {
	var v string
	if err = a.db.QueryRow(`SELECT config FROM notify WHERE user_id = ?`, userID).Scan(&v); errors.Is(err, sql.ErrNoRows) {
		return notifyUser{Problems: true, Requests: true}, nil
	} else if err != nil {
		return u, err
	}
	plain, err := a.decrypt(userID, "notify", "user", v)
	if err != nil {
		return u, err
	}
	return u, json.Unmarshal(plain, &u)
}

func (a *App) saveNotifyUser(userID string, u notifyUser) error {
	_, err := a.db.Exec(`INSERT INTO notify(user_id, config) VALUES (?, ?) ON CONFLICT(user_id) DO UPDATE SET config = excluded.config`,
		userID, a.encrypt(userID, "notify", "user", []byte(mustJSON(u))))
	return err
}

// tell queues a message for a user, on every channel they connected.
func (a *App) tell(userID, kind, subject, body string) {
	user, err := a.getUser(userID)
	if err != nil || user.Disabled {
		return
	}
	u, err := a.notifyUser(userID)
	if err != nil {
		a.log.Printf("message for %s: %v", user.Username, err)
		return
	}
	if (kind == "problems" && !u.Problems) || (kind == "episodes" && !u.Episodes) || (kind == "requests" && !u.Requests) {
		return
	}
	add := func(channel string) {
		if _, err := a.db.Exec(`INSERT INTO outbox(user_id, channel, subject, body, next_at) VALUES (?, ?, ?, ?, ?)`, userID, channel, subject, body, a.nowMs()); err != nil {
			a.log.Printf("message for %s: %v", user.Username, err)
		}
	}
	if u.TelegramChat != 0 {
		add("telegram")
	}
	if u.Email != "" {
		add("email")
	}
}

func (a *App) adminIDs() []string {
	ids, err := a.queryStrings(`SELECT id FROM users WHERE role = 'admin' AND disabled = 0`)
	if err != nil {
		a.log.Printf("admins: %v", err)
	}
	return ids
}

func (a *App) tellAdmins(kind, subject, body string) {
	for _, id := range a.adminIDs() {
		a.tell(id, kind, subject, body)
	}
}

// health tracks something that can break and tells the users once when it does (after `need`
// failures in a row) and once when it works again. Something that never worked isn't news.
func (a *App) health(key string, ok bool, need int, users []string, down, up string) {
	var seen, told bool
	var fails int
	if err := a.db.QueryRow(`SELECT seen_ok, fails, told FROM alert_state WHERE key = ?`, key).Scan(&seen, &fails, &told); err != nil && !errors.Is(err, sql.ErrNoRows) {
		a.log.Printf("health %s: %v", key, err)
		return
	}
	message := ""
	if ok {
		if told {
			message = up
		}
		if seen && fails == 0 && !told {
			return
		}
		seen, fails, told = true, 0, false
	} else {
		fails++
		if seen && !told && fails >= need {
			message, told = down, true
		}
	}
	if _, err := a.db.Exec(`INSERT INTO alert_state(key, seen_ok, fails, told) VALUES (?1, ?2, ?3, ?4)
		ON CONFLICT(key) DO UPDATE SET seen_ok = ?2, fails = ?3, told = ?4`, key, seen, fails, told); err != nil {
		a.log.Printf("health %s: %v", key, err)
		return
	}
	if message != "" {
		for _, id := range users {
			a.tell(id, "problems", a.cfg.Name, message)
		}
	}
}

// ---- sending --------------------------------------------------------------------------------------

func (a *App) sendOutbox(ctx context.Context) {
	if !a.notify.sending.TryLock() {
		return
	}
	defer a.notify.sending.Unlock()
	type message struct {
		id                           int64
		user, channel, subject, body string
		tries                        int
	}
	rows, err := a.db.Query(`SELECT id, user_id, channel, subject, body, tries FROM outbox WHERE next_at <= ? ORDER BY id LIMIT 50`, a.nowMs())
	if err != nil {
		a.log.Printf("messages: %v", err)
		return
	}
	var list []message
	for rows.Next() {
		var m message
		if err = rows.Scan(&m.id, &m.user, &m.channel, &m.subject, &m.body, &m.tries); err != nil {
			break
		}
		list = append(list, m)
	}
	rows.Close()
	if len(list) == 0 {
		return
	}
	srv := a.notifyServer()
	for _, m := range list {
		if ctx.Err() != nil {
			return
		}
		u, err := a.notifyUser(m.user)
		if err == nil {
			switch {
			case m.channel == "telegram" && u.TelegramChat != 0 && srv.TelegramToken != "":
				err = a.sendTelegram(ctx, srv, u.TelegramChat, m.subject+"\n"+m.body)
			case m.channel == "email" && u.Email != "" && srv.SMTPHost != "":
				err = a.sendMail(ctx, srv, u.Email, m.subject, m.body)
			}
		}
		if err != nil && ctx.Err() == nil {
			a.log.Printf("message by %s: %v", m.channel, err)
			if m.tries < 8 {
				wait := time.Minute << m.tries
				_, _ = a.db.Exec(`UPDATE outbox SET tries = tries + 1, next_at = ? WHERE id = ?`, a.now().Add(wait).UnixMilli(), m.id)
				continue
			}
		}
		if ctx.Err() == nil {
			_, _ = a.db.Exec(`DELETE FROM outbox WHERE id = ?`, m.id)
		}
	}
}

// telegram calls a bot method. Errors never contain the address: it holds the bot's token.
func (a *App) telegram(ctx context.Context, token, method string, in, out any) error {
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	body, _ := json.Marshal(in)
	req, err := http.NewRequestWithContext(ctx, "POST", a.notify.telegramAPI+"/bot"+url.PathEscape(token)+"/"+method, bytes.NewReader(body))
	if err != nil {
		return errors.New("Telegram: invalid token")
	}
	req.Header.Set("Content-Type", "application/json")
	res, err := a.httpClient.Do(req)
	if err != nil {
		return errors.New("Telegram can't be reached")
	}
	defer res.Body.Close()
	var r struct {
		OK          bool            `json:"ok"`
		Description string          `json:"description"`
		Result      json.RawMessage `json:"result"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 4<<20)).Decode(&r); err != nil {
		return errors.New("Telegram gave an unreadable answer")
	}
	if !r.OK {
		return fmt.Errorf("Telegram: %s", cleanText(r.Description, 200))
	}
	if out == nil {
		return nil
	}
	return json.Unmarshal(r.Result, out)
}

func (a *App) sendTelegram(ctx context.Context, srv notifyServer, chat int64, text string) error {
	if r := []rune(text); len(r) > 4000 {
		text = string(r[:4000]) + "…"
	}
	return a.telegram(ctx, srv.TelegramToken, "sendMessage", map[string]any{"chat_id": chat, "text": text, "disable_web_page_preview": true}, nil)
}

func (a *App) sendMail(ctx context.Context, srv notifyServer, to, subject, body string) error {
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	addr := net.JoinHostPort(srv.SMTPHost, strconv.Itoa(srv.SMTPPort))
	conn, err := (&net.Dialer{}).DialContext(ctx, "tcp", addr)
	if err != nil {
		return errors.New("the mail server can't be reached")
	}
	defer conn.Close()
	deadline, _ := ctx.Deadline()
	_ = conn.SetDeadline(deadline)
	tlsConf := &tls.Config{ServerName: srv.SMTPHost, MinVersion: tls.VersionTLS12}
	if srv.SMTPPort == 465 {
		conn = tls.Client(conn, tlsConf)
	}
	c, err := smtp.NewClient(conn, srv.SMTPHost)
	if err != nil {
		return fmt.Errorf("mail server: %w", err)
	}
	defer c.Close()
	if ok, _ := c.Extension("STARTTLS"); ok && srv.SMTPPort != 465 {
		if err := c.StartTLS(tlsConf); err != nil {
			return fmt.Errorf("mail server: %w", err)
		}
	}
	if srv.SMTPUser != "" {
		// PlainAuth refuses to send the password over a connection that isn't encrypted.
		if err := c.Auth(smtp.PlainAuth("", srv.SMTPUser, srv.SMTPPassword, srv.SMTPHost)); err != nil {
			return fmt.Errorf("mail server sign-in: %w", err)
		}
	}
	from, err := mail.ParseAddress(srv.SMTPFrom)
	if err != nil {
		return errors.New("the sender address isn't valid")
	}
	if err := c.Mail(from.Address); err != nil {
		return fmt.Errorf("mail server: %w", err)
	}
	if err := c.Rcpt(to); err != nil {
		return fmt.Errorf("mail server: %w", err)
	}
	w, err := c.Data()
	if err != nil {
		return fmt.Errorf("mail server: %w", err)
	}
	enc := base64.StdEncoding.EncodeToString([]byte(body))
	var b strings.Builder
	fmt.Fprintf(&b, "From: %s\r\nTo: <%s>\r\nSubject: %s\r\nDate: %s\r\nMessage-ID: <%s@streamforge>\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n",
		from.String(), to, mime.QEncoding.Encode("utf-8", cleanText(subject, 200)), a.now().Format(time.RFC1123Z), newID("m"))
	for len(enc) > 76 {
		b.WriteString(enc[:76] + "\r\n")
		enc = enc[76:]
	}
	b.WriteString(enc + "\r\n")
	if _, err := io.WriteString(w, b.String()); err != nil {
		return fmt.Errorf("mail server: %w", err)
	}
	if err := w.Close(); err != nil {
		return fmt.Errorf("mail server: %w", err)
	}
	_ = c.Quit()
	return nil
}

// ---- settings API ---------------------------------------------------------------------------------

func (a *App) handleNotifyServer(w http.ResponseWriter, r *http.Request, p *principal) {
	s := a.notifyServer()
	writeJSON(w, http.StatusOK, map[string]any{"telegramBot": s.TelegramBot, "smtpHost": s.SMTPHost, "smtpPort": s.SMTPPort, "smtpUser": s.SMTPUser, "smtpFrom": s.SMTPFrom, "smtpPasswordSet": s.SMTPPassword != ""})
}

func (a *App) handleSetNotifyServer(w http.ResponseWriter, r *http.Request, p *principal) {
	if !backupAccess(w, p) {
		return
	}
	var in struct {
		TelegramToken *string `json:"telegramToken"` // "" turns Telegram off
		SMTPHost      *string `json:"smtpHost"`      // "" turns email off
		SMTPPort      int     `json:"smtpPort"`
		SMTPUser      string  `json:"smtpUser"`
		SMTPPassword  *string `json:"smtpPassword"`
		SMTPFrom      string  `json:"smtpFrom"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	s := a.notifyServer()
	if in.TelegramToken != nil {
		s.TelegramToken, s.TelegramBot = strings.TrimSpace(*in.TelegramToken), ""
		if s.TelegramToken != "" {
			var me struct {
				Username string `json:"username"`
			}
			if err := a.telegram(r.Context(), s.TelegramToken, "getMe", map[string]any{}, &me); err != nil || me.Username == "" {
				msg := "Telegram doesn't know this bot token"
				if err != nil {
					msg = err.Error()
				}
				writeErr(w, http.StatusBadRequest, "telegram_failed", msg)
				return
			}
			s.TelegramBot = me.Username
		}
	}
	if in.SMTPHost != nil {
		host := strings.TrimSpace(*in.SMTPHost)
		if host == "" {
			s.SMTPHost, s.SMTPPort, s.SMTPUser, s.SMTPPassword, s.SMTPFrom = "", 0, "", "", ""
		} else {
			from, err := mail.ParseAddress(in.SMTPFrom)
			if err != nil || in.SMTPPort < 1 || in.SMTPPort > 65535 || strings.ContainsAny(host, " /:@") {
				writeErr(w, http.StatusBadRequest, "invalid_mail", "enter the mail server's name, its port and a valid sender address")
				return
			}
			if in.SMTPPassword != nil && *in.SMTPPassword != "" {
				s.SMTPPassword = *in.SMTPPassword
			} else if host != s.SMTPHost {
				s.SMTPPassword = "" // never hand a saved password to another server
			}
			s.SMTPHost, s.SMTPPort, s.SMTPUser, s.SMTPFrom = host, in.SMTPPort, strings.TrimSpace(in.SMTPUser), from.String()
		}
	}
	if err := a.metaSet("notify_server", a.encrypt("", "notify", "server", []byte(mustJSON(s)))); err != nil {
		writeInternal(w, a, "message settings", err)
		return
	}
	a.auditAdmin(p, "notify.server", "message settings changed")
	a.handleNotifyServer(w, r, p)
}

func (a *App) writeNotifyMe(w http.ResponseWriter, p *principal) {
	u, err := a.notifyUser(p.user.ID)
	if err != nil {
		writeInternal(w, a, "messages", err)
		return
	}
	s := a.notifyServer()
	writeJSON(w, http.StatusOK, map[string]any{"telegramBot": s.TelegramBot, "emailAvailable": s.SMTPHost != "",
		"telegram": u.TelegramName, "telegramOn": u.TelegramChat != 0, "email": u.Email, "problems": u.Problems, "episodes": u.Episodes, "requests": u.Requests})
}

func (a *App) handleNotifyMe(w http.ResponseWriter, r *http.Request, p *principal) {
	a.writeNotifyMe(w, p)
}

func (a *App) handleSetNotifyMe(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Problems, Episodes, Requests *bool
		RemoveTelegram, RemoveEmail  bool
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	u, err := a.notifyUser(p.user.ID)
	if err != nil {
		u = notifyUser{}
	}
	if in.Problems != nil {
		u.Problems = *in.Problems
	}
	if in.Requests != nil {
		u.Requests = *in.Requests
	}
	if in.Episodes != nil {
		if *in.Episodes && !u.Episodes {
			u.EpisodesSince = a.nowMs()
		}
		u.Episodes = *in.Episodes
	}
	if in.RemoveTelegram {
		u.TelegramChat, u.TelegramName = 0, ""
	}
	if in.RemoveEmail {
		u.Email = ""
	}
	if err := a.saveNotifyUser(p.user.ID, u); err != nil {
		writeInternal(w, a, "messages", err)
		return
	}
	a.writeNotifyMe(w, p)
}

// handleNotifyTelegram: without a body flag it starts linking and returns the bot link; with
// {"confirm": true} it looks for the user's "Start" press.
func (a *App) handleNotifyTelegram(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Confirm bool `json:"confirm"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	s := a.notifyServer()
	if s.TelegramToken == "" {
		writeErr(w, http.StatusConflict, "not_set_up", "the admin hasn't set up Telegram")
		return
	}
	if !in.Confirm {
		code := newID("")
		a.notify.mu.Lock()
		a.notify.telegram[p.user.ID] = notifyPending{code: code, expires: a.now().Add(30 * time.Minute)}
		a.notify.mu.Unlock()
		writeJSON(w, http.StatusOK, map[string]any{"link": "https://t.me/" + url.PathEscape(s.TelegramBot) + "?start=" + code})
		return
	}
	a.notify.mu.Lock()
	want := a.notify.telegram[p.user.ID]
	a.notify.mu.Unlock()
	if want.code == "" || a.now().After(want.expires) {
		writeErr(w, http.StatusConflict, "expired", "start connecting Telegram again")
		return
	}
	var updates []struct {
		Message struct {
			Text string `json:"text"`
			Chat struct {
				ID        int64  `json:"id"`
				Username  string `json:"username"`
				FirstName string `json:"first_name"`
			} `json:"chat"`
		} `json:"message"`
	}
	if err := a.telegram(r.Context(), s.TelegramToken, "getUpdates", map[string]any{"offset": -100, "allowed_updates": []string{"message"}}, &updates); err != nil {
		writeErr(w, http.StatusBadGateway, "telegram_failed", err.Error())
		return
	}
	for _, x := range updates {
		if x.Message.Text != "/start "+want.code {
			continue
		}
		u, err := a.notifyUser(p.user.ID)
		if err == nil {
			u.TelegramChat, u.TelegramName = x.Message.Chat.ID, cleanText(x.Message.Chat.Username, 60)
			if u.TelegramName == "" {
				u.TelegramName = cleanText(x.Message.Chat.FirstName, 60)
			}
			err = a.saveNotifyUser(p.user.ID, u)
		}
		if err != nil {
			writeInternal(w, a, "messages", err)
			return
		}
		a.notify.mu.Lock()
		delete(a.notify.telegram, p.user.ID)
		a.notify.mu.Unlock()
		a.writeNotifyMe(w, p)
		return
	}
	writeErr(w, http.StatusNotFound, "not_started", "press Start in the Telegram chat first, then try again")
}

// handleNotifyEmail: {"email"} mails a code, {"code"} confirms it, so nobody gets mail they didn't ask for.
func (a *App) handleNotifyEmail(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Email string `json:"email"`
		Code  string `json:"code"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	key := "mail|" + p.user.ID
	if blocked, retry := a.pwLimiter.blocked(key); blocked {
		writeRateLimited(w, retry)
		return
	}
	a.pwLimiter.hit(key)
	s := a.notifyServer()
	if s.SMTPHost == "" {
		writeErr(w, http.StatusConflict, "not_set_up", "the admin hasn't set up email")
		return
	}
	if in.Code == "" {
		addr, err := mail.ParseAddress(strings.TrimSpace(in.Email))
		if err != nil || strings.ContainsAny(addr.Address, "\r\n<>") || len(addr.Address) > 254 {
			writeErr(w, http.StatusBadRequest, "invalid_email", "enter a valid email address")
			return
		}
		code := totpCode(randBytes(20), 1)
		if err := a.sendMail(r.Context(), s, addr.Address, a.cfg.Name+": your code is "+code, "Type "+code+" on the StreamForge page to get messages at this address. If you didn't ask for this, do nothing."); err != nil {
			writeErr(w, http.StatusBadGateway, "mail_failed", err.Error())
			return
		}
		a.notify.mu.Lock()
		a.notify.email[p.user.ID] = notifyPending{code: code, email: addr.Address, expires: a.now().Add(30 * time.Minute)}
		a.notify.mu.Unlock()
		w.WriteHeader(http.StatusNoContent)
		return
	}
	a.notify.mu.Lock()
	want := a.notify.email[p.user.ID]
	a.notify.mu.Unlock()
	if want.code == "" || a.now().After(want.expires) || cleanCode(in.Code) != want.code {
		writeErr(w, http.StatusBadRequest, "wrong_code", "that code isn't right or has expired")
		return
	}
	u, err := a.notifyUser(p.user.ID)
	if err == nil {
		u.Email = want.email
		err = a.saveNotifyUser(p.user.ID, u)
	}
	if err != nil {
		writeInternal(w, a, "messages", err)
		return
	}
	a.notify.mu.Lock()
	delete(a.notify.email, p.user.ID)
	a.notify.mu.Unlock()
	a.writeNotifyMe(w, p)
}

func (a *App) handleNotifyTest(w http.ResponseWriter, r *http.Request, p *principal) {
	key := "mail|" + p.user.ID
	if blocked, retry := a.pwLimiter.blocked(key); blocked {
		writeRateLimited(w, retry)
		return
	}
	a.pwLimiter.hit(key)
	u, err := a.notifyUser(p.user.ID)
	if err != nil {
		writeInternal(w, a, "messages", err)
		return
	}
	s := a.notifyServer()
	const text = "Messages from your StreamForge server work."
	sent := false
	if u.TelegramChat != 0 && s.TelegramToken != "" {
		err, sent = a.sendTelegram(r.Context(), s, u.TelegramChat, text), true
	}
	if err == nil && u.Email != "" && s.SMTPHost != "" {
		err, sent = a.sendMail(r.Context(), s, u.Email, a.cfg.Name, text), true
	}
	if err != nil {
		writeErr(w, http.StatusBadGateway, "send_failed", err.Error())
		return
	}
	if !sent {
		writeErr(w, http.StatusConflict, "not_set_up", "connect Telegram or an email address first")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// ---- what is watched --------------------------------------------------------------------------------

// checkProviders asks every Dispatcharr server for any answer at all.
func (a *App) checkProviders(ctx context.Context) {
	rows, err := a.db.Query(`SELECT id, name, url FROM dispatcharr_servers`)
	if err != nil {
		a.log.Printf("provider check: %v", err)
		return
	}
	var list [][3]string
	for rows.Next() {
		var x [3]string
		if rows.Scan(&x[0], &x[1], &x[2]) == nil {
			list = append(list, x)
		}
	}
	rows.Close()
	for _, x := range list {
		c, cancel := context.WithTimeout(ctx, 10*time.Second)
		req, err := http.NewRequestWithContext(c, "GET", x[2], nil)
		ok := false
		if err == nil {
			var res *http.Response
			if res, err = a.httpClient.Do(req); err == nil {
				res.Body.Close()
				ok = res.StatusCode < 500
			}
		}
		cancel()
		if ctx.Err() != nil {
			return
		}
		a.health("dispatcharr:"+x[0], ok, 3, a.adminIDs(), "Dispatcharr "+x[1]+" stopped answering.", "Dispatcharr "+x[1]+" works again.")
	}
}

type episodeInfo struct {
	Season   int       `json:"season"`
	Episode  int       `json:"episode"`
	Number   int       `json:"number"`
	Name     string    `json:"name"`
	Title    string    `json:"title"`
	Released time.Time `json:"released"`
}

// seriesEpisodes reads a series' episodes from Cinemeta, the catalogue the apps use too.
func (a *App) seriesEpisodes(ctx context.Context, imdb string) (string, []episodeInfo, error) {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, "GET", a.notify.metaAPI+"/meta/series/"+imdb+".json", nil)
	if err != nil {
		return "", nil, err
	}
	res, err := a.httpClient.Do(req)
	if err != nil {
		return "", nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return "", nil, fmt.Errorf("status %d", res.StatusCode)
	}
	var r struct {
		Meta struct {
			Name   string            `json:"name"`
			Videos []json.RawMessage `json:"videos"`
		} `json:"meta"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 16<<20)).Decode(&r); err != nil {
		return "", nil, err
	}
	var out []episodeInfo
	for _, raw := range r.Meta.Videos {
		var e episodeInfo
		if json.Unmarshal(raw, &e) != nil { // one odd entry doesn't spoil the rest
			continue
		}
		if e.Episode == 0 {
			e.Episode = e.Number
		}
		if e.Name == "" {
			e.Name = e.Title
		}
		out = append(out, e)
	}
	return cleanText(r.Meta.Name, 200), out, nil
}

// checkEpisodes tells users about episodes that came out for series on their watchlist, or that
// they watched in the last 60 days.
func (a *App) checkEpisodes(ctx context.Context) {
	users, err := a.queryStrings(`SELECT n.user_id FROM notify n JOIN users u ON u.id = n.user_id WHERE u.disabled = 0`)
	if err != nil {
		a.log.Printf("episodes: %v", err)
		return
	}
	type follower struct {
		id    string
		since int64
	}
	follow := map[string][]follower{}
	now := a.now()
	for _, id := range users {
		u, err := a.notifyUser(id)
		if err != nil || !u.Episodes || (u.TelegramChat == 0 && u.Email == "") {
			continue
		}
		ids, err := a.queryStrings(`SELECT DISTINCT json_extract(data, '$.item.imdbId') FROM records WHERE user_id = ? AND deleted = 0
			AND json_extract(data, '$.item.type') = 'series' AND json_extract(data, '$.item.imdbId') LIKE 'tt%'
			AND (collection = 'favorites' OR (collection = 'progress' AND updated_at > ?))`, id, now.Add(-60*24*time.Hour).UnixMilli())
		if err != nil {
			a.log.Printf("episodes: %v", err)
			continue
		}
		for _, x := range ids {
			if strings.Trim(x[2:], "0123456789") == "" {
				follow[x] = append(follow[x], follower{id, max(u.EpisodesSince, now.Add(-7*24*time.Hour).UnixMilli())})
			}
		}
	}
	lines := map[string][]string{}
	for imdb, people := range follow {
		if ctx.Err() != nil {
			return
		}
		name, eps, err := a.seriesEpisodes(ctx, imdb)
		if err != nil {
			continue // tried again next time; the 7 days leave room
		}
		for _, e := range eps {
			if e.Season == 0 || e.Released.IsZero() || e.Released.After(now) {
				continue
			}
			for _, f := range people {
				if e.Released.UnixMilli() < f.since {
					continue
				}
				res, err := a.db.Exec(`INSERT OR IGNORE INTO episode_sent(user_id, episode, sent_at) VALUES (?, ?, ?)`, f.id, fmt.Sprintf("%s:%d:%d", imdb, e.Season, e.Episode), now.UnixMilli())
				if err != nil {
					a.log.Printf("episodes: %v", err)
					continue
				}
				if n, _ := res.RowsAffected(); n == 1 {
					line := fmt.Sprintf("%s: season %d, episode %d", name, e.Season, e.Episode)
					if t := cleanText(e.Name, 200); t != "" {
						line += " (" + t + ")"
					}
					lines[f.id] = append(lines[f.id], line)
				}
			}
		}
	}
	for id, l := range lines {
		subject := "New episode"
		if len(l) > 1 {
			subject = "New episodes"
		}
		a.tell(id, "episodes", subject, strings.Join(l, "\n"))
	}
	_, _ = a.db.Exec(`DELETE FROM episode_sent WHERE sent_at < ?`, now.Add(-30*24*time.Hour).UnixMilli())
}
