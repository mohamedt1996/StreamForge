package app

import (
	"bufio"
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/binary"
	"encoding/xml"
	"errors"
	"fmt"
	"hash/fnv"
	"io"
	"net/url"
	"os"
	"path"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"time"
)

// Parsing of M3U playlists and XMLTV guides (PROTOCOL.md §7).

const (
	maxPlaylistChannels = 20000
	maxGuideProgrammes  = 500000
	maxGuideLinks       = 5  // named by one playlist
	maxMergedGuides     = 20 // of all playlists under one label
	maxM3ULine          = 64 << 10
)

// playlistChannel is one live channel of a playlist, as cached on disk.
type playlistChannel struct {
	ID    int64  `json:"id"` // stable across refreshes, so favourites survive
	Num   int    `json:"num"`
	Name  string `json:"name"`
	Logo  string `json:"logo,omitempty"`
	Group string `json:"group,omitempty"`
	TvgID string `json:"tvgId,omitempty"`
	Alt   string `json:"alt,omitempty"` // tvg-name, a second name to find the guide by
	URL   string `json:"url"`
	Radio bool   `json:"radio,omitempty"`
	// As the playlist has them; country() and languages() make sense of them.
	Country string `json:"country,omitempty"`
	Lang    string `json:"lang,omitempty"`
	// The request headers the playlist names for it, see playlist_headers.go.
	Headers headers `json:"headers,omitempty"`
	Src     string  `json:"src,omitempty"`   // which of the playlist's sources it came from
	Guide   string  `json:"guide,omitempty"` // channel id in the guide we serve, "" = no guide
	// The guide channel it takes that from: "<guide>|<id>" as in guideCatalog, and its name.
	GuideRef  string `json:"guideRef,omitempty"`
	GuideName string `json:"guideName,omitempty"`
}

type parsedPlaylist struct {
	Channels []playlistChannel
	Guides   []string                   // guide links named by the playlist itself (url-tvg / x-tvg-url)
	Skipped  int                        // entries that aren't live channels StreamForge can open
	guideOf  map[string]map[string]bool // guide link → the sources that name it
}

var (
	m3uAttr = regexp.MustCompile(`([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"`)
	// Films and episodes: providers list them in the same file as the channels.
	vodExt = map[string]bool{".mp4": true, ".mkv": true, ".avi": true, ".mov": true, ".m4v": true, ".wmv": true, ".flv": true, ".webm": true}
)

func m3uAttrs(line string) map[string]string {
	out := map[string]string{}
	for _, m := range m3uAttr.FindAllStringSubmatch(line, -1) {
		if k := strings.ToLower(m[1]); out[k] == "" {
			out[k] = strings.TrimSpace(m[2])
		}
	}
	return out
}

// m3uTitle returns the text after the first comma that is not inside quotes.
func m3uTitle(line string) string {
	quoted := false
	for i, r := range line {
		switch {
		case r == '"':
			quoted = !quoted
		case r == ',' && !quoted:
			return strings.TrimSpace(line[i+1:])
		}
	}
	return ""
}

// stableID hashes a channel's identity into a positive 31-bit id. Stream addresses are left
// out on purpose: providers change them (tokens) while the channel stays the same.
func stableID(parts ...string) int64 {
	sum := sha256.Sum256([]byte(strings.Join(parts, "\x00")))
	return int64(binary.BigEndian.Uint32(sum[:4])&0x7fffffff) | 1
}

func webURL(s string) bool {
	u, err := url.Parse(s)
	return err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != ""
}

// plainReader decompresses gzip input whatever the server called it.
func plainReader(r io.Reader) (io.Reader, error) {
	br := bufio.NewReaderSize(r, 64<<10)
	if head, _ := br.Peek(2); len(head) == 2 && head[0] == 0x1f && head[1] == 0x8b {
		return gzip.NewReader(br)
	}
	return br, nil
}

var (
	errNotM3U       = errors.New("That isn't an M3U playlist.")
	errNoChannels   = errors.New("The playlist has no live channels StreamForge can open.")
	errPlaylistSize = errors.New("The playlist is too large.")
	errNotXMLTV     = errors.New("That isn't an XMLTV guide.")
	errGuideSize    = errors.New("The guide is too large.")
)

// parseM3U reads a playlist. base resolves relative stream addresses ("" = none).
func parseM3U(r io.Reader, base string) (parsedPlaylist, error) {
	var out parsedPlaylist
	in, err := plainReader(r)
	if err != nil {
		return out, errNotM3U
	}
	baseURL, _ := url.Parse(base)
	sc := bufio.NewScanner(in)
	sc.Buffer(make([]byte, 0, 16<<10), maxM3ULine)
	ids := map[int64]bool{}
	seen := map[string]int{}
	header := false
	var info, group string
	all, lines := headers{}, headers{} // named for the whole playlist, and for the next address
	first := true
	for sc.Scan() {
		line := strings.TrimSpace(strings.ToValidUTF8(strings.TrimPrefix(sc.Text(), "\ufeff"), ""))
		upper := strings.ToUpper(line[:min(len(line), 8)])
		if line == "" {
			continue
		}
		if first && !strings.HasPrefix(upper, "#EXTM3U") && !strings.HasPrefix(upper, "#EXTINF") {
			return out, errNotM3U
		}
		first = false
		switch {
		case strings.HasPrefix(upper, "#EXTM3U"):
			if header {
				continue
			}
			header = true
			attrs := m3uAttrs(line)
			all.attrs(attrs)
			for _, k := range []string{"url-tvg", "x-tvg-url", "tvg-url", "url-epg", "epg-url"} {
				for _, g := range strings.Split(attrs[k], ",") {
					g = strings.TrimSpace(g)
					if webURL(g) && len(g) <= 2048 && len(out.Guides) < maxGuideLinks && !containsString(out.Guides, g) {
						out.Guides = append(out.Guides, g)
					}
				}
			}
		case strings.HasPrefix(upper, "#EXTINF"):
			if info != "" {
				lines = headers{} // those of an entry without an address
			}
			info, group = line, ""
		case strings.HasPrefix(upper, "#EXTGRP:"):
			group = strings.TrimSpace(line[len("#EXTGRP:"):])
		case strings.HasPrefix(line, "#EXT-X-STREAM-INF"), strings.HasPrefix(line, "#EXT-X-TARGETDURATION"):
			// A single stream's HLS playlist, not a list of channels.
			return parsedPlaylist{}, errors.New("That link is a single stream, not a playlist of channels.")
		case strings.HasPrefix(strings.ToUpper(line[:min(len(line), 11)]), "#EXTVLCOPT:"):
			lines.option(line[len("#EXTVLCOPT:"):])
		case strings.HasPrefix(strings.ToUpper(line[:min(len(line), 10)]), "#KODIPROP:"):
			lines.option(line[len("#KODIPROP:"):])
		case strings.HasPrefix(strings.ToUpper(line[:min(len(line), 9)]), "#EXTHTTP:"):
			lines.json(line[len("#EXTHTTP:"):])
		case line[0] == '#':
		default:
			entry, grp, named := info, group, lines
			info, group, lines = "", "", headers{}
			if entry == "" {
				out.Skipped++
				continue
			}
			// "address|User-Agent=…"
			stream, tail, _ := strings.Cut(line, "|")
			if u, err := url.Parse(strings.TrimSpace(stream)); err != nil {
				out.Skipped++
				continue
			} else if baseURL != nil && baseURL.Host != "" {
				stream = baseURL.ResolveReference(u).String()
			} else {
				stream = u.String()
			}
			if u, _ := url.Parse(stream); !webURL(stream) || len(stream) > 4096 || vodExt[strings.ToLower(path.Ext(u.Path))] {
				out.Skipped++
				continue
			}
			if len(out.Channels) >= maxPlaylistChannels {
				return parsedPlaylist{}, fmt.Errorf("The playlist has more than %d channels.", maxPlaylistChannels)
			}
			attrs := m3uAttrs(entry)
			ch := playlistChannel{
				Num: len(out.Channels) + 1, Name: cleanText(m3uTitle(entry), 200), Alt: cleanText(attrs["tvg-name"], 200),
				TvgID: cleanText(attrs["tvg-id"], 200), Group: cleanText(attrs["group-title"], 100), URL: stream,
				Radio: strings.EqualFold(attrs["radio"], "true"), Country: cleanText(attrs["tvg-country"], 200), Lang: cleanText(attrs["tvg-language"], 200),
			}
			at, behind := headers{}, headers{}
			at.attrs(attrs)
			behind.list(tail)
			ch.Headers = all.join(at, named, behind)
			if n, err := strconv.Atoi(attrs["tvg-chno"]); err == nil && n > 0 && n < 1000000 {
				ch.Num = n
			}
			if ch.Group == "" {
				ch.Group = cleanText(grp, 100)
			}
			if ch.Name == "" {
				ch.Name = ch.Alt
			}
			if ch.Name == "" {
				ch.Name = "Channel " + strconv.Itoa(ch.Num)
			}
			if logo := attrs["tvg-logo"]; webURL(logo) && len(logo) <= 2048 {
				ch.Logo = logo
			}
			key := strings.ToLower(ch.TvgID + "\x00" + ch.Name)
			seen[key]++
			ch.ID = stableID(key, strconv.Itoa(seen[key]))
			for n := 0; ids[ch.ID]; n++ {
				ch.ID = stableID(key, strconv.Itoa(seen[key]), "again", strconv.Itoa(n))
			}
			ids[ch.ID] = true
			out.Channels = append(out.Channels, ch)
		}
	}
	if err := sc.Err(); err != nil {
		if errors.Is(err, bufio.ErrTooLong) {
			return parsedPlaylist{}, errNotM3U
		}
		return parsedPlaylist{}, err
	}
	if len(out.Channels) == 0 {
		return parsedPlaylist{}, errNoChannels
	}
	return out, nil
}

func containsString(list []string, s string) bool {
	for _, x := range list {
		if x == s {
			return true
		}
	}
	return false
}

// ---- XMLTV ----------------------------------------------------------------------------------

type xmltvText struct {
	System string `xml:"system,attr"`
	Text   string `xml:",chardata"`
}

type xmltvProgramme struct {
	Titles     []xmltvText `xml:"title"`
	Subtitles  []xmltvText `xml:"sub-title"`
	Descs      []xmltvText `xml:"desc"`
	Categories []xmltvText `xml:"category"`
	Episodes   []xmltvText `xml:"episode-num"`
	Icons      []struct {
		Src string `xml:"src,attr"`
	} `xml:"icon"`
	New      *struct{} `xml:"new"`
	Live     *struct{} `xml:"live"`
	Premiere *struct{} `xml:"premiere"`
}

// parseXMLTVTime reads "20261014120000 +0200" (seconds and offset optional).
func parseXMLTVTime(s string) (time.Time, bool) {
	s = strings.TrimSpace(s)
	for _, layout := range []string{"20060102150405 -0700", "20060102150405-0700", "20060102150405 MST", "20060102150405", "200601021504 -0700", "200601021504"} {
		if t, err := time.Parse(layout, s); err == nil {
			return t.UTC(), true
		}
	}
	return time.Time{}, false
}

func guideName(s string) string { return strings.Join(strings.Fields(strings.ToLower(s)), " ") }

// guideBuilder writes one gzipped XMLTV file holding only the programmes of a playlist's
// channels, from one or more source guides.
type guideBuilder struct {
	channels []playlistChannel
	byID     map[string][]int // tvg-id → channel positions
	byBase   map[string][]int // tvg-id without "@variant"
	byName   map[string][]int
	source   []int           // which guide a channel takes its programmes from (0 = none yet)
	borrowed []bool          // that guide belongs to another source: the channel's own replaces it
	n        int             // current guide
	own      map[string]bool // sources the current guide belongs to, nil = all
	claimed  map[string]bool // ids handed out by claim
	// By hand: a channel's guide ("" = by itself, "-" = none) and by how much its times move.
	byRef    map[string][]int // "<guide>|<id>"
	anyRef   map[string][]int // id, where that guide is gone (e.g. its link changed)
	shift    []int64          // seconds
	taken    []string         // the key in entries
	key      string           // of the current guide
	catalog  guideCatalog
	from, to time.Time
	// Programme texts wait in a file until finish: together they may be larger than the memory.
	texts     *os.File
	w         *bufio.Writer
	size      int64
	entries   map[string][]guideEntry
	names     map[string]string // of the current guide: id → display name
	icons     map[string]string // and its logo
	count     int
	truncated bool
}

// guideCatalog lists what the guides offer, for matching a channel by hand.
type guideCatalog struct {
	Hosts    map[string]string `json:"hosts"` // guide (guideKey) → host of its link
	Channels []guideChannel    `json:"channels"`
}

type guideChannel struct {
	Ref  string `json:"ref"` // "<guide>|<id>"
	Name string `json:"name"`
}

const maxGuideCatalog = 60000

// guideKey names a guide without giving its link away.
func guideKey(link string) string { return strconv.FormatInt(stableID("guide", link), 36) }

// guideEntry is a programme whose text is in guideBuilder.texts.
type guideEntry struct {
	start, stop int64 // unix seconds; stop 0 = the guide doesn't say
	at          int64
	n           int32
	title       uint32 // hash
}

const (
	unknownLength = 30 * 60     // of a programme without an end and with nothing after it
	longestGuess  = 4 * 60 * 60 // of a programme without an end, up to the next one
)

// tidyGuide puts a channel's programmes in order so that no two are on at the same time: guides
// list some twice, or let one run into the next. (The apps do the same: GuideTidy.)
func tidyGuide(list []guideEntry) []guideEntry {
	sort.SliceStable(list, func(i, j int) bool { return list[i].start < list[j].start })
	out := list[:0]
	for _, e := range list {
		for len(out) > 0 {
			last := &out[len(out)-1]
			if e.start == last.start {
				// Listed twice: the shorter one says more than, say, a block of the whole day.
				if e.stop != 0 && (last.stop == 0 || e.stop < last.stop) {
					*last = e
				}
				e.start = -1
				break
			}
			if last.stop == 0 {
				last.stop = min(e.start, last.start+longestGuess)
				break
			}
			if last.stop <= e.start {
				break
			}
			if e.title == last.title && e.start-last.start < (last.stop-last.start)/2 {
				last.stop = max(last.stop, e.stop) // the same one, a little off
				e.start = -1
				break
			}
			last.stop = e.start
			if last.stop-last.start >= 60 {
				break
			}
			out = out[:len(out)-1]
		}
		if e.start >= 0 {
			out = append(out, e)
		}
	}
	if n := len(out); n > 0 && out[n-1].stop == 0 {
		out[n-1].stop = out[n-1].start + unknownLength
	}
	return out
}

func newGuideBuilder(channels []playlistChannel, now time.Time, dir string, edits playlistEdits, guides []string) (*guideBuilder, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	f, err := os.CreateTemp(dir, "guide-*.part")
	if err != nil {
		return nil, err
	}
	_ = os.Remove(f.Name()) // gone with the last handle, also after a crash
	b := &guideBuilder{
		texts: f, w: bufio.NewWriterSize(f, 256<<10), entries: map[string][]guideEntry{}, borrowed: make([]bool, len(channels)),
		channels: channels, byID: map[string][]int{}, byBase: map[string][]int{}, byName: map[string][]int{}, claimed: map[string]bool{},
		source: make([]int, len(channels)), from: now.Add(-24 * time.Hour), to: now.Add(8 * 24 * time.Hour),
	}
	b.byRef, b.anyRef = map[string][]int{}, map[string][]int{}
	b.shift, b.taken = make([]int64, len(channels)), make([]string, len(channels))
	b.catalog.Hosts = map[string]string{}
	for _, g := range guides {
		b.catalog.Hosts[guideKey(g)] = linkHost(g)
	}
	for i := range channels {
		c := &channels[i]
		c.Guide, c.GuideRef, c.GuideName = "", "", ""
		e := edits.channel(*c)
		b.shift[i] = int64(edits.Shift+e.Shift) * 60
		if e.Guide != "" {
			if key, id, ok := strings.Cut(e.Guide, "|"); ok && b.catalog.Hosts[key] != "" {
				b.byRef[e.Guide] = append(b.byRef[e.Guide], i)
			} else if ok {
				b.anyRef[id] = append(b.anyRef[id], i)
			}
			continue
		}
		if id := strings.ToLower(c.TvgID); id != "" {
			b.byID[id] = append(b.byID[id], i)
			base, _, _ := strings.Cut(id, "@")
			b.byBase[base] = append(b.byBase[base], i)
		}
		for _, n := range []string{guideName(c.Name), guideName(c.Alt)} {
			if n != "" && (len(b.byName[n]) == 0 || b.byName[n][len(b.byName[n])-1] != i) {
				b.byName[n] = append(b.byName[n], i)
			}
		}
	}
	return b, nil
}

func (b *guideBuilder) close() {
	_ = b.texts.Close()
	_ = os.Remove(b.texts.Name()) // where an open file can't be removed
}

// claim gives the guide channel id to the playlist channels in list that have no guide yet.
// Unless exact, channels whose own tvg-id the guide lists are left for that entry.
func (b *guideBuilder) claim(list []int, id string, exact bool, declared map[string]bool) {
	for _, i := range list {
		own := b.own == nil || b.own[b.channels[i].Src]
		if (b.source[i] != 0 && !(own && b.borrowed[i])) || (!exact && declared[strings.ToLower(b.channels[i].TvgID)]) {
			continue
		}
		b.take(i, id, !own)
	}
}

func (b *guideBuilder) take(i int, id string, borrowed bool) {
	c := &b.channels[i]
	b.source[i], b.borrowed[i], b.taken[i] = b.n, borrowed, b.guideID(id)
	c.Guide, c.GuideRef = b.guideID(id), b.key+"|"+id
	if b.shift[i] != 0 {
		c.Guide += fmt.Sprintf("@%+d", b.shift[i]/60) // another channel may use the same guide unmoved
	}
	c.GuideName = b.names[id]
	if c.GuideName == "" {
		c.GuideName = cleanText(id, 200)
	}
	if c.Logo == "" {
		c.Logo = b.icons[id]
	}
	b.claimed[b.guideID(id)] = true
}

// guideID is the id we serve. The prefix keeps guides apart, and keeps a guide id such as "5"
// from being taken for channel number 5.
func (b *guideBuilder) guideID(id string) string { return "g" + strconv.Itoa(b.n) + ":" + id }

// add reads one guide; key is its guideKey.
func (b *guideBuilder) add(key string, r io.Reader) error {
	in, err := plainReader(r)
	if err != nil {
		return errNotXMLTV
	}
	b.n++
	b.key, b.names, b.icons = key, map[string]string{}, map[string]string{}
	dec := xml.NewDecoder(in)
	dec.Strict = false
	dec.Entity = xml.HTMLEntity
	dec.CharsetReader = func(charset string, in io.Reader) (io.Reader, error) {
		switch strings.ToLower(charset) {
		case "utf-8", "utf8", "us-ascii", "ascii":
			return in, nil
		case "iso-8859-1", "latin1", "latin-1", "windows-1252":
			return &latin1Reader{r: bufio.NewReader(in)}, nil
		}
		return nil, fmt.Errorf("unsupported charset")
	}
	wanted := map[string]bool{} // guide id → used by a channel of this playlist
	names := map[string][]string{}
	declared := map[string]bool{} // tvg-ids of this playlist that the guide lists
	isTV := false
	for {
		tok, err := dec.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			if !isTV {
				return errNotXMLTV
			}
			return err
		}
		el, ok := tok.(xml.StartElement)
		if !ok {
			continue
		}
		if !isTV {
			if el.Name.Local != "tv" {
				return errNotXMLTV
			}
			isTV = true
			continue
		}
		attr := func(name string) string {
			for _, a := range el.Attr {
				if a.Name.Local == name {
					return strings.TrimSpace(a.Value)
				}
			}
			return ""
		}
		switch el.Name.Local {
		case "channel":
			id := attr("id")
			var c struct {
				Names []xmltvText `xml:"display-name"`
				Icons []struct {
					Src string `xml:"src,attr"`
				} `xml:"icon"`
			}
			if err := dec.DecodeElement(&c, &el); err != nil {
				return err
			}
			if key := strings.ToLower(id); key != "" && len(b.byID[key]) > 0 {
				declared[key] = true
			}
			if id == "" {
				continue
			}
			for _, n := range c.Names {
				if n := cleanText(n.Text, 200); n != "" {
					b.names[id] = n
					break
				}
			}
			for _, x := range c.Icons {
				if webURL(x.Src) && len(x.Src) <= 2048 {
					b.icons[id] = x.Src
					break
				}
			}
			if name := b.names[id]; len(b.catalog.Channels) < maxGuideCatalog && len(id) <= 200 {
				if name == "" {
					name = cleanText(id, 200)
				}
				b.catalog.Channels = append(b.catalog.Channels, guideChannel{key + "|" + id, name})
			}
			for _, n := range c.Names {
				if k := guideName(n.Text); id != "" && len(b.byName[k]) > 0 {
					names[id] = append(names[id], k)
				}
			}
		case "programme":
			id := attr("channel")
			use, known := wanted[id]
			if !known && id != "" {
				for _, i := range append(b.byRef[b.key+"|"+id], b.anyRef[id]...) {
					if b.source[i] == 0 {
						b.take(i, id, false)
					}
				}
				key := strings.ToLower(id)
				b.claim(b.byID[key], id, true, declared)
				b.claim(b.byBase[key], id, false, declared)
				for _, n := range names[id] {
					b.claim(b.byName[n], id, false, declared)
				}
				b.claim(b.byName[guideName(id)], id, false, declared)
				use = b.claimed[b.guideID(id)]
				wanted[id] = use
			}
			start, okStart := parseXMLTVTime(attr("start"))
			stop, okStop := parseXMLTVTime(attr("stop"))
			if !okStop || !stop.After(start) {
				stop = start.Add(unknownLength * time.Second)
				okStop = false
			}
			if !use || !okStart || !stop.After(b.from) || !start.Before(b.to) || b.count >= maxGuideProgrammes {
				b.truncated = b.truncated || b.count >= maxGuideProgrammes
				if err := dec.Skip(); err != nil {
					return err
				}
				continue
			}
			var p xmltvProgramme
			if err := dec.DecodeElement(&p, &el); err != nil {
				return err
			}
			if !okStop {
				stop = time.Time{}
			}
			b.write(b.guideID(id), start, stop, &p)
		default:
			if err := dec.Skip(); err != nil {
				return err
			}
		}
	}
	if !isTV {
		return errNotXMLTV
	}
	return nil
}

func (b *guideBuilder) write(id string, start, stop time.Time, p *xmltvProgramme) {
	var s bytes.Buffer
	text := func(name, attrs, v string, max int) {
		if v = strings.TrimSpace(v); v == "" {
			return
		}
		if r := []rune(v); len(r) > max {
			v = string(r[:max])
		}
		s.WriteString("<" + name + attrs + ">")
		_ = xml.EscapeText(&s, []byte(v))
		s.WriteString("</" + name + ">")
	}
	esc := func(v string) string {
		var e bytes.Buffer
		_ = xml.EscapeText(&e, []byte(v))
		return e.String()
	}
	e := guideEntry{start: start.Unix(), at: b.size}
	if !stop.IsZero() {
		e.stop = stop.Unix()
	}
	if len(p.Titles) > 0 {
		h := fnv.New32a()
		_, _ = h.Write([]byte(guideName(p.Titles[0].Text)))
		e.title = h.Sum32()
		text("title", "", p.Titles[0].Text, 300)
	}
	if len(p.Subtitles) > 0 {
		text("sub-title", "", p.Subtitles[0].Text, 300)
	}
	if len(p.Descs) > 0 {
		text("desc", "", p.Descs[0].Text, 1000)
	}
	for i := 0; i < len(p.Categories) && i < 6; i++ {
		text("category", "", p.Categories[i].Text, 60)
	}
	for i := 0; i < len(p.Episodes) && i < 3; i++ {
		text("episode-num", ` system="`+esc(p.Episodes[i].System)+`"`, p.Episodes[i].Text, 60)
	}
	if len(p.Icons) > 0 && webURL(p.Icons[0].Src) && len(p.Icons[0].Src) <= 2048 {
		s.WriteString(`<icon src="` + esc(p.Icons[0].Src) + `"/>`)
	}
	if p.New != nil {
		s.WriteString("<new/>")
	}
	if p.Live != nil {
		s.WriteString("<live/>")
	}
	if p.Premiere != nil {
		s.WriteString("<premiere/>")
	}
	s.WriteString("</programme>\n")
	_, _ = b.w.Write(s.Bytes()) // a failure shows in finish
	e.n = int32(s.Len())
	b.size += int64(s.Len())
	b.entries[id] = append(b.entries[id], e)
	b.count++
}

// finish returns the gzipped guide and how many channels it covers.
func (b *guideBuilder) finish() ([]byte, int, error) {
	if err := b.w.Flush(); err != nil {
		return nil, 0, err
	}
	const layout = "20060102150405 +0000"
	var buf bytes.Buffer
	gz := gzip.NewWriter(&buf)
	_, _ = gz.Write([]byte(xml.Header + "<tv>\n"))
	covered := 0
	done := map[string]bool{}
	var text []byte
	for i := range b.channels {
		id := b.channels[i].Guide
		if id == "" {
			continue
		}
		covered++
		if done[id] {
			continue
		}
		done[id] = true
		var name bytes.Buffer
		_ = xml.EscapeText(&name, []byte(id))
		for _, e := range tidyGuide(slices.Clone(b.entries[b.taken[i]])) {
			e.start, e.stop = e.start+b.shift[i], e.stop+b.shift[i]
			if cap(text) < int(e.n) {
				text = make([]byte, e.n)
			}
			text = text[:e.n]
			if _, err := b.texts.ReadAt(text, e.at); err != nil {
				return nil, 0, err
			}
			fmt.Fprintf(gz, `<programme start="%s" stop="%s" channel="%s">`, time.Unix(e.start, 0).UTC().Format(layout), time.Unix(e.stop, 0).UTC().Format(layout), name.String())
			_, _ = gz.Write(text)
		}
	}
	_, _ = gz.Write([]byte("</tv>\n"))
	err := gz.Close()
	return buf.Bytes(), covered, err
}

type latin1Reader struct {
	r    io.ByteReader
	next byte
	has  bool
}

func (l *latin1Reader) Read(p []byte) (int, error) {
	n := 0
	for n < len(p) {
		if l.has {
			p[n], l.has = l.next, false
			n++
			continue
		}
		c, err := l.r.ReadByte()
		if err != nil {
			if n > 0 {
				return n, nil
			}
			return 0, err
		}
		if c < 0x80 {
			p[n] = c
		} else {
			p[n] = 0xc0 | c>>6
			l.next, l.has = 0x80|c&0x3f, true
		}
		n++
	}
	return n, nil
}
