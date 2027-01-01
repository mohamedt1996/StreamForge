package app

import (
	"context"
	"database/sql"
	"encoding/base64"
	"errors"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

// Recording a series (PROTOCOL.md §11): a rule names a programme on a channel, and the server plans
// every airing the guide shows, leaving out repeats of an episode it already has.

const (
	maxRecordRules = 100
	ruleAhead      = 7 * 24 * time.Hour
	ruleMoved      = 3 * time.Hour // an airing found this close to a planned one is the same, moved
)

func migrateSeries(db *sql.DB) error {
	for _, q := range []string{
		`CREATE TABLE IF NOT EXISTS record_rules (
 id TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, server_id TEXT NOT NULL, channel_id INTEGER NOT NULL,
 channel TEXT NOT NULL, title TEXT NOT NULL, keep INTEGER NOT NULL DEFAULT 0, error TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL)`,
		`CREATE TABLE IF NOT EXISTS record_seen (rule_id TEXT NOT NULL REFERENCES record_rules(id) ON DELETE CASCADE, key TEXT NOT NULL, PRIMARY KEY(rule_id, key))`,
	} {
		if _, err := db.Exec(q); err != nil {
			return err
		}
	}
	if err := addColumn(db, "recordings", "rule_id", "TEXT NOT NULL DEFAULT ''"); err != nil {
		return err
	}
	return addColumn(db, "recordings", "episode", "TEXT NOT NULL DEFAULT ''")
}

type recordRule struct {
	ID        string `json:"id"`
	ServerID  string `json:"serverId"`
	ChannelID int64  `json:"channelId"`
	Channel   string `json:"channel"`
	Title     string `json:"title"`
	Keep      int    `json:"keep"` // newest recordings to keep, 0 = all
	Error     string `json:"error"`
	Planned   int    `json:"planned"`

	userID string
}

func (a *App) loadRules(where string, args ...any) ([]recordRule, error) {
	rows, err := a.db.Query(`SELECT id, user_id, server_id, channel_id, channel, title, keep, error,
		(SELECT COUNT(*) FROM recordings r WHERE r.rule_id = record_rules.id AND r.status = 'scheduled') FROM record_rules WHERE `+where+` ORDER BY created_at`, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []recordRule{}
	for rows.Next() {
		var x recordRule
		if err := rows.Scan(&x.ID, &x.userID, &x.ServerID, &x.ChannelID, &x.Channel, &x.Title, &x.Keep, &x.Error, &x.Planned); err != nil {
			return nil, err
		}
		out = append(out, x)
	}
	return out, rows.Err()
}

// showName compares titles whatever marks the guide adds to new or live ones.
func showName(s string) string {
	s = guideName(s)
	for _, mark := range []string{"ᴺᵉʷ", "ᴸᶦᵛᵉ", "(new)", "[new]", "(live)", "[live]"} {
		s = strings.ReplaceAll(s, strings.ToLower(mark), "")
	}
	return strings.TrimSpace(strings.TrimPrefix(strings.Join(strings.Fields(s), " "), "new: "))
}

// sourceGuide lists what is on a channel from now on.
func (a *App) sourceGuide(ctx context.Context, s channelSource, channelID int64) ([]programme, error) {
	if s.api == nil {
		return a.playlistProgrammes(s, channelID), nil
	}
	var res struct {
		List []struct {
			Title string      `json:"title"`
			Start looseNumber `json:"start_timestamp"`
			Stop  looseNumber `json:"stop_timestamp"`
		} `json:"epg_listings"`
	}
	if err := a.sourceJSON(ctx, s, url.Values{"action": {"get_short_epg"}, "stream_id": {strconv.FormatInt(channelID, 10)}, "limit": {"500"}}, &res); err != nil {
		return nil, err
	}
	plain := func(s string) string {
		if b, err := base64.StdEncoding.DecodeString(s); err == nil {
			s = string(b)
		}
		return cleanText(s, 300)
	}
	out := []programme{}
	for _, e := range res.List {
		if int64(e.Stop)*1000 > a.nowMs() {
			out = append(out, programme{Title: plain(e.Title), Start: int64(e.Start) * 1000, Stop: int64(e.Stop) * 1000})
		}
	}
	return out, nil
}

func (a *App) checkRules(ctx context.Context) {
	rules, err := a.loadRules(`user_id IN (SELECT id FROM users WHERE disabled = 0)`)
	if err != nil {
		a.log.Printf("record rules: %v", err)
		return
	}
	for _, x := range rules {
		if ctx.Err() != nil {
			return
		}
		a.checkRule(ctx, x)
	}
}

// checkRule plans the airings the guide shows by now.
func (a *App) checkRule(ctx context.Context, x recordRule) {
	a.ruleMu.Lock()
	defer a.ruleMu.Unlock()
	u, err := a.getUser(x.userID)
	if err != nil {
		return
	}
	problem := ""
	var list []programme
	if !a.mayRecord(u) {
		problem = "the admin hasn't allowed recording for users"
	} else if s, err := a.userServer(x.userID, x.ServerID); err != nil {
		problem = "its source isn't there any more, or can't be recorded"
	} else if list, err = a.sourceGuide(ctx, s, x.ChannelID); err != nil {
		if ctx.Err() != nil {
			return
		}
		problem = "the guide couldn't be read"
	} else if len(list) == 0 {
		problem = "this channel has no guide at the moment"
	}
	if problem != x.Error {
		_, _ = a.db.Exec(`UPDATE record_rules SET error = ? WHERE id = ?`, problem, x.ID)
	}
	if problem != "" {
		return
	}
	planned, err := a.loadRecordings(`rule_id = ? AND status IN ('scheduled', 'recording')`, x.ID)
	if err != nil {
		a.log.Printf("record rule: %v", err)
		return
	}
	var open int
	if err := a.db.QueryRow(`SELECT COUNT(*) FROM recordings WHERE user_id = ? AND status IN ('scheduled', 'recording')`, x.userID).Scan(&open); err != nil {
		return
	}
	now, changed := a.now(), false
	for _, g := range list {
		if showName(g.Title) != showName(x.Title) || g.Start > now.Add(ruleAhead).UnixMilli() || g.Stop-g.Start > (recordMaxLength-time.Hour).Milliseconds() {
			continue
		}
		start, stop := max(g.Start-recordPadBefore.Milliseconds(), now.UnixMilli()), g.Stop+recordPadAfter.Milliseconds()
		if g.Start < now.Add(-5*time.Minute).UnixMilli() { // well under way: a later airing is whole
			continue
		}
		known := false
		for i := range planned {
			r := &planned[i]
			moved := r.guideStart() - g.Start
			if moved == 0 || (r.episode == g.Episode && max(moved, -moved) < ruleMoved.Milliseconds() && !airs(list, r.guideStart(), x.Title)) {
				known = true
				if r.Status == "scheduled" && (moved != 0 || r.StopAt != stop) {
					if _, err := a.db.Exec(`UPDATE recordings SET start_at = ?, stop_at = ? WHERE id = ? AND status = 'scheduled'`, start, stop, r.ID); err == nil {
						r.StartAt, r.StopAt, changed = start, stop, true
						_, _ = a.db.Exec(`INSERT OR IGNORE INTO record_seen(rule_id, key) VALUES (?, ?)`, x.ID, airingKey(g))
					}
				}
				break
			}
		}
		if known || open >= 100 {
			continue
		}
		// Seen before: this airing (also when it was cancelled), or this episode at another time.
		fresh := true
		for _, key := range []string{airingKey(g), episodeKey(g)} {
			var n int
			if key != "" && a.db.QueryRow(`SELECT COUNT(*) FROM record_seen WHERE rule_id = ? AND key = ?`, x.ID, key).Scan(&n) == nil && n > 0 {
				fresh = false
			}
		}
		if !fresh {
			continue
		}
		r := recording{ID: newID("rec_"), ServerID: x.ServerID, ChannelID: x.ChannelID, Channel: x.Channel, Title: g.Title, StartAt: start, StopAt: stop,
			Status: "scheduled", userID: x.userID, rule: x.ID, episode: g.Episode}
		if err := a.insertRecording(r); err != nil {
			a.log.Printf("record rule: %v", err)
			return
		}
		for _, key := range []string{airingKey(g), episodeKey(g)} {
			if key != "" {
				_, _ = a.db.Exec(`INSERT OR IGNORE INTO record_seen(rule_id, key) VALUES (?, ?)`, x.ID, key)
			}
		}
		planned, open, changed = append(planned, r), open+1, true
	}
	if changed {
		a.signal(topicRecordings, x.userID)
	}
}

// airs says whether the show is still on at that time.
func airs(list []programme, start int64, title string) bool {
	for _, g := range list {
		if g.Start == start && showName(g.Title) == showName(title) {
			return true
		}
	}
	return false
}

func airingKey(g programme) string { return "at " + strconv.FormatInt(g.Start, 10) }

func episodeKey(g programme) string {
	if g.Episode == "" {
		return ""
	}
	return "ep " + guideName(g.Episode)
}

// ruleRecorded runs when a recording of a rule ended: a failed one may be planned again at its
// next airing, and older ones make room.
func (a *App) ruleRecorded(r recording, ok bool) {
	if r.rule == "" {
		return
	}
	if !ok {
		_, _ = a.db.Exec(`DELETE FROM record_seen WHERE rule_id = ? AND key = ?`, r.rule, episodeKey(programme{Episode: r.episode}))
		return
	}
	rules, err := a.loadRules(`id = ?`, r.rule)
	if err != nil || len(rules) == 0 || rules[0].Keep == 0 {
		return
	}
	old, err := a.loadRecordings(`rule_id = ? AND status IN ('done', 'partial') ORDER BY start_at DESC LIMIT -1 OFFSET ?`, r.rule, rules[0].Keep)
	if err != nil {
		return
	}
	for _, x := range old {
		if _, err := a.db.Exec(`DELETE FROM recordings WHERE id = ?`, x.ID); err == nil {
			_ = os.Remove(a.recordFile(x.ID))
		}
	}
}

// ---- API ---------------------------------------------------------------------------------------------------

func (a *App) handleRules(w http.ResponseWriter, r *http.Request, p *principal) {
	list, err := a.loadRules(`user_id = ?`, p.user.ID)
	if err != nil {
		writeInternal(w, a, "record rules", err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"rules": list})
}

// handleSaveRule adds a rule, or changes how many recordings one keeps.
func (a *App) handleSaveRule(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.recordAccess(w, p) {
		return
	}
	var in recordRule
	if !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	in.ServerID, in.Title, in.Channel = strings.ToLower(in.ServerID), cleanText(in.Title, 300), cleanText(in.Channel, 200)
	if showName(in.Title) == "" || in.Keep < 0 || in.Keep > 1000 {
		writeErr(w, http.StatusBadRequest, "invalid_rule", "choose a programme, and how many recordings to keep")
		return
	}
	if _, _, _, err := a.channelURL(p.user.ID, in.ServerID, in.ChannelID); errors.Is(err, errNotFound) {
		writeErr(w, http.StatusNotFound, "not_found", "that source isn't on your account")
		return
	} else if err != nil {
		writeErr(w, http.StatusBadRequest, "cannot_record", err.Error())
		return
	}
	list, err := a.loadRules(`user_id = ?`, p.user.ID)
	if err != nil {
		writeInternal(w, a, "record rule", err)
		return
	}
	for _, x := range list {
		if x.ServerID == in.ServerID && x.ChannelID == in.ChannelID && showName(x.Title) == showName(in.Title) {
			in.ID = x.ID
		}
	}
	if in.ID != "" && len(list) > 0 {
		_, err = a.db.Exec(`UPDATE record_rules SET keep = ? WHERE id = ? AND user_id = ?`, in.Keep, in.ID, p.user.ID)
	}
	fresh := true
	for _, x := range list {
		fresh = fresh && x.ID != in.ID
	}
	if fresh {
		if len(list) >= maxRecordRules {
			writeErr(w, http.StatusConflict, "too_many", "100 series are already recorded")
			return
		}
		in.ID = newID("rule_")
		_, err = a.db.Exec(`INSERT INTO record_rules(id, user_id, server_id, channel_id, channel, title, keep, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
			in.ID, p.user.ID, in.ServerID, in.ChannelID, in.Channel, in.Title, in.Keep, a.nowMs())
	}
	if err != nil {
		writeInternal(w, a, "record rule", err)
		return
	}
	in.userID = p.user.ID
	a.checkRule(r.Context(), in)
	list, err = a.loadRules(`id = ? AND user_id = ?`, in.ID, p.user.ID)
	if err != nil || len(list) != 1 {
		writeInternal(w, a, "record rule", err)
		return
	}
	a.signal(topicRecordings, p.user.ID)
	writeJSON(w, http.StatusOK, list[0])
}

// handleDeleteRule stops recording a series: what is planned goes, what was recorded stays.
func (a *App) handleDeleteRule(w http.ResponseWriter, r *http.Request, p *principal) {
	if !p.device.has("write") {
		writeErr(w, http.StatusForbidden, "scope_missing", "this device does not have the write scope")
		return
	}
	a.ruleMu.Lock()
	defer a.ruleMu.Unlock()
	id := r.PathValue("id")
	res, err := a.db.Exec(`DELETE FROM record_rules WHERE id = ? AND user_id = ?`, id, p.user.ID)
	if err == nil {
		if n, _ := res.RowsAffected(); n == 0 {
			writeErr(w, http.StatusNotFound, "not_found", "that series isn't recorded")
			return
		}
		_, err = a.db.Exec(`DELETE FROM recordings WHERE rule_id = ? AND user_id = ? AND status = 'scheduled'`, id, p.user.ID)
	}
	if err != nil {
		writeInternal(w, a, "record rule", err)
		return
	}
	a.signal(topicRecordings, p.user.ID)
	w.WriteHeader(http.StatusNoContent)
}
