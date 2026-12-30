package app

import (
	"embed"
	"io/fs"
	"net/http"
	"strings"
)

//go:embed web
var webFS embed.FS

func (a *App) routes() http.Handler {
	mux := http.NewServeMux()

	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) {
		if err := a.db.PingContext(r.Context()); err != nil {
			http.Error(w, "database unavailable", http.StatusServiceUnavailable)
			return
		}
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write([]byte("ok"))
	})

	// First run / sign-up (extensions used by the web admin).
	mux.HandleFunc("GET /api/setup", a.handleSetupStatus)
	mux.HandleFunc("POST /api/setup", a.handleSetup)
	mux.HandleFunc("POST /api/auth/signup", a.handleSignup)

	// Auth
	mux.HandleFunc("POST /api/auth/login", a.handleLogin)
	mux.HandleFunc("POST /api/auth/pair/start", a.handlePairStart)
	mux.HandleFunc("GET /api/auth/pair/{pairId}", a.handlePairPoll)
	mux.HandleFunc("POST /api/auth/logout", a.authed(a.handleLogout))
	mux.HandleFunc("POST /api/pair/approve", a.authed(a.handlePairApprove))

	// Me
	mux.HandleFunc("GET /api/me", a.authed(a.handleMe))
	mux.HandleFunc("POST /api/me/password", a.authed(a.handleChangePassword))

	// Two-step sign-in and invites (PROTOCOL.md §8)
	mux.HandleFunc("GET /api/me/twostep", a.authed(a.handleTwoStepStatus))
	mux.HandleFunc("POST /api/me/twostep", a.authed(a.handleTwoStepStart))
	mux.HandleFunc("POST /api/me/twostep/enable", a.authed(a.handleTwoStepEnable))
	mux.HandleFunc("POST /api/me/twostep/disable", a.authed(a.handleTwoStepDisable))
	mux.HandleFunc("GET /api/invite/{token}", a.handleGetInvite)
	mux.HandleFunc("POST /api/invite/{token}", a.handleAcceptInvite)
	mux.HandleFunc("GET /api/admin/invites", a.adminOnly(a.handleListInvites))
	mux.HandleFunc("POST /api/admin/invites", a.adminOnly(a.handleCreateInvite))
	mux.HandleFunc("DELETE /api/admin/invites/{id}", a.adminOnly(a.handleDeleteInvite))

	// Messages, backup copies, restore, update notice (PROTOCOL.md §9, §10)
	mux.HandleFunc("GET /api/me/notify", a.authed(a.handleNotifyMe))
	mux.HandleFunc("PUT /api/me/notify", a.authed(a.handleSetNotifyMe))
	mux.HandleFunc("POST /api/me/notify/telegram", a.authed(a.handleNotifyTelegram))
	mux.HandleFunc("POST /api/me/notify/email", a.authed(a.handleNotifyEmail))
	mux.HandleFunc("POST /api/me/notify/test", a.authed(a.handleNotifyTest))
	mux.HandleFunc("GET /api/admin/notify", a.adminOnly(a.handleNotifyServer))
	mux.HandleFunc("PUT /api/admin/notify", a.adminOnly(a.handleSetNotifyServer))
	mux.HandleFunc("GET /api/admin/backups/offsite", a.adminOnly(a.handleOffsite))
	mux.HandleFunc("PUT /api/admin/backups/offsite", a.adminOnly(a.handleSetOffsite))
	mux.HandleFunc("POST /api/admin/restore", a.adminOnly(a.handleRestore))
	mux.HandleFunc("POST /api/setup/restore", a.handleSetupRestore)
	mux.HandleFunc("GET /api/admin/update", a.adminOnly(a.handleUpdate))

	// Recordings (PROTOCOL.md §11)
	mux.HandleFunc("GET /api/recordings", a.authed(a.handleRecordings))
	mux.HandleFunc("POST /api/recordings", a.authed(a.handleScheduleRecording))
	mux.HandleFunc("POST /api/recordings/{id}/stop", a.authed(a.handleStopRecording))
	mux.HandleFunc("DELETE /api/recordings/{id}", a.authed(a.handleDeleteRecording))
	mux.HandleFunc("PUT /api/admin/recordings", a.adminOnly(a.handleRecordingSettings))
	mux.HandleFunc("GET /api/record/rules", a.authed(a.handleRules))
	mux.HandleFunc("POST /api/record/rules", a.authed(a.handleSaveRule))
	mux.HandleFunc("DELETE /api/record/rules/{id}", a.authed(a.handleDeleteRule))
	mux.HandleFunc("GET /api/record/sources", a.authed(a.handleRecordSources))
	mux.HandleFunc("GET /api/record/sources/{server}/channels", a.authed(a.handleRecordChannels))
	mux.HandleFunc("GET /api/record/sources/{server}/channels/{channel}/guide", a.authed(a.handleRecordGuide))
	mux.HandleFunc("GET /recordings/{id}/{secret}/{file}", a.handleRecordingFile)

	// Watch time, history and limits (PROTOCOL.md §12)
	mux.HandleFunc("POST /api/playing", a.authed(a.handlePlaying))
	mux.HandleFunc("GET /api/history", a.authed(a.handleHistory))
	mux.HandleFunc("DELETE /api/history", a.authed(a.handleClearHistory))
	mux.HandleFunc("PUT /api/limits/{profile}", a.authed(a.handleSetLimits))

	// Shared lists and requests (PROTOCOL.md §13)
	mux.HandleFunc("GET /api/lists", a.authed(a.handleLists))
	mux.HandleFunc("POST /api/lists", a.authed(a.handleSaveList))
	mux.HandleFunc("PATCH /api/lists/{id}", a.authed(a.handleSaveList))
	mux.HandleFunc("DELETE /api/lists/{id}", a.authed(a.handleDeleteList))
	mux.HandleFunc("POST /api/lists/{id}/items", a.authed(a.handleListItem))
	mux.HandleFunc("GET /api/requests", a.authed(a.handleRequests))
	mux.HandleFunc("POST /api/requests", a.authed(a.handleCreateRequest))
	mux.HandleFunc("PATCH /api/requests/{id}", a.adminOnly(a.handleAnswerRequest))
	mux.HandleFunc("DELETE /api/requests/{id}", a.authed(a.handleDeleteRequest))
	mux.HandleFunc("GET /api/titles", a.authed(a.handleSearchTitles))

	// Devices
	mux.HandleFunc("GET /api/devices", a.authed(a.handleListDevices))
	mux.HandleFunc("PATCH /api/devices/{id}", a.authed(a.handlePatchDevice))
	mux.HandleFunc("DELETE /api/devices/{id}", a.authed(a.handleDeleteDevice))

	// Users (admin)
	mux.HandleFunc("GET /api/admin/signup", a.adminOnly(a.handleGetSignup))
	mux.HandleFunc("PUT /api/admin/signup", a.adminOnly(a.handleSetSignup))
	mux.HandleFunc("GET /api/users", a.adminOnly(a.handleListUsers))
	mux.HandleFunc("POST /api/users", a.adminOnly(a.handleCreateUser))
	mux.HandleFunc("PATCH /api/users/{id}", a.adminOnly(a.handlePatchUser))
	mux.HandleFunc("DELETE /api/users/{id}", a.adminOnly(a.handleDeleteUser))

	// Sync
	mux.HandleFunc("GET /api/sync", a.authed(a.handlePull))
	mux.HandleFunc("POST /api/sync", a.authed(a.handlePush))

	// Watch together (PROTOCOL.md §6)
	mux.HandleFunc("POST /api/watch", a.authed(a.handleWatchCreate))
	mux.HandleFunc("GET /api/watch/{code}", a.authed(a.handleWatchGet))
	mux.HandleFunc("POST /api/watch/{code}", a.authed(a.handleWatchUpdate))
	mux.HandleFunc("DELETE /api/watch/{code}", a.authed(a.handleWatchLeave))

	// The user's own M3U playlists (PROTOCOL.md §7)
	mux.HandleFunc("GET /api/playlists", a.authed(a.handleListPlaylists))
	mux.HandleFunc("POST /api/playlists", a.authed(a.handleCreatePlaylist))
	mux.HandleFunc("PATCH /api/playlists/{id}", a.authed(a.handlePatchPlaylist))
	mux.HandleFunc("DELETE /api/playlists/{id}", a.authed(a.handleDeletePlaylist))
	mux.HandleFunc("POST /api/playlists/{id}/refresh", a.authed(a.handleRefreshPlaylist))
	mux.HandleFunc("GET /api/playlists/{id}/guide-channels", a.authed(a.handleGuideChannels))
	mux.HandleFunc("GET /api/playlists/{id}/channels", a.authed(a.handlePlaylistChannels))
	mux.HandleFunc("PUT /api/playlists/{id}/edits", a.authed(a.handlePlaylistEdits))
	mux.HandleFunc("POST /api/playlists/{id}/check", a.authed(a.handleCheckPlaylist))
	mux.HandleFunc("PUT /api/playlists/{id}/shares", a.adminOnly(a.handleSharePlaylist))
	// What the apps talk to: the Xtream Codes subset they use for live TV.
	mux.HandleFunc("GET /playlists/{id}/player_api.php", a.handlePlaylistAPI)
	mux.HandleFunc("GET /playlists/{id}/xmltv.php", a.handlePlaylistGuide)
	mux.HandleFunc("GET /playlists/{id}/live/{user}/{password}/{channel}", a.handlePlaylistLive)

	// Web admin helpers (extensions)
	mux.HandleFunc("GET /api/stats", a.authed(a.handleStats))
	mux.HandleFunc("GET /api/audit", a.authed(a.handleAudit))

	mux.HandleFunc("GET /api/admin/operations", a.adminOnly(a.handleOperations))
	mux.HandleFunc("GET /api/admin/backups", a.adminOnly(a.handleBackups))
	mux.HandleFunc("POST /api/admin/backups", a.adminOnly(a.handleCreateBackup))
	mux.HandleFunc("PUT /api/admin/backups/schedule", a.adminOnly(a.handleBackupSchedule))
	mux.HandleFunc("GET /api/admin/backups/{name}", a.adminOnly(a.handleDownloadBackup))
	mux.HandleFunc("POST /api/admin/dispatcharr/{id}/users/{userId}/test", a.adminOnly(a.handleTestProvider))
	// Admin-managed configuration (PROTOCOL.md §5)
	mux.HandleFunc("GET /api/admin/dispatcharr", a.adminOnly(a.handleListDispatcharr))
	mux.HandleFunc("POST /api/admin/dispatcharr", a.adminOnly(a.handleCreateDispatcharr))
	mux.HandleFunc("PATCH /api/admin/dispatcharr/{id}", a.adminOnly(a.handlePatchDispatcharr))
	mux.HandleFunc("DELETE /api/admin/dispatcharr/{id}", a.adminOnly(a.handleDeleteDispatcharr))
	mux.HandleFunc("PUT /api/admin/dispatcharr/{id}/users/{userId}", a.adminOnly(a.handlePutAssignment))
	mux.HandleFunc("DELETE /api/admin/dispatcharr/{id}/users/{userId}", a.adminOnly(a.handleDeleteAssignment))
	mux.HandleFunc("GET /api/admin/addons", a.adminOnly(a.handleListAddons))
	mux.HandleFunc("POST /api/admin/addons", a.adminOnly(a.handleCreateAddon))
	mux.HandleFunc("PATCH /api/admin/addons/{id}", a.adminOnly(a.handlePatchAddon))
	mux.HandleFunc("DELETE /api/admin/addons/{id}", a.adminOnly(a.handleDeleteAddon))
	mux.HandleFunc("POST /api/admin/addons/{id}/refresh", a.adminOnly(a.handleRefreshAddon))
	mux.HandleFunc("PUT /api/admin/addons/{id}/users/{userId}", a.adminOnly(a.handlePutAddonUser))
	mux.HandleFunc("DELETE /api/admin/addons/{id}/users/{userId}", a.adminOnly(a.handleDeleteAddonUser))
	mux.HandleFunc("GET /api/admin/settings", a.adminOnly(a.handleGetAdminSettings))
	mux.HandleFunc("PUT /api/admin/settings/defaults", a.adminOnly(a.handlePutDefaultSettings))
	mux.HandleFunc("POST /api/admin/settings/defaults/apply", a.adminOnly(a.handleApplyDefaultSettings))
	mux.HandleFunc("GET /api/admin/users/{id}", a.adminOnly(a.handleAdminUser))
	mux.HandleFunc("PUT /api/admin/users/{id}/settings", a.adminOnly(a.handlePutUserSettings))
	mux.HandleFunc("POST /api/admin/users/{id}/copy", a.adminOnly(a.handleCopyFromUser))
	mux.HandleFunc("POST /api/admin/users/{id}/dismissed/restore", a.adminOnly(a.handleRestoreDismissed))

	mux.HandleFunc("/api/", func(w http.ResponseWriter, r *http.Request) {
		writeErr(w, http.StatusNotFound, "not_found", "no such endpoint")
	})

	// Web admin (static, embedded).
	static, _ := fs.Sub(webFS, "web")
	fileServer := http.FileServerFS(static)
	mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		setPageHeaders(w)
		http.ServeFileFS(w, r, static, "index.html")
	})
	for _, f := range []string{"app.js", "app.css", "icon.svg", "icon-180.png", "icon-192.png", "icon-512.png", "icon-maskable.png", "manifest.webmanifest"} {
		mux.HandleFunc("GET /"+f, func(w http.ResponseWriter, r *http.Request) {
			setPageHeaders(w)
			if strings.HasSuffix(f, ".webmanifest") {
				w.Header().Set("Content-Type", "application/manifest+json")
			}
			fileServer.ServeHTTP(w, r)
		})
	}

	return commonHeaders(mux)
}

const csp = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; " +
	"connect-src 'self'; font-src 'self'; base-uri 'none'; form-action 'self'; manifest-src 'self'; frame-ancestors 'none'"

func setPageHeaders(w http.ResponseWriter) {
	h := w.Header()
	h.Set("Content-Security-Policy", csp)
	h.Set("X-Frame-Options", "DENY")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("Permissions-Policy", "camera=(), microphone=(), geolocation=(), interest-cohort=()")
	h.Set("Cross-Origin-Opener-Policy", "same-origin")
	h.Set("Cache-Control", "no-cache")
}

// commonHeaders adds headers that apply to every response.
func commonHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("X-Content-Type-Options", "nosniff")
		if strings.HasPrefix(r.URL.Path, "/api/") {
			h.Set("Cache-Control", "no-store")
			h.Set("X-Frame-Options", "DENY")
		}
		next.ServeHTTP(w, r)
	})
}
