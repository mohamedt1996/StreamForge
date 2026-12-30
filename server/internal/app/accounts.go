package app

import (
	"crypto/hmac"
	"crypto/sha1"
	"database/sql"
	"encoding/base32"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"time"

	"golang.org/x/crypto/bcrypt"
)

// Two-step sign-in, invite links and guest accounts (PROTOCOL.md §8).

func migrateAccounts(db *sql.DB) error {
	if err := addColumn(db, "users", "expires_at", "INTEGER NOT NULL DEFAULT 0"); err != nil {
		return err
	}
	for _, q := range []string{
		`CREATE TABLE IF NOT EXISTS two_step (
 user_id   TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
 secret    TEXT NOT NULL,
 enabled   INTEGER NOT NULL DEFAULT 0,
 last_step INTEGER NOT NULL DEFAULT 0,
 recovery  TEXT NOT NULL DEFAULT '[]'
)`,
		`CREATE TABLE IF NOT EXISTS invites (
 id          TEXT PRIMARY KEY,
 token_hash  TEXT NOT NULL UNIQUE,
 creator_id  TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 note        TEXT NOT NULL DEFAULT '',
 setup       TEXT NOT NULL,
 guest_until INTEGER NOT NULL DEFAULT 0,
 expires_at  INTEGER NOT NULL,
 used_at     INTEGER NOT NULL DEFAULT 0,
 used_by     TEXT NOT NULL DEFAULT '',
 created_at  INTEGER NOT NULL
)`,
	} {
		if _, err := db.Exec(q); err != nil {
			return err
		}
	}
	return nil
}

// ---- guests -----------------------------------------------------------------------------------

// expireUsers disables guest accounts whose date has passed and signs their devices out.
func (a *App) expireUsers() {
	ids, err := a.queryStrings(`SELECT id FROM users WHERE expires_at > 0 AND expires_at <= ? AND disabled = 0 AND role <> 'admin'`, a.nowMs())
	if err != nil {
		a.log.Printf("guest accounts: %v", err)
		return
	}
	for _, id := range ids {
		u, err := a.getUser(id)
		if err != nil {
			continue
		}
		if _, err := a.db.Exec(`UPDATE users SET disabled = 1 WHERE id = ?`, id); err != nil {
			a.log.Printf("end guest account: %v", err)
			continue
		}
		if _, err := a.deleteUserDevices(id); err != nil {
			a.log.Printf("end guest account: %v", err)
		}
		a.hub.notify(id)
		a.audit(u.ID, u.Username, "", "user.expired", "guest account ended", "")
	}
}

// ---- two-step sign-in ---------------------------------------------------------------------------

const twoStepAAD = "twostep"

var totpEncoding = base32.StdEncoding.WithPadding(base32.NoPadding)

func totpCode(secret []byte, step int64) string {
	var msg [8]byte
	binary.BigEndian.PutUint64(msg[:], uint64(step))
	m := hmac.New(sha1.New, secret)
	m.Write(msg[:])
	sum := m.Sum(nil)
	o := sum[len(sum)-1] & 0x0f
	return fmt.Sprintf("%06d", (binary.BigEndian.Uint32(sum[o:o+4])&0x7fffffff)%1000000)
}

type twoStep struct {
	secret   []byte
	enabled  bool
	lastStep int64
	recovery []string // hashes of unused recovery codes
}

func (a *App) loadTwoStep(userID string) (*twoStep, error) {
	var t twoStep
	var secret, recovery string
	err := a.db.QueryRow(`SELECT secret, enabled, last_step, recovery FROM two_step WHERE user_id = ?`, userID).Scan(&secret, &t.enabled, &t.lastStep, &recovery)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	if t.secret, err = a.decrypt(userID, twoStepAAD, "secret", secret); err != nil {
		return nil, err
	}
	return &t, json.Unmarshal([]byte(recovery), &t.recovery)
}

func cleanCode(s string) string {
	return strings.ToLower(strings.NewReplacer(" ", "", "-", "").Replace(strings.TrimSpace(s)))
}

// useCode accepts a current code, or a recovery code, once.
func (a *App) useCode(userID string, t *twoStep, code string) (bool, error) {
	code = cleanCode(code)
	if len(code) == 6 {
		now := a.now().Unix() / 30
		for _, step := range []int64{now - 1, now, now + 1} {
			if hmac.Equal([]byte(totpCode(t.secret, step)), []byte(code)) {
				res, err := a.db.Exec(`UPDATE two_step SET last_step = ? WHERE user_id = ? AND last_step < ?`, step, userID, step)
				if err != nil {
					return false, err
				}
				n, err := res.RowsAffected()
				return n == 1, err
			}
		}
		return false, nil
	}
	h := hashToken("recovery|" + code)
	for i, x := range t.recovery {
		if hmac.Equal([]byte(x), []byte(h)) {
			left := append(append([]string{}, t.recovery[:i]...), t.recovery[i+1:]...)
			res, err := a.db.Exec(`UPDATE two_step SET recovery = ? WHERE user_id = ? AND recovery = ?`, mustJSON(left), userID, mustJSON(t.recovery))
			if err != nil {
				return false, err
			}
			n, err := res.RowsAffected()
			return n == 1, err
		}
	}
	return false, nil
}

// checkPassword verifies a sign-in. needCode says the password was right but the second step is
// missing or wrong. Apps without a code field work too: the code goes right after the password.
func (a *App) checkPassword(userID string, hash []byte, password, code string) (ok, needCode bool, err error) {
	t, err := a.loadTwoStep(userID)
	if err != nil {
		return false, false, err
	}
	match := func(pw string) bool { return bcrypt.CompareHashAndPassword(hash, []byte(pw)) == nil }
	if t == nil || !t.enabled {
		return match(password), false, nil
	}
	if n := len(password) - 6; code == "" && n > 0 && strings.Trim(password[n:], "0123456789") == "" && match(password[:n]) {
		password, code = password[:n], password[n:]
	} else if !match(password) {
		return false, false, nil
	}
	if code == "" {
		return false, true, nil
	}
	ok, err = a.useCode(userID, t, code)
	return ok, !ok, err
}

// confirmPassword guards account changes made from a signed-in session.
func (a *App) confirmPassword(w http.ResponseWriter, p *principal, password string) bool {
	key := "pw|" + p.user.ID
	if blocked, retry := a.pwLimiter.blocked(key); blocked {
		writeRateLimited(w, retry)
		return false
	}
	hash, err := a.passHash(p.user.ID)
	if err != nil {
		writeInternal(w, a, "password lookup", err)
		return false
	}
	if bcrypt.CompareHashAndPassword(hash, []byte(password)) != nil {
		a.pwLimiter.hit(key)
		writeErr(w, http.StatusForbidden, "wrong_password", "that password is wrong")
		return false
	}
	return true
}

func (a *App) handleTwoStepStatus(w http.ResponseWriter, r *http.Request, p *principal) {
	t, err := a.loadTwoStep(p.user.ID)
	if err != nil {
		writeInternal(w, a, "two-step", err)
		return
	}
	left := 0
	if t != nil {
		left = len(t.recovery)
	}
	writeJSON(w, http.StatusOK, map[string]any{"enabled": t != nil && t.enabled, "recoveryLeft": left})
}

func (a *App) handleTwoStepStart(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Password string `json:"password"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) || !a.confirmPassword(w, p, in.Password) {
		return
	}
	if t, err := a.loadTwoStep(p.user.ID); err == nil && t != nil && t.enabled {
		writeErr(w, http.StatusConflict, "already_on", "two-step sign-in is already on")
		return
	}
	secret := randBytes(20)
	if _, err := a.db.Exec(`INSERT INTO two_step(user_id, secret) VALUES (?, ?) ON CONFLICT(user_id) DO UPDATE SET secret = excluded.secret, enabled = 0, last_step = 0, recovery = '[]'`,
		p.user.ID, a.encrypt(p.user.ID, twoStepAAD, "secret", secret)); err != nil {
		writeInternal(w, a, "two-step", err)
		return
	}
	key := totpEncoding.EncodeToString(secret)
	link := "otpauth://totp/" + url.PathEscape(a.cfg.Name+":"+p.user.Username) + "?" + strings.ReplaceAll(url.Values{"secret": {key}, "issuer": {a.cfg.Name}}.Encode(), "+", "%20")
	writeJSON(w, http.StatusOK, map[string]any{"secret": key, "link": link})
}

func (a *App) handleTwoStepEnable(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Code string `json:"code"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	key := "pw|" + p.user.ID
	if blocked, retry := a.pwLimiter.blocked(key); blocked {
		writeRateLimited(w, retry)
		return
	}
	t, err := a.loadTwoStep(p.user.ID)
	if err != nil {
		writeInternal(w, a, "two-step", err)
		return
	}
	if t == nil || t.enabled {
		writeErr(w, http.StatusConflict, "not_started", "start setting up two-step sign-in again")
		return
	}
	ok, err := a.useCode(p.user.ID, t, in.Code)
	if err != nil {
		writeInternal(w, a, "two-step", err)
		return
	}
	if !ok {
		a.pwLimiter.hit(key)
		writeErr(w, http.StatusBadRequest, "wrong_code", "that code isn't right; check that your phone's clock is set automatically")
		return
	}
	codes, hashes := []string{}, []string{}
	for range 8 {
		c := strings.ToLower(totpEncoding.EncodeToString(randBytes(8)))[:12]
		codes = append(codes, c[:4]+"-"+c[4:8]+"-"+c[8:])
		hashes = append(hashes, hashToken("recovery|"+c))
	}
	if _, err := a.db.Exec(`UPDATE two_step SET enabled = 1, recovery = ? WHERE user_id = ?`, mustJSON(hashes), p.user.ID); err != nil {
		writeInternal(w, a, "two-step", err)
		return
	}
	a.audit(p.user.ID, p.user.Username, p.device.ID, "twostep.on", "two-step sign-in turned on", p.ip)
	writeJSON(w, http.StatusOK, map[string]any{"recoveryCodes": codes})
}

func (a *App) handleTwoStepDisable(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Password string `json:"password"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) || !a.confirmPassword(w, p, in.Password) {
		return
	}
	if _, err := a.db.Exec(`DELETE FROM two_step WHERE user_id = ?`, p.user.ID); err != nil {
		writeInternal(w, a, "two-step", err)
		return
	}
	a.audit(p.user.ID, p.user.Username, p.device.ID, "twostep.off", "two-step sign-in turned off", p.ip)
	w.WriteHeader(http.StatusNoContent)
}

// ---- invites ------------------------------------------------------------------------------------

// inviteSetup is what an invited account starts with. Stored encrypted: it can hold credentials.
type inviteSetup struct {
	Dispatcharr []newUserServer `json:"dispatcharr"`
	Addons      []string        `json:"addons"`
	Playlists   []string        `json:"playlists"` // the creator's playlists to share
}

func (a *App) handleListInvites(w http.ResponseWriter, r *http.Request, p *principal) {
	rows, err := a.db.Query(`SELECT id, note, guest_until, expires_at, used_at, used_by, created_at FROM invites ORDER BY created_at DESC LIMIT 100`)
	if err != nil {
		writeInternal(w, a, "invites", err)
		return
	}
	defer rows.Close()
	out := []map[string]any{}
	for rows.Next() {
		var id, note, by string
		var guest, exp, used, created int64
		if err := rows.Scan(&id, &note, &guest, &exp, &used, &by, &created); err != nil {
			writeInternal(w, a, "invites", err)
			return
		}
		out = append(out, map[string]any{"id": id, "note": note, "guestUntil": guest, "expiresAt": exp, "usedAt": used, "usedBy": by, "createdAt": created})
	}
	writeJSON(w, http.StatusOK, map[string]any{"invites": out})
}

func (a *App) handleCreateInvite(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		inviteSetup
		Note       string `json:"note"`
		Days       int    `json:"days"` // how long the link works
		GuestUntil int64  `json:"guestUntil"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	if in.Days == 0 {
		in.Days = 7
	}
	if in.Days < 1 || in.Days > 90 || (in.GuestUntil != 0 && in.GuestUntil <= a.nowMs()) {
		writeErr(w, http.StatusBadRequest, "invalid_invite", "the link can work for 1 to 90 days, and the guest date must be in the future")
		return
	}
	if msg, err := a.validateNewUserAssignments(in.Dispatcharr, in.Addons); err != nil {
		writeInternal(w, a, "invite", err)
		return
	} else if msg != "" {
		writeErr(w, http.StatusBadRequest, "invalid_assignment", msg)
		return
	}
	for _, id := range in.Playlists {
		if row, err := a.loadPlaylist(id); err != nil || row.userID != p.user.ID {
			writeErr(w, http.StatusBadRequest, "invalid_assignment", "playlist not found")
			return
		}
	}
	id, token := newID("i_"), strings.TrimPrefix(newToken(), "sf_")
	now := a.now()
	if _, err := a.db.Exec(`INSERT INTO invites(id, token_hash, creator_id, note, setup, guest_until, expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
		id, hashToken(token), p.user.ID, cleanText(in.Note, 100), a.encrypt(p.user.ID, "invite", id, []byte(mustJSON(in.inviteSetup))),
		in.GuestUntil, now.Add(time.Duration(in.Days)*24*time.Hour).UnixMilli(), now.UnixMilli()); err != nil {
		writeInternal(w, a, "invite", err)
		return
	}
	a.auditAdmin(p, "invite.create", cleanText(in.Note, 100))
	writeJSON(w, http.StatusOK, map[string]any{"id": id, "token": token})
}

func (a *App) handleDeleteInvite(w http.ResponseWriter, r *http.Request, p *principal) {
	if _, err := a.db.Exec(`DELETE FROM invites WHERE id = ?`, r.PathValue("id")); err != nil {
		writeInternal(w, a, "invite", err)
		return
	}
	a.auditAdmin(p, "invite.delete", r.PathValue("id"))
	w.WriteHeader(http.StatusNoContent)
}

// openInvite finds a usable invite. The creator must still be an active admin.
func (a *App) openInvite(w http.ResponseWriter, r *http.Request) (id, creator, setup string, guestUntil int64, ok bool) {
	ip := a.clientIP(r)
	if blocked, retry := a.pairLimiter.blocked("invite|" + ip); blocked {
		writeRateLimited(w, retry)
		return
	}
	err := a.db.QueryRow(`SELECT i.id, i.creator_id, i.setup, i.guest_until FROM invites i JOIN users u ON u.id = i.creator_id
		WHERE i.token_hash = ?2 AND i.used_at = 0 AND i.expires_at > ?1 AND (i.guest_until = 0 OR i.guest_until > ?1) AND u.disabled = 0 AND u.role = 'admin'`,
		a.nowMs(), hashToken(r.PathValue("token"))).Scan(&id, &creator, &setup, &guestUntil)
	if errors.Is(err, sql.ErrNoRows) {
		a.pairLimiter.hit("invite|" + ip)
		writeErr(w, http.StatusNotFound, "invalid_invite", "this invite was used, has expired or was withdrawn")
		return
	}
	if err != nil {
		writeInternal(w, a, "invite", err)
		return
	}
	ok = true
	return
}

func (a *App) handleGetInvite(w http.ResponseWriter, r *http.Request) {
	if _, _, _, guest, ok := a.openInvite(w, r); ok {
		writeJSON(w, http.StatusOK, map[string]any{"server": a.cfg.Name, "guestUntil": guest})
	}
}

func (a *App) handleAcceptInvite(w http.ResponseWriter, r *http.Request) {
	var req credentialsRequest
	if !decodeJSON(w, r, maxSmallBody, &req) {
		return
	}
	req.Username = strings.TrimSpace(req.Username)
	msg := validateUsername(req.Username)
	if msg == "" {
		msg = validatePassword(req.Password)
	}
	name, platform, dmsg := normalizeDevice(req.Device)
	if msg == "" {
		msg = dmsg
	}
	if msg != "" {
		writeErr(w, http.StatusBadRequest, "invalid_account", msg)
		return
	}
	id, creator, sealed, guest, ok := a.openInvite(w, r)
	if !ok {
		return
	}
	var setup inviteSetup
	plain, err := a.decrypt(creator, "invite", id, sealed)
	if err == nil {
		err = json.Unmarshal(plain, &setup)
	}
	if err != nil {
		writeInternal(w, a, "invite", err)
		return
	}
	// Claim it first: two people opening the same link can't both get an account.
	res, err := a.db.Exec(`UPDATE invites SET used_at = ?, used_by = ? WHERE id = ? AND used_at = 0`, a.nowMs(), req.Username, id)
	if err != nil {
		writeInternal(w, a, "invite", err)
		return
	}
	if n, _ := res.RowsAffected(); n != 1 {
		writeErr(w, http.StatusNotFound, "invalid_invite", "this invite was just used")
		return
	}
	u, err := a.createUser(req.Username, req.Password, "member")
	if err != nil {
		_, _ = a.db.Exec(`UPDATE invites SET used_at = 0, used_by = '' WHERE id = ?`, id)
		if errors.Is(err, errUsernameTaken) {
			writeErr(w, http.StatusConflict, "username_taken", "that username is taken")
			return
		}
		writeInternal(w, a, "invite", err)
		return
	}
	// The credentials did their job; what isn't kept can't leak.
	_, _ = a.db.Exec(`UPDATE invites SET setup = '' WHERE id = ?`, id)
	if guest > 0 {
		if _, err := a.db.Exec(`UPDATE users SET expires_at = ? WHERE id = ?`, guest, u.ID); err != nil {
			writeInternal(w, a, "invite", err)
			return
		}
		u.ExpiresAt = guest
	}
	// Servers or addons deleted since the invite was made are skipped.
	servers, addons := setup.Dispatcharr[:0:0], setup.Addons[:0:0]
	for _, s := range setup.Dispatcharr {
		if msg, err := a.validateNewUserAssignments([]newUserServer{s}, nil); err == nil && msg == "" {
			servers = append(servers, s)
		}
	}
	for _, s := range setup.Addons {
		if msg, err := a.validateNewUserAssignments(nil, []string{s}); err == nil && msg == "" {
			addons = append(addons, s)
		}
	}
	if err := a.applyNewUserAssignments(u.ID, servers, addons); err != nil {
		a.log.Printf("invite assignments for %s: %v", u.Username, err)
	}
	for _, pid := range setup.Playlists {
		if row, err := a.loadPlaylist(pid); err == nil && row.userID == creator {
			_, _ = a.db.Exec(`INSERT OR IGNORE INTO playlist_shares(playlist_id, user_id, secret) VALUES (?, ?, ?)`, pid, u.ID,
				a.encrypt(u.ID, playlistAAD, pid+"/secret", []byte(newToken())))
		}
	}
	if _, err := a.reconcileUser(u.ID); err != nil {
		a.log.Printf("invite reconcile for %s: %v", u.Username, err)
	}
	ip := a.clientIP(r)
	d, token, err := a.createDevice(u.ID, name, platform, allScopes, ip)
	if err != nil {
		writeInternal(w, a, "invite device", err)
		return
	}
	d.Current = true
	a.audit(u.ID, u.Username, d.ID, "signup", "account created from an invite", ip)
	writeJSON(w, http.StatusOK, loginResponse{Token: token, User: u, Device: d})
}
