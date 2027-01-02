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
| `radio` | `id`, `station` | play a radio station (the record of the sync protocol's `stations`), only when the TV's state says `radio` |
| `catchup` | `id`, `name`, `start`, `end` (ms), `title` | play an earlier programme |
| `do` | `what`, `value`? | see below |
| `ping` | | every 5 s; the TV answers `pong`. Either side gives up after 15 s of silence |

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
`arrows` (whether the TV can move its selection; Apple TV doesn't let apps do that), `kids`, and while
something plays `player`: `title`, `subtitle`, `poster`, `item`, `live`, `paused`, `buffering`,
`position`, `duration`, `next`, `skip`, `audio` and `subtitles` (`id`, `name`, `on`).

`radio` in `state`: whether the TV can play a station it is given.

`{"t":"note","text":…}`: a short message to show, e.g. a channel the TV doesn't have.
`{"t":"bye"}`: the TV app is closing or this phone was forgotten.

With a kids profile on the TV, `play` and titles are refused unless the kids filter allows them, and
Settings still ask for the parent PIN.
