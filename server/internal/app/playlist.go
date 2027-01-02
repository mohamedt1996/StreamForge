package app

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// The user's own M3U playlists (PROTOCOL.md §7).
//
// A user adds a playlist (link or file), optionally a guide link, and a label. The server
// downloads both, keeps the live channels and their programmes, and offers them through the
// Xtream Codes calls the apps already use. The playlist reaches the user's devices as a managed
// servers record named after the label, so the apps need nothing new. Streams are not relayed:
// a device is redirected to the channel's own address.
//
// Links can hold sign-ins: they, and everything downloaded with them, are encrypted at rest and
// never sent back to a browser, logged or put in an error.

const (
	maxPlaylistsPerUser = 20
	maxPlaylistBytes    = 64 << 20  // decompressed
	maxGuideBytes       = 400 << 20 // decompressed, per guide
	maxPlaylistUpload   = 8 << 20
	playlistEvery       = 6 * time.Hour
	playlistRetry       = 30 * time.Minute
	playlistTimeout     = 90 * time.Second
	guideTimeout        = 10 * time.Minute
	playlistAAD         = "playlist"
)

// playlistLinks is the encrypted part of a playlist.
type playlistLinks struct {
	URL     string `json:"url,omitempty"`
	Content string `json:"content,omitempty"` // an uploaded file instead of a link
	// Entered by the user, the first one first; they win over the playlist's own.
	Guides []string `json:"guides,omitempty"`
	Guide  string   `json:"guide,omitempty"` // the only one, as older versions saved it
	// More playlists shown under the same label.
	Extra []playlistSource `json:"extra,omitempty"`
}

type playlistSource struct {
	URL     string `json:"url,omitempty"`
	Content string `json:"content,omitempty"`
}

// id names a source without giving its link away.
func (s playlistSource) id() string {
	return strconv.FormatInt(stableID("source", s.URL, s.Content), 36)
}

func (s playlistSource) host() string {
	if s.URL == "" {
		return "file"
	}
	return linkHost(s.URL)
}

func (l playlistLinks) sources() []playlistSource {
	return append([]playlistSource{{URL: l.URL, Content: l.Content}}, l.Extra...)
}

type playlistRow struct {
	id, userID, label, address, links, secret string
	order                                     int
	version                                   int64
	channels, skipped, guideChannels          int
	guideSource, err, guideErr                string
	checkedAt, loadedAt, createdAt            int64
	username                                  string
	admin, disabled                           bool
	edits, health                             string
	checkDaily                                bool
	healthAt                                  int64
	ownSettings                               int    // channels whose playlist names connection settings
	connection                                string // encrypted, see openConnection
}

const playlistColumns = `p.id, p.user_id, p.label, p.address, p.links, p.secret, p.sort_order, p.version, p.channels, p.skipped,
	p.guide_channels, p.guide_source, p.error, p.guide_error, p.checked_at, p.loaded_at, p.created_at, u.username, u.role = 'admin', u.disabled,
	p.edits, p.health, p.check_daily, p.health_at, p.own_settings, p.connection
	FROM playlists p JOIN users u ON u.id = p.user_id`

func (a *App) loadPlaylists(where string, args ...any) ([]playlistRow, error) {
	rows, err := a.db.Query(`SELECT `+playlistColumns+` WHERE `+where+` ORDER BY p.sort_order, p.created_at`, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []playlistRow{}
	for rows.Next() {
		var p playlistRow
		if err := rows.Scan(&p.id, &p.userID, &p.label, &p.address, &p.links, &p.secret, &p.order, &p.version, &p.channels, &p.skipped,
			&p.guideChannels, &p.guideSource, &p.err, &p.guideErr, &p.checkedAt, &p.loadedAt, &p.createdAt, &p.username, &p.admin, &p.disabled,
			&p.edits, &p.health, &p.checkDaily, &p.healthAt, &p.ownSettings, &p.connection); err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

func (a *App) loadPlaylist(id string) (playlistRow, error) {
	list, err := a.loadPlaylists(`p.id = ?`, id)
	if err == nil && len(list) == 0 {
		err = errNotFound
	}
	if err != nil {
		return playlistRow{}, err
	}
	return list[0], nil
}

func (a *App) isPlaylist(id string) (bool, error) {
	var n int
	err := a.db.QueryRow(`SELECT COUNT(*) FROM playlists WHERE id = ?`, id).Scan(&n)
	return n > 0, err
}

func (a *App) openLinks(p playlistRow) (playlistLinks, error) {
	var l playlistLinks
	b, err := a.decrypt(p.userID, playlistAAD, p.id+"/links", p.links)
	if err == nil {
		err = json.Unmarshal(b, &l)
	}
	if l.Guide != "" {
		l.Guides, l.Guide = append([]string{l.Guide}, l.Guides...), ""
	}
	return l, err
}

func (a *App) sealLinks(userID, id string, l playlistLinks) string {
	b, _ := json.Marshal(l)
	return a.encrypt(userID, playlistAAD, id+"/links", b)
}

// desiredPlaylists adds the user's playlists to their managed records. A playlist joins once it
// has channels, so a link that doesn't work never reaches the apps.
func (a *App) desiredPlaylists(q queryer, userID string, desired map[string][]byte, keep map[string]bool) error {
	rows, err := q.Query(`SELECT p.id, p.label, p.address, p.secret, p.sort_order, u.username
		FROM playlists p JOIN users u ON u.id = p.user_id WHERE p.user_id = ?1 AND p.channels > 0
		UNION ALL SELECT p.id, p.label, p.address, s.secret, p.sort_order, u.username
		FROM playlist_shares s JOIN playlists p ON p.id = s.playlist_id JOIN users u ON u.id = s.user_id
		WHERE s.user_id = ?1 AND p.channels > 0`, userID)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var id, label, address, secret, username string
		var order int
		if err := rows.Scan(&id, &label, &address, &secret, &order, &username); err != nil {
			return err
		}
		b, _ := json.Marshal(managedServerData{Name: label, URL: address + "/playlists/" + id, Username: username, AuthMode: "xc", Order: order, Managed: true})
		desired[recKey("servers", id)] = b
		sk := recKey(secretsCollection, "server:"+id)
		pw, err := a.decrypt(userID, playlistAAD, id+"/secret", secret)
		if err != nil {
			a.log.Printf("decrypt playlist sign-in %s: %v", id, err)
			keep[sk] = true
			continue
		}
		sb, _ := json.Marshal(serverSecret{XcPassword: string(pw)})
		desired[sk] = sb
	}
	return rows.Err()
}

// ---- cached files -----------------------------------------------------------------------------

func (a *App) playlistFile(id, kind string) string {
	return filepath.Join(a.cfg.DataDir, "playlists", id+"."+kind)
}

func (a *App) writePlaylistFile(p playlistRow, kind string, data []byte) error {
	name := a.playlistFile(p.id, kind)
	if err := os.MkdirAll(filepath.Dir(name), 0o700); err != nil {
		return err
	}
	tmp := name + ".tmp"
	if err := os.WriteFile(tmp, []byte(a.encrypt(p.userID, playlistAAD, p.id+"/"+kind, data)), 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, name)
}

func (a *App) readPlaylistFile(p playlistRow, kind string) ([]byte, error) {
	b, err := os.ReadFile(a.playlistFile(p.id, kind))
	if err != nil {
		return nil, err
	}
	return a.decrypt(p.userID, playlistAAD, p.id+"/"+kind, string(b))
}

func (a *App) removePlaylistFiles(id string) {
	for _, kind := range []string{"channels", "guide", "catalog"} {
		_ = os.Remove(a.playlistFile(id, kind))
	}
}

// sweepPlaylistFiles removes files whose playlist is gone (e.g. its user was deleted).
func (a *App) sweepPlaylistFiles() {
	entries, err := os.ReadDir(filepath.Join(a.cfg.DataDir, "playlists"))
	if err != nil {
		return
	}
	for _, e := range entries {
		id, _, _ := strings.Cut(e.Name(), ".")
		if ok, err := a.isPlaylist(id); err == nil && !ok && uuidRe.MatchString(id) {
			a.removePlaylistFiles(id)
		}
	}
}

func (a *App) playlistChannels(p playlistRow) ([]playlistChannel, error) {
	b, err := a.readPlaylistFile(p, "channels")
	if err != nil {
		return nil, err
	}
	var list []playlistChannel
	err = json.Unmarshal(b, &list)
	return list, err
}

// ---- downloading --------------------------------------------------------------------------------

// blockedAddress reports whether the server must not fetch from ip. Private and loopback
// addresses are fine only when home is set: an admin's own server at home, typed by them.
func blockedAddress(ip net.IP, home bool) bool {
	if v4 := ip.To4(); v4 != nil {
		ip = v4
	}
	switch {
	case ip.IsUnspecified(), ip.IsMulticast(), ip.IsLinkLocalUnicast(), ip.IsLinkLocalMulticast(), ip.Equal(net.IPv4bcast):
		return true // includes cloud metadata services (169.254.169.254)
	case ip.IsPrivate(), ip.IsLoopback():
		return !home
	}
	for _, n := range reservedNets {
		if n.Contains(ip) {
			return !home
		}
	}
	return false
}

var reservedNets = func() []*net.IPNet {
	var out []*net.IPNet
	// "This network", carrier NAT (also Tailscale), IETF, benchmarking, reserved, and IPv6 ranges
	// that embed an IPv4 address (NAT64, 6to4), which could point back inside.
	for _, s := range []string{"0.0.0.0/8", "100.64.0.0/10", "192.0.0.0/24", "198.18.0.0/15", "240.0.0.0/4", "64:ff9b::/96", "64:ff9b:1::/48", "2002::/16"} {
		_, n, _ := net.ParseCIDR(s)
		out = append(out, n)
	}
	return out
}()

var errBlockedAddress = errors.New("blocked address")

// playlistClient downloads one user-entered link. The address check runs on the resolved IP of
// every connection, so neither DNS nor a redirect can get around it; private addresses are open
// only to the host that was typed, not to one it redirects to. h goes with every request.
func playlistClient(homeHost string, h headers) *http.Client {
	tr := &http.Transport{
		Proxy:                 nil,
		TLSHandshakeTimeout:   15 * time.Second,
		ResponseHeaderTimeout: 60 * time.Second,
		DisableKeepAlives:     true,
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			host, _, err := net.SplitHostPort(addr)
			if err != nil {
				return nil, err
			}
			home := homeHost != "" && strings.EqualFold(host, homeHost)
			d := net.Dialer{Timeout: 15 * time.Second, Control: func(_, address string, _ syscall.RawConn) error {
				h, _, err := net.SplitHostPort(address)
				if err != nil {
					return err
				}
				h, _, _ = strings.Cut(h, "%")
				if ip := net.ParseIP(h); ip == nil || blockedAddress(ip, home) {
					return errBlockedAddress
				}
				return nil
			}}
			return d.DialContext(ctx, network, addr)
		},
	}
	return &http.Client{Transport: headerTransport{tr, h}, CheckRedirect: func(req *http.Request, via []*http.Request) error {
		if len(via) >= 5 {
			return errors.New("too many redirects")
		}
		if req.URL.Scheme != "http" && req.URL.Scheme != "https" {
			return errors.New("unsupported redirect")
		}
		req.Header.Del("Referer") // Go adds the previous link, sign-in included
		return nil
	}}
}

// cappedReader fails with err once more than left bytes were read.
type cappedReader struct {
	r    io.Reader
	left int64
	err  error
}

func (c *cappedReader) Read(p []byte) (int, error) {
	n, err := c.r.Read(p)
	if c.left -= int64(n); c.left < 0 {
		return 0, c.err
	}
	return n, err
}

// download fetches link and hands the decompressed body to read. Errors are safe to show: they
// never contain the link or anything the other side sent.
func (a *App) download(ctx context.Context, link, homeHost string, h headers, timeout time.Duration, limit int64, tooBig error, read func(io.Reader) error) error {
	ctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, link, nil)
	if err != nil {
		return errors.New("That address isn't valid.")
	}
	req.Header.Set("User-Agent", "StreamForgeSync/"+a.cfg.Version)
	req.Header.Set("Accept", "*/*")
	client := playlistClient(homeHost, h)
	defer client.CloseIdleConnections()
	res, err := client.Do(req)
	switch {
	case errors.Is(err, errBlockedAddress):
		return errors.New("That address is on a private network, which only an admin's own links may use.")
	case err != nil && ctx.Err() != nil:
		return errors.New("The address took too long to answer.")
	case err != nil:
		return errors.New("Couldn't connect to that address.")
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("The address answered with an error (HTTP %d).", res.StatusCode)
	}
	plain, err := plainReader(&cappedReader{r: res.Body, left: limit, err: tooBig})
	if err != nil {
		return errors.New("Couldn't read the download.")
	}
	err = read(&cappedReader{r: plain, left: limit, err: tooBig})
	if err != nil && ctx.Err() != nil {
		return errors.New("The download took too long.")
	}
	return err
}

// playlistError turns an error into text for the owner without leaking parser details.
func playlistError(err error, fallback string) string {
	if err == nil {
		return ""
	}
	if s := err.Error(); strings.HasSuffix(s, ".") && s[0] >= 'A' && s[0] <= 'Z' {
		return s // one of ours
	}
	return fallback
}

func linkHost(link string) string {
	u, err := url.Parse(link)
	if err != nil {
		return ""
	}
	return u.Hostname()
}

// ---- refreshing ---------------------------------------------------------------------------------

type playlistJobs struct {
	mu      sync.Mutex
	running map[string]bool // id → run again when done
	// channel checks under way
	checking map[string]bool
	closed   bool
	slots    chan struct{}
	ctx      context.Context
	cancel   context.CancelFunc
}

func newPlaylistJobs() *playlistJobs {
	ctx, cancel := context.WithCancel(context.Background())
	return &playlistJobs{running: map[string]bool{}, checking: map[string]bool{}, slots: make(chan struct{}, 2), ctx: ctx, cancel: cancel}
}

func (j *playlistJobs) close() {
	j.mu.Lock()
	j.closed = true
	j.mu.Unlock()
	j.cancel()
}

// loading lists the playlists being downloaded. Take it before reading their rows: a download that
// ends in between then still counts as loading, instead of passing its old row off as final.
func (j *playlistJobs) loading() map[string]bool {
	j.mu.Lock()
	defer j.mu.Unlock()
	out := make(map[string]bool, len(j.running))
	for id := range j.running {
		out[id] = true
	}
	for id := range j.checking {
		out["check "+id] = true
	}
	return out
}

// refreshPlaylist downloads a playlist in the background. A call during a run queues one more.
func (a *App) refreshPlaylist(id string) {
	j := a.playlists
	j.mu.Lock()
	defer j.mu.Unlock()
	if j.closed {
		return
	}
	if _, ok := j.running[id]; ok {
		j.running[id] = true
		return
	}
	j.running[id] = false
	a.wg.Add(1)
	go func() {
		defer a.wg.Done()
		for {
			select {
			case j.slots <- struct{}{}:
			case <-j.ctx.Done():
				return
			}
			a.runPlaylist(j.ctx, id)
			<-j.slots
			j.mu.Lock()
			if !j.running[id] || j.closed {
				delete(j.running, id)
				j.mu.Unlock()
				return
			}
			j.running[id] = false
			j.mu.Unlock()
		}
	}()
}

func (a *App) playlistLoop() {
	defer a.wg.Done()
	t := time.NewTicker(10 * time.Minute)
	defer t.Stop()
	for {
		a.sweepPlaylistFiles()
		a.refreshDuePlaylists()
		select {
		case <-a.stop:
			return
		case <-t.C:
		}
	}
}

func (a *App) refreshDuePlaylists() {
	list, err := a.loadPlaylists(`u.disabled = 0`)
	if err != nil {
		a.log.Printf("playlists: %v", err)
		return
	}
	now := a.nowMs()
	for _, p := range list {
		every := playlistEvery
		if p.err != "" || p.guideErr != "" {
			every = playlistRetry
		}
		_, missing := os.Stat(a.playlistFile(p.id, "channels")) // e.g. a restored backup
		if now-p.checkedAt >= every.Milliseconds() || (missing != nil && p.channels > 0) {
			a.refreshPlaylist(p.id)
		}
		if p.checkDaily && p.channels > 0 && now-p.healthAt >= (24*time.Hour).Milliseconds() {
			a.checkPlaylist(p.id)
		}
	}
}

// runPlaylist downloads the playlist and its guides and publishes the result. When a download
// fails, what was loaded before stays.
func (a *App) runPlaylist(ctx context.Context, id string) {
	p, err := a.loadPlaylist(id)
	if err != nil {
		if !errors.Is(err, errNotFound) {
			a.log.Printf("playlist %s: %v", id, err)
		}
		return
	}
	links, err := a.openLinks(p)
	if err != nil {
		a.log.Printf("playlist %s: decrypt links: %v", id, err)
		_, _ = a.db.Exec(`UPDATE playlists SET error = ?, checked_at = ? WHERE id = ?`, "The saved link can't be read any more. Enter it again.", a.nowMs(), id)
		return
	}
	home := func(link string) string {
		if p.admin {
			return linkHost(link)
		}
		return ""
	}

	// A provider that wants its channels asked for in a certain way may want that for its lists too.
	typed := a.openConnection(p).Headers
	old, _ := a.playlistChannels(p)
	var parsed parsedPlaylist
	sources := links.sources()
	sourceErr := "" // of one source while others work
	hosts := map[string]bool{}
	for _, s := range sources {
		var one parsedPlaylist
		if s.Content != "" {
			one, err = parseM3U(strings.NewReader(s.Content), "")
		} else {
			hosts[strings.ToLower(linkHost(s.URL))] = true
			err = a.download(ctx, s.URL, home(s.URL), typed, playlistTimeout, maxPlaylistBytes, errPlaylistSize, func(r io.Reader) (err error) {
				one, err = parseM3U(r, s.URL)
				return err
			})
		}
		if ctx.Err() != nil {
			return
		}
		if err != nil && len(sources) > 1 {
			// The other sources carry on, and this one keeps the channels it had.
			sourceErr = s.host() + ": " + playlistError(err, "Couldn't read the playlist.")
			one = parsedPlaylist{}
			for _, c := range old {
				if c.Src == s.id() {
					one.Channels = append(one.Channels, c)
				}
			}
		} else if err != nil {
			break
		}
		parsed.merge(one, s.id())
	}
	if err != nil && len(sources) > 1 {
		err = nil
		if len(parsed.Channels) == 0 {
			err = errNoChannels
		}
	}
	if err == nil && len(parsed.Channels) > maxPlaylistChannels {
		err = fmt.Errorf("The playlist has more than %d channels.", maxPlaylistChannels)
	}
	if err != nil {
		_, _ = a.db.Exec(`UPDATE playlists SET error = ?, checked_at = ? WHERE id = ? AND version = ?`, playlistError(err, "Couldn't read the playlist."), a.nowMs(), id, p.version)
		a.health("playlist:"+id, false, 2, []string{p.userID}, "The playlist "+p.label+" stopped loading: "+playlistError(err, "Couldn't read the playlist.")+" Your devices keep the channels loaded before.", "")
		return
	}

	// The guide link the user entered wins; otherwise the ones the playlist names itself.
	guides, source := links.Guides, "link"
	if len(guides) == 0 {
		guides, source = parsed.Guides, "playlist"
	}
	if len(guides) == 0 {
		source = ""
	}
	guideErr := ""
	edits := p.openEdits()
	var guide, catalog []byte
	covered := 0
	if len(guides) > 0 {
		b, err := newGuideBuilder(parsed.Channels, a.now(), filepath.Join(a.cfg.DataDir, "playlists"), edits, guides)
		if err != nil {
			a.log.Printf("playlist %s: guide: %v", id, err)
			return
		}
		defer b.close()
		for _, g := range guides {
			host, with := "", headers(nil)
			if hosts[strings.ToLower(linkHost(g))] {
				with = typed // not for someone else's guide
			}
			// A link found inside the playlist wasn't typed by the user: it may only reach a
			// private network on the very host the playlist came from.
			if source == "link" || hosts[strings.ToLower(linkHost(g))] {
				host = home(g)
			}
			// A guide a playlist names itself is for its own channels first: another playlist under
			// this label may use the same ids for something else. The user's own link is for all.
			b.own = nil
			if source == "playlist" {
				b.own = parsed.guideOf[g]
			}
			err := a.download(ctx, g, host, with, guideTimeout, maxGuideBytes, errGuideSize, func(r io.Reader) error { return b.add(guideKey(g), r) })
			if ctx.Err() != nil {
				return
			}
			if err != nil && guideErr == "" {
				guideErr = playlistError(err, "Couldn't read the whole guide.")
			}
		}
		if len(b.catalog.Channels) > 0 {
			catalog = []byte(mustJSON(b.catalog))
		}
		if b.count > 0 {
			if guide, covered, err = b.finish(); err != nil {
				a.log.Printf("playlist %s: guide: %v", id, err)
				return
			}
		} else if guideErr == "" {
			guideErr = "The guide has no programmes for these channels."
		}
		if b.truncated && guideErr == "" {
			guideErr = "The guide is very large, so only part of it was kept."
		}
	}
	if guide == nil {
		for i := range parsed.Channels {
			parsed.Channels[i].Guide, parsed.Channels[i].GuideRef, parsed.Channels[i].GuideName = "", "", ""
		}
		// Keep the last guide that worked while its link has trouble.
		if prev, err := a.readPlaylistFile(p, "guide"); err == nil && guideErr != "" && len(prev) > 0 {
			byID := make(map[int64]playlistChannel, len(old))
			for _, c := range old {
				byID[c.ID] = c
			}
			for i := range parsed.Channels {
				c := &parsed.Channels[i]
				if was := byID[c.ID]; was.Guide != "" && edits.channel(*c).Guide != "-" {
					c.Guide, c.GuideRef, c.GuideName = was.Guide, was.GuideRef, was.GuideName
					if c.Logo == "" {
						c.Logo = was.Logo
					}
					covered++
				}
			}
			guide = prev
		}
	}

	// Edited or deleted meanwhile: a newer run (or nobody) owns the files.
	if cur, err := a.loadPlaylist(id); err != nil || cur.version != p.version {
		return
	}
	chans, _ := json.Marshal(parsed.Channels)
	oldGuide, _ := a.readPlaylistFile(p, "guide")
	newChannels, newGuide := !bytes.Equal(chans, []byte(mustJSON(old))), !bytes.Equal(guide, oldGuide)
	oldGuide = nil
	if err = a.writePlaylistFile(p, "guide", guide); err == nil {
		err = a.writePlaylistFile(p, "channels", chans)
	}
	if len(guides) == 0 {
		_ = os.Remove(a.playlistFile(id, "catalog"))
	}
	if err == nil && catalog != nil {
		err = a.writePlaylistFile(p, "catalog", catalog)
	}
	if err != nil {
		a.log.Printf("playlist %s: save: %v", id, err)
		return
	}
	now, ownSettings := a.nowMs(), 0
	for _, c := range parsed.Channels {
		if len(c.Headers) > 0 {
			ownSettings++
		}
	}
	if _, err := a.db.Exec(`UPDATE playlists SET channels = ?, skipped = ?, guide_channels = ?, guide_source = ?, error = ?, guide_error = ?, checked_at = ?, loaded_at = ?, own_settings = ?
		WHERE id = ? AND version = ?`, len(parsed.Channels), parsed.Skipped, covered, source, sourceErr, guideErr, now, now, ownSettings, id, p.version); err != nil {
		a.log.Printf("playlist %s: %v", id, err)
		return
	}
	a.health("playlist:"+id, sourceErr == "", 2, []string{p.userID}, "Part of the playlist "+p.label+" stopped loading. "+sourceErr, "The playlist "+p.label+" loads again.")
	if source != "" {
		a.health("guide:"+id, guideErr == "", 2, []string{p.userID}, "The guide of "+p.label+" has a problem: "+guideErr, "The guide of "+p.label+" works again.")
	}
	_ = a.reconcilePlaylist(p)
	if newChannels {
		a.signalPlaylist(p, topicChannels)
	}
	if newGuide {
		a.signalPlaylist(p, topicGuide)
	}
}

// playlistUsers lists who has the playlist: its owner and everyone it is shared with.
func (a *App) playlistUsers(p playlistRow) ([]string, error) {
	shared, err := a.queryStrings(`SELECT user_id FROM playlist_shares WHERE playlist_id = ?`, p.id)
	return append([]string{p.userID}, shared...), err
}

func (a *App) reconcilePlaylist(p playlistRow) error {
	ids, err := a.playlistUsers(p)
	if err != nil {
		a.log.Printf("playlist %s: users: %v", p.id, err)
		return err
	}
	return a.reconcileUsers(ids)
}

// ---- managing them (the owner) ---------------------------------------------------------------------

type playlistView struct {
	ID            string `json:"id"`
	Label         string `json:"label"`
	Address       string `json:"address"`     // of this server, as the apps reach it
	Source        string `json:"source"`      // host of the link, or "file"
	GuideLink     string `json:"guideLink"`   // host of the first of guides
	GuideSource   string `json:"guideSource"` // link | playlist | ""
	Order         int    `json:"order"`
	Channels      int    `json:"channels"`
	Skipped       int    `json:"skipped"`
	GuideChannels int    `json:"guideChannels"`
	Error         string `json:"error"`
	GuideError    string `json:"guideError"`
	Loading       bool   `json:"loading"`
	Removed       bool   `json:"removed"` // the user removed it in an app
	CheckedAt     int64  `json:"checkedAt"`
	LoadedAt      int64  `json:"loadedAt"`
	CreatedAt     int64  `json:"createdAt"`

	Extra      []sourceView `json:"extra"`  // more playlists under the same label
	Guides     []sourceView `json:"guides"` // the guide links entered, in the order they are used
	Shared     []string     `json:"shared"`
	CheckDaily bool         `json:"checkDaily"`
	HideDead   bool         `json:"hideDead"`
	HealthAt   int64        `json:"healthAt"`
	Dead       int          `json:"dead"`
	Blocked    int          `json:"blocked"`
	Checking   bool         `json:"checking"`

	OwnSettings int             `json:"ownSettings"`          // channels whose playlist names connection settings
	Connection  *connectionView `json:"connection,omitempty"` // only for devices with the secrets scope
}

// connectionView is the part of playlistConnection that is about the whole playlist.
type connectionView struct {
	UseOwn  bool    `json:"useOwn"` // use what the playlist itself names
	Headers headers `json:"headers"`
}

type sourceView struct {
	ID   string `json:"id"`
	Host string `json:"host"`
}

// secrets: whoever asks may see the channels' connection settings, as in the channel list for the apps.
func (a *App) playlistView(p playlistRow, loading map[string]bool, dismissed map[string]dismissalRow, secrets bool) playlistView {
	v := playlistView{
		ID: p.id, Label: p.label, Address: p.address, Source: "file", GuideSource: p.guideSource, Order: p.order,
		Channels: p.channels, Skipped: p.skipped, GuideChannels: p.guideChannels, Error: p.err, GuideError: p.guideErr,
		OwnSettings: p.ownSettings, Loading: loading[p.id], Extra: []sourceView{}, Guides: []sourceView{}, CheckedAt: p.checkedAt, LoadedAt: p.loadedAt, CreatedAt: p.createdAt,
	}
	if l, err := a.openLinks(p); err == nil {
		if l.URL != "" {
			v.Source = linkHost(l.URL)
		}
		for _, g := range l.Guides {
			v.Guides = append(v.Guides, sourceView{guideKey(g), linkHost(g)})
		}
		if len(v.Guides) > 0 {
			v.GuideLink = v.Guides[0].Host
		}
		for _, s := range l.Extra {
			v.Extra = append(v.Extra, sourceView{s.id(), s.host()})
		}
	}
	v.Shared, _ = a.queryStrings(`SELECT user_id FROM playlist_shares WHERE playlist_id = ?`, p.id)
	v.CheckDaily, v.HealthAt, v.HideDead = p.checkDaily, p.healthAt, p.openEdits().HideDead
	v.Checking = loading["check "+p.id]
	if secrets {
		c := a.openConnection(p)
		v.Connection = &connectionView{UseOwn: !c.IgnoreOwn, Headers: c.Headers}
		if c.Headers == nil {
			v.Connection.Headers = headers{} // {} instead of null
		}
	}
	for _, s := range p.openHealth() {
		switch s.state() {
		case "dead":
			v.Dead++
		case "blocked":
			v.Blocked++
		}
	}
	_, v.Removed = dismissed[recKey("servers", p.id)]
	return v
}

func (a *App) handleListPlaylists(w http.ResponseWriter, r *http.Request, p *principal) {
	loading := a.playlists.loading()
	list, err := a.loadPlaylists(`p.user_id = ?`, p.user.ID)
	if err != nil {
		writeInternal(w, a, "list playlists", err)
		return
	}
	dismissed, err := activeDismissals(a.db, p.user.ID)
	if err != nil {
		writeInternal(w, a, "list playlists", err)
		return
	}
	out := []playlistView{}
	for _, x := range list {
		out = append(out, a.playlistView(x, loading, dismissed, p.device.has("secrets")))
	}
	writeJSON(w, http.StatusOK, map[string]any{"playlists": out})
}

type playlistInput struct {
	Label   *string `json:"label"`
	URL     *string `json:"url"`
	Content *string `json:"content"`
	Guide   *string `json:"guide"`
	Address *string `json:"address"`
	Order   *int    `json:"order"`
	// One more playlist under the same label, or the id of one to take out.
	AddURL       string `json:"addUrl"`
	AddContent   string `json:"addContent"`
	RemoveSource string `json:"removeSource"`
	// One more guide link, the id of one to take out, and the ids in the order to use them.
	AddGuide    string   `json:"addGuide"`
	RemoveGuide string   `json:"removeGuide"`
	GuideOrder  []string `json:"guideOrder"`
	CheckDaily  *bool    `json:"checkDaily"`
	// Replaces what was entered for the whole playlist.
	Connection *connectionView `json:"connection"`
}

// playlistChange checks what every change needs: the scopes and the per-user budget.
func (a *App) playlistChange(w http.ResponseWriter, p *principal) bool {
	if !p.device.has("write") || !p.device.has("secrets") {
		writeErr(w, http.StatusForbidden, "scope_missing", "changing playlists needs the write and secrets scopes")
		return false
	}
	if ok, retry := a.playlistLimiter.allow(p.user.ID); !ok {
		writeRateLimited(w, retry)
		return false
	}
	return true
}

func cleanLink(s string) (string, bool) {
	s = strings.TrimSpace(s)
	return s, s == "" || (webURL(s) && len(s) <= 4096)
}

// apply validates the input into row, links and connection settings; the returned message is empty when it is fine.
func (in playlistInput) apply(row *playlistRow, l *playlistLinks, c *playlistConnection) string {
	if in.Label != nil {
		row.label = cleanText(*in.Label, 60)
	}
	if in.Connection != nil {
		h, msg := in.Connection.Headers.clean()
		if msg != "" {
			return msg
		}
		c.IgnoreOwn, c.Headers = !in.Connection.UseOwn, h
	}
	if row.label == "" {
		return "enter a label"
	}
	if in.URL != nil && *in.URL != "" {
		link, ok := cleanLink(*in.URL)
		if !ok || link == "" {
			return "enter the playlist's full link (https://…)"
		}
		l.URL, l.Content = link, ""
	}
	if in.Content != nil && *in.Content != "" {
		if _, err := parseM3U(strings.NewReader(*in.Content), ""); err != nil {
			return playlistError(err, "That file can't be read.")
		}
		l.URL, l.Content = "", *in.Content
	}
	if l.URL == "" && l.Content == "" {
		return "enter the playlist's link or choose a file"
	}
	extra := append([]playlistSource{}, l.Extra...)
	if in.RemoveSource != "" {
		kept := extra[:0]
		for _, s := range extra {
			if s.id() != in.RemoveSource {
				kept = append(kept, s)
			}
		}
		extra = kept
	}
	if in.AddURL != "" || in.AddContent != "" {
		link, ok := cleanLink(in.AddURL)
		if !ok {
			return "enter the playlist's full link (https://…)"
		}
		s := playlistSource{URL: link}
		if link == "" {
			if _, err := parseM3U(strings.NewReader(in.AddContent), ""); err != nil {
				return playlistError(err, "That file can't be read.")
			}
			s.Content = in.AddContent
		}
		if len(extra) >= 9 {
			return "at most 10 playlists under one label"
		}
		for _, x := range append(extra, playlistSource{URL: l.URL, Content: l.Content}) {
			if x == s {
				return "that playlist is already under this label"
			}
		}
		extra = append(extra, s)
	}
	l.Extra = extra
	if in.CheckDaily != nil {
		row.checkDaily = *in.CheckDaily
	}
	if in.Guide != nil {
		link, ok := cleanLink(*in.Guide)
		if !ok {
			return "enter the guide's full link (https://…), or leave it empty"
		}
		l.Guides = nil
		if link != "" {
			l.Guides = []string{link}
		}
	}
	if in.RemoveGuide != "" {
		l.Guides = slices.DeleteFunc(slices.Clone(l.Guides), func(g string) bool { return guideKey(g) == in.RemoveGuide })
	}
	if in.AddGuide != "" {
		link, ok := cleanLink(in.AddGuide)
		if !ok || link == "" {
			return "enter the guide's full link (https://…)"
		}
		if len(l.Guides) >= maxGuideLinks {
			return fmt.Sprintf("at most %d guide links", maxGuideLinks)
		}
		if containsString(l.Guides, link) {
			return "that guide link is already there"
		}
		l.Guides = append(slices.Clone(l.Guides), link)
	}
	if len(in.GuideOrder) > 0 {
		at := func(g string) int {
			if i := slices.Index(in.GuideOrder, guideKey(g)); i >= 0 {
				return i
			}
			return len(in.GuideOrder)
		}
		l.Guides = slices.Clone(l.Guides)
		slices.SortStableFunc(l.Guides, func(x, y string) int { return at(x) - at(y) })
	}
	if in.Address != nil {
		addr, ok := normalizeServerURL(*in.Address)
		if u, _ := url.Parse(addr); !ok || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
			return "enter the address your devices use for this server"
		}
		row.address = addr
	}
	if row.address == "" {
		return "enter the address your devices use for this server"
	}
	if in.Order != nil {
		row.order = *in.Order
	}
	return ""
}

func (a *App) handleCreatePlaylist(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.playlistChange(w, p) {
		return
	}
	var in playlistInput
	if !decodeJSON(w, r, maxPlaylistUpload, &in) {
		return
	}
	var n, last int
	if err := a.db.QueryRow(`SELECT COUNT(*), COALESCE(MAX(sort_order), 99) FROM playlists WHERE user_id = ?`, p.user.ID).Scan(&n, &last); err != nil {
		writeInternal(w, a, "create playlist", err)
		return
	}
	if n >= maxPlaylistsPerUser {
		writeErr(w, http.StatusConflict, "too_many", fmt.Sprintf("at most %d playlists per account", maxPlaylistsPerUser))
		return
	}
	// After the Dispatcharr servers, so a playlist doesn't take their place in the apps.
	row := playlistRow{id: newUUID(), userID: p.user.ID, order: last + 1}
	var links playlistLinks
	var conn playlistConnection
	if msg := in.apply(&row, &links, &conn); msg != "" {
		writeErr(w, http.StatusBadRequest, "invalid_playlist", msg)
		return
	}
	now := a.nowMs()
	if _, err := a.db.Exec(`INSERT INTO playlists(id, user_id, label, address, links, connection, secret, sort_order, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		row.id, row.userID, row.label, row.address, a.sealLinks(row.userID, row.id, links), a.sealConnection(row, conn),
		a.encrypt(row.userID, playlistAAD, row.id+"/secret", []byte(newToken())), row.order, now, now); err != nil {
		writeInternal(w, a, "create playlist", err)
		return
	}
	a.audit(p.user.ID, p.user.Username, p.device.ID, "playlist.create", row.label, p.ip)
	a.refreshPlaylist(row.id)
	a.writePlaylist(w, p, row.id)
}

func (a *App) writePlaylist(w http.ResponseWriter, p *principal, id string) {
	loading := a.playlists.loading()
	row, err := a.loadPlaylist(id)
	if err != nil {
		writeInternal(w, a, "playlist", err)
		return
	}
	dismissed, _ := activeDismissals(a.db, row.userID)
	writeJSON(w, http.StatusOK, a.playlistView(row, loading, dismissed, p.device.has("secrets")))
}

// ownPlaylist loads the playlist in the path if it belongs to the caller.
func (a *App) ownPlaylist(w http.ResponseWriter, r *http.Request, p *principal) (playlistRow, bool) {
	row, err := a.loadPlaylist(r.PathValue("id"))
	if errors.Is(err, errNotFound) || (err == nil && row.userID != p.user.ID) {
		writeErr(w, http.StatusNotFound, "not_found", "playlist not found")
		return row, false
	}
	if err != nil {
		writeInternal(w, a, "playlist", err)
		return row, false
	}
	return row, true
}

func (a *App) handlePatchPlaylist(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.playlistChange(w, p) {
		return
	}
	row, ok := a.ownPlaylist(w, r, p)
	if !ok {
		return
	}
	var in playlistInput
	if !decodeJSON(w, r, maxPlaylistUpload, &in) {
		return
	}
	links, err := a.openLinks(row)
	if err != nil && (in.URL == nil || *in.URL == "") && (in.Content == nil || *in.Content == "") {
		writeErr(w, http.StatusBadRequest, "invalid_playlist", "the saved link can't be read any more, enter it again")
		return
	}
	conn := a.openConnection(row)
	before, had := links, conn
	if msg := in.apply(&row, &links, &conn); msg != "" {
		writeErr(w, http.StatusBadRequest, "invalid_playlist", msg)
		return
	}
	bump := 0
	if mustJSON(links) != mustJSON(before) || mustJSON(conn.Headers) != mustJSON(had.Headers) {
		bump = 1
	}
	if _, err := a.db.Exec(`UPDATE playlists SET label = ?, address = ?, links = ?, connection = ?, sort_order = ?, check_daily = ?, version = version + ?, updated_at = ? WHERE id = ?`,
		row.label, row.address, a.sealLinks(row.userID, row.id, links), a.sealConnection(row, conn), row.order, row.checkDaily, bump, a.nowMs(), row.id); err != nil {
		writeInternal(w, a, "save playlist", err)
		return
	}
	// Saving also brings back a playlist the user removed in an app.
	if _, err := a.reconcileUserClearing(p.user.ID, []string{"servers|" + row.id}); err != nil {
		writeInternal(w, a, "save playlist", err)
		return
	}
	_ = a.reconcilePlaylist(row)
	a.audit(p.user.ID, p.user.Username, p.device.ID, "playlist.update", row.label, p.ip)
	if mustJSON(conn) != mustJSON(had) {
		a.signalPlaylist(row, topicChannels)
	}
	if bump > 0 {
		a.refreshPlaylist(row.id)
	}
	a.writePlaylist(w, p, row.id)
}

func (a *App) handleRefreshPlaylist(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.playlistChange(w, p) {
		return
	}
	row, ok := a.ownPlaylist(w, r, p)
	if !ok {
		return
	}
	a.refreshPlaylist(row.id)
	a.writePlaylist(w, p, row.id)
}

func (a *App) handleDeletePlaylist(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.playlistChange(w, p) {
		return
	}
	row, ok := a.ownPlaylist(w, r, p)
	if !ok {
		return
	}
	users, err := a.playlistUsers(row)
	if err != nil {
		writeInternal(w, a, "delete playlist", err)
		return
	}
	if _, err := a.db.Exec(`DELETE FROM playlists WHERE id = ?`, row.id); err != nil {
		writeInternal(w, a, "delete playlist", err)
		return
	}
	_, _ = a.db.Exec(`DELETE FROM signals WHERE topic IN (?, ?)`, topicChannels+row.id, topicGuide+row.id)
	a.removePlaylistFiles(row.id)
	if err := a.reconcileUsers(users); err != nil {
		writeInternal(w, a, "delete playlist", err)
		return
	}
	a.audit(p.user.ID, p.user.Username, p.device.ID, "playlist.delete", row.label, p.ip)
	w.WriteHeader(http.StatusNoContent)
}

// ---- what the apps read (Xtream Codes) -----------------------------------------------------------------

// playlistLogin checks the sign-in of an app request. It answers itself when that fails.
// The password alone decides (a 256-bit token), so renaming a user changes nothing.
func (a *App) playlistLogin(w http.ResponseWriter, r *http.Request, password string) (playlistRow, bool) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Referrer-Policy", "no-referrer")
	p, err := a.loadPlaylist(r.PathValue("id"))
	if err != nil && !errors.Is(err, errNotFound) {
		writeInternal(w, a, "playlist sign-in", err)
		return p, false
	}
	if err == nil && !p.disabled {
		if want, err := a.decrypt(p.userID, playlistAAD, p.id+"/secret", p.secret); err == nil && len(want) > 0 &&
			subtle.ConstantTimeCompare(want, []byte(password)) == 1 {
			return p, true
		}
		if a.sharedLogin(p, password) {
			return p, true
		}
	}
	writeJSON(w, http.StatusUnauthorized, map[string]any{"user_info": map[string]any{"auth": 0}})
	return p, false
}

func (a *App) playlistReady(w http.ResponseWriter, p playlistRow) ([]playlistChannel, bool) {
	list, err := a.playlistChannels(p)
	if err != nil {
		a.refreshPlaylist(p.id)
		w.Header().Set("Retry-After", "30")
		writeErr(w, http.StatusServiceUnavailable, "loading", "the playlist is still loading, try again in a moment")
		return nil, false
	}
	return list, true
}

func (p playlistRow) group(c playlistChannel) string {
	if c.Group == "" {
		return p.label
	}
	return c.Group
}

func groupID(name string) string { return strconv.FormatInt(stableID("group", name), 10) }

func (a *App) handlePlaylistAPI(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	p, ok := a.playlistLogin(w, r, q.Get("password"))
	if !ok {
		return
	}
	switch q.Get("action") {
	case "":
		now := a.now().UTC()
		writeJSON(w, http.StatusOK, map[string]any{
			"user_info":   map[string]any{"auth": 1, "status": "Active", "username": p.username, "message": p.label},
			"server_info": map[string]any{"timezone": "UTC", "timestamp_now": now.Unix(), "time_now": now.Format("2006-01-02 15:04:05")},
		})
	case "get_live_categories":
		list, ok := a.playlistReady(w, p)
		if !ok {
			return
		}
		out := []map[string]any{}
		_, groups := p.edited(list)
		for _, g := range groups {
			out = append(out, map[string]any{"category_id": groupID(g), "category_name": g, "parent_id": 0})
		}
		writeJSON(w, http.StatusOK, out)
	case "get_live_streams":
		list, ok := a.playlistReady(w, p)
		if !ok {
			return
		}
		out := []map[string]any{}
		health, facts := p.openHealth(), channelsByID(list) // from the source: a renamed channel stays HD
		list, _ = p.edited(list)
		list = a.openConnection(p).connect(list)
		for _, c := range list {
			gid := groupID(c.Group)
			if want := q.Get("category_id"); want != "" && want != gid {
				continue
			}
			kind := "live"
			if c.Radio {
				kind = "radio_streams"
			}
			row := map[string]any{
				"num": c.Num, "name": c.Name, "stream_type": kind, "stream_id": c.ID, "stream_icon": c.Logo,
				"epg_channel_id": c.Guide, "category_id": gid, "is_adult": 0, "tv_archive": 0, "tv_archive_duration": 0,
				// So the apps can play it while they can't reach this server; handlePlaylistLive gives the same.
				"direct_source": c.URL,
			}
			// To open that address with.
			if len(c.Headers) > 0 {
				row["sf_headers"] = c.Headers
			}
			// For the apps' channel filter; other players ignore them.
			src := facts[c.ID]
			if s := health[strconv.FormatInt(c.ID, 10)].state(); s != "" {
				row["sf_state"] = s
			}
			if s := src.country(); s != "" {
				row["sf_country"] = s
			}
			if l := src.languages(); len(l) > 0 {
				row["sf_languages"] = l
			}
			if s := src.quality(); s != "" {
				row["sf_quality"] = s
			}
			out = append(out, row)
		}
		sort.SliceStable(out, func(i, j int) bool { return out[i]["num"].(int) < out[j]["num"].(int) })
		writeCompressed(w, r, out)
	case "get_short_epg", "get_simple_data_table":
		writeJSON(w, http.StatusOK, map[string]any{"epg_listings": []any{}}) // everything is in xmltv.php
	case "get_vod_categories", "get_vod_streams", "get_series_categories", "get_series":
		writeJSON(w, http.StatusOK, []any{})
	default:
		writeErr(w, http.StatusNotFound, "not_found", "playlists only offer live channels")
	}
}

// writeCompressed is writeJSON for long lists, which often travel over a slow link.
func writeCompressed(w http.ResponseWriter, r *http.Request, v any) {
	if !strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		writeJSON(w, http.StatusOK, v)
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Content-Encoding", "gzip")
	w.Header().Add("Vary", "Accept-Encoding")
	gz := gzip.NewWriter(w)
	_ = json.NewEncoder(gz).Encode(v)
	_ = gz.Close()
}

func (a *App) handlePlaylistGuide(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	p, ok := a.playlistLogin(w, r, q.Get("password"))
	if !ok {
		return
	}
	data, err := a.readPlaylistFile(p, "guide")
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		writeInternal(w, a, "playlist guide", err)
		return
	}
	w.Header().Set("Content-Type", "application/xml; charset=utf-8")
	if len(data) == 0 {
		_, _ = io.WriteString(w, `<?xml version="1.0" encoding="UTF-8"?>`+"\n<tv></tv>\n")
		return
	}
	w.Header().Set("Vary", "Accept-Encoding")
	if strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		w.Header().Set("Content-Encoding", "gzip")
		w.Header().Set("Content-Length", strconv.Itoa(len(data)))
		_, _ = w.Write(data)
		return
	}
	zr, err := gzip.NewReader(bytes.NewReader(data))
	if err != nil {
		writeInternal(w, a, "playlist guide", err)
		return
	}
	_, _ = io.Copy(w, zr)
}

// handlePlaylistLive sends the device to the channel's own address.
func (a *App) handlePlaylistLive(w http.ResponseWriter, r *http.Request) {
	p, ok := a.playlistLogin(w, r, r.PathValue("password"))
	if !ok {
		return
	}
	name, _, _ := strings.Cut(r.PathValue("channel"), ".")
	id, err := strconv.ParseInt(name, 10, 64)
	list, ok := a.playlistReady(w, p)
	if !ok {
		return
	}
	for _, c := range list {
		if err == nil && c.ID == id {
			w.Header().Set("Location", c.URL)
			w.WriteHeader(http.StatusFound)
			return
		}
	}
	writeErr(w, http.StatusNotFound, "not_found", "that channel is no longer in the playlist")
}
