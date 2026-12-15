// Copyright © 2026 za7ef
// Minimal RFC 6455 WebSocket client over a TLS socket (Android has no built-in WebSocket client and the app
// uses no third-party library). Text frames only for the app protocol; handles ping/pong, close and fragmentation.
// TLS: platform SSLSocketFactory + SNI + the platform hostname verifier (same trust as HttpsURLConnection).
package io.github.za7ef.projectm.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class WebSocketClient(
    private val url: URL,
    private val token: String,
    private val onText: (String) -> Unit,
    private val onClosed: (Throwable?) -> Unit,
) {
    private var socket: Socket? = null
    private var out: OutputStream? = null
    private val writeLock = Any()
    private val rnd = SecureRandom()
    @Volatile private var closed = false

    /** Blocking: connects, then reads until the connection ends. Run on a background thread. */
    fun run() {
        var err: Throwable? = null
        try {
            connect()
            readLoop()
        } catch (t: Throwable) {
            err = t
        } finally {
            closeQuietly()
            onClosed(if (closed) null else err ?: EOFException())
        }
    }

    private fun connect() {
        val tls = url.protocol == "https"
        val port = if (url.port > 0) url.port else if (tls) 443 else 80
        val host = url.host
        val raw = Socket()
        raw.connect(InetSocketAddress(host, port), 15_000)
        raw.soTimeout = 0
        raw.keepAlive = true
        raw.tcpNoDelay = true
        val s: Socket = if (tls) {
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) as SSLSocket
            val p = ssl.sslParameters
            p.serverNames = listOf(SNIHostName(host))
            ssl.sslParameters = p
            ssl.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
                ssl.close(); throw IOException("hostname mismatch")
            }
            ssl
        } else raw
        socket = s
        val o = s.getOutputStream()
        out = o
        val key = Base64.getEncoder().encodeToString(ByteArray(16).also { rnd.nextBytes(it) })
        val path = (url.path.ifEmpty { "/" }) + (url.query?.let { "?$it" } ?: "")
        val req = "GET $path HTTP/1.1\r\n" +
            "Host: $host${if (url.port > 0) ":$port" else ""}\r\n" +
            "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n" +
            "Authorization: Bearer $token\r\n\r\n"
        o.write(req.toByteArray(Charsets.US_ASCII)); o.flush()
        val input = BufferedInputStream(s.getInputStream())
        inStream = input
        val status = readLine(input)
        if (!status.startsWith("HTTP/1.1 101")) {
            throw IOException(if (status.contains(" 401")) "unauthorized" else if (status.contains(" 403")) "blocked" else "handshake: $status")
        }
        var accept: String? = null
        while (true) {
            val l = readLine(input)
            if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i > 0 && l.substring(0, i).trim().equals("sec-websocket-accept", true)) accept = l.substring(i + 1).trim()
        }
        val expect = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        if (accept != expect) throw IOException("bad accept")
    }

    private var inStream: InputStream? = null

    private fun readLine(i: InputStream): String {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = i.read()
            if (c < 0) throw EOFException()
            if (c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
            if (b.size() > 8192) throw IOException("header too long")
        }
        return b.toString("US-ASCII")
    }

    private fun readFully(i: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = i.read(b, off, n - off)
            if (r < 0) throw EOFException()
            off += r
        }
        return b
    }

    private fun readLoop() {
        val i = inStream ?: return
        val message = ByteArrayOutputStream()
        var messageOp = 0
        while (!closed) {
            val h = readFully(i, 2)
            val fin = (h[0].toInt() and 0x80) != 0
            val op = h[0].toInt() and 0x0F
            var len = (h[1].toInt() and 0x7F).toLong()
            if (len == 126L) { val e = readFully(i, 2); len = ((e[0].toLong() and 0xFF) shl 8) or (e[1].toLong() and 0xFF) }
            else if (len == 127L) { val e = readFully(i, 8); len = 0; for (b in e) len = (len shl 8) or (b.toLong() and 0xFF) }
            if (len > 64L * 1024 * 1024) throw IOException("frame too large")
            val masked = (h[1].toInt() and 0x80) != 0
            val mask = if (masked) readFully(i, 4) else null
            val payload = readFully(i, len.toInt())
            if (mask != null) for (k in payload.indices) payload[k] = (payload[k].toInt() xor mask[k and 3].toInt()).toByte()
            when (op) {
                0x0 -> { message.write(payload); if (fin) { deliver(messageOp, message.toByteArray()); message.reset() } }
                0x1, 0x2 -> {
                    message.reset(); messageOp = op; message.write(payload)
                    if (fin) { deliver(op, message.toByteArray()); message.reset() }
                }
                0x8 -> {
                    runCatching { sendFrame(0x8, payload.copyOf(minOf(2, payload.size))) }
                    // 1.7: 4002 = this device was replaced by a newer login of the same account
                    val code = if (payload.size >= 2) ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF) else 0
                    if (code == 4002) throw IOException("replaced")
                    // 1.9.19: 4005 = this session was signed out (logout or password change elsewhere)
                    if (code == 4005) throw IOException("unauthorized")
                    // 1.8: 4003 = suspended or banned by the developer
                    if (code == 4003) throw IOException("blocked")
                    return
                }
                0x9 -> sendFrame(0xA, payload)
                0xA -> {}
                else -> throw IOException("bad opcode")
            }
        }
    }

    private fun deliver(op: Int, data: ByteArray) {
        if (op == 0x1) onText(String(data, Charsets.UTF_8))
    }

    private fun sendFrame(op: Int, payload: ByteArray) {
        val o = out ?: throw IOException("not connected")
        val head = ByteArrayOutputStream()
        head.write(0x80 or op)
        val n = payload.size
        when {
            n < 126 -> head.write(0x80 or n)
            n < 65536 -> { head.write(0x80 or 126); head.write(n shr 8); head.write(n and 0xFF) }
            else -> { head.write(0x80 or 127); for (s in 7 downTo 0) head.write(((n.toLong() shr (8 * s)) and 0xFF).toInt()) }
        }
        val mask = ByteArray(4).also { rnd.nextBytes(it) }
        head.write(mask)
        val body = ByteArray(n) { (payload[it].toInt() xor mask[it and 3].toInt()).toByte() }
        synchronized(writeLock) {
            o.write(head.toByteArray()); o.write(body); o.flush()
        }
    }

    fun send(text: String) = sendFrame(0x1, text.toByteArray(Charsets.UTF_8))

    fun ping() = sendFrame(0x9, ByteArray(0))

    fun close() {
        closed = true
        runCatching { sendFrame(0x8, byteArrayOf(0x03, 0xE8.toByte())) }
        closeQuietly()
    }

    private fun closeQuietly() { runCatching { socket?.close() } }
}
