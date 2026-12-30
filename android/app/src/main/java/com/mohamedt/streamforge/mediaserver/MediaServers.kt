package com.mohamedt.streamforge.mediaserver

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.HttpException
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.normalizedBase
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.SourceKind
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer

/** Jellyfin and Plex servers on this device: accounts, their libraries, and playable files. Main thread only. */
object MediaServers {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val accountsSerializer = ListSerializer(ServerAccount.serializer())
    private val titlesSerializer = ListSerializer(LibraryTitle.serializer())

    var accounts by mutableStateOf<List<ServerAccount>>(emptyList()); private set
    private val titles = mutableStateMapOf<String, List<LibraryTitle>>()
    private val browsable = mutableStateMapOf<String, List<MediaItem>>()
    /** What went wrong at the last refresh, by account. */
    val errors = mutableStateMapOf<String, String>()
    private val refreshedAt = HashMap<String, Long>()
    private val running = HashMap<String, Job>()

    private val clientId: String
        get() = Store.prefs.getString("mediaserver.device", null)
            ?: UUID.randomUUID().toString().also { Store.prefs.edit().putString("mediaserver.device", it).apply() }

    fun init() {
        accounts = Store.load(accountsSerializer, "mediaservers.json") ?: emptyList()
        for (a in accounts) scope.launch {
            // The library from last time, until the server answers.
            val cached = withContext(Dispatchers.IO) { Store.loadLarge(titlesSerializer, cacheName(a.id)) }
            if (cached != null && a.id !in titles) show(a, cached)
            refresh(a)
        }
    }

    /** Newest first; titles without an IMDb or TMDB id can't be matched to details, so they're left out. */
    fun items(account: ServerAccount): List<MediaItem> = browsable[account.id] ?: emptyList()
    fun unmatchedCount(account: ServerAccount): Int = titles[account.id]?.count { it.imdbId == null && it.tmdbId == null } ?: 0
    fun isLoaded(account: ServerAccount) = account.id in titles

    // MARK: Accounts

    suspend fun addJellyfin(address: String, username: String, password: String) {
        val base = normalizedBase(address) ?: throw IOException("Enter the server's address")
        val login = Jellyfin.signIn(base, username.trim(), password, clientId)
        val old = accounts.firstOrNull { it.kind == ServerKind.JELLYFIN && it.base == base && it.userId == login.userId }
        save(ServerAccount(old?.id ?: UUID.randomUUID().toString(), ServerKind.JELLYFIN, login.serverName, base, userId = login.userId), login.token)
    }

    suspend fun requestPlexPin(): Plex.Pin = Plex.requestPin(clientId)

    /** Waits for the code to be entered at plex.tv/link, then adds every server on that account. */
    suspend fun finishPlex(pin: Plex.Pin) {
        val end = System.currentTimeMillis() + pin.expiresInSeconds * 1000L
        var account: String? = null
        while (account == null) {
            if (System.currentTimeMillis() > end) throw IOException("The code expired. Try again.")
            delay(3000)
            account = try {
                Plex.checkPin(pin, clientId)
            } catch (e: HttpException) {
                if (e.code == 404) throw IOException("The code expired. Try again.")
                null
            } catch (_: IOException) {
                null // Offline for a moment: keep waiting.
            }
        }
        val servers = Plex.servers(account, clientId)
        if (servers.isEmpty()) throw IOException("There's no Plex server on that account")
        for (s in servers) {
            val old = accounts.firstOrNull { it.kind == ServerKind.PLEX && it.serverId == s.id }
            val id = old?.id ?: UUID.randomUUID().toString()
            Store.setSecret("mediaserver.$id.account", account)
            save(ServerAccount(id, ServerKind.PLEX, s.name, "", serverId = s.id), s.token)
        }
    }

    private fun save(account: ServerAccount, token: String) {
        Store.setSecret("mediaserver.${account.id}", token)
        accounts = accounts.filter { it.id != account.id } + account
        Store.save(accountsSerializer, accounts, "mediaservers.json")
        scope.launch { refresh(account, force = true) }
    }

    fun remove(account: ServerAccount) {
        val token = token(account)
        accounts = accounts.filter { it.id != account.id }
        Store.save(accountsSerializer, accounts, "mediaservers.json")
        Store.setSecret("mediaserver.${account.id}", "")
        Store.setSecret("mediaserver.${account.id}.account", "")
        running.remove(account.id)?.cancel()
        titles.remove(account.id)
        browsable.remove(account.id)
        errors.remove(account.id)
        Store.file(cacheName(account.id)).delete()
        if (account.kind == ServerKind.JELLYFIN) scope.launch { runCatching { Jellyfin.signOut(account.base, token) } }
    }

    private fun token(account: ServerAccount) = Store.secret("mediaserver.${account.id}")
    private fun cacheName(id: String) = "mediaserver-$id.json.gz"

    // MARK: Library

    suspend fun refresh(account: ServerAccount, force: Boolean = false) {
        if (!force && System.currentTimeMillis() - (refreshedAt[account.id] ?: 0) < STALE_MS) return
        if (force) running.remove(account.id)?.cancel()
        val job = running[account.id]?.takeIf { it.isActive } ?: scope.launch { load(account.id) }.also { running[account.id] = it }
        job.join()
    }

    private suspend fun load(id: String) {
        val account = accounts.firstOrNull { it.id == id } ?: return
        try {
            val list = onServer(account) { a, token ->
                withContext(Dispatchers.IO) {
                    if (a.kind == ServerKind.JELLYFIN) Jellyfin.library(a.base, token, a.userId) else Plex.library(a.base, token)
                }
            }.sortedByDescending { it.added }
            if (accounts.none { it.id == id }) return
            show(account, list)
            errors.remove(id)
            refreshedAt[id] = System.currentTimeMillis()
            withContext(Dispatchers.IO) { Store.saveLarge(titlesSerializer, list, cacheName(id)) }
            if (accounts.none { it.id == id }) Store.file(cacheName(id)).delete()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors[id] = message(account, e)
        }
    }

    private suspend fun show(account: ServerAccount, list: List<LibraryTitle>) {
        val items = withContext(Dispatchers.Default) { list.mapNotNull { it.toItem() }.distinctBy { it.id } }
        if (accounts.none { it.id == account.id }) return
        titles[account.id] = list
        browsable[account.id] = items
    }

    private fun message(account: ServerAccount, e: Exception): String = when {
        e is HttpException && e.code in listOf(401, 403) -> "${account.name} signed this device out. Remove it and sign in again."
        e is HttpException -> e.message ?: "${account.name} returned an error"
        else -> "Couldn't reach ${account.name}"
    }

    /** Runs a request; a Plex server that stopped answering is looked up again (home network, remote, relay). */
    private suspend fun <T> onServer(account: ServerAccount, request: suspend (ServerAccount, String) -> T): T {
        val current = accounts.firstOrNull { it.id == account.id } ?: account
        if (current.kind == ServerKind.JELLYFIN) return request(current, token(current))
        if (current.base.isNotEmpty()) {
            try {
                return request(current, token(current))
            } catch (e: HttpException) {
                if (e.code !in listOf(401, 403)) throw e
            } catch (_: IOException) {
                // Another network than last time.
            }
        }
        val server = Plex.servers(Store.secret("mediaserver.${current.id}.account"), clientId).firstOrNull { it.id == current.serverId }
            ?: throw IOException("${current.name} is no longer on that Plex account")
        val base = Plex.reachable(server) ?: throw IOException("Couldn't reach ${current.name}")
        val updated = current.copy(base = base, name = server.name)
        if (accounts.any { it.id == current.id }) {
            Store.setSecret("mediaserver.${current.id}", server.token)
            accounts = accounts.map { if (it.id == current.id) updated else it }
            Store.save(accountsSerializer, accounts, "mediaservers.json")
        }
        return request(updated, server.token)
    }

    // MARK: Playback

    /** The files the user's own servers have for a movie or an episode. */
    suspend fun sources(item: MediaItem, episode: Episode?): List<PlaybackSource> = coroutineScope {
        accounts.map { account ->
            async {
                try {
                    // The first library load can take a while; after that the cached list is used and refreshed aside.
                    if (isLoaded(account)) scope.launch { refresh(account) } else refresh(account)
                    val matches = titles[account.id].orEmpty().filter { it.matches(item) }
                    if (matches.isEmpty()) return@async emptyList()
                    onServer(account) { a, token ->
                        val headers = if (a.kind == ServerKind.JELLYFIN) Jellyfin.headers(token) else Plex.headers(token)
                        matches.flatMap { m ->
                            withContext(Dispatchers.IO) {
                                if (a.kind == ServerKind.JELLYFIN) Jellyfin.files(a.base, token, a.userId, m.key, episode?.season, episode?.episode)
                                else Plex.files(a.base, token, m.key, episode?.season, episode?.episode)
                            }
                        }.map { f ->
                            PlaybackSource("mediaserver:${a.id}:${f.id}", SourceKind.Direct(f.url, headers), f.name ?: item.title, "From your ${a.kind.label}",
                                a.name, f.resolution, f.tags + listOfNotNull(f.container?.substringBefore(',')?.uppercase()), size = f.size, cached = true)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }.awaitAll().flatten()
    }

    private const val STALE_MS = 10 * 60_000L
}
