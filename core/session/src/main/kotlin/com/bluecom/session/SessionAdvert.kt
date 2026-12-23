package com.bluecom.session

/**
 * Compact session announcement carried in the transport's advertised name, so joiners can list
 * sessions before connecting:
 *
 * `BC1|<mode>|<sessionId hex>|<depth>|<free slots>|<battery bucket>|<flags>|<session name>|<host name>`
 *
 * Flags: `P` PIN required, `L` locked, `-` none. Relays advertise the same session with depth > 0.
 */
data class SessionAdvert(
    val mode: SessionMode,
    val sessionId: Long,
    val depth: Int,
    val freeSlots: Int,
    val batteryBucket: Int,
    val pinProtected: Boolean,
    val locked: Boolean,
    val sessionName: String,
    val hostName: String,
) {
    fun encode(): String {
        val flags = buildString {
            if (pinProtected) append('P')
            if (locked) append('L')
        }.ifEmpty { "-" }
        return listOf(
            PREFIX,
            mode.code.toString(),
            sessionId.toULong().toString(16),
            depth.coerceIn(0, 9).toString(),
            freeSlots.coerceIn(0, 9).toString(),
            batteryBucket.coerceIn(0, 4).toString(),
            flags,
            clean(sessionName),
            clean(hostName),
        ).joinToString(SEPARATOR)
    }

    /** Lower is better: shallow, has room, healthy battery. */
    fun score(): Int = depth * 10 - batteryBucket * 2 - (if (depth == 0) 3 else 0)

    companion object {
        private const val PREFIX = "BC1"
        private const val SEPARATOR = "|"
        const val MAX_NAME_CHARS = 16

        private fun clean(s: String) = s.replace(SEPARATOR, "/").take(MAX_NAME_CHARS)

        fun parse(name: String): SessionAdvert? {
            val parts = name.split(SEPARATOR)
            if (parts.size != 9 || parts[0] != PREFIX) return null
            return runCatching {
                SessionAdvert(
                    mode = SessionMode.fromCode(parts[1].single()) ?: return null,
                    sessionId = parts[2].toULong(16).toLong(),
                    depth = parts[3].toInt(),
                    freeSlots = parts[4].toInt(),
                    batteryBucket = parts[5].toInt(),
                    pinProtected = 'P' in parts[6],
                    locked = 'L' in parts[6],
                    sessionName = parts[7],
                    hostName = parts[8],
                )
            }.getOrNull()
        }
    }
}
