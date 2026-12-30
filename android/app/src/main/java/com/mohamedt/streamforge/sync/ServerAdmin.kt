package com.mohamedt.streamforge.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// What the dashboard on a TV shows and changes on the sync server (server/PROTOCOL.md). Phones and tablets
// show the server's own web page instead.

@Serializable
data class AdminHealth(val version: String = "", val users: Int = 0, val recentDevices: Int = 0, val databaseBytes: Long = 0, val lastBackupAt: Long = 0)

@Serializable
data class AdminBackup(val name: String = "", val size: Long = 0, val createdAt: Long = 0)

@Serializable
data class AdminBackups(val backups: List<AdminBackup> = emptyList(), val daily: Boolean = false)

@Serializable
data class AdminEvent(val id: Long = 0, val ts: Long = 0, val username: String = "", val event: String = "", val detail: String = "")

@Serializable
data class AdminRequest(val id: String, val user: String = "", val item: PartyItem, val status: String = "")

@Serializable
data class AdminAddon(val id: String, val name: String = "", val allUsers: Boolean = false, val users: List<User> = emptyList()) {
    @Serializable data class User(val id: String = "")
}

object ServerAdmin {
    @Serializable private data class Update(val available: Boolean = false, val version: String = "")
    @Serializable private data class Users(val users: List<SyncUser> = emptyList())
    @Serializable private data class Devices(val devices: List<SyncDevice> = emptyList())
    @Serializable private data class Events(val events: List<AdminEvent> = emptyList())
    @Serializable private data class Requests(val requests: List<AdminRequest> = emptyList())
    @Serializable private data class Addons(val addons: List<AdminAddon> = emptyList())
    @Serializable private data class Mode(val mode: String = "")

    /** Who may create an account by themselves, as the server names it. */
    val SIGNUP_MODES = listOf("home" to "Home network or VPN", "anyone" to "Anyone", "off" to "Nobody")

    private suspend fun send(method: String, path: String, body: JsonObjectBuilder.() -> Unit = {}) {
        val o: JsonObject = buildJsonObject(body)
        ServerExtras.call<Unit>(method, path, null, if (method == "DELETE") null else o)
    }

    suspend fun health(): AdminHealth = ServerExtras.call("GET", "/api/admin/operations", AdminHealth.serializer())!!

    /** A newer server version, if there is one. */
    suspend fun update(): String? = ServerExtras.call("GET", "/api/admin/update", Update.serializer())!!.let { u -> u.version.takeIf { u.available } }

    suspend fun signup(): String = ServerExtras.call("GET", "/api/admin/signup", Mode.serializer())!!.mode
    suspend fun setSignup(mode: String) = send("PUT", "/api/admin/signup") { put("mode", mode) }

    suspend fun users(): List<SyncUser> = ServerExtras.call("GET", "/api/users", Users.serializer())!!.users
    suspend fun addUser(name: String, password: String, admin: Boolean) = send("POST", "/api/users") {
        put("username", name.trim())
        put("password", password)
        put("role", if (admin) "admin" else "member")
    }
    suspend fun setPassword(id: String, password: String) = send("PATCH", "/api/users/$id") { put("password", password) }
    suspend fun setAdmin(id: String, admin: Boolean) = send("PATCH", "/api/users/$id") { put("role", if (admin) "admin" else "member") }
    suspend fun setDisabled(id: String, disabled: Boolean) = send("PATCH", "/api/users/$id") { put("disabled", disabled) }
    suspend fun deleteUser(id: String) = send("DELETE", "/api/users/$id")

    suspend fun devices(userId: String): List<SyncDevice> = ServerExtras.call("GET", "/api/devices?user=$userId", Devices.serializer())!!.devices
    suspend fun removeDevice(id: String) = send("DELETE", "/api/devices/$id")

    suspend fun addons(): List<AdminAddon> = ServerExtras.call("GET", "/api/admin/addons", Addons.serializer())!!.addons
    suspend fun giveAddon(addon: String, userId: String, on: Boolean) = send(if (on) "PUT" else "DELETE", "/api/admin/addons/$addon/users/$userId")

    suspend fun requests(): List<AdminRequest> = ServerExtras.call("GET", "/api/requests", Requests.serializer())!!.requests
    suspend fun answer(id: String, status: String) = send("PATCH", "/api/requests/$id") { put("status", status) }

    suspend fun backups(): AdminBackups = ServerExtras.call("GET", "/api/admin/backups", AdminBackups.serializer())!!
    suspend fun backUp() = send("POST", "/api/admin/backups")
    suspend fun setDailyBackups(on: Boolean) = send("PUT", "/api/admin/backups/schedule") { put("daily", on) }

    suspend fun activity(): List<AdminEvent> = ServerExtras.call("GET", "/api/audit?limit=60", Events.serializer())!!.events
}
