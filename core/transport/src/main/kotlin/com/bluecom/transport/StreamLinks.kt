package com.bluecom.transport

import com.bluecom.security.Crypto
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Link layer for transports that hand us raw byte streams (Wi-Fi Direct TCP sockets, BLE L2CAP
 * channels). Gives them the same semantics as Nearby Connections:
 *
 * 1. Both ends send a link hello: magic, display name, ephemeral P-256 public key.
 * 2. Both derive a 4-digit code from the ECDH secret and emit [TransportEvent.ConnectionInitiated];
 *    a man in the middle would cause the two phones to show different codes.
 * 3. Each side accepts or rejects; when both accepted, [TransportEvent.Connected].
 * 4. Data frames are length-prefixed.
 *
 * Session frames are already encrypted by the session layer, so the stream itself is not.
 */
class StreamLinks(
    private val emit: (TransportEvent) -> Unit,
) {
    private class Link(
        val peer: PeerId,
        val input: DataInputStream,
        val output: DataOutputStream,
        val closeable: Closeable,
        val incoming: Boolean,
    ) {
        @Volatile var localAccepted = false
        @Volatile var remoteAccepted = false
        @Volatile var connected = false
        @Volatile var closed = false
    }

    private val links = ConcurrentHashMap<PeerId, Link>()

    val connectedPeers: Set<PeerId> get() = links.values.filter { it.connected }.map { it.peer }.toSet()

    fun isLinked(peer: PeerId) = links.containsKey(peer)

    /** Takes ownership of a freshly opened stream and starts the link handshake on a background thread. */
    fun attach(peer: PeerId, input: InputStream, output: OutputStream, closeable: Closeable, incoming: Boolean, localName: String) {
        val link = Link(peer, DataInputStream(input.buffered()), DataOutputStream(output.buffered()), closeable, incoming)
        links.put(peer, link)?.let { close(it, notify = false) }
        thread(name = "bluecom-link-${peer.value}", isDaemon = true) { run(link, localName) }
    }

    fun accept(peer: PeerId): Result<Unit> = control(peer, ACCEPT) { it.localAccepted = true; maybeConnected(it) }

    fun reject(peer: PeerId): Result<Unit> {
        val result = control(peer, REJECT) {}
        links[peer]?.let { close(it, notify = false) }
        emit(TransportEvent.ConnectionFailed(peer, "rejected"))
        return result
    }

    fun send(peer: PeerId, bytes: ByteArray): Result<Unit> {
        val link = links[peer]?.takeIf { it.connected } ?: return Result.failure(IOException("not connected"))
        return write(link) {
            it.writeByte(DATA.toInt())
            it.writeInt(bytes.size)
            it.write(bytes)
        }
    }

    /** Local disconnect: like Nearby, the local side is not notified. */
    fun disconnect(peer: PeerId) {
        links[peer]?.let { close(it, notify = false) }
    }

    fun closeAll() {
        links.values.toList().forEach { close(it, notify = false) }
    }

    private fun run(link: Link, localName: String) {
        try {
            val ephemeral = Crypto.newKeyPair()
            write(link) {
                it.writeInt(MAGIC)
                it.writeUTF(localName.take(64))
                val key = Crypto.encodePublic(ephemeral.public)
                it.writeShort(key.size)
                it.write(key)
            }.getOrThrow()
            if (link.input.readInt() != MAGIC) throw IOException("not a BlueCom peer")
            val remoteName = link.input.readUTF()
            val remoteKey = ByteArray(link.input.readUnsignedShort()).also(link.input::readFully)
            val remotePublic = Crypto.decodePublic(remoteKey) ?: throw IOException("bad key")
            val digits = authDigits(Crypto.ecdh(ephemeral.private, remotePublic))
            emit(TransportEvent.ConnectionInitiated(link.peer, remoteName, digits, link.incoming))

            while (!link.closed) {
                when (link.input.readByte()) {
                    ACCEPT -> {
                        link.remoteAccepted = true
                        maybeConnected(link)
                    }
                    REJECT -> throw IOException("rejected by peer")
                    DATA -> {
                        val size = link.input.readInt()
                        if (size < 0 || size > MAX_FRAME) throw IOException("bad frame size $size")
                        val bytes = ByteArray(size).also(link.input::readFully)
                        if (link.connected) emit(TransportEvent.PayloadReceived(link.peer, bytes))
                    }
                    else -> throw IOException("protocol error")
                }
            }
        } catch (e: Exception) {
            if (!link.closed) {
                val wasConnected = link.connected
                close(link, notify = false)
                emit(
                    if (wasConnected) TransportEvent.Disconnected(link.peer)
                    else TransportEvent.ConnectionFailed(link.peer, (e as? EOFException)?.let { "closed" } ?: e.message ?: "failed"),
                )
            }
        }
    }

    private fun maybeConnected(link: Link) {
        synchronized(link) {
            if (link.connected || !link.localAccepted || !link.remoteAccepted) return
            link.connected = true
        }
        emit(TransportEvent.Connected(link.peer))
    }

    private fun control(peer: PeerId, code: Byte, after: (Link) -> Unit): Result<Unit> {
        val link = links[peer] ?: return Result.failure(IOException("unknown peer"))
        return write(link) { it.writeByte(code.toInt()) }.onSuccess { after(link) }
    }

    private fun write(link: Link, block: (DataOutputStream) -> Unit): Result<Unit> = try {
        synchronized(link.output) {
            block(link.output)
            link.output.flush()
        }
        Result.success(Unit)
    } catch (e: IOException) {
        Result.failure(e)
    }

    private fun close(link: Link, notify: Boolean) {
        if (link.closed) return
        link.closed = true
        links.remove(link.peer, link)
        runCatching { link.closeable.close() }
        if (notify && link.connected) emit(TransportEvent.Disconnected(link.peer))
    }

    companion object {
        private const val MAGIC = 0x42434C31 // "BCL1"
        private const val ACCEPT: Byte = 1
        private const val REJECT: Byte = 2
        private const val DATA: Byte = 3
        private const val MAX_FRAME = 64 * 1024

        /** Short code both users can compare, derived from the link's ECDH secret. */
        fun authDigits(shared: ByteArray): String {
            val h = Crypto.sha256("bluecom-sas".toByteArray(), shared)
            val n = ((h[0].toInt() and 0xFF) shl 16 or ((h[1].toInt() and 0xFF) shl 8) or (h[2].toInt() and 0xFF)) % 10_000
            return n.toString().padStart(4, '0')
        }
    }
}
