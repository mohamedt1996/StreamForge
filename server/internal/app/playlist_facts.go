package app

import (
	"regexp"
	"slices"
	"strings"
	"unicode"
)

// What a playlist says about a channel besides its group: country, languages and picture quality.
// The filters in the apps and on the Channels page use it (PROTOCOL.md §7). Playlists have no common
// way to say these, so what isn't clear is left out rather than guessed.

// ISO 3166-1 codes, to tell a country from any other two letters.
var countryCodes = func() map[string]bool {
	out := map[string]bool{}
	for _, c := range strings.Fields(`AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BV BW BY BZ
		CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR GA GB GD GE GF GG GH GI GL
		GM GN GP GQ GR GS GT GU GW GY HK HM HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP KR KW KY KZ LA LB LC LI LK LR LS
		LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV MW MX MY MZ NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM
		PN PR PS PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TF TG TH TJ TK TL TM TN TO TR TT TV TW
		TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS XK YE YT ZA ZM ZW`) {
		out[c] = true
	}
	return out
}()

var (
	countryAlias = map[string]string{"UK": "GB", "ENG": "GB", "USA": "US", "UAE": "AE", "KSA": "SA"}
	// In front of a name these mean something else far more often: Arabic, Latin America, Africa,
	// Asia, television, radio and picture quality.
	notCountryPrefix = map[string]bool{"AR": true, "LA": true, "AF": true, "AS": true, "TV": true, "FM": true, "SD": true}

	// "BBCOne.uk@HD", "ESPN.us2"
	tvgCountry = regexp.MustCompile(`\.([A-Za-z]{2})\d?(@.*)?$`)
	// "UK: BBC One", "|FR| TF1", "[DE] ARD", "USA - CNN"
	namePrefix = regexp.MustCompile(`^\s*[\[(|┃]?\s*([A-Z]{2,3})(?:\s*[\])|┃:]|\s+[-–]\s)`)

	// "BBC One ᴴᴰ", "Full HD" and the marks of Free-TV's list.
	plainQuality = strings.NewReplacer("ᴴ", "h", "ᴰ", "d", "ᵁ", "u", "ᶠ", "f", "ᴷ", "k", "ᵏ", "k", "⁴", "4", "⁸", "8", "ˢ", "s", "ⓢ", " sd ", "full hd", "fullhd")
	// Best first: "UHD/HD" is 4K.
	qualityOrder = []string{"4k", "fhd", "hd", "sd"}
	qualityWords = map[string]string{
		"4k": "4k", "8k": "4k", "uhd": "4k", "2160p": "4k", "4320p": "4k", "fhd": "fhd", "fullhd": "fhd", "1080p": "fhd", "1080i": "fhd",
		"hd": "hd", "720p": "hd", "720i": "hd", "sd": "sd", "576p": "sd", "576i": "sd", "540p": "sd", "480p": "sd", "480i": "sd", "360p": "sd", "240p": "sd",
	}
)

func countryCode(s string) string {
	s = strings.ToUpper(strings.TrimSpace(s))
	if a := countryAlias[s]; a != "" {
		return a
	}
	if countryCodes[s] {
		return s
	}
	return ""
}

func splitList(s string) []string {
	return strings.FieldsFunc(s, func(r rune) bool { return strings.ContainsRune(";,/|", r) })
}

// country is where a channel is from ("GB"), "" when the playlist doesn't say.
func (c playlistChannel) country() string {
	// Several countries are where a channel can be seen, not where it is from.
	if l := splitList(c.Country); len(l) == 1 {
		if code := countryCode(l[0]); code != "" {
			return code
		}
	}
	if m := tvgCountry.FindStringSubmatch(c.TvgID); m != nil && !strings.EqualFold(m[1], "tv") && !strings.EqualFold(m[1], "fm") {
		if code := countryCode(m[1]); code != "" {
			return code
		}
	}
	for _, s := range []string{c.Name, c.Alt, c.Group} {
		if m := namePrefix.FindStringSubmatch(s); m != nil && !notCountryPrefix[m[1]] {
			if code := countryCode(m[1]); code != "" {
				return code
			}
		}
	}
	return ""
}

// languages are the names or codes the playlist gives: "Arabic", "en".
func (c playlistChannel) languages() []string {
	var out []string
	for _, l := range splitList(c.Lang) {
		l = strings.ToLower(cleanText(l, 40))
		if r := []rune(l); len(r) > 3 {
			l = strings.ToUpper(string(r[:1])) + string(r[1:])
		}
		if l != "" && len(out) < 5 && !slices.Contains(out, l) {
			out = append(out, l)
		}
	}
	return out
}

// quality is "4k", "fhd", "hd" or "sd" as the channel's name says, else "". The apps read the names
// of other sources the same way (ChannelQuality).
func (c playlistChannel) quality() string {
	for _, s := range []string{c.Name, c.Alt} {
		best := len(qualityOrder)
		for _, w := range strings.FieldsFunc(plainQuality.Replace(strings.ToLower(s)), func(r rune) bool { return !unicode.IsLetter(r) && !unicode.IsNumber(r) }) {
			if q := qualityWords[w]; q != "" {
				best = min(best, slices.Index(qualityOrder, q))
			}
		}
		if best < len(qualityOrder) {
			return qualityOrder[best]
		}
	}
	return ""
}
