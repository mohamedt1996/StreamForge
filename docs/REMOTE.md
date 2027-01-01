# Phone remote

A phone or tablet controls StreamForge on a TV over the local network. All four apps speak the same
protocol: the TV app (Apple TV, Android TV) listens, the phone app (iPhone, iPad, Android) connects.
Nothing goes through a server.

## Finding a TV

The TV app advertises `_sfremote._tcp` with Bonjour while it is open. TXT record: `id` (random id of
this install), `v` (`1`). The service name is what the phone shows.

It listens on TCP port 47180, or on any other port when that one is taken. When the phone finds nothing
by name for 3 seconds (some routers and TV boxes drop multicast), it asks every address of its own /24
network on that port: `{"t":"who","v":1}`, answered with `{"t":"who","v":1,"id":…,"name":…}`. The person can
also type the address that the TV shows in Settings > Phone as TV remote. Older TV apps answer `who`
with `bye`; the phone then learns the id while pairing.

## Frames

Every message is a 4-byte big-endian length followed by that many bytes, at most 1 MiB (4 KiB before
the connection is encrypted). Frames hold UTF-8 JSON, sealed once the handshake is over. Byte strings
in JSON are standard base64. Public keys are P-256 points in uncompressed form (65 bytes), nonces are
32 random bytes. Unknown messages and fields are ignored.

## Pairing

Both screens show the same six digits; the person confirms on both. The phone commits to its key
before it sees the TV's, so somebody in between has one try in a million at matching numbers.

| | Message |
|---|---|
| phone | `{"t":"pair","v":1,"id":…,"name":…,"commit":sha256(phoneKey ‖ phoneNonce)}` |
| TV | `{"t":"pair","v":1,"id":…,"name":…,"key":tvKey,"nonce":tvNonce}` |
| phone | `{"t":"reveal","key":phoneKey,"nonce":phoneNonce}` |

The TV closes the connection when the commitment doesn't match.

- `secret` = ECDH x-coordinate (32 bytes)
- `code` = first 4 bytes, big endian, of `sha256("streamforge-remote-code" ‖ phoneKey ‖ tvKey ‖ phoneNonce ‖ tvNonce)`, modulo 1 000 000, six digits
- `pairKey` = HKDF-SHA256(secret, salt = phoneNonce ‖ tvNonce, info = `"streamforge-remote-pair" ‖ phoneId ‖ "|" ‖ tvId`), 32 bytes

The TV sends `{"t":"allowed"}` or `{"t":"denied"}` when the person answers there. The phone keeps
`pairKey` only when the TV allowed it **and** the person said on the phone that the numbers match.
Both store it encrypted (Keychain, Android Keystore). The connection then closes and the phone
connects normally. One pairing at a time.

## Connecting

| | Message |
|---|---|
| phone | `{"t":"hello","v":1,"id":phoneId,"key":fresh key,"nonce":…}` |
| TV | `{"t":"hello","v":1,"id":tvId,"key":fresh key,"nonce":…}`, or `{"t":"unknown"}` when it was never paired or was forgotten |

`material` = pairKey ‖ ECDH(fresh keys), salt = phoneNonce ‖ tvNonce. HKDF-SHA256 gives two 32-byte
keys: info `"streamforge-remote-phone"` for what the phone sends, `"streamforge-remote-tv"` for what
the TV sends. From here every frame is AES-256-GCM: ciphertext ‖ 16-byte tag, nonce = 4 zero bytes ‖
64-bit big-endian counter from 0 for each direction. A frame that doesn't open ends the connection,
so replayed, reordered or forged frames do nothing. The TV acts on nothing before a sealed frame opens.

## Phone to TV

| `t` | Fields | Effect |
|---|---|---|
| `ready` | | first sealed message; the TV answers with its state |
| `place` | `tab`, `screen`?, `query`?, `front`? | show the same page as the phone. Ignored while the TV plays, unless `front` is true: then the player closes |
| `play` | `item`, `episode`?, `source`?, `position`? (s), `upcoming`? | play; without `source`, open the title and let the TV choose |
| `channel` | `id`, `name` | tune a channel of the TV's own list |
| `catchup` | `id`, `name`, `start`, `end` (ms), `title` | play an earlier programme |
| `shake` | `on` | tell me about the big moments of the film, or no longer. See "Feeling the film". Only when the TV's `state` says `shake` |
| `do` | `what`, `value`? | see below |
| `ping` | | every 5 s; the TV answers `pong`. Either side gives up after 15 s of silence |
| `clock` | `at` | where exactly is the film? See "The film's clock". Only when the TV's `state` says `clock` |

`tab`: `home live movies series search activity settings`. `screen.kind`: `detail` (`item`),
`person` (`id`, `name`), `collection` (`id`, `name`), `catalog` (`addonId`, `type`, `id`, `name`),
`category` (`type`, `id`, `name`), `guide`, `recordings`, `calendar`.

`do.what`: `toggle`, `play`, `pause`, `seek` (s), `seekBy` (s), `next`, `previous`, `stop`,
`audio` (track id), `subtitle` (track id, -1 = off), `skip` (intro or credits), `volumeBy` (percent),
`up down left right ok back home`.

`item` and `episode` are the Item and episode objects of the sync protocol (server/PROTOCOL.md §3),
with `genres` added. `source`: `id`, `title`, `provider`, `detail`, `resolution`, `size`,
`bingeGroup`, `filename` and either `url` + `headers` or `torrent` (`infoHash`, `fileIdx`,
`filename`, `trackers`, `title`, `season`, `episode`). Downloads on the phone are never sent.

## TV to phone

`{"t":"state", …}` when something changes, at most twice a second: `tab`, `title` (open page),
`arrows` (whether the TV can move its selection; Apple TV doesn't let apps do that), `kids`, `clock` (true
when the TV answers `clock`), `shake` (true when the TV can find the big moments of a film), and while something plays `player`: `title`, `subtitle`, `poster`, `item`, `live`, `paused`, `buffering`,
`position`, `duration`, `next`, `skip`, `audio` and `subtitles` (`id`, `name`, `on`).

`{"t":"note","text":…}`: a short message to show, e.g. a channel the TV doesn't have.
`{"t":"bye"}`: the TV app is closing or this phone was forgotten.

With a kids profile on the TV, `play` and titles are refused unless the kids filter allows them, and
Settings still ask for the parent PIN.

## The film's clock

`state` rounds the position to whole seconds. A phone that does something in step with the picture asks for
it exactly:

| | Message |
|---|---|
| phone | `{"t":"clock","at":81234567.1}` |
| TV | `{"t":"clock","at":81234567.1,"now":5511223.9,"position":3121.0482,"rate":1,"film":4}` |

- `at`: anything the phone wants back, in ms of its own clock: when the question left.
- `now`: ms of the TV's own clock, which has nothing to do with the phone's or with the time of day.
- `position`: film seconds that are heard and seen at `now`, as the player knows it: the delay of the TV
  device's own sound output is taken into account, what the television or a soundbar adds after it is not.
- `rate`: film seconds a second: 1, another speed, or 0 while the film is paused, loads or waits for data.
- `film`: a number that changes with every title and source.

The TV answers at once, and not at all while it plays nothing or live TV. When the film starts, stops, jumps or
changes speed, it sends the same message without `at`, unasked, to phones that asked in the last 5 s.

How far apart the two clocks are follows from the quickest recent answer: `now` was the middle between the
question and the answer, give or take half the time it took. The moment the film would have been at 0,
`now - position / rate`, stays the same while it plays, so the middle of the last few answers evens out what the
player isn't sure of; more than 0.12 s off means that the film jumped. `FilmClock` (Swift and Kotlin) does both:
on the phone, call `RemotePhone.followFilm(true)`, then ask `RemotePhone.clock` for `position(at:)` or
`moment(of:)`, and plan again when `turns` changes. It asks 8 times quickly after every turn, then once a second.

## Feeling the film

A phone can shake with the explosions and engines of the film on the TV. Nothing in a film says where those are, so
the TV measures the sound while it plays it, about a second before it is heard (`PulseTap.kt`, `FilmPulse.kt`), and
sends each big moment in pieces to the phones that asked with `{"t":"shake","on":true}`:

`{"t":"shake","film":4,"at":3121.4,"step":0.04,"power":[62,88,95,90],"hit":true}`

- `film`, `at`: the film's number and its seconds, as in the film's clock. The phone plans the piece with
  `FilmClock.moment(of: at)`, skips what has passed already, and drops everything planned when `turns` changes.
- `step`: film seconds that each of `power` lasts; `power`: how strong, 0 to 100. Pieces of one moment follow
  each other without a gap.
- `hit`: it begins with a blow, such as an explosion, and not slowly like an engine.

The TV measures films and episodes only, and only while a phone asks. Everything else is the phone's business: the
strength, whether it can vibrate at all, and that iOS and Android only let the app in front do so, with the screen on.
Android TV can measure; Apple TV can't yet: its player library has no filter that does.
