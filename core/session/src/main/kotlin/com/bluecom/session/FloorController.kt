package com.bluecom.session

/**
 * Host-side arbiter for the single talk slot ("floor"). Only the host runs this; everyone else
 * learns the outcome from signed FLOOR_GRANT broadcasts.
 */
class FloorController(
    private val mode: SessionMode,
    private val maxTalkMs: Int = DEFAULT_MAX_TALK_MS,
) {
    sealed interface Decision {
        data class Granted(val grant: FloorState) : Decision
        data class Denied(val reason: DenyReason) : Decision
    }

    var state = FloorState()
        private set

    private var nextGrantId = 1

    fun request(requester: Member, priority: Boolean, holderRole: Role?, nowMs: Long): Decision {
        if (requester.muted) return Decision.Denied(DenyReason.MUTED)
        if (requester.role == Role.LISTENER) return Decision.Denied(DenyReason.NOT_ALLOWED)
        val holder = state.holder
        val canTake = holder == null || holder == requester.nodeId ||
            (priority && requester.role.canPreempt && holderRole != Role.HOST)
        if (!canTake) return Decision.Denied(DenyReason.BUSY)
        state = FloorState(requester.nodeId, nextGrantId++, nowMs, limitFor(requester.role))
        return Decision.Granted(state)
    }

    /** Returns true when the floor became free. */
    fun release(nodeId: Long, grantId: Int? = null): Boolean {
        if (state.holder != nodeId || (grantId != null && grantId != state.grantId)) return false
        free()
        return true
    }

    /** Frees the floor if the holder exceeded the talk limit. */
    fun expire(nowMs: Long): Boolean {
        val s = state
        if (s.holder == null || s.maxTalkMs == 0 || nowMs - s.sinceMs < s.maxTalkMs) return false
        free()
        return true
    }

    /** Frees the floor if [nodeId] holds it (left, removed, muted). */
    fun revoke(nodeId: Long): Boolean {
        if (state.holder != nodeId) return false
        free()
        return true
    }

    private fun free() {
        state = FloorState(null, nextGrantId++, 0, 0)
    }

    /** Tour guide hosts talk as long as they want; everyone else is capped. */
    private fun limitFor(role: Role): Int = if (mode == SessionMode.TOUR_GUIDE && role == Role.HOST) 0 else maxTalkMs

    companion object {
        const val DEFAULT_MAX_TALK_MS = 60_000
    }
}

/** Remembers (source, sequence) pairs seen recently so each frame is processed and forwarded once. */
class DuplicateFilter(private val capacity: Int = 4096, private val ttlMs: Long = 10_000) {
    private data class Key(val source: Long, val sequence: UInt)

    private val seen = object : LinkedHashMap<Key, Long>(capacity, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Long>) = size > capacity
    }

    @Synchronized
    fun firstSeen(source: Long, sequence: UInt, nowMs: Long): Boolean {
        val key = Key(source, sequence)
        val at = seen[key]
        if (at != null && nowMs - at <= ttlMs) return false
        seen.remove(key)
        seen[key] = nowMs
        return true
    }
}
