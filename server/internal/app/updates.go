package app

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"
)

const releasesAPI = "https://api.github.com/repos/mohamedt1996/StreamForge"

type updateInfo struct {
	Version   string   `json:"version"` // newest release
	URL       string   `json:"url"`
	Changes   []string `json:"changes"`
	CheckedAt int64    `json:"checkedAt"`
}

// newerVersion compares "0.1.57" style versions; anything else (dev builds) is never outdated.
func newerVersion(latest, current string) bool {
	parse := func(s string) (out []int) {
		for _, p := range strings.Split(strings.TrimPrefix(s, "v"), ".") {
			n, err := strconv.Atoi(p)
			if err != nil {
				return nil
			}
			out = append(out, n)
		}
		return out
	}
	a, b := parse(latest), parse(current)
	if len(a) != 3 || len(b) != 3 {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return a[i] > b[i]
		}
	}
	return false
}

func (a *App) fetchJSON(ctx context.Context, url string, out any) error {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, "GET", url, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "application/json")
	res, err := a.httpClient.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("status %d", res.StatusCode)
	}
	return json.NewDecoder(io.LimitReader(res.Body, 16<<20)).Decode(out)
}

func (a *App) checkUpdate(ctx context.Context) {
	var rel struct {
		Tag string `json:"tag_name"`
		URL string `json:"html_url"`
	}
	if err := a.fetchJSON(ctx, a.releases+"/releases/latest", &rel); err != nil {
		a.log.Printf("update check: %v", err)
		return
	}
	info := updateInfo{Version: strings.TrimPrefix(rel.Tag, "v"), URL: rel.URL, Changes: []string{}, CheckedAt: a.nowMs()}
	if newerVersion(info.Version, a.cfg.Version) {
		var cmp struct {
			Commits []struct {
				Commit struct {
					Message string `json:"message"`
				} `json:"commit"`
			} `json:"commits"`
		}
		if err := a.fetchJSON(ctx, a.releases+"/compare/v"+strings.TrimPrefix(a.cfg.Version, "v")+"..."+rel.Tag, &cmp); err == nil {
			for i := len(cmp.Commits) - 1; i >= 0 && len(info.Changes) < 30; i-- {
				line, _, _ := strings.Cut(cmp.Commits[i].Commit.Message, "\n")
				if line = cleanText(line, 200); line != "" && !strings.HasPrefix(line, "Merge ") {
					info.Changes = append(info.Changes, line)
				}
			}
		}
		if a.metaGet("update_told") != info.Version {
			a.tellAdmins("problems", a.cfg.Name, "Version "+info.Version+" of the StreamForge server is out; you have "+a.cfg.Version+".")
			_ = a.metaSet("update_told", info.Version)
		}
	}
	a.updateMu.Lock()
	a.update = info
	a.updateMu.Unlock()
}

func (a *App) handleUpdate(w http.ResponseWriter, r *http.Request, p *principal) {
	a.updateMu.Lock()
	info := a.update
	a.updateMu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"current": a.cfg.Version, "available": newerVersion(info.Version, a.cfg.Version), "version": info.Version, "url": info.URL, "changes": info.Changes, "checkedAt": info.CheckedAt})
}
