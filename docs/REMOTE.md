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
| phone | `{"t":"hello","v":1,"id":phoneId,"key":fresh key,"nonce":…}`, with `"for":"sound"` for a connection that only carries the film's sound |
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
| `radio` | `id`, `station` | play a radio station (the record of the sync protocol's `stations`), only when the TV's state says `radio` |
| `catchup` | `id`, `name`, `start`, `end` (ms), `title` | play an earlier programme |
| `shake` | `on` | tell me about the big moments of the film, or no longer. See "Feeling the film". Only when the TV's `state` says `shake` |
| `do` | `what`, `value`? | see below |
| `ping` | | every 5 s; the TV answers `pong`. Either side gives up after 15 s of silence |
| `clock` | `at` | where exactly is the film? See "The film's clock". Only when the TV's `state` says `clock` |

`tab`: `home live movies series search activity settings`. `screen.kind`: `detail` (`item`),
`person` (`id`, `name`), `collection` (`id`, `name`), `catalog` (`addonId`, `type`, `id`, `name`),
`category` (`type`, `id`, `name`), `guide`, `recordings`, `calendar`, `radio`.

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
`position`, `duration`, `next`, `skip`, `audio` and `subtitles` (`id`, `name`, `on`, `lang`: the language as the
file writes it, `text`: true for subtitles that are letters and not pictures), `episode`, `file` and `size` (the
film's file, for finding subtitles that fit it), `shares` (see "Hearing the film").

`radio` in `state`: whether the TV can play a station it is given.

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

## Hearing the film

One TV, and everyone hears the film in their own language: the phone plays another of its soundtracks on
earphones, or reads its subtitles aloud, in step with the picture. The film's clock says where the picture is;
this section is about where the phone gets the sound from. Any number of phones can listen.

The TV reads the film once, for itself, and hands out what passes by: no phone downloads the film, and sources
that allow one connection keep working. For that the player opens the film through a small server inside the app
(`SoundTap`), which picks the sound and the text subtitles out of the bytes (`FilmScanner`) and keeps about as much
of them as the player has read ahead (`SoundStore`). The first phone makes the TV open the film again at the same
moment, a short wait; while phones listen, the next film opens that way from the start. `shares` in the state's
`player` says that this can work: MKV, WebM and MP4 (not fragmented), and HLS. Of HLS the TV only passes on the
address, because there every soundtrack can be read without the picture. Files of other kinds, live TV and a TV that
casts don't share.

A phone opens a second connection to the TV for it, with `"for":"sound"` in its `hello`, so that sound never
keeps the remote's messages waiting. Messages on that connection:

| | Message | |
|---|---|---|
| phone | `{"t":"hear","n":7,"film":4,"track":2,"at":3120.5}` | this soundtrack (`id` in the state's `audio`), from this moment on |
| phone | `{"t":"read","n":8,"film":4,"track":5,"at":3120.5}` | the same for a text track of `subtitles` |
| phone | `{"t":"hush"}` | enough |
| phone | `{"t":"ping"}` | every 5 s, as on the remote's connection |
| TV | `{"t":"sound","n":7,"film":4,"track":2,"zero":0}` | the answer: the sound follows |
| TV | `{"t":"sound", …, "zero":0,"url":…,"index":2,"headers":{…}}` | the answer for HLS: open this address, soundtrack number `index` |
| TV | `{"t":"sound", …, "none":true}` | not possible, or not just now: the phone may ask again after a few seconds |
| TV | `{"t":"line","n":8,"start":3121.2,"end":3123,"text":…}` | a subtitle, as soon as the TV has read it; `end` may be missing |
| TV | `{"t":"sound", …, "over":true}` | nothing follows: the film was opened anew, or is another one |

`n` is the phone's number for the question and comes back with everything that belongs to the answer, `film` is the
clock's. A new question ends the one before it. Times are film seconds; `zero` is what the file itself calls the
film's first moment, to be taken off the times inside the sound.

The sound itself comes in frames that begin with the byte 1 instead of JSON's `{`. Without that byte and put together
they are one Matroska file with a single track, as the film has it, not converted: header first, then a cluster for
each piece. Sound begins a little before `at`, and comes as fast as the TV reads the film. After a jump the phone asks again
when the player doesn't have that moment yet.

Staying in step, in `SoundStep` and `FilmSound` (iPhone): every 0.1 s the phone compares what its own player says is
heard with the clock. A difference under 6 ms is left alone, up to 0.25 s is made up by playing at most 1 % faster or
slower, and a larger one by a jump, which allows for what the last jump missed by. Two things no app can measure
are the delay of the television or soundbar behind the TV device, and that of some wireless earphones. The
listener sets them by ear in steps of 0.05 s, kept for each pair of earphones.

Reading aloud needs only the clock, so it works with every film and every TV app that answers `clock`: the lines come
from the film's own text subtitles when the TV shares it, otherwise from the phone's subtitle add-ons. The phone turns
them into sound some lines ahead with its own voices and says each one when it is due, a little faster when the next
one is near, and leaves out what would come more than 2 s late.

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
