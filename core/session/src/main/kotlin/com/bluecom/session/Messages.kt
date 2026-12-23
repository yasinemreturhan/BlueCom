package com.bluecom.session

/**
 * Session-layer message bodies. KEY_EXCHANGE frames are plaintext at this layer (their secrets are
 * sealed individually); every other session frame is sealed with the session key, and messages the
 * host must be the author of carry an ECDSA signature.
 */
sealed interface KeyExchange {
    /** Destination node; 0 addresses the session host. */
    val target: Long

    class JoinRequest(override val target: Long, val ephemeralPublic: ByteArray, val nonce: ByteArray, val credential: Int, val name: String) : KeyExchange
    class JoinChallenge(override val target: Long, val ephemeralPublic: ByteArray, val nonce: ByteArray) : KeyExchange
    class JoinProof(override val target: Long, val credential: Int, val mac: ByteArray) : KeyExchange
    class JoinAccept(override val target: Long, val sealedWelcome: ByteArray) : KeyExchange
    class JoinReject(override val target: Long, val reason: RejectReason) : KeyExchange
    class Rekey(override val target: Long, val sealed: ByteArray) : KeyExchange
    class Handover(override val target: Long, val sealed: ByteArray) : KeyExchange

    fun encode(): ByteArray {
        val w = WireWriter()
        when (this) {
            is JoinRequest -> w.u8(1).u64(target).bytes(ephemeralPublic).raw(nonce).u8(credential).str(name)
            is JoinChallenge -> w.u8(2).u64(target).bytes(ephemeralPublic).raw(nonce)
            is JoinProof -> w.u8(3).u64(target).u8(credential).raw(mac)
            is JoinAccept -> w.u8(4).u64(target).bytes(sealedWelcome)
            is JoinReject -> w.u8(5).u64(target).u8(reason.wire)
            is Rekey -> w.u8(6).u64(target).bytes(sealed)
            is Handover -> w.u8(7).u64(target).bytes(sealed)
        }
        return w.toByteArray()
    }

    companion object {
        const val NONCE_BYTES = 16
        const val MAC_BYTES = 32

        fun decode(bytes: ByteArray): KeyExchange? = decodeOrNull(bytes) {
            val kind = u8()
            val target = u64()
            val message = when (kind) {
                1 -> JoinRequest(target, bytes(), raw(NONCE_BYTES), u8(), str())
                2 -> JoinChallenge(target, bytes(), raw(NONCE_BYTES))
                3 -> JoinProof(target, u8(), raw(MAC_BYTES))
                4 -> JoinAccept(target, bytes())
                5 -> JoinReject(target, RejectReason.fromWire(u8()))
                6 -> Rekey(target, bytes())
                7 -> Handover(target, bytes())
                else -> throw WireException("kind $kind")
            }
            end()
            message
        }
    }
}

/** Everything a new member needs, sealed with the pairwise member key. */
class Welcome(
    val epoch: Int,
    val sessionKey: ByteArray,
    val hostSigningKey: ByteArray,
    val rejoinToken: ByteArray,
    val minSequence: Int,
    val role: Role,
    val hostNodeId: Long,
    /** Roster version that first includes the new member; older rosters must be ignored. */
    val rosterVersion: Int,
    val settings: SessionSettings,
) {
    fun encode(): ByteArray = WireWriter().apply {
        u32(epoch)
        raw(sessionKey)
        bytes(hostSigningKey)
        raw(rejoinToken)
        u32(minSequence)
        u8(role.wire)
        u64(hostNodeId)
        u32(rosterVersion)
        settings.encode(this)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): Welcome? = decodeOrNull(bytes) {
            Welcome(
                epoch = u32(),
                sessionKey = raw(32),
                hostSigningKey = bytes(),
                rejoinToken = raw(16),
                minSequence = u32(),
                role = Role.fromWire(u8()) ?: throw WireException("role"),
                hostNodeId = u64(),
                rosterVersion = u32(),
                settings = SessionSettings.decode(this),
            ).also { end() }
        }
    }
}

class RekeyBody(val epoch: Int, val key: ByteArray) {
    fun encode() = WireWriter().u32(epoch).raw(key).toByteArray()

    companion object {
        fun decode(bytes: ByteArray) = decodeOrNull(bytes) { RekeyBody(u32(), raw(32)).also { end() } }
    }
}

/** Host state transferred to the new host. */
class HandoverBody(
    val epoch: Int,
    val sessionKey: ByteArray,
    val signingPrivate: ByteArray,
    val signingPublic: ByteArray,
    val joinSecret: ByteArray,
    val pin: String?,
    val memberKeys: Map<Long, ByteArray>,
    val rejoinTokens: Map<Long, ByteArray>,
    val banned: Set<Long>,
    val rosterVersion: Int,
    val maxProfileId: Int,
) {
    fun encode(): ByteArray = WireWriter().apply {
        u32(epoch)
        raw(sessionKey)
        bytes(signingPrivate)
        bytes(signingPublic)
        raw(joinSecret)
        str(pin.orEmpty())
        u16(memberKeys.size)
        memberKeys.forEach { (id, key) -> u64(id).raw(key) }
        u16(rejoinTokens.size)
        rejoinTokens.forEach { (id, token) -> u64(id).raw(token) }
        u16(banned.size)
        banned.forEach { u64(it) }
        u32(rosterVersion)
        u8(maxProfileId)
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): HandoverBody? = decodeOrNull(bytes) {
            HandoverBody(
                epoch = u32(),
                sessionKey = raw(32),
                signingPrivate = bytes(),
                signingPublic = bytes(),
                joinSecret = raw(16),
                pin = str().ifEmpty { null },
                memberKeys = (0 until u16()).associate { u64() to raw(32) },
                rejoinTokens = (0 until u16()).associate { u64() to raw(16) },
                banned = (0 until u16()).map { u64() }.toSet(),
                rosterVersion = u32(),
                maxProfileId = u8(),
            ).also { end() }
        }
    }
}

/** Plaintext of SESSION_CONTROL frames. */
sealed interface Control {
    class Roster(val version: Int, val settings: SessionSettings, val members: List<Member>) : Control
    data object SpeakRequest : Control
    data object Closed : Control
    class HostChanged(val newHost: Long, val signingKey: ByteArray) : Control
    data object Leave : Control
    class Report(val lossPermille: Int, val depth: Int, val battery: Int, val children: Int) : Control

    val hostSigned: Boolean get() = this is Roster || this is Closed || this is HostChanged

    fun encode(): ByteArray = WireWriter().apply {
        when (val c = this@Control) {
            is Roster -> {
                u8(1).u32(c.version)
                c.settings.encode(this)
                u16(c.members.size)
                c.members.forEach { m -> u64(m.nodeId).str(m.name, 32).u8(m.role.wire).u8(if (m.muted) 1 else 0).u8(m.depth) }
            }
            SpeakRequest -> u8(2)
            Closed -> u8(3)
            is HostChanged -> u8(4).u64(c.newHost).bytes(c.signingKey)
            Leave -> u8(5)
            is Report -> u8(6).u16(c.lossPermille).u8(c.depth).u8(c.battery).u8(c.children)
        }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): Control? = decodeOrNull(bytes) {
            val control = when (val kind = u8()) {
                1 -> Roster(u32(), SessionSettings.decode(this), (0 until u16()).map {
                    Member(u64(), str(), Role.fromWire(u8()) ?: throw WireException("role"), u8() != 0, u8())
                })
                2 -> SpeakRequest
                3 -> Closed
                4 -> HostChanged(u64(), bytes())
                5 -> Leave
                6 -> Report(u16(), u8(), u8(), u8())
                else -> throw WireException("control $kind")
            }
            end()
            control
        }
    }
}

/** Plaintext of FLOOR_* frames. */
sealed interface Floor {
    class Request(val priority: Boolean) : Floor
    class Grant(val holder: Long, val grantId: Int, val maxTalkMs: Int) : Floor
    class Release(val grantId: Int) : Floor
    class Deny(val target: Long, val reason: DenyReason) : Floor

    fun encode(): ByteArray = WireWriter().apply {
        when (val f = this@Floor) {
            is Request -> bool(f.priority)
            is Grant -> u64(f.holder).u32(f.grantId).u32(f.maxTalkMs)
            is Release -> u32(f.grantId)
            is Deny -> u64(f.target).u8(f.reason.wire)
        }
    }.toByteArray()

    companion object {
        fun decodeRequest(b: ByteArray) = decodeOrNull(b) { Request(bool()).also { end() } }
        fun decodeGrant(b: ByteArray) = decodeOrNull(b) { Grant(u64(), u32(), u32()).also { end() } }
        fun decodeRelease(b: ByteArray) = decodeOrNull(b) { Release(u32()).also { end() } }
        fun decodeDeny(b: ByteArray) = decodeOrNull(b) { Deny(u64(), DenyReason.fromWire(u8())).also { end() } }
    }
}

/** A signed message is `bytes(body) || bytes(signature)`; unsigned ones are the body alone. */
object Signed {
    fun wrap(body: ByteArray, signature: ByteArray): ByteArray = WireWriter().bytes(body).bytes(signature).toByteArray()

    fun unwrap(bytes: ByteArray): Pair<ByteArray, ByteArray>? = decodeOrNull(bytes) { (bytes() to bytes()).also { end() } }
}
