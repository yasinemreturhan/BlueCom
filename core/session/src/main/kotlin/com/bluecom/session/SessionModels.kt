package com.bluecom.session

import com.bluecom.media.AudioProfile
import com.bluecom.transport.PeerId

enum class SessionMode(val code: Char) {
    WALKIE_TALKIE('W'),
    TOUR_GUIDE('T');

    companion object {
        fun fromCode(c: Char) = entries.firstOrNull { it.code == c }
    }
}

enum class Role(val wire: Int) {
    HOST(1),
    ADMIN(2),
    SPEAKER(3),
    LISTENER(4);

    val canPreempt: Boolean get() = this == HOST || this == ADMIN

    companion object {
        fun fromWire(v: Int) = entries.firstOrNull { it.wire == v }
    }
}

data class SessionSettings(
    val mode: SessionMode,
    val name: String,
    val profile: AudioProfile,
    val locked: Boolean = false,
    val pinProtected: Boolean = false,
    val allowSpeakRequests: Boolean = true,
) {
    fun encode(w: WireWriter) {
        w.u8(mode.code.code)
        w.str(name, MAX_NAME_BYTES)
        w.u8(profile.id)
        w.u8((if (locked) 1 else 0) or (if (pinProtected) 2 else 0) or (if (allowSpeakRequests) 4 else 0))
    }

    companion object {
        const val MAX_NAME_BYTES = 48

        fun decode(r: WireReader): SessionSettings {
            val mode = SessionMode.fromCode(r.u8().toChar()) ?: throw WireException("mode")
            val name = r.str()
            val profile = AudioProfile.fromId(r.u8()) ?: throw WireException("profile")
            val flags = r.u8()
            return SessionSettings(mode, name, profile, flags and 1 != 0, flags and 2 != 0, flags and 4 != 0)
        }
    }
}

data class Member(
    val nodeId: Long,
    val name: String,
    val role: Role,
    val muted: Boolean = false,
    /** Hops from the host in the distribution tree (host = 0). */
    val depth: Int = 0,
)

data class FloorState(val holder: Long? = null, val grantId: Int = 0, val sinceMs: Long = 0, val maxTalkMs: Int = 0)

enum class SessionPhase { IDLE, JOINING, ACTIVE, RECONNECTING, ENDED }

enum class EndReason { LEFT, CLOSED_BY_HOST, REMOVED, CONNECTION_LOST, JOIN_FAILED }

enum class RejectReason(val wire: Int) {
    BAD_CREDENTIAL(1),
    LOCKED(2),
    FULL(3),
    BANNED(4),
    PIN_REQUIRED(5);

    companion object {
        fun fromWire(v: Int) = entries.firstOrNull { it.wire == v } ?: BAD_CREDENTIAL
    }
}

enum class DenyReason(val wire: Int) {
    BUSY(1),
    MUTED(2),
    NOT_ALLOWED(3);

    companion object {
        fun fromWire(v: Int) = entries.firstOrNull { it.wire == v } ?: BUSY
    }
}

/** How a joiner proves it may enter. */
sealed interface JoinCredential {
    val wire: Int

    data object Open : JoinCredential { override val wire = 0 }

    class QrSecret(val secret: ByteArray) : JoinCredential { override val wire = 1 }

    class Pin(val pin: String) : JoinCredential { override val wire = 2 }

    class Rejoin(val token: ByteArray) : JoinCredential { override val wire = 3 }
}

data class DiscoveredSession(val peer: PeerId, val advert: SessionAdvert)

data class BatteryInfo(val percent: Int, val charging: Boolean) {
    /** 0..4, used in adverts and relay choice. */
    val bucket: Int get() = if (charging) 4 else (percent / 25).coerceIn(0, 4)
    val canRelay: Boolean get() = charging || percent >= 30
}

data class SessionState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val sessionId: Long? = null,
    val settings: SessionSettings? = null,
    val myNodeId: Long = 0,
    val myRole: Role? = null,
    val hostNodeId: Long? = null,
    val members: List<Member> = emptyList(),
    val floor: FloorState = FloorState(),
    /** Host only: listeners asking to speak. */
    val speakRequests: List<Long> = emptyList(),
    val depth: Int = 0,
    val relayChildren: Int = 0,
    val hostReachable: Boolean = true,
    val endReason: EndReason? = null,
    val error: String? = null,
) {
    val isHost: Boolean get() = myRole == Role.HOST
    val me: Member? get() = members.firstOrNull { it.nodeId == myNodeId }
    val iHoldFloor: Boolean get() = floor.holder != null && floor.holder == myNodeId
}

sealed interface SessionEvent {
    data class FloorDenied(val reason: DenyReason) : SessionEvent
    data class JoinFailed(val reason: String) : SessionEvent
    data class Ended(val reason: EndReason) : SessionEvent
    data class SpeakRequested(val nodeId: Long) : SessionEvent
    data object BecameHost : SessionEvent
}

class IncomingAudio(
    val sourceId: Long,
    val payload: ByteArray,
    val arrivalMs: Long,
    /** Sender's capture time on this phone's clock, when the sender is a direct neighbour with a known offset. */
    val captureLocalMs: Long?,
)
