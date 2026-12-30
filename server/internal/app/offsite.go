package app

import (
	"archive/zip"
	"bufio"
	"bytes"
	"context"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"golang.org/x/crypto/scrypt"
)

// Copies of the backups on another machine, and restoring a backup from the web page
// (PROTOCOL.md §10). Copies are encrypted with a passphrase before they leave the server,
// because a backup holds every credential together with its key.

// ---- encrypted file: "SFBACKUP1" + salt + chunks of AES-256-GCM ------------------------------------

const (
	sealMagic = "SFBACKUP1"
	sealChunk = 1 << 20
)

func sealKey(passphrase string, salt []byte) (cipher.AEAD, error) {
	key, err := scrypt.Key([]byte(passphrase), salt, 1<<15, 8, 1, 32)
	if err != nil {
		return nil, err
	}
	return newAEAD(key)
}

// chunkNonce numbers the chunks and marks the last, so a shortened or reordered file is noticed.
// The key is new for every file, so nonces can't repeat.
func chunkNonce(n uint64, last bool) []byte {
	b := make([]byte, 12)
	binary.BigEndian.PutUint64(b[3:11], n)
	if last {
		b[11] = 1
	}
	return b
}

func sealFile(dst io.Writer, src io.Reader, passphrase string) error {
	salt := randBytes(16)
	aead, err := sealKey(passphrase, salt)
	if err != nil {
		return err
	}
	if _, err := dst.Write(append([]byte(sealMagic), salt...)); err != nil {
		return err
	}
	in := bufio.NewReaderSize(src, sealChunk+1)
	buf := make([]byte, sealChunk)
	for n := uint64(0); ; n++ {
		k, err := io.ReadFull(in, buf)
		if err != nil && !errors.Is(err, io.EOF) && !errors.Is(err, io.ErrUnexpectedEOF) {
			return err
		}
		_, peek := in.Peek(1)
		last := peek != nil
		if _, err := dst.Write(aead.Seal(nil, chunkNonce(n, last), buf[:k], nil)); err != nil {
			return err
		}
		if last {
			return nil
		}
	}
}

var errPassphrase = errors.New("the passphrase is wrong or the file is damaged")

func openSealed(dst io.Writer, src io.Reader, passphrase string) error {
	in := bufio.NewReaderSize(src, sealChunk+64)
	head := make([]byte, len(sealMagic)+16)
	if _, err := io.ReadFull(in, head); err != nil || string(head[:len(sealMagic)]) != sealMagic {
		return errPassphrase
	}
	aead, err := sealKey(passphrase, head[len(sealMagic):])
	if err != nil {
		return err
	}
	buf := make([]byte, sealChunk+aead.Overhead())
	for n := uint64(0); ; n++ {
		k, err := io.ReadFull(in, buf)
		if err != nil && !errors.Is(err, io.ErrUnexpectedEOF) {
			return errPassphrase
		}
		_, peek := in.Peek(1)
		plain, err := aead.Open(nil, chunkNonce(n, peek != nil), buf[:k], nil)
		if err != nil {
			return errPassphrase
		}
		if _, err := dst.Write(plain); err != nil {
			return err
		}
		if peek != nil {
			return nil
		}
	}
}

// ---- copies on another machine ----------------------------------------------------------------------

type offsite struct {
	Kind       string `json:"kind"` // "webdav" or "s3"
	URL        string `json:"url"`  // the folder, or https://endpoint/bucket/folder
	User       string `json:"user"` // or access key
	Password   string `json:"password"`
	Region     string `json:"region"`
	Passphrase string `json:"passphrase"`
}

type offsiteStatus struct {
	Last  string   `json:"last"` // newest backup copied
	At    int64    `json:"at"`
	Error string   `json:"error"`
	Files []string `json:"files"` // copies this server made, oldest first
}

const offsiteKeep = 7

func (a *App) offsite() (o offsite, on bool) {
	v := a.metaGet("offsite")
	if v == "" {
		return o, false
	}
	plain, err := a.decrypt("", "offsite", "config", v)
	if err == nil {
		err = json.Unmarshal(plain, &o)
	}
	if err != nil {
		a.log.Printf("backup copies: %v", err)
		return o, false
	}
	return o, true
}

func (a *App) offsiteStatus() (s offsiteStatus) {
	_ = json.Unmarshal([]byte(a.metaGet("offsite_status")), &s)
	return s
}

func (o offsite) request(ctx context.Context, method, name string, body io.Reader, size int64, now time.Time) (*http.Request, error) {
	u, err := url.Parse(strings.TrimRight(o.URL, "/") + "/" + url.PathEscape(name))
	if err != nil {
		return nil, errors.New("the address isn't valid")
	}
	req, err := http.NewRequestWithContext(ctx, method, u.String(), body)
	if err != nil {
		return nil, errors.New("the address isn't valid")
	}
	if body != nil {
		req.ContentLength = size
		req.Header.Set("Content-Type", "application/octet-stream")
	}
	if o.Kind == "webdav" {
		req.SetBasicAuth(o.User, o.Password)
		return req, nil
	}
	signS3(req, o.User, o.Password, o.Region, now)
	return req, nil
}

// signS3 adds an AWS Signature v4 with an unsigned payload (the file is already authenticated).
func signS3(req *http.Request, key, secret, region string, now time.Time) {
	stamp := now.UTC().Format("20060102T150405Z")
	day := stamp[:8]
	req.Header.Set("X-Amz-Date", stamp)
	req.Header.Set("X-Amz-Content-Sha256", "UNSIGNED-PAYLOAD")
	const signed = "host;x-amz-content-sha256;x-amz-date"
	canonical := strings.Join([]string{req.Method, req.URL.EscapedPath(), "", "host:" + req.URL.Host, "x-amz-content-sha256:UNSIGNED-PAYLOAD", "x-amz-date:" + stamp, "", signed, "UNSIGNED-PAYLOAD"}, "\n")
	sum := sha256.Sum256([]byte(canonical))
	scope := day + "/" + region + "/s3/aws4_request"
	mac := func(k []byte, s string) []byte { m := hmac.New(sha256.New, k); m.Write([]byte(s)); return m.Sum(nil) }
	k := mac(mac(mac(mac([]byte("AWS4"+secret), day), region), "s3"), "aws4_request")
	sig := hex.EncodeToString(mac(k, "AWS4-HMAC-SHA256\n"+stamp+"\n"+scope+"\n"+hex.EncodeToString(sum[:])))
	req.Header.Set("Authorization", "AWS4-HMAC-SHA256 Credential="+key+"/"+scope+", SignedHeaders="+signed+", Signature="+sig)
}

func (a *App) offsiteDo(ctx context.Context, o offsite, method, name string, body io.Reader, size int64) error {
	req, err := o.request(ctx, method, name, body, size, time.Now())
	if err != nil {
		return err
	}
	client := &http.Client{Transport: a.httpClient.Transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := client.Do(req)
	if err != nil {
		return errors.New("the other server can't be reached")
	}
	defer res.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(res.Body, 64<<10))
	switch {
	case res.StatusCode >= 200 && res.StatusCode < 300, method == "DELETE" && res.StatusCode == http.StatusNotFound:
		return nil
	case res.StatusCode == 401 || res.StatusCode == 403:
		return errors.New("the other server refused the sign-in")
	case res.StatusCode == 404 || res.StatusCode == 409:
		return errors.New("the folder or bucket doesn't exist on the other server")
	case res.StatusCode == 507:
		return errors.New("the other server is full")
	}
	return fmt.Errorf("the other server answered %d", res.StatusCode)
}

// copyBackups sends the newest backup away when that hasn't happened yet.
func (a *App) copyBackups(ctx context.Context) {
	if !a.offsiteMu.TryLock() {
		return
	}
	defer a.offsiteMu.Unlock()
	o, on := a.offsite()
	if !on {
		return
	}
	list, err := a.backups()
	if err != nil || len(list) == 0 {
		return
	}
	st := a.offsiteStatus()
	if st.Last == list[0].Name {
		return
	}
	ctx, cancel := context.WithTimeout(ctx, 2*time.Hour)
	defer cancel()
	name := strings.TrimSuffix(list[0].Name, ".zip") + ".sfbackup"
	err = a.copyBackup(ctx, o, list[0].Name, name)
	if err != nil {
		if ctx.Err() != nil && a.ctx.Err() != nil {
			return
		}
		st.Error = err.Error()
	} else {
		st.Last, st.At, st.Error = list[0].Name, a.nowMs(), ""
		st.Files = append(st.Files, name)
		for len(st.Files) > offsiteKeep {
			if err := a.offsiteDo(ctx, o, "DELETE", st.Files[0], nil, 0); err != nil {
				a.log.Printf("remove old backup copy: %v", err)
				break
			}
			st.Files = st.Files[1:]
		}
	}
	if e := a.metaSet("offsite_status", mustJSON(st)); e != nil {
		a.log.Printf("backup copies: %v", e)
	}
	a.reportBackup("offsite", err)
}

func (a *App) copyBackup(ctx context.Context, o offsite, src, name string) error {
	in, err := os.Open(filepath.Join(a.backupDir(), src))
	if err != nil {
		return errors.New("the backup can't be read")
	}
	defer in.Close()
	tmp, err := os.CreateTemp(a.backupDir(), "copy-")
	if err != nil {
		return errors.New("no room to prepare the copy")
	}
	defer os.Remove(tmp.Name())
	defer tmp.Close()
	if err := sealFile(tmp, in, o.Passphrase); err != nil {
		return errors.New("no room to prepare the copy")
	}
	size, err := tmp.Seek(0, io.SeekCurrent)
	if err == nil {
		_, err = tmp.Seek(0, io.SeekStart)
	}
	if err != nil {
		return err
	}
	return a.offsiteDo(ctx, o, "PUT", name, tmp, size)
}

// reportBackup tells admins about a failed backup, and when backups work again.
func (a *App) reportBackup(kind string, err error) {
	what := "The daily backup"
	if kind == "offsite" {
		what = "Copying the backup to the other server"
	}
	if err != nil {
		// A backup that never worked is worth a message too.
		_, _ = a.db.Exec(`INSERT OR IGNORE INTO alert_state(key, seen_ok) VALUES (?, 1)`, "backup:"+kind)
	}
	msg := ""
	if err != nil {
		msg = what + " failed: " + err.Error() + "."
	}
	a.health("backup:"+kind, err == nil, 2, a.adminIDs(), msg, what+" works again.")
}

func (a *App) writeOffsite(w http.ResponseWriter) {
	o, on := a.offsite()
	st := a.offsiteStatus()
	copying := !a.offsiteMu.TryLock()
	if !copying {
		a.offsiteMu.Unlock()
	}
	writeJSON(w, http.StatusOK, map[string]any{"on": on, "kind": o.Kind, "url": o.URL, "user": o.User, "region": o.Region, "lastAt": st.At, "error": st.Error, "copies": len(st.Files), "copying": copying})
}

func (a *App) handleOffsite(w http.ResponseWriter, r *http.Request, p *principal) {
	if backupAccess(w, p) {
		a.writeOffsite(w)
	}
}

func (a *App) handleSetOffsite(w http.ResponseWriter, r *http.Request, p *principal) {
	if !backupAccess(w, p) {
		return
	}
	var in struct {
		Off bool `json:"off"`
		offsite
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	if in.Off {
		if err := errors.Join(a.metaSet("offsite", ""), a.metaSet("offsite_status", "")); err != nil {
			writeInternal(w, a, "backup copies", err)
			return
		}
		a.auditAdmin(p, "backup_offsite", "off")
		a.writeOffsite(w)
		return
	}
	o := in.offsite
	o.URL, o.User, o.Region = strings.TrimSpace(o.URL), strings.TrimSpace(o.User), strings.TrimSpace(o.Region)
	if o.Region == "" {
		o.Region = "us-east-1"
	}
	u, err := url.Parse(o.URL)
	if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || (o.Kind != "webdav" && o.Kind != "s3") || (o.Kind == "s3" && strings.Trim(u.Path, "/") == "") {
		writeErr(w, http.StatusBadRequest, "invalid_offsite", "enter the folder's full address, or for S3 https://server/bucket")
		return
	}
	old, had := a.offsite()
	same := had && old.URL == o.URL && old.User == o.User
	if o.Password == "" && same {
		o.Password = old.Password
	}
	if o.Passphrase == "" && had {
		o.Passphrase = old.Passphrase
	}
	if len(o.Passphrase) < 10 {
		writeErr(w, http.StatusBadRequest, "weak_passphrase", "choose a passphrase of at least 10 characters")
		return
	}
	// Prove it works before saving it.
	const probe = "streamforge-test.txt"
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	if err := a.offsiteDo(ctx, o, "PUT", probe, bytes.NewReader([]byte("test")), 4); err != nil {
		writeErr(w, http.StatusBadGateway, "offsite_failed", err.Error())
		return
	}
	_ = a.offsiteDo(ctx, o, "DELETE", probe, nil, 0)
	st := a.offsiteStatus()
	if !same {
		st = offsiteStatus{}
	}
	st.Last, st.Error = "", ""
	if err := errors.Join(a.metaSet("offsite", a.encrypt("", "offsite", "config", []byte(mustJSON(o)))), a.metaSet("offsite_status", mustJSON(st))); err != nil {
		writeInternal(w, a, "backup copies", err)
		return
	}
	a.auditAdmin(p, "backup_offsite", o.Kind+" "+u.Host)
	a.background(a.copyBackups)
	a.writeOffsite(w)
}

// ---- restore ------------------------------------------------------------------------------------------

const (
	maxRestoreUpload = 4 << 30
	maxRestoreDB     = 16 << 30
	restoreDirName   = "restore"
)

// Restart is signalled after a backup was accepted: close this App and call New again, which puts
// the backup in place before it opens the database.
func (a *App) Restart() <-chan struct{} { return a.restart }

// applyRestore swaps in a checked backup. What was there before stays in before-restore/.
func applyRestore(dir string) error {
	staged := filepath.Join(dir, restoreDirName)
	if _, err := os.Stat(filepath.Join(staged, "ready")); err != nil {
		_ = os.RemoveAll(staged) // an upload that never finished
		return nil
	}
	old := filepath.Join(dir, "before-restore")
	files := []string{"streamforge.db", "streamforge.db-wal", "streamforge.db-shm", "secret.key"}
	// Every step can be repeated, so a swap that was interrupted continues here.
	if _, err := os.Stat(filepath.Join(staged, "secret.key")); err == nil {
		if _, err := os.Stat(filepath.Join(dir, "streamforge.db")); err == nil {
			if err := os.RemoveAll(old); err != nil {
				return err
			}
		}
		if err := os.MkdirAll(old, 0o700); err != nil {
			return err
		}
		for _, f := range files {
			if err := os.Rename(filepath.Join(dir, f), filepath.Join(old, f)); err != nil && !errors.Is(err, os.ErrNotExist) {
				return err
			}
		}
		if err := os.Rename(filepath.Join(staged, "secret.key"), filepath.Join(dir, "secret.key")); err != nil {
			return err
		}
	}
	if _, err := os.Stat(filepath.Join(staged, "streamforge.db")); err == nil {
		if err := os.Rename(filepath.Join(staged, "streamforge.db"), filepath.Join(dir, "streamforge.db")); err != nil {
			return err
		}
	}
	return os.RemoveAll(staged)
}

// restoreHeader carries the password and passphrase as base64 JSON; the body is the file.
type restoreHeader struct {
	Password   string `json:"password"`
	Passphrase string `json:"passphrase"`
}

func readRestoreHeader(r *http.Request) (h restoreHeader) {
	if b, err := base64.StdEncoding.DecodeString(r.Header.Get("X-Restore")); err == nil {
		_ = json.Unmarshal(b, &h)
	}
	return h
}

func (a *App) handleRestore(w http.ResponseWriter, r *http.Request, p *principal) {
	h := readRestoreHeader(r)
	if !backupAccess(w, p) || !a.confirmPassword(w, p, h.Password) {
		return
	}
	// The current state stays available as a normal backup.
	ctx, cancel := context.WithTimeout(r.Context(), 5*time.Minute)
	defer cancel()
	if _, err := a.createBackup(ctx); err != nil {
		writeInternal(w, a, "backup before restore", err)
		return
	}
	a.auditAdmin(p, "backup_restore", "restoring a backup")
	a.stageRestore(w, r, h.Passphrase)
}

// handleSetupRestore brings back a backup on a new, empty server.
func (a *App) handleSetupRestore(w http.ResponseWriter, r *http.Request) {
	if n, err := a.userCount(); err != nil || n > 0 {
		writeErr(w, http.StatusConflict, "already_set_up", "this server is already set up")
		return
	}
	a.stageRestore(w, r, readRestoreHeader(r).Passphrase)
}

func (a *App) stageRestore(w http.ResponseWriter, r *http.Request, passphrase string) {
	if !a.restoreMu.TryLock() {
		writeErr(w, http.StatusConflict, "busy", "a restore is already running")
		return
	}
	defer a.restoreMu.Unlock()
	rc := http.NewResponseController(w)
	_ = rc.SetReadDeadline(time.Now().Add(2 * time.Hour))
	_ = rc.SetWriteDeadline(time.Now().Add(2 * time.Hour))
	dir := filepath.Join(a.cfg.DataDir, restoreDirName)
	if err := errors.Join(os.RemoveAll(dir), os.MkdirAll(dir, 0o700)); err != nil {
		writeInternal(w, a, "restore", err)
		return
	}
	msg, err := a.unpackRestore(dir, http.MaxBytesReader(w, r.Body, maxRestoreUpload), passphrase)
	if err == nil && msg == "" {
		err = os.WriteFile(filepath.Join(dir, "ready"), nil, 0o600)
	}
	if err != nil || msg != "" {
		_ = os.RemoveAll(dir)
		if err != nil {
			writeInternal(w, a, "restore", err)
		} else {
			writeErr(w, http.StatusBadRequest, "invalid_backup", msg)
		}
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"restarting": true})
	_ = rc.Flush()
	a.log.Printf("backup accepted, restarting to restore it")
	select {
	case a.restart <- struct{}{}:
	default:
	}
}

// unpackRestore puts a checked streamforge.db and secret.key into dir. msg explains a file that
// can't be used.
func (a *App) unpackRestore(dir string, body io.Reader, passphrase string) (msg string, err error) {
	upload := filepath.Join(dir, "upload")
	save := func(path string, src func(io.Writer) error) error {
		f, err := os.OpenFile(path, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
		if err != nil {
			return err
		}
		return errors.Join(src(f), f.Close())
	}
	in := bufio.NewReader(body)
	head, _ := in.Peek(len(sealMagic))
	if string(head) == sealMagic {
		if passphrase == "" {
			return "this backup is encrypted: enter its passphrase", nil
		}
		err = save(upload, func(w io.Writer) error { return openSealed(w, in, passphrase) })
		if errors.Is(err, errPassphrase) {
			return errPassphrase.Error(), nil
		}
	} else {
		err = save(upload, func(w io.Writer) error { _, err := io.Copy(w, in); return err })
	}
	if err != nil {
		var tooBig *http.MaxBytesError
		if errors.As(err, &tooBig) {
			return "the file is too large", nil
		}
		return "", err
	}
	const notOurs = "this isn't a StreamForge backup"
	z, err := zip.OpenReader(upload)
	if err != nil {
		return notOurs, nil
	}
	found := map[string]bool{}
	for _, f := range z.File {
		limit := uint64(64)
		if f.Name == "streamforge.db" {
			limit = maxRestoreDB
		} else if f.Name != "secret.key" {
			continue
		}
		if found[f.Name] || f.UncompressedSize64 > limit {
			z.Close()
			return notOurs, nil
		}
		src, err := f.Open()
		if err != nil {
			z.Close()
			return notOurs, nil
		}
		// archive/zip checks the size and the checksum.
		err = save(filepath.Join(dir, f.Name), func(w io.Writer) error { _, err := io.Copy(w, src); return err })
		src.Close()
		if err != nil {
			z.Close()
			if errors.Is(err, zip.ErrChecksum) || errors.Is(err, zip.ErrFormat) || errors.Is(err, io.ErrUnexpectedEOF) {
				return "the backup is damaged", nil
			}
			return "", err
		}
		found[f.Name] = true
	}
	z.Close()
	if err := os.Remove(upload); err != nil {
		return "", err
	}
	if !found["streamforge.db"] || !found["secret.key"] {
		return notOurs, nil
	}
	return checkRestore(dir), nil
}

// checkRestore opens the unpacked backup the way the server would.
func checkRestore(dir string) string {
	key, err := os.ReadFile(filepath.Join(dir, "secret.key"))
	if err != nil || len(key) != 32 {
		return "the backup's key is damaged"
	}
	aead, err := newAEAD(key)
	if err != nil {
		return "the backup's key is damaged"
	}
	db, err := openDB(filepath.Join(dir, "streamforge.db"))
	if err != nil {
		return "the backup's database is damaged or from a newer version"
	}
	defer db.Close()
	var state string
	if err := db.QueryRow(`PRAGMA quick_check(1)`).Scan(&state); err != nil || state != "ok" {
		return "the backup's database is damaged"
	}
	var admins int
	if err := db.QueryRow(`SELECT COUNT(*) FROM users WHERE role = 'admin' AND disabled = 0`).Scan(&admins); err != nil || admins == 0 {
		return "the backup has no admin account"
	}
	var user, id, data string
	err = db.QueryRow(`SELECT user_id, id, data FROM records WHERE collection = 'secrets' AND deleted = 0 AND data IS NOT NULL LIMIT 1`).Scan(&user, &id, &data)
	if err == nil {
		if _, err := (&App{aead: aead}).decrypt(user, secretsCollection, id, data); err != nil {
			return "the key in the backup doesn't belong to its database"
		}
	} else if !errors.Is(err, sql.ErrNoRows) {
		return "the backup's database is damaged"
	}
	if _, err := db.Exec(`PRAGMA wal_checkpoint(TRUNCATE)`); err != nil {
		return "the backup's database is damaged"
	}
	return ""
}
