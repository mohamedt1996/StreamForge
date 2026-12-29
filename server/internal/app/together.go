package app

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
)

// Lists several users share, and requests an admin answers (PROTOCOL.md §13).

func migrateTogether(db *sql.DB) error {
	for _, q := range []string{
		`CREATE TABLE IF NOT EXISTS shared_lists (id TEXT PRIMARY KEY, name TEXT NOT NULL, owner_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, created_at INTEGER NOT NULL)`,
		`CREATE TABLE IF NOT EXISTS shared_list_members (list_id TEXT NOT NULL REFERENCES shared_lists(id) ON DELETE CASCADE, user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, PRIMARY KEY(list_id, user_id))`,
		`CREATE TABLE IF NOT EXISTS shared_list_items (list_id TEXT NOT NULL REFERENCES shared_lists(id) ON DELETE CASCADE, key TEXT NOT NULL, item TEXT NOT NULL, added_by TEXT NOT NULL, added_at INTEGER NOT NULL, PRIMARY KEY(list_id, key))`,
		`CREATE TABLE IF NOT EXISTS requests (id TEXT PRIMARY KEY, user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, key TEXT NOT NULL, item TEXT NOT NULL,
 note TEXT NOT NULL, status TEXT NOT NULL, answer TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL, decided_at INTEGER NOT NULL DEFAULT 0, UNIQUE(user_id, key))`,
	} {
		if _, err := db.Exec(q); err != nil {
			return err
		}
	}
	return nil
}

// titleRef is a film or series by its public ids; everyone plays it from their own sources.
type titleRef struct {
	Type   string `json:"type"` // movie or series
	Title  string `json:"title"`
	Year   int    `json:"year,omitempty"`
	ImdbID string `json:"imdbId,omitempty"`
	TmdbID int64  `json:"tmdbId,omitempty"`
}

func (t *titleRef) key() string {
	t.Title = cleanText(t.Title, 300)
	if (t.Type != "movie" && t.Type != "series") || t.Title == "" {
		return ""
	}
	if t.Year < 1800 || t.Year > 2200 {
		t.Year = 0
	}
	if len(t.ImdbID) > 2 && len(t.ImdbID) < 20 && strings.HasPrefix(t.ImdbID, "tt") && strings.Trim(t.ImdbID[2:], "0123456789") == "" {
		return t.Type + ":" + t.ImdbID
	}
	t.ImdbID = ""
	if t.TmdbID > 0 {
		return t.Type + ":tmdb:" + strconv.FormatInt(t.TmdbID, 10)
	}
	return ""
}

func (t titleRef) label() string {
	if t.Year > 0 {
		return t.Title + " (" + strconv.Itoa(t.Year) + ")"
	}
	return t.Title
}

func (a *App) canWrite(w http.ResponseWriter, p *principal) bool {
	if !p.device.has("write") {
		writeErr(w, http.StatusForbidden, "scope_missing", "this device does not have the write scope")
		return false
	}
	return true
}

type sharedItem struct {
	Key     string   `json:"key"`
	Item    titleRef `json:"item"`
	AddedBy string   `json:"addedBy"`
	AddedAt int64    `json:"addedAt"`
}

type sharedList struct {
	ID      string       `json:"id"`
	Name    string       `json:"name"`
	Owner   string       `json:"owner"`
	Mine    bool         `json:"mine"`
	Members []string     `json:"members"` // usernames, the owner included
	Items   []sharedItem `json:"items"`
}

func (a *App) userLists(userID, only string) ([]sharedList, error) {
	rows, err := a.db.Query(`SELECT l.id, l.name, u.username, l.owner_id = ?1 FROM shared_lists l JOIN users u ON u.id = l.owner_id
		WHERE (l.owner_id = ?1 OR EXISTS (SELECT 1 FROM shared_list_members m WHERE m.list_id = l.id AND m.user_id = ?1)) AND (?2 = '' OR l.id = ?2) ORDER BY l.created_at`, userID, only)
	if err != nil {
		return nil, err
	}
	out := []sharedList{}
	for rows.Next() {
		l := sharedList{Items: []sharedItem{}}
		if err := rows.Scan(&l.ID, &l.Name, &l.Owner, &l.Mine); err != nil {
			rows.Close()
			return nil, err
		}
		out = append(out, l)
	}
	rows.Close()
	for i := range out {
		l := &out[i]
		names, err := a.queryStrings(`SELECT u.username FROM shared_list_members m JOIN users u ON u.id = m.user_id WHERE m.list_id = ? ORDER BY u.username`, l.ID)
		if err != nil {
			return nil, err
		}
		l.Members = append([]string{l.Owner}, names...)
		rows, err := a.db.Query(`SELECT key, item, added_by, added_at FROM shared_list_items WHERE list_id = ? ORDER BY added_at DESC`, l.ID)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			var x sharedItem
			var item string
			if err := rows.Scan(&x.Key, &item, &x.AddedBy, &x.AddedAt); err != nil {
				rows.Close()
				return nil, err
			}
			if json.Unmarshal([]byte(item), &x.Item) == nil {
				l.Items = append(l.Items, x)
			}
		}
		rows.Close()
	}
	return out, nil
}

func (a *App) handleLists(w http.ResponseWriter, r *http.Request, p *principal) {
	l, err := a.userLists(p.user.ID, "")
	if err != nil {
		writeInternal(w, a, "lists", err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"lists": l})
}

func (a *App) writeList(w http.ResponseWriter, userID, id string) {
	l, err := a.userLists(userID, id)
	if err != nil {
		writeInternal(w, a, "list", err)
		return
	}
	if len(l) == 0 {
		writeErr(w, http.StatusNotFound, "not_found", "that list doesn't exist")
		return
	}
	writeJSON(w, http.StatusOK, l[0])
}

// handleSaveList creates a list (no id in the path) or changes one's name and members.
func (a *App) handleSaveList(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Name    string    `json:"name"`
		Members *[]string `json:"members"` // usernames
	}
	if !a.canWrite(w, p) || !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	id := r.PathValue("id")
	name := cleanText(in.Name, 60)
	if id != "" {
		l, err := a.userLists(p.user.ID, id)
		if err != nil {
			writeInternal(w, a, "list", err)
			return
		}
		if len(l) == 0 || !l[0].Mine {
			writeErr(w, http.StatusNotFound, "not_found", "only the person who made the list can change it")
			return
		}
		if name == "" {
			name = l[0].Name
		}
	}
	if name == "" {
		writeErr(w, http.StatusBadRequest, "invalid_name", "give the list a name")
		return
	}
	var members []string
	if in.Members != nil {
		key := "names|" + p.user.ID
		if blocked, retry := a.watchLimiter.blocked(key); blocked {
			writeRateLimited(w, retry)
			return
		}
		if len(*in.Members) > 50 {
			writeErr(w, http.StatusBadRequest, "too_many", "at most 50 people")
			return
		}
		for _, n := range *in.Members {
			n = strings.TrimSpace(n)
			u, _, err := a.userByName(n)
			if errors.Is(err, errNotFound) {
				a.watchLimiter.hit(key) // no guessing who has an account
				writeErr(w, http.StatusBadRequest, "unknown_user", "there is no user called "+cleanText(n, 64))
				return
			}
			if err != nil {
				writeInternal(w, a, "list", err)
				return
			}
			if u.ID != p.user.ID {
				members = append(members, u.ID)
			}
		}
	}
	before := a.listViewers(id)
	tx, err := a.db.Begin()
	if err != nil {
		writeInternal(w, a, "list", err)
		return
	}
	defer tx.Rollback()
	if id == "" {
		var n int
		if err = tx.QueryRow(`SELECT COUNT(*) FROM shared_lists WHERE owner_id = ?`, p.user.ID).Scan(&n); err == nil && n >= 50 {
			writeErr(w, http.StatusConflict, "too_many", "you already have 50 lists")
			return
		}
		id = newID("l_")
		if err == nil {
			_, err = tx.Exec(`INSERT INTO shared_lists(id, name, owner_id, created_at) VALUES (?, ?, ?, ?)`, id, name, p.user.ID, a.nowMs())
		}
	} else {
		_, err = tx.Exec(`UPDATE shared_lists SET name = ? WHERE id = ?`, name, id)
	}
	if err == nil && in.Members != nil {
		_, err = tx.Exec(`DELETE FROM shared_list_members WHERE list_id = ?`, id)
		for _, m := range members {
			if err == nil {
				_, err = tx.Exec(`INSERT OR IGNORE INTO shared_list_members(list_id, user_id) VALUES (?, ?)`, id, m)
			}
		}
	}
	if err == nil {
		err = tx.Commit()
	}
	if err != nil {
		writeInternal(w, a, "list", err)
		return
	}
	a.signal(topicLists, append(before, a.listViewers(id)...)...)
	a.writeList(w, p.user.ID, id)
}

// handleDeleteList deletes one's own list, or leaves someone else's.
func (a *App) handleDeleteList(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.canWrite(w, p) {
		return
	}
	id := r.PathValue("id")
	users := a.listViewers(id)
	_, err := a.db.Exec(`DELETE FROM shared_lists WHERE id = ? AND owner_id = ?`, id, p.user.ID)
	if err == nil {
		_, err = a.db.Exec(`DELETE FROM shared_list_members WHERE list_id = ? AND user_id = ?`, id, p.user.ID)
	}
	if err != nil {
		writeInternal(w, a, "list", err)
		return
	}
	if containsString(users, p.user.ID) {
		a.signal(topicLists, users...)
	}
	w.WriteHeader(http.StatusNoContent)
}

// handleListItem adds {"item"} to a list, or takes it out with {"item", "remove": true}.
func (a *App) handleListItem(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Item   titleRef `json:"item"`
		Remove bool     `json:"remove"`
	}
	if !a.canWrite(w, p) || !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	id := r.PathValue("id")
	l, err := a.userLists(p.user.ID, id)
	if err != nil {
		writeInternal(w, a, "list", err)
		return
	}
	if len(l) == 0 {
		writeErr(w, http.StatusNotFound, "not_found", "that list doesn't exist")
		return
	}
	key := in.Item.key()
	if key == "" {
		writeErr(w, http.StatusBadRequest, "invalid_item", "this title has no IMDb or TMDB match, so others couldn't find it")
		return
	}
	if in.Remove {
		_, err = a.db.Exec(`DELETE FROM shared_list_items WHERE list_id = ? AND key = ?`, id, key)
	} else if len(l[0].Items) >= 1000 {
		writeErr(w, http.StatusConflict, "too_many", "the list is full (1000 titles)")
		return
	} else {
		_, err = a.db.Exec(`INSERT OR IGNORE INTO shared_list_items(list_id, key, item, added_by, added_at) VALUES (?, ?, ?, ?, ?)`, id, key, mustJSON(in.Item), p.user.Username, a.nowMs())
	}
	if err != nil {
		writeInternal(w, a, "list", err)
		return
	}
	a.signal(topicLists, a.listViewers(id)...)
	a.writeList(w, p.user.ID, id)
}

// ---- requests ---------------------------------------------------------------------------------------------

type requestView struct {
	ID        string   `json:"id"`
	User      string   `json:"user"`
	Mine      bool     `json:"mine"`
	Item      titleRef `json:"item"`
	Note      string   `json:"note"`
	Status    string   `json:"status"` // open, approved, added, declined
	Answer    string   `json:"answer"`
	CreatedAt int64    `json:"createdAt"`
	DecidedAt int64    `json:"decidedAt"`

	userID string
}

func (a *App) loadRequests(viewer, where string, args ...any) ([]requestView, error) {
	rows, err := a.db.Query(`SELECT r.id, r.user_id, u.username, r.item, r.note, r.status, r.answer, r.created_at, r.decided_at FROM requests r JOIN users u ON u.id = r.user_id WHERE `+where+` ORDER BY r.status <> 'open', r.created_at DESC LIMIT 500`, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []requestView{}
	for rows.Next() {
		var v requestView
		var item string
		if err := rows.Scan(&v.ID, &v.userID, &v.User, &item, &v.Note, &v.Status, &v.Answer, &v.CreatedAt, &v.DecidedAt); err != nil {
			return nil, err
		}
		_ = json.Unmarshal([]byte(item), &v.Item)
		v.Mine = v.userID == viewer
		out = append(out, v)
	}
	return out, rows.Err()
}

func (a *App) handleRequests(w http.ResponseWriter, r *http.Request, p *principal) {
	where, args := `r.user_id = ?`, []any{p.user.ID}
	if p.user.Role == "admin" && r.URL.Query().Get("mine") == "" {
		where, args = `1 = 1`, nil
	}
	list, err := a.loadRequests(p.user.ID, where, args...)
	if err != nil {
		writeInternal(w, a, "requests", err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"requests": list})
}

func (a *App) handleCreateRequest(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Item titleRef `json:"item"`
		Note string   `json:"note"`
	}
	if !a.canWrite(w, p) || !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	key := in.Item.key()
	if key == "" {
		writeErr(w, http.StatusBadRequest, "invalid_item", "this title has no IMDb or TMDB match")
		return
	}
	var open int
	if err := a.db.QueryRow(`SELECT COUNT(*) FROM requests WHERE user_id = ? AND status = 'open'`, p.user.ID).Scan(&open); err != nil {
		writeInternal(w, a, "request", err)
		return
	}
	if open >= 50 {
		writeErr(w, http.StatusConflict, "too_many", "50 of your requests are still waiting")
		return
	}
	note := cleanText(in.Note, 300)
	// Asking again reopens a request that was declined.
	res, err := a.db.Exec(`INSERT INTO requests(id, user_id, key, item, note, status, created_at) VALUES (?, ?, ?, ?, ?, 'open', ?)
		ON CONFLICT(user_id, key) DO UPDATE SET status = 'open', note = excluded.note, answer = '', created_at = excluded.created_at, decided_at = 0 WHERE status = 'declined'`,
		newID("q_"), p.user.ID, key, mustJSON(in.Item), note, a.nowMs())
	if err != nil {
		writeInternal(w, a, "request", err)
		return
	}
	if n, _ := res.RowsAffected(); n > 0 {
		a.signal(topicRequests, append(a.adminIDs(), p.user.ID)...)
		text := p.user.Username + " asks for " + in.Item.label() + "."
		if note != "" {
			text += " " + note
		}
		for _, id := range a.adminIDs() {
			if id != p.user.ID {
				a.tell(id, "requests", "New request", text)
			}
		}
	}
	list, err := a.loadRequests(p.user.ID, `r.user_id = ? AND r.key = ?`, p.user.ID, key)
	if err != nil || len(list) != 1 {
		writeInternal(w, a, "request", err)
		return
	}
	writeJSON(w, http.StatusOK, list[0])
}

func (a *App) handleAnswerRequest(w http.ResponseWriter, r *http.Request, p *principal) {
	var in struct {
		Status string `json:"status"`
		Answer string `json:"answer"`
	}
	if !a.canWrite(w, p) || !decodeJSON(w, r, maxSmallBody, &in) {
		return
	}
	said := map[string]string{"approved": "was approved", "added": "is ready to watch", "declined": "was declined"}[in.Status]
	if said == "" {
		writeErr(w, http.StatusBadRequest, "invalid_status", "choose approved, added or declined")
		return
	}
	list, err := a.loadRequests(p.user.ID, `r.id = ?`, r.PathValue("id"))
	if err != nil {
		writeInternal(w, a, "request", err)
		return
	}
	if len(list) == 0 {
		writeErr(w, http.StatusNotFound, "not_found", "that request doesn't exist")
		return
	}
	q := list[0]
	answer := cleanText(in.Answer, 300)
	if _, err := a.db.Exec(`UPDATE requests SET status = ?, answer = ?, decided_at = ? WHERE id = ?`, in.Status, answer, a.nowMs(), q.ID); err != nil {
		writeInternal(w, a, "request", err)
		return
	}
	a.signal(topicRequests, append(a.adminIDs(), q.userID)...)
	if !q.Mine && in.Status != q.Status {
		text := "Your request for " + q.Item.label() + " " + said + "."
		if answer != "" {
			text += " " + answer
		}
		a.tell(q.userID, "requests", "Your request", text)
	}
	a.auditAdmin(p, "request."+in.Status, q.Item.label())
	list, err = a.loadRequests(p.user.ID, `r.id = ?`, q.ID)
	if err != nil || len(list) != 1 {
		writeInternal(w, a, "request", err)
		return
	}
	writeJSON(w, http.StatusOK, list[0])
}

func (a *App) handleDeleteRequest(w http.ResponseWriter, r *http.Request, p *principal) {
	if !a.canWrite(w, p) {
		return
	}
	who, _ := a.queryStrings(`SELECT user_id FROM requests WHERE id = ?`, r.PathValue("id"))
	if _, err := a.db.Exec(`DELETE FROM requests WHERE id = ? AND (user_id = ? OR ?)`, r.PathValue("id"), p.user.ID, p.user.Role == "admin"); err != nil {
		writeInternal(w, a, "request", err)
		return
	}
	a.signal(topicRequests, append(who, a.adminIDs()...)...)
	w.WriteHeader(http.StatusNoContent)
}

// handleSearchTitles finds films and series by name, for the web page.
func (a *App) handleSearchTitles(w http.ResponseWriter, r *http.Request, p *principal) {
	q := cleanText(r.URL.Query().Get("q"), 100)
	if q == "" {
		writeJSON(w, http.StatusOK, map[string]any{"titles": []titleRef{}})
		return
	}
	kinds := []string{"movie", "series"}
	found := make([][]titleRef, len(kinds))
	errs := make([]error, len(kinds))
	var wg sync.WaitGroup
	for i, kind := range kinds {
		wg.Add(1)
		go func() {
			defer wg.Done()
			found[i], errs[i] = a.searchTitles(r.Context(), kind, q)
		}()
	}
	wg.Wait()
	if errs[0] != nil && errs[1] != nil {
		writeErr(w, http.StatusBadGateway, "search_failed", "the film catalogue can't be reached")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"titles": append(append([]titleRef{}, found[0]...), found[1]...)})
}

func (a *App) searchTitles(ctx context.Context, kind, q string) ([]titleRef, error) {
	var res struct {
		Metas []struct {
			ID          string `json:"id"`
			Name        string `json:"name"`
			ReleaseInfo string `json:"releaseInfo"`
		} `json:"metas"`
	}
	if err := a.fetchJSON(ctx, a.notify.metaAPI+"/catalog/"+kind+"/top/search="+url.PathEscape(q)+".json", &res); err != nil {
		return nil, err
	}
	out := []titleRef{}
	for _, m := range res.Metas {
		t := titleRef{Type: kind, Title: m.Name, ImdbID: m.ID}
		if len(m.ReleaseInfo) >= 4 {
			t.Year, _ = strconv.Atoi(m.ReleaseInfo[:4])
		}
		if t.key() != "" && len(out) < 10 {
			out = append(out, t)
		}
	}
	return out, nil
}
