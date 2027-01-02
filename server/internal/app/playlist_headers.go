package app

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/textproto"
	"net/url"
	"strconv"
	"strings"
)

// Connection settings of channels (PROTOCOL.md §7): the request headers a channel's server asks for,
// such as User-Agent and Referer. A playlist names them for a channel, or the owner enters them for
// the playlist or one channel. Players agree on no single way to write them, so all common ones are
// read. Nothing is made up here: a channel gets what its playlist or its owner says, or nothing.
//
// They can hold sign-ins (Cookie, Authorization), so they are encrypted like the links.

// headers are request headers by their usual spelling ("User-Agent").
type headers map[string]string

const (
	maxChannelHeaders = 12
	maxHeaderValue    = 4096
)

var (
	// The other names these go by: VLC's options, attributes of #EXTINF and #EXTM3U, and misspellings.
	headerAlias = map[string]string{
		"http-user-agent": "User-Agent", "user-agent": "User-Agent", "useragent": "User-Agent",
		"http-referrer": "Referer", "http-referer": "Referer", "referrer": "Referer", "referer": "Referer",
		"http-origin": "Origin", "origin": "Origin", "http-cookie": "Cookie", "http-cookies": "Cookie",
	}
	// Names without a dash that are headers, to tell them from the rest of an address that wasn't encoded.
	plainHeaders = map[string]bool{"User-Agent": true, "Referer": true, "Origin": true, "Cookie": true, "Authorization": true, "Accept": true, "Dnt": true, "Token": true}
	// Options of Kodi that stand between the headers of an address.
	notHeaders = map[string]bool{"Auth": true, "Seekable": true, "Noshout": true, "Sslcipherlist": true, "Connection-Timeout": true, "Failonerror": true,
		"Redirect-Limit": true, "Postdata": true, "Customrequest": true, "Verifypeer": true, "Active-Remote": true, "Acceptencoding": true, "Encoding": true, "Cookies": true}
	// What the connection itself needs is up to the player.
	ownedHeaders = map[string]bool{"Host": true, "Connection": true, "Content-Length": true, "Content-Type": true, "Transfer-Encoding": true, "Te": true,
		"Trailer": true, "Upgrade": true, "Expect": true, "Keep-Alive": true, "Range": true, "If-Range": true, "Accept-Encoding": true}
	// These say that the request comes from somewhere else. That gets around a region block, which isn't what
	// connection settings are for.
	placeHeaders = map[string]bool{"Forwarded": true, "Via": true, "X-Real-Ip": true, "X-Client-Ip": true, "Client-Ip": true, "True-Client-Ip": true,
		"Cf-Connecting-Ip": true, "Cf-Ipcountry": true, "X-Originating-Ip": true, "X-Remote-Ip": true, "X-Remote-Addr": true, "X-Cluster-Client-Ip": true, "Fastly-Client-Ip": true}
)

func headerName(s string) string {
	s = strings.TrimSpace(s)
	if a := headerAlias[strings.ToLower(s)]; a != "" {
		return a
	}
	return textproto.CanonicalMIMEHeaderKey(s)
}

// checkHeader says what is wrong with a header, "" when it can be sent. name as headerName gives it.
func checkHeader(name, value string) string {
	ok := name != "" && len(name) <= 64
	for i := 0; i < len(name); i++ {
		c := name[i]
		ok = ok && (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_' || c == '.')
	}
	switch {
	case !ok:
		return `"` + cleanText(name, 40) + `" isn't the name of a header`
	case ownedHeaders[name], strings.HasPrefix(name, "Proxy-"):
		return name + " is set by the player and can't be changed"
	case placeHeaders[name], strings.HasPrefix(name, "X-Forwarded"):
		return name + " can't be set: it says that you are somewhere else"
	case value == "" || len(value) > maxHeaderValue:
		return fmt.Sprintf("enter 1 to %d characters for %s", maxHeaderValue, name)
	}
	for i := 0; i < len(value); i++ {
		if value[i] < 0x20 || value[i] > 0x7e {
			return name + " can only hold plain letters, digits and signs"
		}
	}
	if value[len(value)-1] == '\\' { // the players' lists of headers can't hold it
		return name + " can't end with \\"
	}
	return ""
}

// set adds a header a playlist names, unless it can't be sent.
func (h headers) set(name, value string) {
	name, value = headerName(name), strings.TrimSpace(value)
	if n := len(value); n > 1 && (value[0] == '"' || value[0] == '\'') && value[n-1] == value[0] {
		value = value[1 : n-1]
	}
	if checkHeader(name, value) != "" || (h[name] == "" && len(h) >= maxChannelHeaders) {
		return
	}
	h[name] = value
}

// join puts sets together; a later one wins where two name the same header.
func (h headers) join(more ...headers) headers {
	var out headers
	for _, m := range append([]headers{h}, more...) {
		for k, v := range m {
			if out == nil {
				out = headers{}
			}
			out[k] = v
		}
	}
	return out
}

// option reads "name=value" of #EXTVLCOPT and #KODIPROP.
func (h headers) option(line string) {
	key, value, ok := strings.Cut(line, "=")
	if !ok {
		return
	}
	switch key = strings.ToLower(strings.TrimSpace(key)); key {
	case "http-header":
		if name, v, ok := strings.Cut(value, ":"); ok {
			h.set(name, v)
		}
	case "inputstream.adaptive.manifest_headers", "inputstream.adaptive.stream_headers", "inputstream.adaptive.common_headers":
		h.list(value)
	default:
		if headerAlias[key] != "" {
			h.set(key, value)
		}
	}
}

// attrs reads the attributes of #EXTINF or #EXTM3U.
func (h headers) attrs(attrs map[string]string) {
	for k, v := range attrs {
		if headerAlias[k] != "" {
			h.set(k, v)
		}
	}
}

// json reads #EXTHTTP:{"User-Agent":"…"}.
func (h headers) json(text string) {
	var in map[string]any
	if json.Unmarshal([]byte(text), &in) != nil {
		return
	}
	for k, v := range in {
		if s, ok := v.(string); ok {
			h.set(k, s)
		}
	}
}

// list reads "User-Agent=…&Referer=…", as behind the | of an address. Values are URL-encoded, or not.
func (h headers) list(text string) {
	var name, value string
	flush := func() {
		if name != "" && !notHeaders[headerName(name)] {
			h.set(name, decodeHeader(name, value))
		}
	}
	for _, part := range strings.Split(strings.Trim(strings.TrimSpace(text), `"`), "&") {
		k, v, ok := strings.Cut(part, "=")
		custom := strings.HasPrefix(k, "!") // Kodi's mark for names it doesn't know
		k = strings.TrimPrefix(k, "!")
		known := custom || strings.Contains(k, "-") || plainHeaders[headerName(k)]
		// Referer=https://a.example/?x=1&y=2, not encoded: y belongs to the address.
		if name != "" && (!ok || (!known && strings.Contains(value, "?"))) {
			value += "&" + part
			continue
		}
		flush()
		name, value = k, v
	}
	flush()
}

func decodeHeader(name, value string) string {
	plus := headerName(name) == "User-Agent" || strings.Contains(value, "%")
	if plus && !strings.Contains(value, " ") {
		if s, err := url.QueryUnescape(value); err == nil {
			return s
		}
	}
	if s, err := url.PathUnescape(value); err == nil {
		return s
	}
	return value
}

// clean checks what the owner entered.
func (h headers) clean() (headers, string) {
	out := headers{}
	for k, v := range h {
		k, v = headerName(k), strings.TrimSpace(v)
		if msg := checkHeader(k, v); msg != "" {
			return nil, msg
		}
		out[k] = v
	}
	if len(out) > maxChannelHeaders {
		return nil, fmt.Sprintf("at most %d connection settings", maxChannelHeaders)
	}
	if len(out) == 0 {
		out = nil
	}
	return out, ""
}

// headerTransport sends headers with every request of a client, also after a redirect.
type headerTransport struct {
	*http.Transport
	h headers
}

func (t headerTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	r = r.Clone(r.Context())
	for k, v := range t.h {
		r.Header.Set(k, v)
	}
	return t.Transport.RoundTrip(r)
}

// ---- what the owner entered --------------------------------------------------------------------------

// playlistConnection is kept encrypted in playlists.connection.
type playlistConnection struct {
	IgnoreOwn bool               `json:"ignoreOwn,omitempty"` // leave out what the playlist itself names
	Headers   headers            `json:"headers,omitempty"`   // for channels whose playlist doesn't name them
	Channels  map[string]headers `json:"channels,omitempty"`  // by channel id; these win
}

func (a *App) openConnection(p playlistRow) playlistConnection {
	var c playlistConnection
	if p.connection == "" {
		return c
	}
	b, err := a.decrypt(p.userID, playlistAAD, p.id+"/connection", p.connection)
	if err == nil {
		err = json.Unmarshal(b, &c)
	}
	if err != nil {
		a.log.Printf("playlist %s: decrypt connection settings: %v", p.id, err)
	}
	return c
}

func (a *App) sealConnection(p playlistRow, c playlistConnection) string {
	s := mustJSON(c)
	if s == "{}" {
		return ""
	}
	return a.encrypt(p.userID, playlistAAD, p.id+"/connection", []byte(s))
}

// of gives the headers to open a channel with.
func (c playlistConnection) of(ch playlistChannel) headers {
	own := ch.Headers
	if c.IgnoreOwn {
		own = nil
	}
	return c.Headers.join(own, c.Channels[strconv.FormatInt(ch.ID, 10)])
}

// connect replaces each channel's own headers by those to open it with.
func (c playlistConnection) connect(list []playlistChannel) []playlistChannel {
	for i := range list {
		list[i].Headers = c.of(list[i])
	}
	return list
}
