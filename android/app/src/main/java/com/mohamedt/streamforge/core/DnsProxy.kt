package com.mohamedt.streamforge.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.Executors
import okio.ByteString.Companion.encodeUtf8

/**
 * A small HTTP proxy on 127.0.0.1 that opens the video player's connections with [resolve] instead of
 * the system DNS. HTTPS stays encrypted end to end (CONNECT). A random password keeps other apps on
 * the device from using it.
 */
class DnsProxy(private val resolve: (String) -> List<InetAddress>) {
    private val password = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val authorization = "Basic " + "sf:$password".encodeUtf8().base64()
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "dns-proxy").apply { isDaemon = true } }
    private val server: ServerSocket by lazy {
        ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).also { s ->
            threads.execute {
                while (true) {
                    val client = try { s.accept() } catch (_: IOException) { break }
                    threads.execute { handle(client) }
                }
            }
        }
    }

    val url: String get() = "http://sf:$password@127.0.0.1:${server.localPort}"

    private fun handle(client: Socket) {
        var upstream: Socket? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = 15_000
            val input = client.getInputStream()
            val output = client.getOutputStream()
            val head = readHead(input) ?: return
            val lines = head.split("\r\n")
            val request = lines[0].split(' ')
            if (request.size != 3) return reply(output, "400 Bad Request")
            val headers = lines.drop(1).filter { it.isNotEmpty() }
            val auth = headers.firstOrNull { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
            if (auth?.substringAfter(':')?.trim() != authorization) {
                return reply(output, "407 Proxy Authentication Required", "Proxy-Authenticate: Basic realm=\"StreamForge\"\r\n")
            }
            val connect = request[0].equals("CONNECT", ignoreCase = true)
            val target = URI(if (connect) "http://${request[1]}" else request[1].substringBefore('?').substringBefore('#').authorityOnly())
            val host = target.host?.removeSurrounding("[", "]") ?: return reply(output, "400 Bad Request")
            val port = if (target.port > 0) target.port else if (connect) 443 else 80
            val remote = try {
                open(host, port)
            } catch (_: IOException) {
                return reply(output, "502 Bad Gateway")
            }
            upstream = remote
            if (connect) {
                output.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            } else {
                // One request per connection: the next one may be for another host.
                val path = request[1].substringAfter("://").let { r -> r.indexOfFirst { it == '/' || it == '?' }.let { i -> if (i < 0) "/" else r.substring(i) } }
                val kept = headers.filterNot { h -> listOf("Proxy-", "Connection:").any { h.startsWith(it, ignoreCase = true) } }
                val rewritten = (listOf("${request[0]} ${if (path.startsWith("?")) "/$path" else path} ${request[2]}") + kept + "Connection: close")
                    .joinToString("\r\n", postfix = "\r\n\r\n")
                remote.getOutputStream().write(rewritten.toByteArray(Charsets.ISO_8859_1))
            }
            // Paused video can sit idle for a long time; the player's own timeout closes dead streams.
            client.soTimeout = 0
            threads.execute {
                try { pump(input, remote.getOutputStream()) } finally { close(client, remote) }
            }
            pump(remote.getInputStream(), output)
        } catch (_: Exception) {
            // The player closed the connection or the server dropped it; it sees that as a closed socket.
        } finally {
            close(client, upstream)
        }
    }

    /** "http://host:1/a b|c" → "http://host:1": paths may hold characters URI refuses. */
    private fun String.authorityOnly(): String = substringBefore("://") + "://" + substringAfter("://").substringBefore('/').substringAfterLast('@')

    private fun open(host: String, port: Int): Socket {
        var last = IOException("No address for $host")
        for (address in resolve(host).sortedBy { it.address.size }) {
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(address, port), 10_000)
                return socket
            } catch (e: IOException) {
                last = e
                close(socket)
            }
        }
        throw last
    }

    private fun readHead(input: InputStream): String? {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0 || sb.length > 64 * 1024) return null
            sb.append(b.toChar())
        }
        return sb.dropLast(4).toString()
    }

    private fun pump(from: InputStream, to: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        try {
            while (true) {
                val n = from.read(buffer)
                if (n < 0) return
                to.write(buffer, 0, n)
            }
        } catch (_: IOException) {
        }
    }

    private fun reply(output: OutputStream, status: String, extra: String = "") =
        output.write("HTTP/1.1 $status\r\n${extra}Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))

    private fun close(vararg sockets: Socket?) = sockets.forEach { s -> try { s?.close() } catch (_: IOException) { } }
}
