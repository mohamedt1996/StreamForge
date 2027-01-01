package app

import (
	"bufio"
	"bytes"
	"cmp"
	"compress/gzip"
	"context"
	"crypto/subtle"
	"database/sql"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Recording live TV on the server (PROTOCOL.md §11): channels of the user's playlists and of
// Dispatcharr servers with an XC sign-in. Runs with every app closed; the apps play the files.

const (
	recordDefaultGB = 50
	recordAtOnce    = 4
	recordMaxLength = 12 * time.Hour
	recordFreeSpace = 2 << 30 // left for the database and backups
	recordStall     = 30 * time.Second
	recordPadBefore = time.Minute
	recordPadAfter  = 3 * time.Minute
)

func migrateRecordings(db *sql.DB) error {
	_, err := db.Exec(`CREATE TABLE IF NOT EXISTS recordings (
 id         TEXT PRIMARY KEY,
 user_id    TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 server_id  TEXT NOT NULL,
 channel_id INTEGER NOT NULL,
 channel    TEXT NOT NULL,
 title      TEXT NOT NULL,
 start_at   INTEGER NOT NULL,
 stop_at    INTEGER NOT NULL,
 status     TEXT NOT NULL,
 error      TEXT NOT NULL DEFAULT '',
 bytes      INTEGER NOT NULL DEFAULT 0,
 ext        TEXT NOT NULL DEFAULT '',
 secret     TEXT NOT NULL,
 created_at INTEGER NOT NULL
)`)
	return err
}

type recording struct {
	ID        string `json:"id"`
	ServerID  string `json:"serverId"`
	ChannelID int64  `json:"channelId"`
	Channel   string `json:"channel"`
	Title     string `json:"title"`
	StartAt   int64  `json:"startAt"`
	StopAt    int64  `json:"stopAt"`
	Status    string `json:"status"` // scheduled, recording, done, partial, failed
	Error     string `json:"error"`
	Bytes     int64  `json:"bytes"`
	Path      string `json:"path"` // on this server, plays without signing in; "" = nothing to play

	// Set when a series rule planned it.
	Series bool `json:"series,omitempty"`

	userID, ext, secret string
	rule, episode       string
}

// guideStart is when the programme itself starts, for one planned by a rule.
func (r recording) guideStart() int64 { return r.StartAt + recordPadBefore.Milliseconds() }

func (a *App) insertRecording(r recording) error {
	_, err := a.db.Exec(`INSERT INTO recordings(id, user_id, server_id, channel_id, channel, title, start_at, stop_at, status, secret, created_at, rule_id, episode) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'scheduled', ?, ?, ?, ?)`,
		r.ID, r.userID, r.ServerID, r.ChannelID, r.Channel, r.Title, r.StartAt, r.StopAt, strings.TrimPrefix(newToken(), "sf_"), a.nowMs(), r.rule, r.episode)
	return err
}

const recordingCols = `id, user_id, server_id, channel_id, channel, title, start_at, stop_at, status, error, bytes, ext, secret, rule_id, episode`

func (a *App) loadRecordings(where string, args ...any) ([]recording, error) {
	rows, err := a.db.Query(`SELECT `+recordingCols+` FROM recordings WHERE `+where, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []recording{}
	for rows.Next() {
		var r recording
		if err := rows.Scan(&r.ID, &r.userID, &r.ServerID, &r.ChannelID, &r.Channel, &r.Title, &r.StartAt, &r.StopAt, &r.Status, &r.Error, &r.Bytes, &r.ext, &r.secret, &r.rule, &r.episode); err != nil {
			return nil, err
		}
		if r.ext != "" && (r.Bytes > 0 || r.Status == "recording") {
			r.Path = "/recordings/" + r.ID + "/" + r.secret + "/recording." + r.ext
		}
		r.Series = r.rule != ""
		out = append(out, r)
	}
	return out, rows.Err()
}

type recorder struct {
	mu      sync.Mutex
	running map[string]context.CancelFunc
}

func (a *App) recordDir() string { return filepath.Join(a.cfg.DataDir, "recordings") }

func (a *App) recordFile(id string) string { return filepath.Join(a.recordDir(), id) }

func (a *App) recordLimit() int64 {
	gb, err := strconv.ParseInt(a.metaGet("recordings_gb"), 10, 64)
	if err != nil {
		gb = recordDefaultGB
	}
	return gb << 30
}

func (a *App) mayRecord(u User) bool {
	return u.Role == "admin" || a.metaGet("recordings_members") == "true"
}

func (a *App) recordUsed() int64 {
	var used int64
	entries, _ := os.ReadDir(a.recordDir())
	for _, e := range entries {
		if info, err := e.Info(); err == nil {
			used += info.Size()
		}
	}
	return used
}

var errRecordSpace = errors.New("the space for recordings is full")

func (a *App) recordRoom() error {
	if a.recordUsed() >= a.recordLimit() || diskFree(a.recordDir()) < recordFreeSpace {
		return errRecordSpace
	}
	return nil
}

// ---- scheduler ----------------------------------------------------------------------------------------

func (a *App) recordTick(context.Context) {
	now := a.nowMs()
	due, err := a.loadRecordings(`status IN ('scheduled', 'recording') AND start_at <= ? ORDER BY start_at`, now)
	if err != nil {
		a.log.Printf("recordings: %v", err)
		return
	}
	for _, r := range due {
		a.recorder.mu.Lock()
		_, active := a.recorder.running[r.ID]
		busy := len(a.recorder.running) >= recordAtOnce
		a.recorder.mu.Unlock()
		switch {
		case active:
		case r.StopAt <= now: // the server was off, or never got a free slot
			a.finishRecording(r, "", errors.New("the server wasn't running or was busy at that time"))
		case !busy:
			a.startRecording(r)
		}
	}
}

func (a *App) startRecording(r recording) {
	ctx, cancel := context.WithDeadline(a.ctx, time.Now().Add(time.Duration(r.StopAt-a.nowMs())*time.Millisecond))
	a.recorder.mu.Lock()
	a.recorder.running[r.ID] = cancel
	a.recorder.mu.Unlock()
	if _, err := a.db.Exec(`UPDATE recordings SET status = 'recording' WHERE id = ?`, r.ID); err != nil {
		a.log.Printf("recording: %v", err)
	}
	a.signal(topicRecordings, r.userID)
	a.background(func(context.Context) {
		err := a.capture(ctx, &r)
		cancel()
		if a.ctx.Err() == nil { // on shutdown it stays "recording" and goes on after the restart
			a.finishRecording(r, r.ext, err)
		}
		a.recorder.mu.Lock()
		delete(a.recorder.running, r.ID)
		a.recorder.mu.Unlock()
	})
}

func (a *App) finishRecording(r recording, ext string, err error) {
	if ext == "" {
		ext = r.ext
	}
	var size int64
	if info, e := os.Stat(a.recordFile(r.ID)); e == nil {
		size = info.Size()
	}
	status, text := "done", ""
	switch {
	case size == 0:
		status, text = "failed", "the channel sent nothing"
		_ = os.Remove(a.recordFile(r.ID))
	case err != nil:
		status = "partial"
	}
	if err != nil {
		text = err.Error()
	}
	res, e := a.db.Exec(`UPDATE recordings SET status = ?, error = ?, bytes = ?, ext = ? WHERE id = ?`, status, text, size, ext, r.ID)
	if e != nil {
		a.log.Printf("recording: %v", e)
		return
	}
	if n, _ := res.RowsAffected(); n == 0 { // deleted meanwhile
		_ = os.Remove(a.recordFile(r.ID))
		return
	}
	a.ruleRecorded(r, status != "failed")
	a.signal(topicRecordings, r.userID)
	if status != "done" {
		a.tell(r.userID, "problems", a.cfg.Name, "The recording of "+r.Title+" on "+r.Channel+map[string]string{"failed": " failed: ", "partial": " isn't complete: "}[status]+text+".")
	}
}

// ---- where a channel comes from ----------------------------------------------------------------------

type channelSource struct {
	url  string
	home string // host that may be on a private network
	name string
	api  func(url.Values) string // Dispatcharr's player_api.php, nil for a playlist
	list []playlistChannel       // of a playlist
	p    playlistRow
}

var errNoSource = errors.New("this source can't be recorded by the sync server")

// userServer opens one of the user's sources: a playlist, or a synced Dispatcharr server.
func (a *App) userServer(userID, serverID string) (channelSource, error) {
	var s channelSource
	if yes, err := a.isPlaylist(serverID); err != nil {
		return s, err
	} else if yes {
		p, err := a.loadPlaylist(serverID)
		if err != nil {
			return s, err
		}
		users, err := a.playlistUsers(p)
		if err != nil || !containsString(users, userID) {
			return s, errNotFound
		}
		all, err := a.playlistChannels(p)
		s.list, _ = p.edited(all)
		s.list = a.openConnection(p).connect(s.list)
		s.p, s.name = p, p.label
		return s, err
	}
	var data, sealed string
	var managed bool
	err := a.db.QueryRow(`SELECT r.data, r.managed, COALESCE((SELECT x.data FROM records x WHERE x.user_id = r.user_id AND x.collection = 'secrets' AND x.id = 'server:' || r.id AND x.deleted = 0), '')
		FROM records r WHERE r.user_id = ? AND r.collection = 'servers' AND r.id = ? AND r.deleted = 0`, userID, serverID).Scan(&data, &managed, &sealed)
	if errors.Is(err, sql.ErrNoRows) {
		return s, errNotFound
	}
	if err != nil {
		return s, err
	}
	var rec struct{ Name, URL, Username string }
	var sec struct{ XcPassword string }
	if err := json.Unmarshal([]byte(data), &rec); err != nil {
		return s, err
	}
	if sealed != "" {
		plain, err := a.decrypt(userID, secretsCollection, "server:"+serverID, sealed)
		if err != nil {
			return s, err
		}
		_ = json.Unmarshal(plain, &sec)
	}
	s.name = rec.Name
	if sec.XcPassword == "" || rec.Username == "" || !webURL(rec.URL) {
		return s, errNoSource
	}
	u, err := a.getUser(userID)
	if err != nil {
		return s, err
	}
	if managed || u.Role == "admin" {
		s.home = linkHost(rec.URL)
	}
	base := strings.TrimRight(rec.URL, "/")
	s.url = base + "/live/" + url.PathEscape(rec.Username) + "/" + url.PathEscape(sec.XcPassword) + "/"
	s.api = func(q url.Values) string {
		q.Set("username", rec.Username)
		q.Set("password", sec.XcPassword)
		return base + "/player_api.php?" + q.Encode()
	}
	return s, nil
}

// channelURL tells where a channel is, the host of it that may be on a private network, and what to ask with.
func (a *App) channelURL(userID, serverID string, channelID int64) (link, home string, with headers, err error) {
	s, err := a.userServer(userID, serverID)
	if err != nil {
		return "", "", nil, err
	}
	if s.api != nil {
		return s.url + strconv.FormatInt(channelID, 10), s.home, nil, nil
	}
	for _, c := range s.list {
		if c.ID == channelID {
			if s.p.admin {
				home = linkHost(c.URL)
			}
			return c.URL, home, c.Headers, nil
		}
	}
	return "", "", nil, errors.New("the channel is no longer in the playlist")
}

// ---- capture --------------------------------------------------------------------------------------------

var (
	errEncrypted = errors.New("the channel is encrypted, so it can't be recorded")
	errSplit     = errors.New("the channel sends picture and sound apart, which can't be recorded")
)

// capture writes the channel to its file until ctx ends. A lost connection is opened again; the
// error says what is missing at the end.
func (a *App) capture(ctx context.Context, r *recording) error {
	if err := os.MkdirAll(a.recordDir(), 0o700); err != nil {
		return errors.New("the recording can't be saved")
	}
	f, err := os.OpenFile(a.recordFile(r.ID), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return errors.New("the recording can't be saved")
	}
	defer f.Close()
	w := &recordWriter{a: a, f: f, r: r}
	var missing time.Duration
	if late := a.now().Sub(time.UnixMilli(r.StartAt)); late > 2*time.Minute {
		missing = late
	}
	wait := time.Second
	var last error
	for ctx.Err() == nil {
		began, had := time.Now(), w.total
		link, home, with, err := a.channelURL(r.userID, r.ServerID, r.ChannelID)
		if err == nil {
			err = a.captureOnce(ctx, link, home, with, w)
		}
		if ctx.Err() != nil {
			break
		}
		if errors.Is(err, errEncrypted) || errors.Is(err, errSplit) || errors.Is(err, errRecordSpace) || errors.Is(err, errRecordWrite) || errors.Is(err, errNoSource) || errors.Is(err, errNotFound) {
			return err
		}
		last = err
		if w.total > had {
			wait = time.Second
			if !w.lastAt.IsZero() {
				missing += time.Since(w.lastAt)
			}
		} else {
			missing += time.Since(began)
		}
		select {
		case <-ctx.Done():
		case <-time.After(wait):
		}
		missing += wait
		wait = min(2*wait, 30*time.Second)
	}
	if missing > time.Minute {
		text := fmt.Sprintf("about %d min are missing", int(missing.Round(time.Minute)/time.Minute))
		if w.total == 0 && last != nil {
			text = strings.TrimSuffix(last.Error(), ".")
		}
		return errors.New(text)
	}
	return nil
}

var errRecordWrite = errors.New("the recording can't be saved")

type recordWriter struct {
	a       *App
	f       *os.File
	r       *recording
	total   int64
	checked int64
	lastAt  time.Time
}

func (w *recordWriter) Write(p []byte) (int, error) {
	if w.r.ext == "" && len(p) > 0 {
		w.r.ext = sniffStream(p)
		_, _ = w.a.db.Exec(`UPDATE recordings SET ext = ? WHERE id = ?`, w.r.ext, w.r.ID)
	}
	if w.total == 0 || w.total-w.checked > 32<<20 {
		if err := w.a.recordRoom(); err != nil {
			return 0, err
		}
		w.checked = w.total
		_, _ = w.a.db.Exec(`UPDATE recordings SET bytes = ? WHERE id = ?`, w.total, w.r.ID)
	}
	n, err := w.f.Write(p)
	w.total += int64(n)
	w.lastAt = time.Now()
	if err != nil {
		return n, errRecordWrite
	}
	return n, nil
}

func sniffStream(p []byte) string {
	switch {
	case len(p) > 8 && (string(p[4:8]) == "ftyp" || string(p[4:8]) == "styp" || string(p[4:8]) == "moof"):
		return "mp4"
	case bytes.HasPrefix(p, []byte("ID3")), len(p) > 1 && p[0] == 0xff && p[1]&0xf6 == 0xf0:
		return "aac"
	case len(p) > 1 && p[0] == 0xff && p[1]&0xe0 == 0xe0:
		return "mp3"
	}
	return "ts"
}

// stallReader ends the request when nothing arrives for a while.
type stallReader struct {
	r io.Reader
	t *time.Timer
}

func (s stallReader) Read(p []byte) (int, error) {
	n, err := s.r.Read(p)
	s.t.Reset(recordStall)
	return n, err
}

func (a *App) openStream(ctx context.Context, client *http.Client, link string) (*http.Response, context.CancelFunc, io.Reader, error) {
	ctx, cancel := context.WithCancel(ctx)
	timer := time.AfterFunc(recordStall, cancel)
	stop := func() { timer.Stop(); cancel() }
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, link, nil)
	if err != nil {
		stop()
		return nil, nil, nil, errors.New("the channel's address isn't valid")
	}
	req.Header.Set("User-Agent", "StreamForgeSync/"+a.cfg.Version)
	res, err := client.Do(req)
	if err != nil {
		stop()
		if errors.Is(err, errBlockedAddress) {
			return nil, nil, nil, errors.New("the channel's address is on a private network")
		}
		return nil, nil, nil, errors.New("the channel can't be reached")
	}
	if res.StatusCode != http.StatusOK {
		res.Body.Close()
		stop()
		return nil, nil, nil, fmt.Errorf("the channel answered with an error (HTTP %d)", res.StatusCode)
	}
	return res, stop, stallReader{res.Body, timer}, nil
}

func (a *App) captureOnce(ctx context.Context, link, home string, with headers, w *recordWriter) error {
	client := playlistClient(home, with)
	defer client.CloseIdleConnections()
	res, stop, body, err := a.openStream(ctx, client, link)
	if err != nil {
		return err
	}
	in := bufio.NewReaderSize(body, 64<<10)
	head, _ := in.Peek(7)
	if string(head) != "#EXTM3U" {
		defer stop()
		defer res.Body.Close()
		_, err := io.CopyBuffer(w, in, make([]byte, 256<<10))
		return err
	}
	text, err := io.ReadAll(io.LimitReader(in, 2<<20))
	at := res.Request.URL
	res.Body.Close()
	stop()
	if err != nil {
		return errors.New("the channel can't be reached")
	}
	return a.captureHLS(ctx, client, at, string(text), w)
}

type hlsPlaylist struct {
	variant  string // the best one, for a master playlist
	split    bool   // ...only offers sound in a separate stream
	target   time.Duration
	seq      int64
	segments []string
	init     string
	locked   bool
	ended    bool
}

func parseHLS(text string) (p hlsPlaylist) {
	p.target = 6 * time.Second
	audio := map[string]bool{} // groups whose sound is a stream of its own
	best, pending := -1, ""
	segment := false
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		tag, value, _ := strings.Cut(line, ":")
		switch {
		case line == "":
		case tag == "#EXT-X-MEDIA":
			if at := m3uAttrsComma(value); at["TYPE"] == "AUDIO" && at["URI"] != "" {
				audio[at["GROUP-ID"]] = true
			}
		case tag == "#EXT-X-STREAM-INF":
			pending = value
		case tag == "#EXT-X-TARGETDURATION":
			if n, err := strconv.Atoi(value); err == nil && n > 0 && n < 120 {
				p.target = time.Duration(n) * time.Second
			}
		case tag == "#EXT-X-MEDIA-SEQUENCE":
			p.seq, _ = strconv.ParseInt(value, 10, 64)
		case tag == "#EXT-X-KEY" || tag == "#EXT-X-SESSION-KEY":
			p.locked = m3uAttrsComma(value)["METHOD"] != "NONE"
		case tag == "#EXT-X-MAP":
			p.init = m3uAttrsComma(value)["URI"]
		case tag == "#EXTINF":
			segment = true
		case tag == "#EXT-X-ENDLIST":
			p.ended = true
		case line[0] == '#':
		case pending != "":
			at := m3uAttrsComma(pending)
			pending = ""
			bw, _ := strconv.Atoi(at["BANDWIDTH"])
			if audio[at["AUDIO"]] {
				p.split = true
			} else if bw > best {
				best, p.variant = bw, line
			}
		case segment:
			p.segments, segment = append(p.segments, line), false
		}
	}
	p.split = p.split && p.variant == ""
	return p
}

// m3uAttrsComma reads HLS attributes: A=1,B="x,y".
func m3uAttrsComma(s string) map[string]string {
	out := map[string]string{}
	for s != "" {
		key, rest, ok := strings.Cut(s, "=")
		if !ok {
			break
		}
		var v string
		if strings.HasPrefix(rest, `"`) {
			v, rest, _ = strings.Cut(rest[1:], `"`)
			rest = strings.TrimPrefix(rest, ",")
		} else {
			v, rest, _ = strings.Cut(rest, ",")
		}
		out[strings.TrimSpace(key)], s = v, rest
	}
	return out
}

func (a *App) captureHLS(ctx context.Context, client *http.Client, at *url.URL, text string, w *recordWriter) error {
	next := int64(-1)
	written := ""
	fresh := time.Now()
	for {
		p := parseHLS(text)
		if p.locked {
			return errEncrypted
		}
		if p.split {
			return errSplit
		}
		reload := at.String()
		if p.variant != "" {
			u, err := at.Parse(p.variant)
			if err != nil {
				return errors.New("the channel's playlist is damaged")
			}
			reload = u.String()
		} else {
			if next < 0 || p.seq+int64(len(p.segments)) < next { // first time, or the channel started counting again
				next = p.seq + max(0, int64(len(p.segments))-3)
			}
			for i, seg := range p.segments {
				if p.seq+int64(i) < next {
					continue
				}
				if p.init != "" && p.init != written {
					if err := a.copyPart(ctx, client, at, p.init, w); err != nil {
						return err
					}
					written = p.init
				}
				if err := a.copyPart(ctx, client, at, seg, w); err != nil {
					return err
				}
				next, fresh = p.seq+int64(i)+1, time.Now()
			}
			if p.ended {
				return errors.New("the channel ended")
			}
			if time.Since(fresh) > recordStall+p.target {
				return errors.New("the channel stopped sending")
			}
			select {
			case <-ctx.Done():
				return ctx.Err()
			case <-time.After(p.target / 2):
			}
		}
		res, stop, body, err := a.openStream(ctx, client, reload)
		if err != nil {
			return err
		}
		b, err := io.ReadAll(io.LimitReader(body, 2<<20))
		at = res.Request.URL
		res.Body.Close()
		stop()
		if err != nil || !bytes.HasPrefix(b, []byte("#EXTM3U")) {
			return errors.New("the channel's playlist is damaged")
		}
		text = string(b)
	}
}

func (a *App) copyPart(ctx context.Context, client *http.Client, at *url.URL, ref string, w *recordWriter) error {
	u, err := at.Parse(ref)
	if err != nil {
		return errors.New("the channel's playlist is damaged")
	}
	res, stop, body, err := a.openStream(ctx, client, u.String())
	if err != nil {
		return err
	}
	defer stop()
	defer res.Body.Close()
	_, err = io.CopyBuffer(w, body, make([]byte, 256<<10))
	return err
}

// ---- API ---------------------------------------------------------------------------------------------------

func (a *App) recordAccess(w http.ResponseWriter, p *principal) bool {
	if !p.device.has("secrets") {
		writeErr(w, http.StatusForbidden, "scope_missing", "recording needs the secrets scope")
		return false
	}
	if !a.mayRecord(p.user) {
		writeErr(w, http.StatusForbidden, "not_allowed", "the admin hasn't allowed recording for users")
		return false
	}
	return true
}

func (a *App) handleRecordings(w http.ResponseWriter, r *http.Request, p *principal) {
	list, err := a.loadRecordings(`user_id = ? ORDER BY start_at DESC`, p.user.ID)
	if err != nil {
		writeInternal(w, a, "recordings", err)
		return
	}
	canRead := p.device.has("read")
	for i := range list {
		if info, err := os.Stat(a.recordFile(list[i].ID)); err == nil {
			list[i].Bytes = info.Size()
		} else {
			list[i].Path = ""
			if list[i].Status == "done" || list[i].Status == "partial" {
				list[i].Status, list[i].Error = "failed", "the file is no longer there"
			}
		}
		if !canRead {
			list[i].Path = ""
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"recordings": list, "allowed": a.mayRecord(p.user), "members": a.metaGet("recordings_members") == "true",
		"limitGb": a.recordLimit() >> 30, "usedBytes": a.recordUsed()})
}

func (a *App) handleRecordingSettings(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Members *bool `json:"members"`
		LimitGB *int  `json:"limitGb"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	var err error
	if in.Members != nil {
		err = a.metaSet("recordings_members", strconv.FormatBool(*in.Members))
	}
	if in.LimitGB != nil {
		if *in.LimitGB < 1 || *in.LimitGB > 100000 {
			writeErr(w, http.StatusBadRequest, "invalid_limit", "enter at least 1 GB")
			return
		}
		err = errors.Join(err, a.metaSet("recordings_gb", strconv.Itoa(*in.LimitGB)))
	}
	if err != nil {
		writeInternal(w, a, "recording settings", err)
		return
	}
	a.auditAdmin(p, "recordings.settings", "recording settings changed")
	a.handleRecordings(w, r, p)
}

func (a *App) handleScheduleRecording(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.recordAccess(w, p) {
		return
	}
	var in struct {
		ServerID  string `json:"serverId"`
		ChannelID int64  `json:"channelId"`
		Channel   string `json:"channel"`
		Title     string `json:"title"`
		StartAt   int64  `json:"startAt"`
		StopAt    int64  `json:"stopAt"`
		Pad       bool   `json:"pad"` // a minute earlier and three later: programmes rarely keep time
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	if in.Pad {
		in.StartAt -= recordPadBefore.Milliseconds()
		in.StopAt += recordPadAfter.Milliseconds()
	}
	now := a.nowMs()
	in.StartAt = max(in.StartAt, now)
	if in.StopAt <= in.StartAt || in.StopAt-in.StartAt > recordMaxLength.Milliseconds() || in.StartAt > a.now().Add(60*24*time.Hour).UnixMilli() {
		writeErr(w, http.StatusBadRequest, "invalid_time", "choose an end after now and the start, at most 12 hours long and within 60 days")
		return
	}
	in.ServerID = strings.ToLower(in.ServerID)
	if _, _, _, err := a.channelURL(p.user.ID, in.ServerID, in.ChannelID); errors.Is(err, errNotFound) {
		writeErr(w, http.StatusNotFound, "not_found", "that source isn't on your account")
		return
	} else if err != nil {
		writeErr(w, http.StatusBadRequest, "cannot_record", err.Error())
		return
	}
	var open int
	if err := a.db.QueryRow(`SELECT COUNT(*) FROM recordings WHERE user_id = ? AND status IN ('scheduled', 'recording')`, p.user.ID).Scan(&open); err != nil {
		writeInternal(w, a, "recording", err)
		return
	}
	if open >= 100 {
		writeErr(w, http.StatusConflict, "too_many", "100 recordings are already planned")
		return
	}
	channel, title := cleanText(in.Channel, 200), cleanText(in.Title, 300)
	if channel == "" {
		channel = "Channel " + strconv.FormatInt(in.ChannelID, 10)
	}
	if title == "" {
		title = channel
	}
	id := newID("rec_")
	if err := a.insertRecording(recording{ID: id, userID: p.user.ID, ServerID: in.ServerID, ChannelID: in.ChannelID, Channel: channel, Title: title, StartAt: in.StartAt, StopAt: in.StopAt}); err != nil {
		writeInternal(w, a, "recording", err)
		return
	}
	a.signal(topicRecordings, p.user.ID)
	a.recordTick(a.ctx)
	list, err := a.loadRecordings(`id = ?`, id)
	if err != nil || len(list) != 1 {
		writeInternal(w, a, "recording", err)
		return
	}
	writeJSON(w, http.StatusOK, list[0])
}

func (a *App) ownRecording(w http.ResponseWriter, r *http.Request, p *principal) (recording, bool) {
	list, err := a.loadRecordings(`id = ? AND user_id = ?`, r.PathValue("id"), p.user.ID)
	if err != nil {
		writeInternal(w, a, "recording", err)
		return recording{}, false
	}
	if len(list) == 0 {
		writeErr(w, http.StatusNotFound, "not_found", "that recording doesn't exist")
		return recording{}, false
	}
	return list[0], true
}

func (a *App) stopRecording(id string) {
	a.recorder.mu.Lock()
	defer a.recorder.mu.Unlock()
	if cancel := a.recorder.running[id]; cancel != nil {
		cancel()
	}
}

func (a *App) handleStopRecording(w http.ResponseWriter, r *http.Request, p *principal) {
	rec, ok := a.ownRecording(w, r, p)
	if !ok {
		return
	}
	a.stopRecording(rec.ID)
	w.WriteHeader(http.StatusNoContent)
}

func (a *App) handleDeleteRecording(w http.ResponseWriter, r *http.Request, p *principal) {
	if !p.device.has("write") {
		writeErr(w, http.StatusForbidden, "scope_missing", "this device does not have the write scope")
		return
	}
	rec, ok := a.ownRecording(w, r, p)
	if !ok {
		return
	}
	if _, err := a.db.Exec(`DELETE FROM recordings WHERE id = ?`, rec.ID); err != nil {
		writeInternal(w, a, "recording", err)
		return
	}
	a.stopRecording(rec.ID) // its end removes the file when it is still being written
	_ = os.Remove(a.recordFile(rec.ID))
	a.signal(topicRecordings, rec.userID)
	w.WriteHeader(http.StatusNoContent)
}

func (a *App) handleRecordingFile(w http.ResponseWriter, r *http.Request) {
	list, err := a.loadRecordings(`id = ?`, r.PathValue("id"))
	if err != nil || len(list) == 0 || subtle.ConstantTimeCompare([]byte(list[0].secret), []byte(r.PathValue("secret"))) != 1 {
		http.NotFound(w, r)
		return
	}
	f, err := os.Open(a.recordFile(list[0].ID))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil {
		http.NotFound(w, r)
		return
	}
	_ = http.NewResponseController(w).SetWriteDeadline(time.Now().Add(recordMaxLength))
	kind := map[string]string{"ts": "video/mp2t", "mp4": "video/mp4", "aac": "audio/aac", "mp3": "audio/mpeg"}[list[0].ext]
	if kind == "" {
		kind = "application/octet-stream"
	}
	w.Header().Set("Content-Type", kind)
	w.Header().Set("Cache-Control", "private, no-store")
	http.ServeContent(w, r, "", info.ModTime(), f)
}

// sweepRecordings removes files whose recording or user is gone.
func (a *App) sweepRecordings() {
	entries, _ := os.ReadDir(a.recordDir())
	for _, e := range entries {
		var n int
		if a.db.QueryRow(`SELECT COUNT(*) FROM recordings WHERE id = ?`, e.Name()).Scan(&n) == nil && n == 0 && strings.HasPrefix(e.Name(), "rec_") {
			_ = os.Remove(a.recordFile(e.Name()))
		}
	}
}

// ---- choosing what to record on the web page -----------------------------------------------------------

func (a *App) handleRecordSources(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.recordAccess(w, p) {
		return
	}
	ids, err := a.queryStrings(`SELECT id FROM records WHERE user_id = ? AND collection = 'servers' AND deleted = 0`, p.user.ID)
	if err != nil {
		writeInternal(w, a, "sources", err)
		return
	}
	out := []map[string]any{}
	for _, id := range ids {
		s, err := a.userServer(p.user.ID, id)
		if s.name != "" {
			out = append(out, map[string]any{"id": id, "name": s.name, "ok": err == nil})
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"sources": out})
}

func (a *App) sourceJSON(ctx context.Context, s channelSource, q url.Values, out any) error {
	return a.download(ctx, s.api(q), s.home, nil, 30*time.Second, 64<<20, errors.New("The list is too large."), func(r io.Reader) error {
		if json.NewDecoder(r).Decode(out) != nil {
			return errors.New("The server's answer can't be read.")
		}
		return nil
	})
}

// looseNumber reads 12 and "12": Xtream servers send both.
type looseNumber int64

func (n *looseNumber) UnmarshalJSON(b []byte) error {
	v, err := strconv.ParseFloat(strings.Trim(string(b), `"`), 64)
	if err == nil {
		*n = looseNumber(v)
	}
	return nil
}

func (a *App) handleRecordChannels(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.recordAccess(w, p) {
		return
	}
	s, err := a.userServer(p.user.ID, r.PathValue("server"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, "cannot_record", err.Error())
		return
	}
	type channel struct {
		ID   int64  `json:"id"`
		Num  int64  `json:"num"`
		Name string `json:"name"`
	}
	out := []channel{}
	if s.api == nil {
		for _, c := range s.list {
			out = append(out, channel{c.ID, int64(c.Num), c.Name})
		}
	} else {
		var list []struct {
			ID   looseNumber `json:"stream_id"`
			Num  looseNumber `json:"num"`
			Name string      `json:"name"`
		}
		if err := a.sourceJSON(r.Context(), s, url.Values{"action": {"get_live_streams"}}, &list); err != nil {
			writeErr(w, http.StatusBadGateway, "source_failed", err.Error())
			return
		}
		for _, c := range list {
			out = append(out, channel{int64(c.ID), int64(c.Num), c.Name})
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"channels": out})
}

type programme struct {
	Title string `json:"title"`
	Start int64  `json:"startAt"`
	Stop  int64  `json:"stopAt"`
	// What tells episodes apart: a number or a subtitle. (Descriptions are often the same every day.)
	Episode string `json:"episode"`
}

func (a *App) handleRecordGuide(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.recordAccess(w, p) {
		return
	}
	id, _ := strconv.ParseInt(r.PathValue("channel"), 10, 64)
	s, err := a.userServer(p.user.ID, r.PathValue("server"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, "cannot_record", err.Error())
		return
	}
	// No guide is no reason to fail: a time can be entered by hand.
	out, err := a.sourceGuide(r.Context(), s, id)
	if err != nil {
		out = []programme{}
	}
	writeJSON(w, http.StatusOK, map[string]any{"programmes": out})
}

func (a *App) playlistProgrammes(s channelSource, channelID int64) []programme {
	out := []programme{}
	guide := ""
	for _, c := range s.list {
		if c.ID == channelID {
			guide = c.Guide
		}
	}
	data, err := a.readPlaylistFile(s.p, "guide")
	if guide == "" || err != nil {
		return out
	}
	z, err := gzip.NewReader(bytes.NewReader(data))
	if err != nil {
		return out
	}
	d := xml.NewDecoder(z)
	for {
		t, err := d.Token()
		if err != nil {
			return out
		}
		el, ok := t.(xml.StartElement)
		if !ok || el.Name.Local != "programme" {
			continue
		}
		at := map[string]string{}
		for _, x := range el.Attr {
			at[x.Name.Local] = x.Value
		}
		if at["channel"] != guide {
			_ = d.Skip()
			continue
		}
		var body struct {
			Title    string `xml:"title"`
			Subtitle string `xml:"sub-title"`
			Number   string `xml:"episode-num"`
		}
		if d.DecodeElement(&body, &el) != nil {
			return out
		}
		start, ok1 := parseXMLTVTime(at["start"])
		stop, ok2 := parseXMLTVTime(at["stop"])
		if ok1 && ok2 && stop.After(a.now()) && len(out) < 200 {
			out = append(out, programme{cleanText(body.Title, 300), start.UnixMilli(), stop.UnixMilli(), cleanText(cmp.Or(strings.TrimSpace(body.Number), body.Subtitle), 300)})
		}
	}
}
