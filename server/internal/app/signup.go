package app

import (
	"net/http"
	"net/netip"
)

// Who may create an account from the apps or the sign-in page (PROTOCOL.md §1).
const (
	signupOff    = "off"
	signupHome   = "home"   // only from the home network or a VPN such as Tailscale
	signupAnyone = "anyone" // everyone who can reach the server
)

const signupKey = "signup"

// signupMode is what an admin chose, or else what the environment says.
func (a *App) signupMode() string {
	switch v := a.metaGet(signupKey); v {
	case signupOff, signupHome, signupAnyone:
		return v
	}
	switch {
	case a.cfg.OpenSignup:
		return signupAnyone
	case a.cfg.HomeSignup:
		return signupHome
	}
	return signupOff
}

func (a *App) signupAllowed(r *http.Request) bool {
	switch a.signupMode() {
	case signupAnyone:
		return true
	case signupHome:
		return a.fromHome(r)
	}
	return false
}

// tailscaleRange (RFC 6598) is not "private" for the standard library.
var tailscaleRange = netip.MustParsePrefix("100.64.0.0/10")

// forwardedHeaders are set by reverse proxies and tunnels. The connection then comes from the proxy,
// which is usually at home itself, so its address says nothing about who is asking.
var forwardedHeaders = []string{"X-Forwarded-For", "X-Real-Ip", "Forwarded", "Cf-Connecting-Ip", "Via"}

func (a *App) fromHome(r *http.Request) bool {
	if !a.cfg.TrustProxy {
		for _, h := range forwardedHeaders {
			if r.Header.Get(h) != "" {
				return false
			}
		}
	}
	return homeAddr(a.clientIP(r))
}

func homeAddr(s string) bool {
	ip, err := netip.ParseAddr(s)
	if err != nil {
		return false
	}
	ip = ip.Unmap().WithZone("")
	return ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast() || tailscaleRange.Contains(ip)
}

func (a *App) handleGetSignup(w http.ResponseWriter, r *http.Request, p *principal) {
	writeJSON(w, http.StatusOK, map[string]any{"mode": a.signupMode()})
}

func (a *App) handleSetSignup(w http.ResponseWriter, r *http.Request, p *principal) {
	var req struct {
		Mode string `json:"mode"`
	}
	if !decodeJSON(w, r, maxSmallBody, &req) {
		return
	}
	if req.Mode != signupOff && req.Mode != signupHome && req.Mode != signupAnyone {
		writeErr(w, http.StatusBadRequest, "invalid_mode", "mode must be off, home or anyone")
		return
	}
	if err := a.metaSet(signupKey, req.Mode); err != nil {
		writeInternal(w, a, "save sign-up", err)
		return
	}
	a.audit(p.user.ID, p.user.Username, p.device.ID, "admin.signup", "new accounts: "+req.Mode, p.ip)
	writeJSON(w, http.StatusOK, map[string]any{"mode": req.Mode})
}
