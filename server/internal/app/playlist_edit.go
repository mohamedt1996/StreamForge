package app

import (
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"path"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// The channel editor, the channel check and sharing of playlists (PROTOCOL.md §7).

func mustJSON(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}

// shownStates lists the channels the apps would see with these edits and check results, each with
// its result.
func shownStates(p playlistRow, edits, health string, list []playlistChannel) string {
	p.edits, p.health = edits, health
	h := p.openHealth()
	shown, _ := p.edited(list)
	out := make([]string, 0, len(shown))
	for _, c := range shown {
		id := strconv.FormatInt(c.ID, 10)
		out = append(out, id+h[id].state())
	}
	return strings.Join(out, ",")
}

func channelsByID(list []playlistChannel) map[int64]playlistChannel {
	out := make(map[int64]playlistChannel, len(list))
	for _, c := range list {
		out[c.ID] = c
	}
	return out
}

// merge adds another source's channels, keeping channel ids unique and as stable as they can be.
func (p *parsedPlaylist) merge(other parsedPlaylist, src string) {
	used := make(map[int64]bool, len(p.Channels))
	top := 0
	for _, c := range p.Channels {
		used[c.ID] = true
		top = max(top, c.Num)
	}
	for _, c := range other.Channels {
		id := c.ID
		for n := 0; used[c.ID]; n++ {
			c.ID = stableID(strconv.FormatInt(id, 10), src, strconv.Itoa(n))
		}
		used[c.ID] = true
		c.Num += top
		c.Src = src
		p.Channels = append(p.Channels, c)
	}
	p.Skipped += other.Skipped
	for _, g := range other.Guides {
		if !containsString(p.Guides, g) {
			if len(p.Guides) >= maxMergedGuides {
				continue
			}
			p.Guides = append(p.Guides, g)
		}
		if p.guideOf == nil {
			p.guideOf = map[string]map[string]bool{}
		}
		if p.guideOf[g] == nil {
			p.guideOf[g] = map[string]bool{}
		}
		p.guideOf[g][src] = true
	}
}

// ---- editor -----------------------------------------------------------------------------------

type channelEdit struct {
	Hide  bool   `json:"hide,omitempty"`
	Name  string `json:"name,omitempty"`
	Group string `json:"group,omitempty"` // moved to this group (its shown name)
	Num   int    `json:"num,omitempty"`
	Logo  string `json:"logo,omitempty"`
	Guide string `json:"guide,omitempty"` // "<guide>|<id>" (guideCatalog), "-" = none, "" = found by itself
	Shift int    `json:"shift,omitempty"` // minutes its guide is moved, on top of playlistEdits.Shift
	// Its connection settings. They travel with the edits but are kept in playlistConnection, encrypted.
	Headers headers `json:"headers,omitempty"`
}

type groupEdit struct {
	Hide bool   `json:"hide,omitempty"`
	Name string `json:"name,omitempty"`
}

// playlistEdits is what the owner changed, kept apart from the source so a refresh keeps it.
type playlistEdits struct {
	Channels map[string]channelEdit `json:"channels,omitempty"` // by channel id
	Groups   map[string]groupEdit   `json:"groups,omitempty"`   // by the source's group name
	Order    []string               `json:"order,omitempty"`    // shown group names, first ones first
	HideDead bool                   `json:"hideDead,omitempty"`
	Shift    int                    `json:"shift,omitempty"` // minutes the whole guide is moved
}

const maxGuideShift = 12 * 60

// guideEdits is the part of the edits the served guide depends on.
func (e playlistEdits) guideEdits() string {
	part := playlistEdits{Shift: e.Shift, Channels: map[string]channelEdit{}}
	for id, c := range e.Channels {
		if c.Guide != "" || c.Shift != 0 {
			part.Channels[id] = channelEdit{Guide: c.Guide, Shift: c.Shift}
		}
	}
	return mustJSON(part)
}

func (p playlistRow) openEdits() playlistEdits {
	var e playlistEdits
	_ = json.Unmarshal([]byte(p.edits), &e)
	return e
}

func (e playlistEdits) channel(c playlistChannel) channelEdit {
	return e.Channels[strconv.FormatInt(c.ID, 10)]
}

// shownGroup is the group a channel is listed under after edits.
func (p playlistRow) shownGroup(e playlistEdits, c playlistChannel) string {
	if g := e.channel(c).Group; g != "" {
		return g
	}
	g := p.group(c)
	if n := e.Groups[g].Name; n != "" {
		return n
	}
	return g
}

func (p playlistRow) hidden(e playlistEdits, h map[string]channelHealth, c playlistChannel) bool {
	x := e.channel(c)
	return x.Hide || (x.Group == "" && e.Groups[p.group(c)].Hide) || (e.HideDead && h[strconv.FormatInt(c.ID, 10)].state() == "dead")
}

// edited applies the owner's changes: the channels as the apps should list them, and the
// groups in order.
func (p playlistRow) edited(list []playlistChannel) ([]playlistChannel, []string) {
	e, h := p.openEdits(), p.openHealth()
	out := make([]playlistChannel, 0, len(list))
	present := map[string]bool{}
	var groups []string
	for _, c := range list {
		if p.hidden(e, h, c) {
			continue
		}
		c.Group = p.shownGroup(e, c)
		if x := e.channel(c); true {
			if x.Name != "" {
				c.Name = x.Name
			}
			if x.Num > 0 {
				c.Num = x.Num
			}
			if x.Logo != "" {
				c.Logo = x.Logo
			}
		}
		if !present[c.Group] {
			present[c.Group] = true
			groups = append(groups, c.Group)
		}
		out = append(out, c)
	}
	return out, orderGroups(groups, e.Order)
}

func orderGroups(groups, order []string) []string {
	rank := map[string]int{}
	for i, g := range order {
		rank[g] = i + 1
	}
	pos := func(g string) int {
		if r := rank[g]; r > 0 {
			return r
		}
		return len(order) + 1
	}
	sort.SliceStable(groups, func(i, j int) bool { return pos(groups[i]) < pos(groups[j]) })
	return groups
}

// sourceNames gives each playlist under a label its host as a name, by playlistChannel.Src. It is
// empty when there is only one.
func (a *App) sourceNames(p playlistRow) map[string]string {
	out := map[string]string{}
	l, err := a.openLinks(p)
	if err != nil || len(l.Extra) == 0 {
		return out
	}
	used := map[string]int{}
	for _, s := range l.sources() {
		name := s.host()
		if used[name]++; used[name] > 1 {
			name += " (" + strconv.Itoa(used[name]) + ")"
		}
		out[s.id()] = name
	}
	return out
}

func (a *App) handlePlaylistChannels(w http.ResponseWriter, r *http.Request, p *principal) {
	row, ok := a.ownPlaylist(w, r, p)
	if !ok {
		return
	}
	list, ok := a.playlistReady(w, row)
	if !ok {
		return
	}
	type channelView struct {
		ID       string `json:"id"`
		Num      int    `json:"num"`
		Name     string `json:"name"`
		Original string `json:"original"`
		Group    string `json:"group"`  // shown
		Source   string `json:"source"` // the group in the playlist
		Hidden   bool   `json:"hidden"`
		State    string `json:"state"` // "" | ok | failing | dead | blocked
		Guide    bool   `json:"guide"`
		Logo     string `json:"logo"`
		// The guide channel in use, and whether it was chosen by hand.
		GuideRef  string `json:"guideRef"`
		GuideName string `json:"guideName"`
		ByHand    bool   `json:"byHand"`
		// To filter by; "" and [] where the playlist doesn't say.
		Country   string   `json:"country"`
		Languages []string `json:"languages"`
		Quality   string   `json:"quality"`
		From      string   `json:"from"` // the playlist it is in, when there are several under this label
		// Connection settings it is opened with unless its edits say otherwise, for devices with the secrets scope.
		Headers headers `json:"headers,omitempty"`
	}
	secrets := p.device.has("secrets")
	from := a.sourceNames(row)
	e, h := row.openEdits(), row.openHealth()
	conn := a.openConnection(row)
	if secrets {
		for id, x := range conn.Channels {
			c := e.Channels[id]
			c.Headers = x
			if e.Channels == nil {
				e.Channels = map[string]channelEdit{}
			}
			e.Channels[id] = c
		}
	}
	conn.Channels = nil
	out := make([]channelView, 0, len(list))
	seen := map[string]bool{}
	var groups []string
	for _, c := range list {
		id := strconv.FormatInt(c.ID, 10)
		v := channelView{ID: id, Num: c.Num, Name: c.Name, Original: c.Name, Group: row.shownGroup(e, c), Source: row.group(c),
			Hidden: e.channel(c).Hide, State: h[id].state(), Guide: c.Guide != "",
			Logo: c.Logo, GuideRef: c.GuideRef, GuideName: c.GuideName, ByHand: e.channel(c).Guide != "",
			Country: c.country(), Languages: append([]string{}, c.languages()...), Quality: c.quality(), From: from[c.Src]}
		if secrets {
			v.Headers = conn.of(c)
		}
		if x := e.channel(c); x.Logo != "" {
			v.Logo = x.Logo
		}
		if x := e.channel(c); x.Name != "" {
			v.Name = x.Name
		}
		if x := e.channel(c); x.Num > 0 {
			v.Num = x.Num
		}
		if !seen[v.Group] {
			seen[v.Group] = true
			groups = append(groups, v.Group)
		}
		out = append(out, v)
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Num < out[j].Num })
	writeJSON(w, http.StatusOK, map[string]any{"channels": out, "groups": orderGroups(groups, e.Order), "edits": e, "canConnect": secrets})
}

// handleGuideChannels searches what the guides offer: ?q=<words>.
func (a *App) handleGuideChannels(w http.ResponseWriter, r *http.Request, p *principal) {
	row, ok := a.ownPlaylist(w, r, p)
	if !ok {
		return
	}
	type found struct {
		guideChannel
		Host string `json:"host"`
	}
	out := []found{}
	var c guideCatalog
	if b, err := a.readPlaylistFile(row, "catalog"); err == nil {
		_ = json.Unmarshal(b, &c)
	}
	words := strings.Fields(strings.ToLower(r.URL.Query().Get("q")))
	for _, x := range c.Channels {
		key, id, _ := strings.Cut(x.Ref, "|")
		text := strings.ToLower(x.Name + " " + id)
		if !slices.ContainsFunc(words, func(w string) bool { return !strings.Contains(text, w) }) {
			if out = append(out, found{x, c.Hosts[key]}); len(out) == 100 {
				break
			}
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"channels": out, "total": len(c.Channels)})
}

func (a *App) handlePlaylistEdits(w http.ResponseWriter, r *http.Request, p *principal) {
	if !p.device.has("write") {
		writeErr(w, http.StatusForbidden, "scope_missing", "this device does not have the write scope")
		return
	}
	row, ok := a.ownPlaylist(w, r, p)
	if !ok {
		return
	}
	var in playlistEdits
	if !decodeJSON(w, r, 4<<20, &in) {
		return
	}
	if len(in.Channels) > maxPlaylistChannels || len(in.Groups) > maxPlaylistChannels || len(in.Order) > maxPlaylistChannels {
		writeErr(w, http.StatusBadRequest, "invalid_edits", "too many changes")
		return
	}
	clean := playlistEdits{Channels: map[string]channelEdit{}, Groups: map[string]groupEdit{}, HideDead: in.HideDead, Shift: in.Shift}
	if in.Shift < -maxGuideShift || in.Shift > maxGuideShift {
		writeErr(w, http.StatusBadRequest, "invalid_edits", "a guide can be moved by up to 12 hours")
		return
	}
	conn := a.openConnection(row)
	secrets, entered := p.device.has("secrets"), map[string]headers{}
	for id, c := range in.Channels {
		if _, err := strconv.ParseInt(id, 10, 64); err != nil || c.Num < 0 || c.Num > 999999 {
			writeErr(w, http.StatusBadRequest, "invalid_edits", "channel numbers go from 1 to 999999")
			return
		}
		if c.Shift < -maxGuideShift || c.Shift > maxGuideShift {
			writeErr(w, http.StatusBadRequest, "invalid_edits", "a guide can be moved by up to 12 hours")
			return
		}
		if c.Logo != "" && (!webURL(c.Logo) || len(c.Logo) > 2048) {
			writeErr(w, http.StatusBadRequest, "invalid_edits", "enter the logo's full link (https://…)")
			return
		}
		if c.Guide != "" && c.Guide != "-" && (!strings.Contains(c.Guide, "|") || len(c.Guide) > 220) {
			writeErr(w, http.StatusBadRequest, "invalid_edits", "choose the guide from the list")
			return
		}
		c.Name, c.Group = cleanText(c.Name, 200), cleanText(c.Group, 100)
		h, msg := c.Headers.clean()
		if msg != "" {
			writeErr(w, http.StatusBadRequest, "invalid_edits", msg)
			return
		}
		if c.Headers = nil; h != nil {
			entered[id] = h
		}
		if mustJSON(c) != "{}" {
			clean.Channels[id] = c
		}
	}
	for g, x := range in.Groups {
		x.Name = cleanText(x.Name, 100)
		if x != (groupEdit{}) {
			clean.Groups[cleanText(g, 100)] = x
		}
	}
	for _, g := range in.Order {
		clean.Order = append(clean.Order, cleanText(g, 100))
	}
	if secrets { // others don't see them, so they can't mean to remove them
		conn.Channels = entered
	}
	if _, err := a.db.Exec(`UPDATE playlists SET edits = ?, connection = ?, updated_at = ? WHERE id = ?`, mustJSON(clean), a.sealConnection(row, conn), a.nowMs(), row.id); err != nil {
		writeInternal(w, a, "save channel edits", err)
		return
	}
	a.signalPlaylist(row, topicChannels)
	if clean.guideEdits() != row.openEdits().guideEdits() {
		a.refreshPlaylist(row.id) // the guide is put together again
	}
	a.audit(p.user.ID, p.user.Username, p.device.ID, "playlist.channels", row.label, p.ip)
	a.writePlaylist(w, p, row.id)
}

// ---- channel check ------------------------------------------------------------------------------

// channelHealth is the outcome of the last checks. A channel counts as dead after two failures in
// a row, so one hiccup doesn't hide it.
type channelHealth struct {
	Fails   int  `json:"f,omitempty"`
	Blocked bool `json:"b,omitempty"` // refused from where the server is; may work on the device
	OK      bool `json:"o,omitempty"`
}

func (h channelHealth) state() string {
	switch {
	case h.Blocked:
		return "blocked"
	case h.Fails >= 2:
		return "dead"
	case h.Fails == 1:
		return "failing"
	case h.OK:
		return "ok"
	}
	return ""
}

func (p playlistRow) openHealth() map[string]channelHealth {
	h := map[string]channelHealth{}
	_ = json.Unmarshal([]byte(p.health), &h)
	return h
}

const (
	probeTimeout = 12 * time.Second
	checkTimeout = 45 * time.Minute
)

// probeChannel opens a stream just long enough to see that something plays. known is false when
// the server can't tell (an address it must not fetch).
func (a *App) probeChannel(ctx context.Context, link, homeHost string, with headers) (h channelHealth, known bool) {
	ctx, cancel := context.WithTimeout(ctx, probeTimeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, link, nil)
	if err != nil {
		return channelHealth{Fails: 1}, true
	}
	req.Header.Set("User-Agent", "StreamForgeSync/"+a.cfg.Version)
	client := playlistClient(homeHost, with)
	defer client.CloseIdleConnections()
	res, err := client.Do(req)
	if errors.Is(err, errBlockedAddress) {
		return h, false
	}
	if err != nil {
		return channelHealth{Fails: 1}, true
	}
	defer res.Body.Close()
	switch res.StatusCode {
	case http.StatusUnauthorized, http.StatusForbidden, http.StatusUnavailableForLegalReasons, http.StatusTooManyRequests:
		return channelHealth{Blocked: true}, true
	}
	if res.StatusCode/100 != 2 {
		return channelHealth{Fails: 1}, true
	}
	head := make([]byte, 1024)
	n, _ := io.ReadAtLeast(res.Body, head, 7)
	head = bytes.TrimLeft(bytes.TrimPrefix(head[:n], []byte("\ufeff")), "\r\n\t ")
	playlist := false
	if u, err := url.Parse(link); err == nil {
		playlist = strings.EqualFold(path.Ext(u.Path), ".m3u8")
	}
	page := strings.HasPrefix(strings.ToLower(res.Header.Get("Content-Type")), "text/html")
	if len(head) == 0 || (playlist && !bytes.HasPrefix(head, []byte("#EXTM3U"))) || (page && !bytes.HasPrefix(head, []byte("#EXTM3U"))) {
		return channelHealth{Fails: 1}, true
	}
	return channelHealth{OK: true}, true
}

// checkPlaylist tests every channel in the background: one at a time per host, so a provider
// that allows a single connection isn't flooded.
func (a *App) checkPlaylist(id string) {
	j := a.playlists
	j.mu.Lock()
	defer j.mu.Unlock()
	if j.closed || j.checking[id] {
		return
	}
	j.checking[id] = true
	a.wg.Add(1)
	go func() {
		defer a.wg.Done()
		defer func() {
			j.mu.Lock()
			delete(j.checking, id)
			j.mu.Unlock()
		}()
		ctx, cancel := context.WithTimeout(j.ctx, checkTimeout)
		defer cancel()
		a.runCheck(ctx, id)
	}()
}

func (a *App) runCheck(ctx context.Context, id string) {
	p, err := a.loadPlaylist(id)
	if err != nil {
		return
	}
	list, err := a.playlistChannels(p)
	if err != nil {
		return
	}
	homes := map[string]bool{}
	if links, err := a.openLinks(p); err == nil && p.admin {
		for _, s := range links.sources() {
			homes[linkHost(s.URL)] = true
		}
	}
	list = a.openConnection(p).connect(list)
	before := p.openHealth()
	after := make(map[string]channelHealth, len(list))
	byHost := map[string][]playlistChannel{}
	var hosts []string
	for _, c := range list {
		h := linkHost(c.URL)
		if byHost[h] == nil {
			hosts = append(hosts, h)
		}
		byHost[h] = append(byHost[h], c)
		if x, ok := before[strconv.FormatInt(c.ID, 10)]; ok {
			after[strconv.FormatInt(c.ID, 10)] = x // kept if this run doesn't get to it
		}
	}
	var mu sync.Mutex
	var wg sync.WaitGroup
	slots := make(chan struct{}, 8)
	failed, tested := 0, 0
	for _, host := range hosts {
		slots <- struct{}{}
		wg.Add(1)
		go func() {
			defer wg.Done()
			defer func() { <-slots }()
			home := ""
			if homes[host] {
				home = host
			}
			for _, c := range byHost[host] {
				if ctx.Err() != nil {
					return
				}
				h, known := a.probeChannel(ctx, c.URL, home, c.Headers)
				if ctx.Err() != nil {
					return
				}
				key := strconv.FormatInt(c.ID, 10)
				mu.Lock()
				if known {
					tested++
					if h.Fails > 0 {
						failed++
						h.Fails = min(before[key].Fails+1, 9)
					}
					after[key] = h
				} else {
					delete(after, key)
				}
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	if a.playlists.ctx.Err() != nil {
		return
	}
	// Everything failing at once means the server's own connection is down, not the channels.
	if tested > 3 && failed == tested {
		after = before
	}
	if _, err := a.db.Exec(`UPDATE playlists SET health = ?, health_at = ? WHERE id = ?`, mustJSON(after), a.nowMs(), id); err != nil {
		a.log.Printf("playlist %s: save check: %v", id, err)
		return
	}
	// The check may take most of an hour: compare with the edits as they are now.
	if now, err := a.loadPlaylist(id); err == nil && shownStates(now, now.edits, p.health, list) != shownStates(now, now.edits, now.health, list) {
		a.signalPlaylist(now, topicChannels)
	}
}

func (a *App) handleCheckPlaylist(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.playlistChange(w, p) {
		return
	}
	row, ok := a.ownPlaylist(w, r, p)
	if !ok {
		return
	}
	a.checkPlaylist(row.id)
	a.writePlaylist(w, p, row.id)
}

// ---- sharing ------------------------------------------------------------------------------------

// sharedLogin checks the sign-in of someone the playlist is shared with. Everyone has their
// own, so taking it back from one person leaves the others alone.
func (a *App) sharedLogin(p playlistRow, password string) bool {
	rows, err := a.db.Query(`SELECT s.user_id, s.secret FROM playlist_shares s JOIN users u ON u.id = s.user_id WHERE s.playlist_id = ? AND u.disabled = 0`, p.id)
	if err != nil {
		return false
	}
	defer rows.Close()
	ok := false
	for rows.Next() {
		var uid, secret string
		if rows.Scan(&uid, &secret) != nil {
			return false
		}
		want, err := a.decrypt(uid, playlistAAD, p.id+"/secret", secret)
		ok = (err == nil && subtle.ConstantTimeCompare(want, []byte(password)) == 1) || ok
	}
	return ok
}

func (a *App) handleSharePlaylist(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.playlistChange(w, p) {
		return
	}
	row, ok := a.ownPlaylist(w, r, p)
	if !ok {
		return
	}
	var in struct {
		Users []string `json:"users"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	want := map[string]bool{}
	for _, id := range in.Users {
		if _, err := a.getUser(id); err != nil {
			writeErr(w, http.StatusBadRequest, "invalid_user", "user not found")
			return
		}
		if id != row.userID {
			want[id] = true
		}
	}
	had, err := a.queryStrings(`SELECT user_id FROM playlist_shares WHERE playlist_id = ?`, row.id)
	if err != nil {
		writeInternal(w, a, "share playlist", err)
		return
	}
	touched := []string{}
	for _, id := range had {
		if want[id] {
			delete(want, id)
			continue
		}
		if _, err := a.db.Exec(`DELETE FROM playlist_shares WHERE playlist_id = ? AND user_id = ?`, row.id, id); err != nil {
			writeInternal(w, a, "share playlist", err)
			return
		}
		touched = append(touched, id)
	}
	for id := range want {
		if _, err := a.db.Exec(`INSERT INTO playlist_shares(playlist_id, user_id, secret) VALUES (?, ?, ?)`, row.id, id,
			a.encrypt(id, playlistAAD, row.id+"/secret", []byte(newToken()))); err != nil {
			writeInternal(w, a, "share playlist", err)
			return
		}
		touched = append(touched, id)
	}
	if err := a.reconcileUsers(touched); err != nil {
		writeInternal(w, a, "share playlist", err)
		return
	}
	a.auditAdmin(p, "playlist.share", row.label)
	a.writePlaylist(w, p, row.id)
}
