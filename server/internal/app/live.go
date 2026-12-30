package app

import (
	"database/sql"
	"strconv"
)

// Signals (PROTOCOL.md §2): what changed for a user apart from the synced records, such as a shared
// list or the channels inside a playlist. They travel in the answer of the long poll the apps
// already hold open, so an open app learns of a change at once and without another connection.

func migrateSignals(db *sql.DB) error {
	_, err := db.Exec(`CREATE TABLE IF NOT EXISTS signals (
 user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE, topic TEXT NOT NULL, rev INTEGER NOT NULL, PRIMARY KEY(user_id, topic))`)
	return err
}

const (
	topicLists      = "lists"
	topicRequests   = "requests"
	topicRecordings = "recordings"
	topicLimits     = "limits"
	topicChannels   = "channels:" // + playlist id
	topicGuide      = "guide:"    // + playlist id
)

// signal notes the change and wakes the apps of these users. Not to be called while rows are open.
func (a *App) signal(topic string, users ...string) {
	seen := map[string]bool{}
	for _, id := range users {
		if id == "" || seen[id] {
			continue
		}
		seen[id] = true
		if _, err := a.db.Exec(`INSERT INTO signals(user_id, topic, rev)
			SELECT id, ?2, COALESCE((SELECT MAX(rev) FROM signals WHERE user_id = ?1), 0) + 1 FROM users WHERE id = ?1
			ON CONFLICT(user_id, topic) DO UPDATE SET rev = excluded.rev`, id, topic); err != nil {
			a.log.Printf("signal %s: %v", topic, err)
			continue
		}
		a.hub.notify(id)
	}
}

// changedSince lists the topics that changed after seen, and the newest number. An app that is
// ahead of the server (a restored backup) is told about everything.
func (a *App) changedSince(userID string, seen int64) (int64, []string, error) {
	rows, err := a.db.Query(`SELECT topic, rev FROM signals WHERE user_id = ? ORDER BY rev`, userID)
	if err != nil {
		return 0, nil, err
	}
	defer rows.Close()
	var top int64
	all, topics := []string{}, []string{}
	for rows.Next() {
		var t string
		if err := rows.Scan(&t, &top); err != nil {
			return 0, nil, err
		}
		all = append(all, t)
		if top > seen {
			topics = append(topics, t)
		}
	}
	if seen > top {
		topics = all
	}
	return top, topics, rows.Err()
}

// parseSeen reads the seen parameter. ok is false for apps that don't ask for signals.
func parseSeen(s string) (seen int64, ok bool) {
	if s == "" {
		return 0, false
	}
	n, err := strconv.ParseInt(s, 10, 64)
	return n, err == nil
}

func (a *App) signalPlaylist(p playlistRow, topics ...string) {
	users, err := a.playlistUsers(p)
	if err != nil {
		a.log.Printf("playlist %s: users: %v", p.id, err)
		return
	}
	for _, t := range topics {
		a.signal(t+p.id, users...)
	}
}

// listViewers lists who sees a shared list.
func (a *App) listViewers(id string) []string {
	users, err := a.queryStrings(`SELECT owner_id FROM shared_lists WHERE id = ?1 UNION SELECT user_id FROM shared_list_members WHERE list_id = ?1`, id)
	if err != nil {
		a.log.Printf("list %s: users: %v", id, err)
	}
	return users
}
