package com.mohamedt.streamforge.sound

import com.mohamedt.streamforge.core.Http
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import kotlin.concurrent.thread
import okhttp3.Request

/**
 * Stands between the player and the film's address. What the player reads passes through here, and the soundtracks in it
 * are kept for the phones in the room. So nobody downloads the film a second time, however many listen.
 */
internal class SoundTap(private val source: String, private val headers: Map<String, String>, most: Long) {
    val store = SoundStore(most)
    private val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val server = ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    /** For the player only: other apps on this device don't know the path. */
    val address = "http://127.0.0.1:${server.localPort}/$secret"

    private var scanner: FilmScanner? = null
    /** The connection whose bytes count: the player closes one and opens another to jump. */
    private var newest: Socket? = null

    init {
        thread(name = "sound-tap", isDaemon = true) {
            while (true) {
                val client = try { server.accept() } catch (_: IOException) { break }
                synchronized(this) { newest = client }
                thread(name = "sound-tap-read", isDaemon = true) { client.use { runCatching { serve(it) } } }
            }
        }
    }

    fun close() {
        runCatching { server.close() }
        synchronized(this) { runCatching { newest?.close() } }
        store.close()
    }

    private fun serve(client: Socket) {
        client.tcpNoDelay = true
        val lines = (head(client.getInputStream()) ?: return).split("\r\n")
        val output = client.getOutputStream()
        if (lines[0].split(' ').getOrNull(1) != "/$secret") return output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        val asked = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val range = asked["range"]
        if (source.startsWith("/") || source.startsWith("file:")) file(client, output, range) else web(client, output, range, asked["user-agent"])
    }

    private fun web(client: Socket, output: OutputStream, range: String?, agent: String?) {
        val request = Request.Builder().url(source)
        headers.forEach { (k, v) -> request.header(k, v) }
        if (agent != null && headers.keys.none { it.equals("User-Agent", true) }) request.header("User-Agent", agent)
        range?.let { request.header("Range", it) }
        // As it is: a packed answer would have no length and no places to jump to.
        request.header("Accept-Encoding", "identity")
        val call = Http.client.newCall(request.build())
        val response = try { call.execute() } catch (e: IOException) {
            return output.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        }
        response.use { r ->
            val head = StringBuilder("HTTP/1.1 ${r.code} ${r.message.ifEmpty { "OK" }}\r\n")
            for (name in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Last-Modified", "ETag")) r.header(name)?.let { head.append("$name: $it\r\n") }
            output.write(head.append("Connection: close\r\n\r\n").toString().toByteArray(Charsets.ISO_8859_1))
            val from = r.header("Content-Range")?.substringAfter("bytes ", "")?.substringBefore('-')?.trim()?.toLongOrNull() ?: 0L
            try { pass(client, r.body.byteStream(), output, if (r.isSuccessful) from else null) } finally { call.cancel() }
        }
    }

    private fun file(client: Socket, output: OutputStream, range: String?) {
        RandomAccessFile(File(source.removePrefix("file://")), "r").use { f ->
            val from = range?.substringAfter("bytes=", "")?.substringBefore('-')?.toLongOrNull()?.coerceIn(0, f.length()) ?: 0L
            val last = f.length() - 1
            output.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: ${last - from + 1}\r\nContent-Range: bytes $from-$last/${f.length()}\r\n" +
                "Accept-Ranges: bytes\r\nConnection: close\r\n\r\n").toByteArray())
            f.seek(from)
            pass(client, object : InputStream() {
                override fun read() = f.read()
                override fun read(b: ByteArray, off: Int, len: Int) = f.read(b, off, len)
            }, output, from)
        }
    }

    /** [from]: where in the file this begins; null for something that isn't the file. */
    private fun pass(client: Socket, input: InputStream, output: OutputStream, from: Long?) {
        val buffer = ByteArray(64 * 1024)
        var at = from ?: 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (from != null) synchronized(this) { if (newest === client) look(at, buffer, n) }
            at += n
            output.write(buffer, 0, n)
        }
        output.flush()
    }

    private fun look(at: Long, buffer: ByteArray, n: Int) {
        if (at == 0L && scanner == null) scanner = FilmScanner.of(buffer, n, store) ?: return store.refused()
        // A film that confuses the scanner still plays.
        runCatching { scanner?.feed(at, buffer, 0, n) }.onFailure { scanner = null; store.refused() }
    }

    private fun head(input: InputStream): String? {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0 || sb.length > 64 * 1024) return null
            sb.append(b.toChar())
        }
        return sb.dropLast(4).toString()
    }

    companion object {
        /** Lists of pieces name them by their place next to the list, which nobody would find here. */
        fun suits(url: String): Boolean = !url.substringBefore('?').lowercase().let { it.endsWith(".m3u8") || it.endsWith(".mpd") || it.endsWith(".m3u") }
    }
}
