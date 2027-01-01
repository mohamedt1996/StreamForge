package app

import (
	"database/sql"
	"errors"
	"fmt"
	"net/url"
	"strings"

	"golang.org/x/crypto/bcrypt"
	_ "modernc.org/sqlite" // pure-Go SQLite driver, registers "sqlite"
)

const schema = `
CREATE TABLE IF NOT EXISTS meta (
	key   TEXT PRIMARY KEY,
	value TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS users (
	id           TEXT PRIMARY KEY,
	username     TEXT NOT NULL UNIQUE COLLATE NOCASE,
	pass_hash    TEXT NOT NULL,
	role         TEXT NOT NULL,
	disabled     INTEGER NOT NULL DEFAULT 0,
	created_at   INTEGER NOT NULL,
	rev          INTEGER NOT NULL DEFAULT 0,
	last_sync_at INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS devices (
	id           TEXT PRIMARY KEY,
	user_id      TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
	name         TEXT NOT NULL,
	platform     TEXT NOT NULL,
	scopes       TEXT NOT NULL,
	token_hash   TEXT NOT NULL UNIQUE,
	created_at   INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL DEFAULT 0,
	last_ip      TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS devices_user ON devices(user_id);
CREATE TABLE IF NOT EXISTS records (
	user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
	collection TEXT NOT NULL,
	id         TEXT NOT NULL,
	data       TEXT,
	deleted    INTEGER NOT NULL DEFAULT 0,
	updated_at INTEGER NOT NULL,
	rev        INTEGER NOT NULL,
	device_id  TEXT NOT NULL DEFAULT '',
	stored_at  INTEGER NOT NULL,
	PRIMARY KEY (user_id, collection, id)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS records_rev ON records(user_id, rev);
CREATE TABLE IF NOT EXISTS audit (
	id        INTEGER PRIMARY KEY AUTOINCREMENT,
	ts        INTEGER NOT NULL,
	user_id   TEXT NOT NULL DEFAULT '',
	username  TEXT NOT NULL DEFAULT '',
	device_id TEXT NOT NULL DEFAULT '',
	event     TEXT NOT NULL,
	detail    TEXT NOT NULL DEFAULT '',
	ip        TEXT NOT NULL DEFAULT ''
);
CREATE INDEX IF NOT EXISTS audit_user ON audit(user_id, id);
`

func openDB(path string) (*sql.DB, error) {
	q := url.Values{}
	q.Add("_pragma", "busy_timeout(5000)")
	q.Add("_pragma", "journal_mode(WAL)")
	q.Add("_pragma", "synchronous(NORMAL)")
	q.Add("_pragma", "foreign_keys(1)")
	dsn := "file:" + path + "?" + q.Encode()
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, fmt.Errorf("open database: %w", err)
	}
	// One connection serialises all access. For a personal/household sync server this is
	// plenty, and it makes read-modify-write transactions (LWW push) trivially safe.
	// Long polls never hold the connection while they wait.
	db.SetMaxOpenConns(1)
	db.SetMaxIdleConns(1)
	db.SetConnMaxLifetime(0)
	if _, err := db.Exec(schema); err != nil {
		db.Close()
		return nil, fmt.Errorf("migrate database: %w", err)
	}
	if _, err := db.Exec(`INSERT OR IGNORE INTO meta(key, value) VALUES ('schema_version', '1')`); err != nil {
		db.Close()
		return nil, fmt.Errorf("migrate database: %w", err)
	}
	if err := migrateManaged(db); err != nil {
		db.Close()
		return nil, fmt.Errorf("migrate database: %w", err)
	}
	if _, err := db.Exec(`CREATE TABLE IF NOT EXISTS device_health (
 device_id TEXT PRIMARY KEY REFERENCES devices(id) ON DELETE CASCADE,
 last_sync_at INTEGER NOT NULL DEFAULT 0
)`); err != nil {
		db.Close()
		return nil, err
	}
	// M3U playlists (PROTOCOL.md §7). links and secret are encrypted like the secrets collection.
	if _, err := db.Exec(`CREATE TABLE IF NOT EXISTS playlists (
 id            TEXT PRIMARY KEY,
 user_id       TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 label         TEXT NOT NULL,
 address       TEXT NOT NULL,
 links         TEXT NOT NULL,
 secret        TEXT NOT NULL,
 sort_order    INTEGER NOT NULL DEFAULT 0,
 version       INTEGER NOT NULL DEFAULT 1,
 channels      INTEGER NOT NULL DEFAULT 0,
 skipped       INTEGER NOT NULL DEFAULT 0,
 guide_channels INTEGER NOT NULL DEFAULT 0,
 guide_source  TEXT NOT NULL DEFAULT '',
 error         TEXT NOT NULL DEFAULT '',
 guide_error   TEXT NOT NULL DEFAULT '',
 checked_at    INTEGER NOT NULL DEFAULT 0,
 loaded_at     INTEGER NOT NULL DEFAULT 0,
 created_at    INTEGER NOT NULL,
 updated_at    INTEGER NOT NULL
)`); err != nil {
		db.Close()
		return nil, err
	}
	if err := migrateAccounts(db); err != nil {
		db.Close()
		return nil, fmt.Errorf("migrate database: %w", err)
	}
	for _, migrate := range []func(*sql.DB) error{migrateNotify, migrateRecordings, migrateWatchtime, migrateTogether, migrateSignals, migrateSeries} {
		if err := migrate(db); err != nil {
			db.Close()
			return nil, fmt.Errorf("migrate database: %w", err)
		}
	}
	if err := migratePlaylists(db); err != nil {
		db.Close()
		return nil, fmt.Errorf("migrate database: %w", err)
	}
	return db, nil
}

// addColumn adds a column unless the table already has it.
func addColumn(db *sql.DB, table, column, def string) error {
	var n int
	if err := db.QueryRow(`SELECT COUNT(*) FROM pragma_table_info(?) WHERE name = ?`, table, column).Scan(&n); err != nil || n > 0 {
		return err
	}
	_, err := db.Exec(`ALTER TABLE ` + table + ` ADD COLUMN ` + column + ` ` + def)
	return err
}

// migratePlaylists adds the channel editor, the channel check, sharing and connection settings.
func migratePlaylists(db *sql.DB) error {
	var known int
	if err := db.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('playlists') WHERE name = 'connection'`).Scan(&known); err != nil {
		return err
	}
	for _, c := range [][2]string{{"edits", "TEXT NOT NULL DEFAULT '{}'"}, {"health", "TEXT NOT NULL DEFAULT '{}'"},
		{"check_daily", "INTEGER NOT NULL DEFAULT 0"}, {"health_at", "INTEGER NOT NULL DEFAULT 0"},
		{"own_settings", "INTEGER NOT NULL DEFAULT 0"}, {"connection", "TEXT NOT NULL DEFAULT ''"}} {
		if err := addColumn(db, "playlists", c[0], c[1]); err != nil {
			return err
		}
	}
	if known == 0 {
		// Loaded by a version that left out the connection settings of channels: read again now.
		if _, err := db.Exec(`UPDATE playlists SET checked_at = 0`); err != nil {
			return err
		}
	}
	_, err := db.Exec(`CREATE TABLE IF NOT EXISTS playlist_shares (
 playlist_id TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
 user_id     TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 secret      TEXT NOT NULL,
 PRIMARY KEY (playlist_id, user_id)
)`)
	return err
}

// migrateManaged (schema v2) adds admin-managed configuration: the records.managed flag,
// Dispatcharr connections and their per-user assignments, the addon library and managed
// settings. Every step is idempotent.
func migrateManaged(db *sql.DB) error {
	var has int
	if err := db.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('records') WHERE name = 'managed'`).Scan(&has); err != nil {
		return err
	}
	if has == 0 {
		if _, err := db.Exec(`ALTER TABLE records ADD COLUMN managed INTEGER NOT NULL DEFAULT 0`); err != nil {
			return err
		}
	}
	for _, stmt := range []string{
		`CREATE TABLE IF NOT EXISTS dispatcharr_servers (
			id         TEXT PRIMARY KEY,
			name       TEXT NOT NULL,
			url        TEXT NOT NULL,
			sort_order INTEGER NOT NULL DEFAULT 0,
			created_at INTEGER NOT NULL,
			updated_at INTEGER NOT NULL
		)`,
		`CREATE TABLE IF NOT EXISTS dispatcharr_assignments (
			server_id  TEXT NOT NULL REFERENCES dispatcharr_servers(id) ON DELETE CASCADE,
			user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
			auth_mode  TEXT NOT NULL,
			username   TEXT NOT NULL DEFAULT '',
			secret     TEXT NOT NULL DEFAULT '',
			created_at INTEGER NOT NULL,
			updated_at INTEGER NOT NULL,
			PRIMARY KEY (server_id, user_id)
		)`,
		`CREATE INDEX IF NOT EXISTS dispatcharr_assignments_user ON dispatcharr_assignments(user_id)`,
		`CREATE TABLE IF NOT EXISTS addon_library (
			id            TEXT PRIMARY KEY,
			transport_url TEXT NOT NULL UNIQUE,
			name          TEXT NOT NULL DEFAULT '',
			manifest_name TEXT NOT NULL DEFAULT '',
			manifest_id   TEXT NOT NULL DEFAULT '',
			version       TEXT NOT NULL DEFAULT '',
			description   TEXT NOT NULL DEFAULT '',
			logo          TEXT NOT NULL DEFAULT '',
			all_users     INTEGER NOT NULL DEFAULT 0,
			sort_order    INTEGER NOT NULL DEFAULT 0,
			fetched_at    INTEGER NOT NULL DEFAULT 0,
			fetch_error   TEXT NOT NULL DEFAULT '',
			created_at    INTEGER NOT NULL,
			updated_at    INTEGER NOT NULL
		)`,
		`CREATE TABLE IF NOT EXISTS addon_assignments (
			addon_id   TEXT NOT NULL REFERENCES addon_library(id) ON DELETE CASCADE,
			user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
			created_at INTEGER NOT NULL,
			PRIMARY KEY (addon_id, user_id)
		)`,
		`CREATE INDEX IF NOT EXISTS addon_assignments_user ON addon_assignments(user_id)`,
		`CREATE TABLE IF NOT EXISTS default_settings (
			key        TEXT PRIMARY KEY,
			value      TEXT NOT NULL,
			updated_at INTEGER NOT NULL
		)`,
		`CREATE TABLE IF NOT EXISTS managed_settings (
			user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
			key        TEXT NOT NULL,
			value      TEXT NOT NULL,
			updated_at INTEGER NOT NULL,
			PRIMARY KEY (user_id, key)
		)`,
		`INSERT INTO meta(key, value) VALUES ('schema_version', '2')
			ON CONFLICT(key) DO UPDATE SET value = excluded.value WHERE CAST(meta.value AS INTEGER) < 2`,
	} {
		if _, err := db.Exec(stmt); err != nil {
			return err
		}
	}
	return nil
}

// ---- users ----------------------------------------------------------------

// User is the public user representation.
type User struct {
	ID        string `json:"id"`
	Username  string `json:"username"`
	Role      string `json:"role"`
	Disabled  bool   `json:"disabled"`
	CreatedAt int64  `json:"createdAt"`
	ExpiresAt int64  `json:"expiresAt,omitempty"` // guest accounts end then
}

var errNotFound = errors.New("not found")

const userCols = `id, username, role, disabled, created_at, expires_at`

func scanUser(s interface{ Scan(...any) error }) (User, error) {
	var u User
	var disabled int
	err := s.Scan(&u.ID, &u.Username, &u.Role, &disabled, &u.CreatedAt, &u.ExpiresAt)
	u.Disabled = disabled != 0
	if errors.Is(err, sql.ErrNoRows) {
		return u, errNotFound
	}
	return u, err
}

func (a *App) userCount() (int, error) {
	var n int
	err := a.db.QueryRow(`SELECT COUNT(*) FROM users`).Scan(&n)
	return n, err
}

func (a *App) getUser(id string) (User, error) {
	return scanUser(a.db.QueryRow(`SELECT `+userCols+` FROM users WHERE id = ?`, id))
}

func (a *App) userByName(name string) (User, []byte, error) {
	var hash string
	var u User
	var disabled int
	err := a.db.QueryRow(`SELECT id, username, role, disabled, created_at, expires_at, pass_hash FROM users WHERE username = ?`, name).
		Scan(&u.ID, &u.Username, &u.Role, &disabled, &u.CreatedAt, &u.ExpiresAt, &hash)
	if errors.Is(err, sql.ErrNoRows) {
		return u, nil, errNotFound
	}
	u.Disabled = disabled != 0
	return u, []byte(hash), err
}

func (a *App) listUsers() ([]User, error) {
	rows, err := a.db.Query(`SELECT ` + userCols + ` FROM users ORDER BY created_at, username`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	users := []User{}
	for rows.Next() {
		u, err := scanUser(rows)
		if err != nil {
			return nil, err
		}
		users = append(users, u)
	}
	return users, rows.Err()
}

var errUsernameTaken = errors.New("username taken")

func (a *App) createUser(username, password, role string) (User, error) {
	hash, err := bcrypt.GenerateFromPassword([]byte(password), a.cfg.BcryptCost)
	if err != nil {
		return User{}, err
	}
	u := User{ID: newID("u_"), Username: username, Role: role, CreatedAt: a.nowMs()}
	_, err = a.db.Exec(`INSERT INTO users(id, username, pass_hash, role, created_at) VALUES (?, ?, ?, ?, ?)`,
		u.ID, u.Username, string(hash), u.Role, u.CreatedAt)
	if err != nil {
		if isUniqueErr(err) {
			return User{}, errUsernameTaken
		}
		return User{}, err
	}
	// "All users" configuration (default managed settings, addons for everyone) applies to
	// users created later too. A failure here must not fail the sign-up; the next admin
	// change to the configuration reconciles the user again.
	if err := a.provisionUser(u.ID); err != nil {
		a.log.Printf("provision managed configuration for %s: %v", u.Username, err)
	}
	return u, nil
}

func (a *App) setPassword(userID, password string) error {
	hash, err := bcrypt.GenerateFromPassword([]byte(password), a.cfg.BcryptCost)
	if err != nil {
		return err
	}
	_, err = a.db.Exec(`UPDATE users SET pass_hash = ? WHERE id = ?`, string(hash), userID)
	return err
}

func (a *App) passHash(userID string) ([]byte, error) {
	var h string
	err := a.db.QueryRow(`SELECT pass_hash FROM users WHERE id = ?`, userID).Scan(&h)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, errNotFound
	}
	return []byte(h), err
}

// enabledAdminsExcluding counts enabled admins other than the given user.
func (a *App) enabledAdminsExcluding(userID string) (int, error) {
	var n int
	err := a.db.QueryRow(`SELECT COUNT(*) FROM users WHERE role = 'admin' AND disabled = 0 AND id <> ?`, userID).Scan(&n)
	return n, err
}

func isUniqueErr(err error) bool {
	return err != nil && strings.Contains(strings.ToLower(err.Error()), "unique")
}

// ---- devices --------------------------------------------------------------

// Device is the public device representation.
type Device struct {
	ID         string   `json:"id"`
	Name       string   `json:"name"`
	Platform   string   `json:"platform"`
	Scopes     []string `json:"scopes"`
	CreatedAt  int64    `json:"createdAt"`
	LastSeenAt int64    `json:"lastSeenAt"`
	LastSyncAt int64    `json:"lastSyncAt"`
	LastIP     string   `json:"lastIp"`
	Current    bool     `json:"current"`

	userID string
}

func (d Device) has(scope string) bool {
	for _, s := range d.Scopes {
		if s == scope {
			return true
		}
	}
	return false
}

const deviceCols = `id, user_id, name, platform, scopes, created_at, last_seen_at, last_ip`

func scanDevice(s interface{ Scan(...any) error }) (Device, error) {
	var d Device
	var scopes string
	err := s.Scan(&d.ID, &d.userID, &d.Name, &d.Platform, &scopes, &d.CreatedAt, &d.LastSeenAt, &d.LastIP)
	if errors.Is(err, sql.ErrNoRows) {
		return d, errNotFound
	}
	d.Scopes = splitScopes(scopes)
	return d, err
}

func (a *App) getDevice(id string) (Device, error) {
	return scanDevice(a.db.QueryRow(`SELECT `+deviceCols+` FROM devices WHERE id = ?`, id))
}

func (a *App) listDevices(userID string) ([]Device, error) {
	rows, err := a.db.Query(`SELECT `+deviceCols+` FROM devices WHERE user_id = ? ORDER BY created_at`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Device{}
	for rows.Next() {
		d, err := scanDevice(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, d)
	}
	return out, rows.Err()
}

// createDevice inserts a device for the user and returns it with its plaintext token.
func (a *App) createDevice(userID, name, platform string, scopes []string, ip string) (Device, string, error) {
	token := newToken()
	now := a.nowMs()
	d := Device{ID: newID("d_"), Name: name, Platform: platform, Scopes: scopes, CreatedAt: now, LastSeenAt: now, LastIP: ip, userID: userID}
	_, err := a.db.Exec(`INSERT INTO devices(id, user_id, name, platform, scopes, token_hash, created_at, last_seen_at, last_ip) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		d.ID, userID, d.Name, d.Platform, joinScopes(scopes), hashToken(token), now, now, ip)
	if err != nil {
		return Device{}, "", err
	}
	return d, token, nil
}

func (a *App) deleteDevice(id string) error {
	_, err := a.db.Exec(`DELETE FROM devices WHERE id = ?`, id)
	return err
}

func (a *App) deleteUserDevices(userID string) (int64, error) {
	res, err := a.db.Exec(`DELETE FROM devices WHERE user_id = ?`, userID)
	if err != nil {
		return 0, err
	}
	return res.RowsAffected()
}

// ---- audit ----------------------------------------------------------------

// AuditEvent is one entry of the activity log.
type AuditEvent struct {
	ID       int64  `json:"id"`
	TS       int64  `json:"ts"`
	UserID   string `json:"userId"`
	Username string `json:"username"`
	DeviceID string `json:"deviceId"`
	Event    string `json:"event"`
	Detail   string `json:"detail"`
	IP       string `json:"ip"`
}

func (a *App) audit(userID, username, deviceID, event, detail, ip string) {
	_, err := a.db.Exec(`INSERT INTO audit(ts, user_id, username, device_id, event, detail, ip) VALUES (?, ?, ?, ?, ?, ?, ?)`,
		a.nowMs(), userID, cleanText(username, 64), deviceID, event, cleanText(detail, 300), ip)
	if err != nil {
		a.log.Printf("audit write failed: %v", err)
	}
}
