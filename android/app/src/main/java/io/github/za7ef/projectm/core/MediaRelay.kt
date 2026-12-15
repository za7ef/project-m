// Copyright © 2026 za7ef
// UDP link to the Project M media relay (iOS MediaRelay.swift), java.net only.
package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.crypto.CallCrypto
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MediaRelay(private val host: String, private val port: Int, callId: ByteArray, private val side: Int, expiry: Long,
                 ticket: ByteArray, secret: ByteArray) {
    // 1.9.23: VIDEO_CTL_TO = target side (1) | video control, for calls with more than two people (only that side acts on it)
    companion object { const val HELLO = 0; const val OPUS = 1; const val VIDEO = 2; const val VIDEO_CTL = 3; const val VIDEO_CTL_TO = 4; const val MAX_SIDES = 8; const val ROOM_SIDES = 64 }

    private val header = CallCrypto.header(callId, side, expiry, ticket)
    private val sendKey = CallCrypto.key(secret, callId, side)
    // 1.9.23: one key and one replay window per other side (sides 0…7); the pair call is sides 0 and 1
    private val recvKeys = Array(ROOM_SIDES) { s -> if (s == side) null else CallCrypto.key(secret, callId, s) }
    private class Win { var lastSeq = 0L; var lastAudioSeq = 0L; var window = 0L }
    private val wins = Array(ROOM_SIDES) { Win() }
    private val sendQ = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pm.relay.send").apply { priority = Thread.MAX_PRIORITY } }
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var addr: InetAddress? = null
    private var seq = 0L                       // send queue only
    @Volatile private var running = false
    /** Called on the receive thread for every authentic packet from another side. */
    @Volatile var onPacket: ((kind: Int, side: Int, seq: Long, data: ByteArray) -> Unit)? = null
    val ownSide get() = side

    fun start() {
        running = true
        sendQ.execute {
            runCatching {
                addr = InetAddress.getByName(host)
                socket = DatagramSocket().also { it.trafficClass = 0xB8 }   // EF: interactive voice
            }
        }
        // keepalive: registers our address with the relay and keeps the NAT mapping open
        sendQ.scheduleWithFixedDelay({ send(HELLO, ByteArray(0)) }, 0, 1, TimeUnit.SECONDS)
        Thread({ receive() }, "pm.relay.recv").apply { priority = Thread.MAX_PRIORITY; isDaemon = true }.start()
    }

    fun send(kind: Int, data: ByteArray) = sendBatch(kind, listOf(data))

    /** Several packets at once (a video frame's fragments), sealed in order. */
    fun sendBatch(kind: Int, parts: List<ByteArray>) {
        if (!running) return
        runCatching {
            sendQ.execute {
                val s = socket ?: return@execute; val a = addr ?: return@execute
                for (d in parts) {
                    seq++
                    val pkt = runCatching { CallCrypto.seal(sendKey, side, seq, header, kind, d) }.getOrNull() ?: continue
                    runCatching { s.send(DatagramPacket(pkt, pkt.size, a, port)) }
                }
            }
        }
    }

    private fun receive() {
        val buf = ByteArray(2048)
        while (running) {
            val s = socket
            if (s == null) { Thread.sleep(20); continue }
            val p = DatagramPacket(buf, buf.size)
            try { s.receive(p) } catch (e: Exception) { if (!running) return else { Thread.sleep(20); continue } }
            if (p.length <= CallCrypto.HEADER) continue
            val from = buf[17].toInt() and 0xFF
            val key = recvKeys.getOrNull(from) ?: continue
            val o = runCatching { CallCrypto.open(key, buf, p.length) }.getOrNull() ?: continue
            val w = wins[from]
            if (o.side != from || o.kind > VIDEO_CTL_TO || !accept(w, o.seq)) continue
            if (o.kind == OPUS) { if (o.seq <= w.lastAudioSeq) continue; w.lastAudioSeq = o.seq }   // audio: late = dropped
            if (o.kind == VIDEO_CTL_TO) {
                if (o.data.size < 2 || (o.data[0].toInt() and 0xFF) != side) continue
                runCatching { onPacket?.invoke(VIDEO_CTL, from, o.seq, o.data.copyOfRange(1, o.data.size)) }
                continue
            }
            runCatching { onPacket?.invoke(o.kind, from, o.seq, o.data) }
        }
    }

    /** Anti-replay with reordering: newer than anything seen, or within the last 64 and not seen before. */
    private fun accept(w: Win, seq: Long): Boolean {
        if (seq > w.lastSeq) {
            val shift = seq - w.lastSeq
            w.window = if (shift >= 64) 1L else (w.window shl shift.toInt()) or 1L
            w.lastSeq = seq
            return true
        }
        val back = w.lastSeq - seq
        if (back >= 64 || w.window and (1L shl back.toInt()) != 0L) return false
        w.window = w.window or (1L shl back.toInt())
        return true
    }

    /** 2.8.2: bye ×3 on the media path (videoCtl, body 0x05), then the socket closes ~150 ms later. */
    fun sendByeAndStop() {
        if (!running) return
        // 1.7.1: bye every 100 ms for 1 s (was 3 at once), so a lossy moment can't swallow all of them
        runCatching { for (i in 0 until 10) sendQ.schedule({ runCatching { if (running) send(VIDEO_CTL, byteArrayOf(5)) } }, 100L * i, TimeUnit.MILLISECONDS) }
        runCatching { sendQ.schedule({ stop() }, 1050, TimeUnit.MILLISECONDS) }.onFailure { stop() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        sendQ.shutdownNow()
    }
}
