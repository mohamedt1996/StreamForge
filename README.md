# StreamForge

A media hub for **iPhone, iPad, Apple TV, Android phones/tablets and Android TV** (native SwiftUI on Apple, Kotlin + Compose on Android):

- **Dispatcharr IPTV**: live channels, a full TV guide grid, catch-up, DVR scheduling and playback, movies and series.
- **Stremio addons**: install any addon by manifest link; catalogs, metadata, streams and subtitles.
- **Torrent streaming**: TorrServer's engine runs *inside the app* on iPhone/iPad, or use a remote TorrServer (required on Apple TV).
- **Metadata from several sources**: your IPTV provider, TMDB, Cinemeta, OMDb (IMDb/RT/Metacritic scores), Fanart.tv logos, with a user-defined priority order.
- **mpv player** (libmpv via MPVKit): Metal/MoltenVK rendering, VideoToolbox hardware decoding, HDR10/HLG/Dolby Vision, ASS subtitles, chapters, audio/subtitle delay, stats overlay.
- **Trakt**: device sign-in, scrobbling, watchlist.
- **Jellyfin and Plex**: sign in to your own servers in Settings; their titles show on Home and their files are offered as sources on every details page.
- **Your own playlists**: add an M3U link or file with a label on your sync server; its channels and guide appear in Live TV on every device. Channels that ask for a certain User-Agent or Referer play too: the playlist names them, or you enter them in its *Connection settings*. *All sources together* shows every server and playlist in one Live TV and guide. *Filter* in Live TV narrows a long list by country, language, quality and whether the last check could play a channel.
- **Sync server extras**: record live TV and whole series on the server and watch it anywhere, shared watchlists, title requests, watch history with time limits per profile, invite links, guests, two-step sign-in, and Telegram or email messages ([details](server/README.md)).
- **Watch together**: share play, pause and seeking with others on your sync server; join with a code, everyone plays their own source.
- **Next episode without a wait**: with *Autoplay next episode* on, its source is found about three minutes before the end, and its start is loaded once the current episode is fully in memory (up to 64 MB, on mobile data 6 MB, in Low Data Mode or with Data Saver nothing). A torrent is only prepared when a torrent is playing; on mobile data only its peers are found.
- **Record live TV to the device** (iPhone, iPad, Android) while the app is open, **two subtitles at once**, and **automatic switching** to another source when one fails.
- **Subtitles line themselves up**: when a subtitle from an addon is early, late or made for another speed, the player moves it onto the voices. It listens to what is already loaded, on the device and without extra data. Undo is in the subtitle panel, a delay set by hand always wins, and *Settings* turns it off.
- **Everyone hears the film in their own language**: the TV keeps its own sound while each iPhone plays another of the film's soundtracks on earphones in step with the picture, or reads its subtitles aloud (Android TV and iPhone/iPad; how it works: [docs/REMOTE.md](docs/REMOTE.md)).
- **Feel the film**: the phone in your hand shakes with the explosions and engines of the film on the TV, light to strong or off (films on Android TV, felt on iPhone and Android phones; how it works: [docs/REMOTE.md](docs/REMOTE.md)).
- **Control D DNS** (optional): enter your resolver ID in Settings and live TV (channels, catch-up, recording a channel) uses it on any network. Torrents, films, series and downloads keep the device's own DNS, also while a channel plays. Channels that aren't web addresses (rtmp, rtsp, udp) keep it too.

### Also on Apple platforms
- Player: skip intro/recap/credits (TheIntroDB, chapter names, your own per-series markers), subtitle styling, audio boost and night mode, AirPlay, frame-rate and HDR matching on Apple TV, Picture-in-Picture (also for MKV and live TV via mpv's software renderer).
- Live TV: full XMLTV guide from Dispatcharr (cached, refreshed every few hours), multiview (2–4 channels), pause and rewind live TV, number entry and last-channel, programme reminders, sports and event highlighting.
- Movies and series: collections/franchises, Trakt Up Next with new-episode badges, person pages that show what's on your server, trailer autoplay.
- Profiles with PINs and kids mode, iCloud sync (needs a build signed with iCloud), local-network sync and backups, widgets, Apple TV Top Shelf, Siri ("Play BBC One in StreamForge"), downloads for offline viewing.

### Android
Live TV with the full guide, catch-up and DVR, the organized movie/series library, Stremio addons, on-device or remote torrent streaming with a live status tab, TMDB metadata (collections, person pages), and an mpv player with skip intro, subtitle styling, night mode and volume boost, live rewind, channel number entry / last channel, and Picture-in-Picture on phones. Profiles with a kids mode, server sync, Trakt, programme reminders and multiview work here too; phones and tablets add downloads, home screen widgets and Chromecast (films and episodes). iCloud sync is Apple-only. Texts in Arabic, French and Spanish live in `Localization/strings.tsv` (run `Localization/generate.py` after editing).

## How the pieces fit

| Area | Implementation |
| --- | --- |
| Dispatcharr | Xtream Codes API (`player_api.php`) for live/EPG/VOD/series/catch-up when the user has an XC password; otherwise the REST API (`/api/channels`, `/api/vod`, `/api/epg`), `/output/epg` and the stream proxy (`/proxy/ts`, `/proxy/vod`), without catch-up. REST API (JWT / API key) for DVR recordings |
| Addons | Stremio addon protocol: `manifest`, `catalog`, `meta`, `stream`, `subtitles` |
| Torrents | `TorrServerKit.xcframework` (TorrServer built with gomobile), started on `127.0.0.1:8091`; same HTTP API for remote servers |
| Player | `MPVKit` (LGPL build), `vo=gpu-next`, `gpu-context=moltenvk`, `hwdec=videotoolbox` |
| Images | Nuke with a 600 MB disk cache |

## Setting up

1. **Dispatcharr**: Settings → Dispatcharr → Add Server and sign in with your normal Dispatcharr **username and password** (or an API key). No XC password is needed: the app reads it from your account if there is one (admins without one get one created); otherwise it streams through Dispatcharr's own API and stream proxy (everything except catch-up). The full TV guide downloads in the background and refreshes every few hours.
2. **Addons**: Cinemeta and OpenSubtitles are installed by default. Paste any other addon's manifest link in Settings → Addons, or open a `stremio://` link.
3. **Metadata**: add a free TMDB key (themoviedb.org → Settings → API) for artwork, cast, trailers and trending. OMDb and Fanart.tv keys are optional.
4. **Torrents**: iPhone/iPad work out of the box. Apple TV needs a TorrServer address (e.g. `http://192.168.1.10:8090`).

## Building

Everything builds in GitHub Actions (see `.github/workflows/build.yml`). Every green build of `main` publishes a GitHub release with unsigned `.ipa` files for iOS and tvOS (sign/sideload them with AltStore, SideStore, Sideloadly, etc.) and signed Android APKs.

The Android apps update themselves from these releases (`core/Updates.kt`): they look when opened, every hour while used and every six hours otherwise, fetch the file while nothing plays, and install it once the app has been left. Android 12 and later don't ask, after StreamForge was allowed once to install apps; older versions ask each time. Settings → About turns it off.

Android APKs are signed with the sideload key in `android/app/streamforge-release.jks` (password in `android/app/build.gradle.kts`) so updates install over older versions. To use your own key, add `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_PASSWORD` secrets and replace the keystore.

Widgets, Top Shelf and iCloud sync rely on an App Group and iCloud entitlements; they work when the app is signed with a paid Apple Developer account that has those capabilities. Free sideloading usually strips them; everything else keeps working.

Locally (macOS with Xcode 16+, Go 1.25+, Node 20):

```bash
brew install xcodegen
bash scripts/build-torrserverkit.sh   # builds Frameworks/TorrServerKit.xcframework (~10 min, once)
xcodegen generate
open StreamForge.xcodeproj
```

If Metal API Validation crashes on HDR content in Debug, turn it off in the scheme's Run → Diagnostics (a known MoltenVK issue).

## Project layout

```
Sources/Shared/
  App/          entry point, tabs, routing, deep links
  Core/         HTTP, tolerant JSON decoding, storage, settings, shared models
  Dispatcharr/  XC + REST clients, library store (cached, deduped, grouped)
  Stremio/      addon protocol models and manager
  Metadata/     TMDB, OMDb, Fanart.tv, Trakt, merging service
  Torrent/      TorrServer client + embedded engine lifecycle
  Player/       libmpv wrapper, player model, player UI, source ranking
  Features/     Home, Live TV + Guide, Movies/Series, Detail, Search, Library, Settings
Sources/iOS, Sources/tvOS   small platform shims
```

## Licensing notes

MPVKit's LGPL build links mpv/FFmpeg dynamically-compatible static libraries; TorrServer is GPL-3.0. If you distribute builds, comply with those licenses (publish this source alongside your binaries).

The voice detector that lines up subtitles is StreamForge's own: a network of about 11,000 weights, taught on public-domain and Creative Commons films with [Silero VAD](https://github.com/snakers4/silero-vad) (MIT) as its teacher. Nothing of Silero VAD is in the apps. [scripts/subsync](scripts/subsync) holds how it was taught and tested. The Android app replaces one FFmpeg library of its player with one built from the same FFmpeg release plus the Matroska writer ([script](scripts/build-libavformat-android.sh), LGPL).

### October issue fixes

Android My List now includes removal with Undo. Poster-grid context previews and player trailer controls use native AVPlayer on Apple platforms; direct trailer media is supported, and YouTube native previews need an Invidious instance configured in Settings. See [issue changes and device QA](docs/ISSUES-QA.md) for behavior, regression coverage and current build-verification limitations.
