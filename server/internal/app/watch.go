package app

import (
	"net/http"
	"slices"
	"strings"
	"sync"
	"time"
)

// Watch together (PROTOCOL.md §6). A room holds what is playing and where; each member plays
// their own source and follows. Rooms live in memory only: a restart simply ends them.

const (
	watchRoomTTL     = 15 * time.Minute // without anyone in it
	watchMemberTTL   = 90 * time.Second // without a request; polls are at most maxWaitSeconds apart
	maxWatchRooms    = 500
	maxWatchMembers  = 20
	maxWatchPosition = 48 * 60 * 60 * 1000
)

// watchItem says what is playing, by public ids only: never a stream address.
type watchItem struct {
	Type         string `json:"type"` // movie | series
	Title        string `json:"title"`
	Year         int    `json:"year,omitempty"`
	ImdbID       string `json:"imdbId,omitempty"`
	TmdbID       int    `json:"tmdbId,omitempty"`
	Season       *int   `json:"season,omitempty"`
	Episode      *int   `json:"episode,omitempty"`
	EpisodeTitle string `json:"episodeTitle,omitempty"`
}

func (i *watchItem) clean() string {
	i.Title, i.EpisodeTitle = cleanText(i.Title, 200), cleanText(i.EpisodeTitle, 200)
	switch {
	case i.Type != "movie" && i.Type != "series":
		return "item.type must be movie or series"
	case i.Title == "":
		return "item.title is required"
	case i.ImdbID != "" && !validImdbID(i.ImdbID), i.TmdbID < 0:
		return "invalid item id"
	case i.ImdbID == "" && i.TmdbID == 0:
		return "item needs an imdbId or tmdbId"
	case i.Type == "series" && (i.Season == nil || i.Episode == nil || *i.Season < 0 || *i.Episode < 0):
		return "a series needs a season and an episode"
	}
	if i.Type == "movie" {
		i.Season, i.Episode, i.EpisodeTitle = nil, nil, ""
	}
	return ""
}

func validImdbID(s string) bool {
	return len(s) > 2 && len(s) <= 16 && strings.HasPrefix(s, "tt") && strings.Trim(s[2:], "0123456789") == ""
}

type watchMember struct {
	deviceID, name string
	seen           time.Time
}

type watchRoom struct {
	code      string
	rev       int64 // any change, members included
	stateRev  int64 // item, position or pause changed
	item      watchItem
	position  int64 // ms, at the time of `changed`
	paused    bool
	changed   time.Time
	changedBy string
	device    string // that made the last change
	members   []*watchMember
	emptyFrom time.Time
	wake      chan struct{}
}

func (r *watchRoom) bump() {
	r.rev++
	close(r.wake)
	r.wake = make(chan struct{})
}

func (r *watchRoom) member(p *principal) *watchMember {
	for _, m := range r.members {
		if m.deviceID == p.device.ID {
			return m
		}
	}
	return nil
}

// prune drops members that went quiet.
func (r *watchRoom) prune(now time.Time) {
	r.removeWhere(now, func(m *watchMember) bool { return now.Sub(m.seen) > watchMemberTTL })
}

type watchStore struct {
	mu    sync.Mutex
	rooms map[string]*watchRoom
}

func newWatchStore() *watchStore { return &watchStore{rooms: map[string]*watchRoom{}} }

func (s *watchStore) cleanupLocked(now time.Time) {
	for code, r := range s.rooms {
		r.prune(now)
		if len(r.members) == 0 && now.Sub(r.emptyFrom) > watchRoomTTL {
			delete(s.rooms, code)
			r.bump()
		}
	}
}

func (s *watchStore) cleanup(now time.Time) {
	s.mu.Lock()
	s.cleanupLocked(now)
	s.mu.Unlock()
}

func (r *watchRoom) removeWhere(now time.Time, match func(*watchMember) bool) {
	before := len(r.members)
	r.members = slices.DeleteFunc(r.members, match)
	if len(r.members) != before {
		if len(r.members) == 0 {
			r.emptyFrom = now
		}
		r.bump()
	}
}

type watchMemberView struct {
	Name string `json:"name"`
	You  bool   `json:"you,omitempty"`
}

type watchView struct {
	Code       string            `json:"code"`
	Rev        int64             `json:"rev"`
	StateRev   int64             `json:"stateRev"`
	Item       watchItem         `json:"item"`
	PositionMs int64             `json:"positionMs"` // now, not when it was reported
	Paused     bool              `json:"paused"`
	By         string            `json:"by"`
	ByYou      bool              `json:"byYou,omitempty"`
	Members    []watchMemberView `json:"members"`
}

func (r *watchRoom) view(p *principal, now time.Time) watchView {
	pos := r.position
	if !r.paused {
		pos += now.Sub(r.changed).Milliseconds()
	}
	v := watchView{Code: r.code, Rev: r.rev, StateRev: r.stateRev, Item: r.item, PositionMs: pos, Paused: r.paused,
		By: r.changedBy, ByYou: r.device == p.device.ID, Members: []watchMemberView{}}
	for _, m := range r.members {
		v.Members = append(v.Members, watchMemberView{Name: m.name, You: m.deviceID == p.device.ID})
	}
	return v
}

type watchState struct {
	Item       *watchItem `json:"item"`
	PositionMs int64      `json:"positionMs"`
	Paused     bool       `json:"paused"`
}

func (r *watchRoom) apply(st watchState, p *principal, now time.Time) {
	if st.Item != nil {
		r.item = *st.Item
	}
	r.position, r.paused, r.changed = st.PositionMs, st.Paused, now
	r.changedBy, r.device = p.user.Username, p.device.ID
	r.stateRev++
	r.bump()
}

func readWatchState(w http.ResponseWriter, r *http.Request, needItem bool) (watchState, bool) {
	var st watchState
	if !decodeJSON(w, r, maxSmallBody, &st) {
		return st, false
	}
	msg := ""
	switch {
	case st.PositionMs < 0 || st.PositionMs > maxWatchPosition:
		msg = "positionMs is out of range"
	case st.Item == nil && needItem:
		msg = "item is required"
	case st.Item != nil:
		msg = st.Item.clean()
	}
	if msg != "" {
		writeErr(w, http.StatusBadRequest, "bad_request", msg)
		return st, false
	}
	return st, true
}

func (a *App) handleWatchCreate(w http.ResponseWriter, r *http.Request, p *principal) {
	st, ok := readWatchState(w, r, true)
	if !ok {
		return
	}
	s, now := a.watch, a.now()
	s.mu.Lock()
	defer s.mu.Unlock()
	s.cleanupLocked(now)
	// One room per device: starting another leaves the first.
	for _, old := range s.rooms {
		old.removeWhere(now, func(m *watchMember) bool { return m.deviceID == p.device.ID })
	}
	if len(s.rooms) >= maxWatchRooms {
		writeErr(w, http.StatusServiceUnavailable, "too_many_rooms", "too many rooms are open, try again later")
		return
	}
	code := newPairCode()
	for s.rooms[code] != nil {
		code = newPairCode()
	}
	room := &watchRoom{code: code, wake: make(chan struct{})}
	room.members = []*watchMember{{deviceID: p.device.ID, name: p.user.Username, seen: now}}
	room.apply(st, p, now)
	s.rooms[code] = room
	writeJSON(w, http.StatusCreated, room.view(p, now))
}

// enterLocked finds the room and makes the caller a member; it writes the error itself.
func (a *App) enterLocked(w http.ResponseWriter, code string, p *principal, now time.Time) *watchRoom {
	room := a.watch.rooms[code]
	if room == nil {
		writeErr(w, http.StatusNotFound, "not_found", "that code is wrong or everyone has left")
		return nil
	}
	room.prune(now)
	if m := room.member(p); m != nil {
		m.seen = now
		return room
	}
	if len(room.members) >= maxWatchMembers {
		writeErr(w, http.StatusConflict, "room_full", "that room is full")
		return nil
	}
	room.members = append(room.members, &watchMember{deviceID: p.device.ID, name: p.user.Username, seen: now})
	room.bump()
	return room
}

// watchCode reads the code from the path. Wrong guesses are limited per user.
func (a *App) watchCode(w http.ResponseWriter, r *http.Request, p *principal) (string, bool) {
	if blocked, retry := a.watchLimiter.blocked(p.user.ID); blocked {
		writeRateLimited(w, retry)
		return "", false
	}
	code, ok := normalizePairCode(r.PathValue("code"))
	if ok {
		a.watch.mu.Lock()
		ok = a.watch.rooms[code] != nil
		a.watch.mu.Unlock()
	}
	if !ok {
		a.watchLimiter.hit(p.user.ID)
		writeErr(w, http.StatusNotFound, "not_found", "that code is wrong or everyone has left")
	}
	return code, ok
}

// handleWatchGet joins the room if needed and returns it; with wait it answers once rev moves past `rev`.
func (a *App) handleWatchGet(w http.ResponseWriter, r *http.Request, p *principal) {
	q := r.URL.Query()
	rev, err := parseIntParam(q.Get("rev"), 0)
	wait, err2 := parseIntParam(q.Get("wait"), 0)
	if err != nil || err2 != nil || wait < 0 {
		writeErr(w, http.StatusBadRequest, "bad_request", "rev and wait must be integers")
		return
	}
	code, ok := a.watchCode(w, r, p)
	if !ok {
		return
	}
	timer := time.NewTimer(time.Duration(min(wait, maxWaitSeconds)) * time.Second)
	defer timer.Stop()
	for done := wait == 0; ; {
		now := a.now()
		a.watch.mu.Lock()
		room := a.enterLocked(w, code, p, now)
		if room == nil {
			a.watch.mu.Unlock()
			return
		}
		view, wake := room.view(p, now), room.wake
		a.watch.mu.Unlock()
		if done || view.Rev != rev {
			writeJSON(w, http.StatusOK, view)
			return
		}
		select {
		case <-r.Context().Done():
			return
		case <-a.stop:
			done = true
		case <-timer.C:
			done = true
		case <-wake:
			// The device may have been revoked while we were waiting.
			if _, err := a.lookupToken(p.tokenHash); err != nil {
				writeErr(w, http.StatusUnauthorized, "unauthorized", "missing, invalid or revoked token")
				return
			}
		}
	}
}

func (a *App) handleWatchUpdate(w http.ResponseWriter, r *http.Request, p *principal) {
	st, ok := readWatchState(w, r, false)
	if !ok {
		return
	}
	code, ok := a.watchCode(w, r, p)
	if !ok {
		return
	}
	now := a.now()
	a.watch.mu.Lock()
	defer a.watch.mu.Unlock()
	if room := a.enterLocked(w, code, p, now); room != nil {
		room.apply(st, p, now)
		writeJSON(w, http.StatusOK, room.view(p, now))
	}
}

func (a *App) handleWatchLeave(w http.ResponseWriter, r *http.Request, p *principal) {
	if code, ok := normalizePairCode(r.PathValue("code")); ok {
		now := a.now()
		a.watch.mu.Lock()
		if room := a.watch.rooms[code]; room != nil {
			room.removeWhere(now, func(m *watchMember) bool { return m.deviceID == p.device.ID })
		}
		a.watch.mu.Unlock()
	}
	w.WriteHeader(http.StatusNoContent)
}
