package app

import (
	"database/sql"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"time"
	_ "time/tzdata" // the container image has no time zones of its own
)

// What was watched and for how long, and limits per profile (PROTOCOL.md §12). The apps report
// about once a minute while something plays, live TV included, and stop when the answer says so.

func migrateWatchtime(db *sql.DB) error {
	for _, q := range []string{
		`CREATE TABLE IF NOT EXISTS watch_days (
 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, profile TEXT NOT NULL, day TEXT NOT NULL, seconds INTEGER NOT NULL, PRIMARY KEY(user_id, profile, day))`,
		`CREATE TABLE IF NOT EXISTS watch_log (
 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, profile TEXT NOT NULL, day TEXT NOT NULL, key TEXT NOT NULL,
 kind TEXT NOT NULL, title TEXT NOT NULL, detail TEXT NOT NULL, seconds INTEGER NOT NULL, last_at INTEGER NOT NULL, PRIMARY KEY(user_id, profile, day, key))`,
		`CREATE TABLE IF NOT EXISTS watch_limits (
 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, profile TEXT NOT NULL, config TEXT NOT NULL, PRIMARY KEY(user_id, profile))`,
	} {
		if _, err := db.Exec(q); err != nil {
			return err
		}
	}
	return nil
}

type watchLimits struct {
	Minutes  int    `json:"minutes"` // a day; 0 = no limit
	From     string `json:"from"`    // "07:00"; both empty = any time
	To       string `json:"to"`
	Zone     string `json:"zone"` // IANA name
	ExtraDay string `json:"extraDay,omitempty"`
	Extra    int    `json:"extra,omitempty"` // minutes more on that day
}

func (l watchLimits) zone() *time.Location {
	if z, err := time.LoadLocation(l.Zone); err == nil && l.Zone != "" {
		return z
	}
	return time.UTC
}

type watchAnswer struct {
	Allowed   bool   `json:"allowed"`
	Reason    string `json:"reason,omitempty"`    // "time" or "hours"
	Message   string `json:"message,omitempty"`   // to show
	Remaining *int64 `json:"remaining,omitempty"` // seconds left today
	Until     int64  `json:"until,omitempty"`     // end of the allowed hours, ms
	Day       string `json:"day"`
}

func (a *App) loadLimits(userID, profile string) (watchLimits, error) {
	var l watchLimits
	var s string
	err := a.db.QueryRow(`SELECT config FROM watch_limits WHERE user_id = ? AND profile = ?`, userID, profile).Scan(&s)
	if errors.Is(err, sql.ErrNoRows) {
		return l, nil
	}
	if err != nil {
		return l, err
	}
	return l, json.Unmarshal([]byte(s), &l)
}

func (l watchLimits) check(now time.Time, watched int64) watchAnswer {
	now = now.In(l.zone())
	out := watchAnswer{Allowed: true, Day: now.Format(time.DateOnly)}
	if l.From != "" && l.To != "" && l.From != l.To {
		clock := now.Format("15:04")
		inside := clock >= l.From && clock < l.To
		if l.From > l.To { // past midnight
			inside = clock >= l.From || clock < l.To
		}
		if !inside {
			out.Allowed, out.Reason, out.Message = false, "hours", "Watching is allowed from "+l.From+" to "+l.To+"."
			return out
		}
		end, _ := time.ParseInLocation("2006-01-02 15:04", out.Day+" "+l.To, now.Location())
		if !end.After(now) {
			end = end.AddDate(0, 0, 1)
		}
		out.Until = end.UnixMilli()
	}
	if l.Minutes > 0 {
		left := int64(l.Minutes) * 60
		if l.ExtraDay == out.Day {
			left += int64(l.Extra) * 60
		}
		left = max(0, left-watched)
		out.Remaining = &left
		if left == 0 {
			out.Allowed, out.Reason, out.Message = false, "time", "Today's watch time is used up."
		}
	}
	return out
}

func cleanProfile(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	if s == "" || len(s) > 64 {
		return "default"
	}
	return s
}

func (a *App) handlePlaying(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Profile string `json:"profile"`
		Seconds int64  `json:"seconds"` // since the last report; 0 only asks
		Zone    string `json:"zone"`
		Kind    string `json:"kind"` // movie, series, live, other
		Key     string `json:"key"`
		Title   string `json:"title"`
		Detail  string `json:"detail"` // e.g. "S1E2 · Name", or the programme on a channel
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	in.Profile = cleanProfile(in.Profile)
	l, err := a.loadLimits(p.user.ID, in.Profile)
	if err != nil {
		writeInternal(w, a, "limits", err)
		return
	}
	zone := l
	if zone.Zone == "" && len(in.Zone) < 64 {
		zone.Zone = in.Zone
	}
	now := a.now()
	day := now.In(zone.zone()).Format(time.DateOnly)
	secs := min(max(in.Seconds, 0), 600)
	if secs > 0 {
		if in.Kind != "movie" && in.Kind != "series" && in.Kind != "live" {
			in.Kind = "other"
		}
		title := cleanText(in.Title, 300)
		key := in.Key
		if key == "" || len(key) > 512 {
			key = in.Kind + ":" + title
		}
		tx, err := a.db.Begin()
		if err != nil {
			writeInternal(w, a, "watch time", err)
			return
		}
		defer tx.Rollback()
		_, err = tx.Exec(`INSERT INTO watch_days(user_id, profile, day, seconds) VALUES (?, ?, ?, ?) ON CONFLICT DO UPDATE SET seconds = seconds + excluded.seconds`, p.user.ID, in.Profile, day, secs)
		if err == nil {
			_, err = tx.Exec(`INSERT INTO watch_log(user_id, profile, day, key, kind, title, detail, seconds, last_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
				ON CONFLICT DO UPDATE SET seconds = seconds + excluded.seconds, last_at = excluded.last_at, title = excluded.title, detail = excluded.detail`,
				p.user.ID, in.Profile, day, key, in.Kind, title, cleanText(in.Detail, 300), secs, now.UnixMilli())
		}
		if err == nil {
			err = tx.Commit()
		}
		if err != nil {
			writeInternal(w, a, "watch time", err)
			return
		}
	}
	watched, err := a.watchedToday(p.user.ID, in.Profile, day)
	if err != nil {
		writeInternal(w, a, "watch time", err)
		return
	}
	writeJSON(w, http.StatusOK, zone.check(now, watched))
}

func (a *App) watchedToday(userID, profile, day string) (int64, error) {
	var n int64
	err := a.db.QueryRow(`SELECT COALESCE(SUM(seconds), 0) FROM watch_days WHERE user_id = ? AND profile = ? AND day = ?`, userID, profile, day).Scan(&n)
	return n, err
}

// historyUser: everyone sees their own history, an admin everyone's.
func (a *App) historyUser(w http.ResponseWriter, r *http.Request, p *principal) (string, bool) {
	id := r.URL.Query().Get("user")
	if id == "" || id == p.user.ID {
		return p.user.ID, true
	}
	if p.user.Role != "admin" {
		writeErr(w, http.StatusForbidden, "forbidden", "only an admin can see other users' history")
		return "", false
	}
	return id, true
}

func (a *App) handleHistory(w http.ResponseWriter, r *http.Request, p *principal) {
	user, ok := a.historyUser(w, r, p)
	if !ok {
		return
	}
	since := a.now().AddDate(0, 0, -30).Format(time.DateOnly)
	type day struct {
		Profile string `json:"profile"`
		Day     string `json:"day"`
		Seconds int64  `json:"seconds"`
	}
	type item struct {
		day
		Kind   string `json:"kind"`
		Title  string `json:"title"`
		Detail string `json:"detail"`
		LastAt int64  `json:"lastAt"`
	}
	type profile struct {
		ID     string      `json:"id"`
		Name   string      `json:"name"`
		Kids   bool        `json:"kids"`
		Today  int64       `json:"today"`
		Limits watchLimits `json:"limits"`
		Now    watchAnswer `json:"now"`
	}
	days, items := []day{}, []item{}
	profiles := []profile{{ID: "default", Name: "Main profile"}}
	err := func() error {
		rows, err := a.db.Query(`SELECT profile, day, seconds FROM watch_days WHERE user_id = ? AND day >= ? ORDER BY day`, user, since)
		if err != nil {
			return err
		}
		for rows.Next() {
			var d day
			if err := rows.Scan(&d.Profile, &d.Day, &d.Seconds); err != nil {
				rows.Close()
				return err
			}
			days = append(days, d)
		}
		rows.Close()
		rows, err = a.db.Query(`SELECT profile, day, seconds, kind, title, detail, last_at FROM watch_log WHERE user_id = ? AND day >= ? ORDER BY last_at DESC LIMIT 500`, user, since)
		if err != nil {
			return err
		}
		for rows.Next() {
			var x item
			if err := rows.Scan(&x.Profile, &x.Day, &x.Seconds, &x.Kind, &x.Title, &x.Detail, &x.LastAt); err != nil {
				rows.Close()
				return err
			}
			items = append(items, x)
		}
		rows.Close()
		rows, err = a.db.Query(`SELECT id, data FROM records WHERE user_id = ? AND collection = 'profiles' AND deleted = 0 ORDER BY stored_at`, user)
		if err != nil {
			return err
		}
		for rows.Next() {
			var id, data string
			if err := rows.Scan(&id, &data); err != nil {
				rows.Close()
				return err
			}
			var d struct {
				Name string
				Kids bool
			}
			_ = json.Unmarshal([]byte(data), &d)
			if id == "default" {
				profiles[0].Name, profiles[0].Kids = d.Name, d.Kids
			} else {
				profiles = append(profiles, profile{ID: id, Name: d.Name, Kids: d.Kids})
			}
		}
		rows.Close()
		for i := range profiles {
			x := &profiles[i]
			if x.Limits, err = a.loadLimits(user, x.ID); err != nil {
				return err
			}
			x.Now = x.Limits.check(a.now(), 0)
			if x.Today, err = a.watchedToday(user, x.ID, x.Now.Day); err != nil {
				return err
			}
			x.Now = x.Limits.check(a.now(), x.Today)
		}
		return nil
	}()
	if err != nil {
		writeInternal(w, a, "history", err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"days": days, "items": items, "profiles": profiles})
}

// handleClearHistory forgets the titles. Today's time stays, or clearing would lift a limit.
func (a *App) handleClearHistory(w http.ResponseWriter, r *http.Request, p *principal) {
	yesterday := a.now().AddDate(0, 0, -1).Format(time.DateOnly)
	_, err := a.db.Exec(`DELETE FROM watch_log WHERE user_id = ?`, p.user.ID)
	if err == nil {
		_, err = a.db.Exec(`DELETE FROM watch_days WHERE user_id = ? AND day < ?`, p.user.ID, yesterday)
	}
	if err != nil {
		writeInternal(w, a, "clear history", err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (a *App) handleSetLimits(w http.ResponseWriter, r *http.Request, p *principal) {
	user, ok := a.historyUser(w, r, p)
	if !ok {
		return
	}
	if !p.device.has("secrets") {
		writeErr(w, http.StatusForbidden, "scope_missing", "changing limits needs the secrets scope")
		return
	}
	var in struct {
		watchLimits
		AddToday int `json:"addToday"`
	}
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	if _, err := a.getUser(user); err != nil {
		writeErr(w, http.StatusNotFound, "not_found", "user not found")
		return
	}
	profile := cleanProfile(r.PathValue("profile"))
	l, err := a.loadLimits(user, profile)
	if err != nil {
		writeInternal(w, a, "limits", err)
		return
	}
	if in.AddToday > 0 {
		day := a.now().In(l.zone()).Format(time.DateOnly)
		if l.ExtraDay != day {
			l.ExtraDay, l.Extra = day, 0
		}
		l.Extra = min(l.Extra+in.AddToday, 1440)
	} else {
		in.ExtraDay, in.Extra = l.ExtraDay, l.Extra
		l = in.watchLimits
		okTime := func(s string) bool { _, err := time.Parse("15:04", s); return err == nil && len(s) == 5 }
		_, zerr := time.LoadLocation(l.Zone)
		if l.Minutes < 0 || l.Minutes > 1440 || (l.From == "") != (l.To == "") || (l.From != "" && (!okTime(l.From) || !okTime(l.To))) || l.Zone == "" || zerr != nil {
			writeErr(w, http.StatusBadRequest, "invalid_limits", "enter up to 1440 minutes, and both a start and an end time")
			return
		}
	}
	if _, err := a.db.Exec(`INSERT INTO watch_limits(user_id, profile, config) VALUES (?, ?, ?) ON CONFLICT DO UPDATE SET config = excluded.config`, user, profile, mustJSON(l)); err != nil {
		writeInternal(w, a, "limits", err)
		return
	}
	a.signal(topicLimits, user)
	a.audit(user, p.user.Username, p.device.ID, "limits", "changed watch time limits of a profile", p.ip)
	writeJSON(w, http.StatusOK, l)
}
