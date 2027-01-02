# StreamForge Sync — protocol v1

A self-hosted server that keeps watch progress, library, addons, Dispatcharr servers and settings
in step across iPhone, iPad, Apple TV and Android, with accounts and per-device access control.

**Local-first.** Every app keeps working from its own on-device data. Sync is a background
exchange of *records*; a device that is offline simply catches up later. Nothing in the app ever
waits on the server.

All bodies are JSON (`Content-Type: application/json`). Times are **milliseconds since the Unix
epoch**. Authenticated calls send `Authorization: Bearer <device token>`.

Errors: `{"error": "human readable message", "code": "machine_code"}` with a 4xx/5xx status.
`401` = token missing/revoked (client signs out locally but **keeps its data**), `403` = scope
missing, `429` = rate limited (honour `Retry-After`).

---

## 1. Accounts, devices and access control

* **Users** have a role: `admin` or `member`. Each user has their own completely separate data.
  The first account is created by the setup page (or `STREAMFORGE_ADMIN_USER` /
  `STREAMFORGE_ADMIN_PASSWORD` env on first start). Admins create other users, and people
  can create a `member` account themselves (*New accounts* below).
* **Devices.** Every sign-in creates a device with its own random token (stored hashed with
  SHA-256 on the server). Devices can be listed, renamed, restricted and revoked at any time.
* **Scopes** (per device):
  * `read` — may pull records.
  * `write` — may push records.
  * `secrets` — may pull/push the `secrets` collection (Dispatcharr passwords, API keys, PINs,
    Trakt token). A device without it never receives a single secret.
  Default for a password sign-in: all three. Pairing approval can grant fewer.

### Sign in with password
`POST /api/auth/login`
```json
{"username": "mo", "password": "…", "device": {"name": "Mo's iPhone", "platform": "ios"}}
```
→ `200 {"token": "sf_…", "user": User, "device": Device}`
`platform` ∈ `ios`, `ipados`, `tvos`, `android`, `androidtv`, `web`.

### New accounts
`POST /api/auth/signup`, body and answer as for login. An admin chooses who may use it with
`PUT /api/admin/signup` `{"mode": "off" | "home" | "anyone"}` (`GET` reads it). Until then
`STREAMFORGE_OPEN_SIGNUP` decides: `true` = `anyone`, `false` = `off`, unset = `home`.
* `home`: private, loopback, link-local and 100.64.0.0/10 (Tailscale) addresses. Requests that came through a
  proxy don't count, unless `STREAMFORGE_TRUST_PROXY` is on and the forwarded address is one of these.
* `403 signup_disabled`, `409 username_taken`, `409 needs_setup` (no accounts yet: use `POST /api/setup`, whose
  account is the admin).
* `GET /api/setup` → `{"needsSetup", "openSignup", "name", "version"}`; `openSignup` is the answer for the caller.
* Login answers `401 no_account` instead of `invalid_credentials` when the name doesn't exist **and** the caller may
  create accounts. Apps then offer to create it, and ask for the password a second time, so that a mistyped name
  doesn't quietly become a second account.

### Dashboard in the apps
Phones and tablets show the web admin to admins, signed in with the device's own token (`sessionStorage.sf_token`).
The app sets `window.StreamForgeApp` = `{download(path, name), copy(text)}`, and the page then leaves out signing in
and out. TVs have a page of their own on the same endpoints.

### Pair a TV (no keyboard needed)
1. TV: `POST /api/auth/pair/start` `{"device": {...}}` → `{"pairId": "…", "code": "K7Q-4MX", "expiresIn": 600}`
   The TV shows the code (and the server URL).
2. Any signed-in device (phone app or the web admin):
   `POST /api/pair/approve` `{"code": "K7Q-4MX", "scopes": ["read","write","secrets"]}` → `200 {"device": Device}`
   (the new device belongs to the approver's user).
3. TV polls `GET /api/auth/pair/{pairId}` every 2 s:
   `202 {"status": "pending"}` · `200 {"status": "approved", "token": "…", "user": User, "device": Device}` · `410` expired/denied.

### Me / sign out
* `GET /api/me` → `{"user": User, "device": Device, "server": {"name": "...", "version": "1.0.0"}}`
* `POST /api/auth/logout` → revokes the calling device.

### Devices
* `GET /api/devices` → `{"devices": [Device]}` (own user's; admins may pass `?user=<id>`)
* `PATCH /api/devices/{id}` `{"name"?: "...", "scopes"?: [...]}` → `Device`
* `DELETE /api/devices/{id}` → `204` (token stops working immediately)

### Users (admin only)
* `GET /api/users` → `{"users": [User]}`
* `POST /api/users` `{"username", "password", "role"}` → `User`
* `PATCH /api/users/{id}` `{"password"?, "role"?, "disabled"?}` → `User` (disabling revokes all its devices)
* `DELETE /api/users/{id}` → `204` (deletes the user's data)
* Any user: `POST /api/me/password` `{"current", "new"}` → `204`

```
User   = {"id": "u_…", "username": "mo", "role": "admin", "disabled": false, "createdAt": 0}
Device = {"id": "d_…", "name": "Living room TV", "platform": "tvos", "scopes": ["read","write"],
          "createdAt": 0, "lastSeenAt": 0, "lastIp": "…", "current": true}
```

---

## 2. Sync

### Record
```json
{
  "collection": "progress",
  "id": "default|movie:tt0111161",
  "data": { ... } ,
  "deleted": false,
  "updatedAt": 1739999999999,
  "rev": 1234,
  "device": "d_…"
}
```
* `(collection, id)` identifies a record. `data` is collection-specific JSON (below); `null` when deleted.
* **Conflict rule: last writer wins by `updatedAt`** (the client's clock when the user made the
  change). The server stores a pushed record only if its `updatedAt` is greater than the stored
  one (ties: keep stored). The server clamps `updatedAt` to at most `now + 5 min`.
* `rev` is a server-wide, per-user monotonically increasing counter assigned when a record is stored.
* Deletions are tombstones (`deleted: true`), kept 180 days.

### Pull
`GET /api/sync?since=<rev>&limit=1000&wait=<0..55>`
→ `200 {"rev": 1300, "records": [Record], "more": false}`
* Returns records with `rev > since`, ordered by `rev`. `more: true` → call again with the returned `rev`.
* `wait` > 0 = long poll: if nothing is newer the server holds the request up to `wait` seconds and
  answers as soon as any device of the same user pushes.
* Records the device pushed itself are included (harmless; clients compare `updatedAt`).
* Without the `secrets` scope the `secrets` collection is filtered out.

**Signals.** Things that aren't records also change: shared lists, or the channels inside a playlist. A
client that adds `&seen=<n>` learns of them through the same request:
`{"rev", "records", "more", "seen": 12, "changed": ["lists", "channels:<uuid>"]}`.
* `seen` is the newest signal number; send it back next time. `changed` lists what changed after the
  number sent, each once however often it changed. A change ends a waiting long poll.
* Start with `seen=-1` after launch (everything is loaded fresh then): nothing is listed, only the current
  number is returned. Keep the number while in the background, so what was missed arrives on return.
* A number higher than the server's (restored backup) lists everything.

| `changed` | Reload |
|---|---|
| `lists` | `GET /api/lists` (§13) |
| `requests` | `GET /api/requests` (§13) |
| `recordings` | `GET /api/recordings` if shown (§11): one was planned, started, ended or deleted |
| `limits` | ask `POST /api/playing` again if something plays (§12) |
| `channels:<uuid>` | the channels of that playlist (§7) |
| `guide:<uuid>` | the guide of that playlist (§7) |

Clients ignore topics they don't know. Without `seen` in the request the answer has neither field.

### Push
`POST /api/sync` `{"records": [ {collection, id, data, deleted, updatedAt} ]}` (≤ 500 per call)
→ `200 {"rev": 1310, "results": [{"collection","id","status": "applied"|"stale", "rev": 1309}]}`
* `stale` = server already has a newer version; the client should take the server copy on its next pull.
* Max 256 KB per record `data`, 2 MB per request.

### Client algorithm (both platforms)
1. Keep `lastRev` and an **outbox** of local changes (collection, id, data, deleted, updatedAt) on disk.
2. Every local change → upsert into the outbox (replacing an older entry for the same key) → push
   debounced ~3 s. Remove outbox entries that came back `applied` or `stale`.
3. Pull loop while the app is in the foreground: `GET /api/sync?since=lastRev&wait=50`; apply each
   record only if its `updatedAt` > the local copy's `updatedAt` (keep a per-record `updatedAt` map
   locally); save `lastRev`. On network errors back off 5 s → 60 s; start over at once when
   the network returns or changes, or the app comes back to the foreground.
4. **First sign-in on a device:** queue *every* local record into the outbox (so nothing on this
   device is lost), then pull from `since=0`; LWW decides each record.
5. Applying remote records must not re-queue them in the outbox.
6. Sign-out keeps all local data.

---

## 3. Collections

`profile` is the local profile UUID (lowercase) or `"default"` for single-profile setups.

### Canonical item key (shared by both platforms)
* Movie/series with an IMDb id: `movie:tt0111161`, `series:tt0944947`
* else TMDB: `movie:tmdb:278`
* else Dispatcharr: `movie:dispatcharr:<serverUUID>:<streamId>`, `series:dispatcharr:<serverUUID>:<seriesId>`
* else addon meta id: `series:meta:<metaId>`
* Episode: series key + `:s<season>e<episode>` e.g. `series:tt0944947:s1e2`

### Item (embedded so another device can show the card without fetching anything)
```json
{"key": "movie:tt0111161", "type": "movie"|"series", "title": "…", "year": 1994,
 "poster": "https://…", "backdrop": "https://…", "logo": "https://…",
 "imdbId": "tt0111161", "tmdbId": 278, "runtimeMinutes": 142,
 "origin": {"kind": "dispatcharrMovie"|"dispatcharrSeries"|"addon"|"tmdb"|"other",
            "serverId": "uuid", "streamId": 12, "ext": "mkv", "addonId": "…", "metaId": "…", "metaType": "movie"}}
```
Unknown fields are ignored; missing optional fields are fine.

| collection | id | data |
|---|---|---|
| `progress` | `<profile>\|<itemKey or episodeKey>` | `{"profile", "item": Item, "episode": {"season", "episode", "title", "still", "dispatcharrEpisodeId", "ext"}?, "position": secs, "duration": secs}` |
| `watched` | `<profile>\|<itemKey or episodeKey>` | `{"profile", "key"}` — delete = unwatched |
| `favorites` | `<profile>\|<itemKey>` | `{"profile", "item": Item, "addedAt": ms}` — delete = removed |
| `channels` | `<profile>\|<serverUUID>\|<channelId>` | `{"profile", "serverId", "channelId", "favorite": true}` — delete = unfavourited |
| `stations` | `<profile>\|<station id>` | `{"profile", "name", "url", "picture"?, "country"?, "tags"?, "codec"?, "bitrate"?, "addedAt"}` — favourite radio stations; the id is radio-browser.info's `stationuuid`. Stations of a playlist are `channels`. Delete = unfavourited |
| `addons` | transport (manifest) URL | `{"transportUrl", "name", "enabled": true, "order": 0}` — clients fetch the manifest themselves |
| `servers` | Dispatcharr server UUID (lowercase) | `{"name", "url", "username", "authMode": "xc"|"web"|"apiKey", "order": 0}` |
| `profiles` | profile UUID | `{"name", "avatar", "color", "kids": false}` |
| `settings` | key below | `{"value": any}` |
| `secrets` | `server:<uuid>`, `key:tmdb`, `key:omdb`, `key:fanart`, `trakt`, `pin:<profile>`, `parentPin` | `{"xcPassword","webPassword","apiKey"}` / `{"value": "…"}` / Trakt token object |
| `dismissed` | `<collection>\|<id>` of a managed item, e.g. `addons\|https://…/manifest.json`, `servers\|<uuid>`, `settings\|seekStep` | `{"collection", "id", "dismissedAt": ms}` — the user removed an admin-managed item from their account (§5 *Dismissals*); delete = restore it |

Synced `settings` keys (each client maps those it has; others are ignored):
`metadataLanguage`, `metadataSource`, `maxResolution`, `excludeCam`, `streamSort`, `autoplayNext`,
`resumePlayback`, `seekStep`, `skipIntros`, `autoSkip`, `audioLanguage`, `subtitleLanguage`,
`autoSubtitles`, `subtitleScale`, `hideAdult`, `trailerAutoplay`, `torrentMode`, `remoteTorrServer`.
Device-specific things (active server, active profile, hardware decoding, last channel) never sync.

---

## 4. Server

* Single Go binary / Docker image `ghcr.io/mohamedt1996/streamforge-sync`, SQLite in `/data`.
* Env: `STREAMFORGE_ADDR` (`:8484`), `STREAMFORGE_DATA` (`/data`), `STREAMFORGE_ADMIN_USER`,
  `STREAMFORGE_ADMIN_PASSWORD`, `STREAMFORGE_OPEN_SIGNUP`, `STREAMFORGE_NAME`,
  `STREAMFORGE_TRUST_PROXY` (use `X-Forwarded-For`).
* The `secrets` collection is encrypted at rest (AES-256-GCM, key in `/data/secret.key`).
* Web admin at `/`: sign in, approve TV pairing codes, manage devices/scopes, users (with a per-user
  detail page), Dispatcharr connections, the addon library, default settings (§5), change password.
* Dispatcharr credentials of admin assignments are encrypted at rest like the `secrets` collection.
* `GET /healthz` → `ok`. Put it behind HTTPS (reverse proxy) when exposed outside your LAN.

---

## 5. Admin-managed configuration

Admins can manage Dispatcharr connections, addons and settings centrally on the server and push
them to specific users. The server materialises them as **ordinary records** in each affected
user's store, so clients need no new endpoints: they pull them like anything else.

| what the admin manages | records written into the user's store |
|---|---|
| Dispatcharr connection assigned to the user | `servers/<uuid>` `{"name","url","username","authMode","order","managed":true}` and `secrets/server:<uuid>` `{"xcPassword","webPassword","apiKey"}` (the user's own credentials for that connection) |
| Addon from the library (assigned to the user, or to all users) | `addons/<transportUrl>` `{"transportUrl","name","enabled":true,"order","managed":true}` |
| Managed setting | `settings/<key>` `{"value": any, "managed": true}` |

* Every write gets `updatedAt = max(now, stored updatedAt + 1)`, a new `rev` and wakes the user's
  long polls; `device` is `"server"`.
* Pulled records that are managed also carry a top-level `"managed": true` (clients may use it to
  hide delete/edit controls). The `secrets` collection is still filtered for devices without the
  `secrets` scope.
* **Removal.** Unassigning a connection or addon, deleting it, or switching an addon off "all
  users" writes **tombstones** (`servers` + `secrets`, or `addons`) for the affected users. Releasing
  a managed setting re-writes `settings/<key>` as `{"value": …}` (same value, no longer managed).
  Afterwards the user owns those ids again.
* **Enforcement.** A push to a managed record from a device whose user is not an admin is not
  stored. Instead the server re-stamps the stored copy (`updatedAt = max(now, incoming.updatedAt + 1,
  stored.updatedAt + 1)`, new `rev`) and answers `stale`; the device then pulls the managed version
  back (it is newer than its local change) and restores it. Admins' own devices may change managed
  records of their own account normally (the next admin change to that configuration overwrites them).
  Exception: removals the user confirmed, see *Dismissals*.
* **Dismissals** ("Continue without it"). A user may remove a managed `servers`, `addons` or
  `settings` item from their own account. The apps only do this after an explicit confirmation
  (removing the item → *Set up by your server* → *Remove from this account*, or *Continue without it*
  when sync brings back an item the user had removed). The device pushes, in one batch:
  * `dismissed/<collection>|<id>` `{"collection","id","dismissedAt"}`, and
  * the item's change: a tombstone for `servers/<uuid>` (+ `secrets/server:<uuid>`) or
    `addons/<transportUrl>`; for a setting the user's own value `settings/<key>` `{"value": …}`
    (no `managed`). Clients use `updatedAt = max(now, known updatedAt + 1)`.

  When a push contains a dismissal (or the user already has an active one) for the item, a member's
  change to the managed record is accepted like any other push (LWW) and the record stops being
  managed. After storing a changed `dismissed` record the server reconciles the user: while the
  dismissal exists (not deleted) the item is left out of that user's managed configuration —
  servers (with their secrets) and addons are tombstoned, settings are released (§5 *Removal*) —
  even if the device's own change came back `stale`. Edits of managed records **without** a
  dismissal keep being refused (*Enforcement*).

  A dismissal ends when:
  * the user restores the item (*Restore from sync*): the device pushes a tombstone for
    `dismissed/<collection>|<id>`; the server writes the managed record again (new `updatedAt`
    and `rev`), so it reaches all the user's devices;
  * the admin pushes it again (`POST /api/admin/users/{id}/dismissed/restore`), assigns the
    connection/addon to the user anew (a *new* assignment), or sets that managed setting for the
    user (per-user settings, or *apply defaults*) — the server tombstones the dismissal and writes
    the item;
  * the item stops being assigned to the user — the server tombstones the dismissal, so a later
    assignment reaches the user normally.

  Clients keep the set of managed `(collection, id)` keys from pulled records (the top-level
  `managed`) and the active `dismissed` ids. When a pull brings back a managed record for an item the
  user had removed on this device (not via a dismissal, e.g. while sync was off), the apps don't
  re-add it silently: they hold it and ask once, for all such items, *Restore from sync* (apply the
  held records) or *Continue without it* (push dismissals as above).
* **Addon ids** are normalised exactly like the apps do: trim; `stremio://` → `https://`; add
  `https://` when there is no scheme; strip trailing `/` and `/manifest.json`; append
  `/manifest.json`; percent-encode (UTF-8, upper-case hex) every character that is not an ASCII
  letter/digit or one of ``-._~!$&'()*+,;=:@/?#%[]`` — e.g.
  `stremio://torrentio.strem.fun/sort=size|qualityfilter=cam` →
  `https://torrentio.strem.fun/sort=size%7Cqualityfilter=cam/manifest.json`.
* "All users" addons and the default settings are applied to users created later (setup, admin
  creation, open sign-up). Default settings reach existing users only via *apply*.

### Endpoints (admin only, every change is written to the activity log)

Credentials are write-only: responses only say whether each is set
(`hasXcPassword`, `hasWebPassword`, `hasApiKey`).

**Dispatcharr connections**
* `GET /api/admin/dispatcharr` → `{"servers": [Server]}`
* `POST /api/admin/dispatcharr` `{"name", "url", "id"?: uuid, "order"?}` → `Server`
* `PATCH /api/admin/dispatcharr/{id}` `{"name"?, "url"?, "order"?}` → `Server` (rewrites records of assigned users)
* `DELETE /api/admin/dispatcharr/{id}` → `204` (tombstones for assigned users)
* `PUT /api/admin/dispatcharr/{id}/users/{userId}` `{"authMode"?: "xc"|"web"|"apiKey", "username"?, "xcPassword"?, "webPassword"?, "apiKey"?}` → `Assignment`.
  Creates or updates the assignment; omitted fields keep their value, `""` clears a credential.
* `DELETE /api/admin/dispatcharr/{id}/users/{userId}` → `204`

```
Server     = {"id": "uuid", "name", "url", "order", "createdAt", "updatedAt", "assignments": [Assignment]}
Assignment = {"serverId", "serverName", "serverUrl", "userId", "user": "<username>", "authMode",
              "username": "<Dispatcharr account>", "hasXcPassword", "hasWebPassword", "hasApiKey", "updatedAt"}
```

**Addon library**
* `GET /api/admin/addons` → `{"addons": [Addon]}`
* `POST /api/admin/addons` `{"url", "name"?, "allUsers"?, "order"?, "users"?: [userId]}` → `Addon`.
  The manifest is fetched server-side (5 s timeout) for name/logo/description; failure is recorded
  in `fetchError` and doesn't block. `409 addon_exists` (with `id`) if the normalised URL is already in the library.
* `PATCH /api/admin/addons/{id}` `{"name"?, "allUsers"?, "order"?}` → `Addon`
* `POST /api/admin/addons/{id}/refresh` → `Addon` (fetch the manifest again)
* `DELETE /api/admin/addons/{id}` → `204`
* `PUT` / `DELETE /api/admin/addons/{id}/users/{userId}` → `204`

```
Addon = {"id": "a_…", "transportUrl", "name", "customName", "manifestName", "manifestId", "version",
         "description", "logo": "data:image/…" | "", "allUsers", "order", "fetchedAt", "fetchError",
         "createdAt", "updatedAt", "users": [{"id", "username"}]}
```

**Settings** (keys and value types: §3)
* `GET /api/admin/settings` → `{"keys": [{"key","label","type","options"?,"min"?,"max"?}], "defaults": {key: value}}`
* `PUT /api/admin/settings/defaults` `{"values": {key: value | null}}` → same as GET (`null` removes a default)
* `POST /api/admin/settings/defaults/apply` `{"users"?: [userId]}` → `{"users": n}` — writes the
  defaults as managed settings of existing users (all users when omitted)
* `PUT /api/admin/users/{id}/settings` `{"values": {key: value | null}}` → `{"settings": [UserSetting]}` (`null` releases)

**Per user**
* `GET /api/admin/users/{id}` → `{"user", "devices", "stats", "dispatcharr": [Assignment], "servers": [...],
  "addons": [{"transportUrl","name","enabled","order","managed","libraryId","logo","source": "all"|"direct"|""}],
  "libraryAddons": [...], "settings": [UserSetting]}` where
  `UserSetting = {key, label, type, …, "value": <synced value>|null, "managed", "managedValue"|null}`
* The user detail also has `"dismissed": [{"collection": "servers"|"addons"|"settings", "id", "name", "dismissedAt"}]`
  — managed items the user removed (*Removed by user* in the web admin).
* `POST /api/admin/users/{id}/dismissed/restore` `{"collection", "id"}` → `204` ("Push again"):
  ends the dismissal and writes the item to the user again. `404` if there is no such dismissal.
* `POST /api/admin/users/{id}/copy` `{"from": userId, "addons"?: true, "servers"?: true, "settings"?: true}`
  → `{"addons": n, "servers": n, "settings": n}` — assigns the other user's current addons,
  Dispatcharr servers (with their credentials; connections are created for servers the library
  doesn't know yet, keeping their UUID) and synced settings as managed configuration.
* `POST /api/users` additionally accepts `"dispatcharr": [{"serverId","authMode","username","xcPassword"?,"webPassword"?,"apiKey"?}]`
  and `"addons": ["a_…"]` to assign right away.


## Progress conflict extension (optional, backward compatible)

Updated clients send `baseRev` on `progress` pushes: the revision of that record last
observed from the server (0 when it has never been observed). Keep this revision when
replacing an unsent edit in the outbox. Store revisions from pulls and applied push
results independently of local optimistic timestamps.

If another device has replaced that base revision, the server retains the current
record, returns `stale`, and republishes the winner with a new revision and timestamp
so existing timestamp-based pull/apply logic converges. This also protects progress
tombstones. Changes following the same device's writes remain timestamp ordered.
A seek backward or restart based on the current revision is allowed: progress is
never merged by taking the maximum position. Clients without `baseRev` retain the
original last-write-wins behavior. Deploy the updated server and Apple/Android clients together
for this protection. Older clients remain compatible but do not send revision guards.

## Operations endpoints (admin)

- `GET /api/admin/operations`: database health, version, server-wide counts, recent
  device contacts (15 minutes), SQLite file size, latest backup time.
- `GET /api/devices`: now also returns `lastSyncAt`, initially 0 for older devices.
  This records a successful sync request, not playback or client-side application.
- `GET /api/admin/backups`: completed archives, daily schedule, retention count.
- `POST /api/admin/backups`: create a consistent snapshot, returning archive metadata.
- `PUT /api/admin/backups/schedule`: `{ "daily": true }` enables the hourly scheduler's
  daily backup check. Default off; the next due check runs within an hour or at startup.
- `GET /api/admin/backups/{name}`: download an archive.
- `POST /api/admin/dispatcharr/{id}/users/{userId}/test`: test saved credentials with
  an 8-second deadline. Returns `ok`, safe `message`, `latencyMs`, `checkedAt`.

Backup and provider-test endpoints additionally require the device's `secrets` scope.
Connection tests do not follow redirects or expose raw upstream responses. A successful
probe verifies authentication from the server; it does not prove device connectivity
or that every stream plays. Existing addon refresh tests manifest connectivity.

---

## 6. Watch together

Two or more signed-in devices, of the same or of different users, watch the same movie or episode in
step. The server only relays *what* is playing and *where*; every device plays its own source.
Rooms are kept in memory, so a restart ends them. All calls need a device token, no scope.

* `POST /api/watch` `{"item": Item, "positionMs": 61000, "paused": false}` → `201 Room`. The caller
  is in the room; `code` (`"K7Q-4MX"`) is what the others type. A device is in one room at a time.
* `GET /api/watch/{code}?rev=<rev>&wait=<0..55>` → `200 Room`. Joins the room when the caller isn't in
  it. With `wait` it answers as soon as `rev` changes. It is also the sign of life: a device that
  sends nothing for 90 s is out.
* `POST /api/watch/{code}` `{"positionMs", "paused", "item"?}` → `200 Room`. Anyone may play, pause,
  seek or move on to another title.
* `DELETE /api/watch/{code}` → `204`, leaves. A room without anyone in it ends after 15 minutes.

`404` = wrong code or ended; 10 wrong codes in 15 minutes give `429`. At most 20 devices per room (`409`).

```
Item = {"type": "movie" | "series", "title": "…", "year": 2008, "imdbId": "tt…", "tmdbId": 1396,
        "season": 1, "episode": 2, "episodeTitle": "…"}      // imdbId or tmdbId is required
Room = {"code": "K7Q-4MX", "rev": 7, "stateRev": 4, "item": Item, "positionMs": 75000, "paused": true,
        "by": "sam", "byYou": false, "members": [{"name": "mo", "you": true}, {"name": "sam"}]}
```
`positionMs` is where the room is at the moment of the answer, so no clocks are compared.
`stateRev` changes only with the item, position or pause state; `rev` also when someone joins or leaves.
Clients follow a new `stateRev`, and seek when they are more than 3 s off while playing.

---

## 7. Playlists

A user's own M3U playlists. The server downloads playlist and guide and offers the live channels
through the Xtream Codes calls the apps already use, so clients need no new code: a playlist with at
least one channel is a managed `servers/<uuid>` record (§5) named after its label, `authMode` `xc`, with
`url` `<address>/playlists/<uuid>`, plus `secrets/server:<uuid>`. Dismissing it in an app works like any
managed server; the next `PATCH` of the playlist brings it back.

### Managing (owner only)
Changes need the `write` and `secrets` scopes and are limited to 40 per 15 minutes per user, 20 playlists each.

* `GET /api/playlists` → `{"playlists": [Playlist]}`
* `POST /api/playlists` `{"label", "url" | "content", "guide"?, "address", "order"?, "connection"?}` → `Playlist`; loading
  goes on in the background (`loading`).
* `PATCH /api/playlists/{id}` any of the same fields → `Playlist`. Empty `url`/`content` keep what is
  saved; `guide: ""` clears the entered guide link.
* `POST /api/playlists/{id}/refresh` → `Playlist`
* `DELETE /api/playlists/{id}` → `204` (tombstones the records)
* `PATCH` also takes `addUrl` / `addContent` (another playlist under the same label), `removeSource`
  (an id from `extra`) and `checkDaily`. For guides: `addGuide` (another link, at most 5), `removeGuide`
  (an id from `guides`) and `guideOrder` (all ids, best first).
* `GET /api/playlists/{id}/channels` → `{"channels": [{"id", "num", "name", "original", "group", "source",
  "hidden", "state": ""|"ok"|"failing"|"dead"|"blocked", "guide", "logo", "guideRef", "guideName", "byHand",
  "country", "languages": ["…"], "quality", "from", "headers"?}], "groups": ["…"], "edits": Edits, "canConnect"}`. `from`
  names the playlist a channel is in when there are several under the label. `headers` are its connection settings
  without those in `edits`; they, and those in `edits`, are only there with the `secrets` scope (`canConnect`).
* `PUT /api/playlists/{id}/edits` `Edits` → `Playlist`. Replaces all edits; they are kept apart from the
  source, so a refresh keeps them. From a device without the `secrets` scope, channels keep the `headers` they have.
* `GET /api/playlists/{id}/guide-channels?q=` → `{"channels": [{"ref", "name", "host"}], "total"}`: the
  channels of the playlist's guides, to match one by hand.
* `POST /api/playlists/{id}/check` → tests every channel in the background, one at a time per host.
  A channel is `dead` after two failures in a row; `blocked` means it refused the server's location and
  may still play on a device.
* `PUT /api/playlists/{id}/shares` `{"users": ["<userId>"]}` → `Playlist` (admin, own playlists). Everyone
  gets the playlist as a managed server with a password of their own.

```
Playlist = {"id", "label", "address", "source": "<host of the link>"|"file", "guideLink": "<host>"|"", "guides": [{"id", "host"}],
            "guideSource": "link"|"playlist"|"", "order", "channels", "skipped", "guideChannels",
            "error", "guideError", "loading", "removed", "checkedAt", "loadedAt", "createdAt",
            "extra": [{"id", "host"}], "shared": ["<userId>"], "checkDaily", "hideDead", "healthAt",
            "dead", "blocked", "checking", "ownSettings", "connection"?: {"useOwn", "headers": Headers}}
Headers = {"<header>": "<value>"}
Edits = {"channels": {"<channel id>": {"hide", "name", "group", "num", "logo", "guide", "shift", "headers": Headers}},
         "groups": {"<group in the source>": {"hide", "name"}}, "order": ["<shown group>"], "hideDead", "shift"}
```
A channel's `guide` is a `ref` from `guide-channels`, `"-"` for no guide, or empty to match by itself.
`shift` moves programmes by minutes (at most 720 either way); a channel's comes on top of the playlist's.
Links are write-only: only their host is returned.

* **Connection settings** are the request headers to open a channel with. For each header the first of these counts:
  the channel's `edits`, what the playlist names (unless `connection.useOwn` is false), `connection.headers`.
  `ownSettings` counts the channels whose playlist names some. Read from a playlist, the nearest to the address first:
  `address|User-Agent=…&Referer=…` (URL-encoded or not, `!` in front of a name is dropped); on lines between the
  channels `#EXTVLCOPT:http-user-agent=…`, `http-referrer`, `http-origin`, `http-cookie`, `http-header=Name: value`,
  `#EXTHTTP:{"Name": "value"}` and `#KODIPROP:inputstream.adaptive.stream_headers=…` (also `manifest_headers`,
  `common_headers`); attributes of `#EXTINF` and then of `#EXTM3U` (`user-agent`, `http-user-agent`, `referrer`, …).
  At most 12 a channel, values in printable ASCII up to 4096 characters. Left out, or `400` when entered: what belongs
  to the connection (`Host`, `Range`, `Connection`, …) and what claims another place (`X-Forwarded-*`, `X-Real-IP`, …).
  The server uses them for the channel check and recordings, and `connection.headers` also to load the playlist and a
  guide on the same host. A change signals `channels:<id>`.
* **Guide.** The entered links when there are any, a channel taking the first one that covers it, otherwise up to 5 links from the `#EXTM3U` line (`url-tvg`, `x-tvg-url`,
  comma separated). Programmes match channels by `tvg-id`, then `tvg-id` without `@variant`, then name.
  From 1 day back to 8 days ahead is kept. A guide named by one of several playlists under a label goes to
  that playlist's channels first; others only borrow it while their own guide doesn't cover them.
* **No overlaps.** On each channel programmes listed twice are kept once, one that runs into the next is cut
  at its start, and one without an end lasts until the next (at most 4 hours). The apps do the same with
  any other guide.
* **Logos.** The edited one, then the playlist's, then the guide's `<icon>`.
* **Channel ids** derive from `tvg-id` and name, so favourites survive changed stream addresses.
* **Fetching.** Only `http(s)`, at most 5 redirects, 64 MB per playlist and 400 MB per guide
  (decompressed). The resolved address of every connection is checked: link-local and multicast
  addresses are never allowed; private and loopback ones only for an admin's playlist, and only on the
  host that was typed (not one it redirects to, or a guide link found inside the playlist on another host).

### Used by the apps
`username` / `password` as in the synced records; a wrong password answers `401`.

* `GET /playlists/{id}/player_api.php` — sign-in, `get_live_categories`, `get_live_streams`; film and
  series lists are empty.
  To filter by, `get_live_streams` adds to a channel, where it is known: `sf_state` (the last check: `ok`,
  `failing`, `dead`, `blocked`), `sf_country` (ISO 3166, `"GB"`), `sf_languages` (`["Arabic", "en"]`, as the playlist
  has them) and `sf_quality` (`4k`, `fhd`, `hd`, `sd`). They come from `tvg-country`, `tvg-language`, the end of the
  `tvg-id` (`BBCOne.uk`), a prefix (`UK: …`) and the name (`(1080p)`, `HD`). Other servers don't send them: apps then
  read the quality from the name and offer no filter for the rest. A check that changes a result signals `channels:<id>`.
  Each stream's `direct_source` is the channel's own address; the apps save it (encrypted) and play from
  it, so a playlist also works while this server can't be reached. They ask `/live/…` when an address fails.
  `sf_headers` (`{"User-Agent": "…"}`), where there are any, are the channel's connection settings: to be sent with every
  request for it, its lists, keys and pieces included, and saved like the address. They hold for `/live/…` too.
  Links can hold sign-ins: only devices with the `secrets` scope get this password.
* `GET /playlists/{id}/xmltv.php` — the guide, only for channels of this playlist.
* `GET /playlists/{id}/live/{username}/{password}/{streamId}` — `302` to the channel's own address.

---

## 8. Two-step sign-in, invites, guests

* `GET /api/me/twostep` → `{"enabled", "recoveryLeft"}`
* `POST /api/me/twostep` `{"password"}` → `{"secret", "link": "otpauth://…"}`, then
  `POST /api/me/twostep/enable` `{"code"}` → `{"recoveryCodes": [8 codes]}`, shown once, each works once.
* `POST /api/me/twostep/disable` `{"password"}` → `204`. An admin turns it off for someone with
  `PATCH /api/users/{id}` `{"resetTwoStep": true}`.

`POST /api/auth/login` takes `code` (6 digits, or a recovery code). When the password is right and the
code is missing or wrong it answers `401` with error code `code_required`. Clients without a code field work
too: the 6 digits go right after the password. A code works once. Pairing a TV needs no code.

* `POST /api/admin/invites` `{"note", "days": 1..90, "guestUntil"?, "dispatcharr"?, "addons"?, "playlists"?}`
  → `{"id", "token"}`; the link is `<server>/#/invite?t=<token>`. `GET` lists them without tokens, `DELETE
  /api/admin/invites/{id}` withdraws one.
* `GET /api/invite/{token}` → `{"server", "guestUntil"}`; `POST` `{"username", "password", "device"?}`
  creates the account and answers like login. A link works once.

A user with `expiresAt` (ms, `PATCH /api/users/{id}`; `0` = never) is a guest: at that time the account
is disabled and its devices are signed out.

---

## 9. Messages

Telegram and email. The admin enters a bot token and/or a mail server; each user connects themself.

* `GET` / `PUT /api/admin/notify` — `telegramToken`, `smtpHost`, `smtpPort`, `smtpUser`, `smtpPassword`,
  `smtpFrom`. Token and password are write-only; `""` turns a channel off.
* `GET` / `PUT /api/me/notify` — what to be told about: `problems`, `episodes`, `requests`.
* `POST /api/me/notify/telegram` starts linking and returns the bot's link; `{"confirm": true}` finishes it.
  `POST /api/me/notify/email` `{"email"}` mails a code, `{"code"}` confirms it.
* `POST /api/me/notify/test`

A problem is told once when it starts and once when it is over. New episodes are looked up every 3 hours
in Cinemeta for favourite series and series watched in the last 60 days; only IMDb ids leave the server.

---

## 10. Backup copies, restore, update notice

* `GET` / `PUT /api/admin/backups/offsite` — `{"kind": "webdav"|"s3", "url", "user", "password", "region",
  "passphrase"}`, or `{"off": true}`. The newest backup is copied encrypted (`.sfbackup`: AES-256-GCM in
  chunks, key from the passphrase). Password and passphrase are write-only.
* `POST /api/admin/restore` — body: a backup ZIP or `.sfbackup`; header `X-Restore`: base64 of
  `{"password", "passphrase"}`. The present state is backed up first. → `{"restarting": true}`; the server
  checks the file, restarts and swaps it in. The replaced files stay in `before-restore/`.
* `POST /api/setup/restore` — the same on a server without users; only `passphrase` is needed.
* `GET /api/admin/update` — the newest release on GitHub, checked twice a day.

---

## 11. Recordings

The server records live channels of the user's playlists (§7) and synced Dispatcharr servers with an XC
sign-in, with every app closed. Scheduling needs the `secrets` scope and, for members, the admin's
permission. DRM-protected streams are refused.

* `GET /api/recordings` → `{"recordings": [Recording], "allowed", "members", "limitGb", "usedBytes"}`
* `POST /api/recordings` `{"serverId", "channelId", "channel", "title", "startAt", "stopAt", "pad"}` →
  `Recording`. `serverId` is the id of the `servers` record. `pad` starts 1 minute early and ends 3 late.
  At most 12 hours, 60 days ahead, 100 planned per user, 4 at once.
* `POST /api/recordings/{id}/stop`, `DELETE /api/recordings/{id}` → `204`
* `PUT /api/admin/recordings` `{"members": bool, "limitGb"}`
* `GET <path>` — the file, with ranges, also while it is still recording. `path` holds a secret and needs
  no token, so players can open it; it is only given to devices with the `read` scope.
* `GET /api/record/rules` → `{"rules": [Rule]}`, `POST /api/record/rules` `{"serverId", "channelId",
  "channel", "title", "keep"}` → `Rule`, `DELETE /api/record/rules/{id}` → `204` (planned ones are
  cancelled, files stay). A rule records every airing of a title on a channel. The guide is checked hourly
  for the next 7 days; an episode already recorded is left out when the guide gives its number or
  subtitle. `keep` above 0 keeps only the newest ones.
* `GET /api/record/sources`, `…/{server}/channels`, `…/{server}/channels/{channel}/guide` — for picking a
  channel on the web page.

```
Recording = {"id", "serverId", "channelId", "channel", "title", "startAt", "stopAt",
             "status": "scheduled"|"recording"|"done"|"partial"|"failed", "error", "bytes", "path", "series": bool}
Rule = {"id", "serverId", "channelId", "channel", "title", "keep", "error", "planned"}
```

---

## 12. Watch time, history and limits

* `POST /api/playing` `{"profile", "seconds", "zone", "kind": "movie"|"series"|"live"|"other", "key",
  "title", "detail"}` → `{"allowed", "reason"?, "message"?, "remaining"?, "until"?, "day"}`.
  Sent when a player opens and about once a minute while something plays. `seconds` is what was watched
  since the last report that arrived (`0` only asks); `zone` an IANA name; `profile` the id of the
  `profiles` record. `remaining` = seconds left today, `until` = end of the allowed hours (ms).
  When not allowed, clients stop and show `message`. Offline they keep to the last answer of `day`, so
  limits are a household agreement and not a security boundary.
* `GET /api/history[?user=]` — time per profile and day, latest titles and limits. Everyone sees their
  own; an admin sees everyone's. `DELETE` forgets one's titles and earlier days, not today's time.
* `PUT /api/limits/{profile}[?user=]` `{"minutes", "from": "07:00", "to": "20:00", "zone"}` or
  `{"addToday": 30}`. Needs the `secrets` scope.

---

## 13. Shared lists and requests

Titles are `{"type": "movie"|"series", "title", "year"?, "imdbId"?, "tmdbId"?}`; one of the ids is required.

* `GET /api/lists` → `{"lists": [{"id", "name", "owner", "mine", "members": ["<username>"],
  "items": [{"key", "item", "addedBy", "addedAt"}]}]}`
* `POST /api/lists`, `PATCH /api/lists/{id}` `{"name", "members"?}`; `DELETE` removes one's own list, or
  leaves someone else's.
* `POST /api/lists/{id}/items` `{"item", "remove"?}` → the list. Any member may add and remove.
* `GET /api/requests[?mine=1]` → `{"requests": [{"id", "user", "mine", "item", "note", "status":
  "open"|"approved"|"added"|"declined", "answer", "createdAt", "decidedAt"}]}`; admins get everyone's
  without `mine`.
* `POST /api/requests` `{"item", "note"?}`; `PATCH /api/requests/{id}` `{"status", "answer"}` (admin);
  `DELETE /api/requests/{id}`
* `GET /api/titles?q=` — search for the web page (Cinemeta).
