package com.bluecom.session

import com.bluecom.transport.TransportKind
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * Contents of the Tour Guide / group QR code:
 * `bluecom://join?v=1&s=<sessionId hex>&m=<mode>&k=<join secret, base64url>&n=<name>&t=<transport>`.
 * The join secret lets the joiner authenticate against the host without a PIN.
 */
class QrInvite(
    val sessionId: Long,
    val mode: SessionMode,
    val secret: ByteArray,
    val sessionName: String,
    val transport: TransportKind,
) {
    fun encode(): String {
        val name = URLEncoder.encode(sessionName, "UTF-8")
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(secret)
        return "$SCHEME://join?v=1&s=${sessionId.toULong().toString(16)}&m=${mode.code}&k=$key&n=$name&t=${transport.name}"
    }

    companion object {
        const val SCHEME = "bluecom"

        fun parse(text: String): QrInvite? = runCatching {
            val uri = URI(text.trim())
            if (uri.scheme != SCHEME || uri.host != "join") return null
            val params = uri.rawQuery.split("&").associate {
                val (k, v) = it.split("=", limit = 2) + listOf("")
                k to URLDecoder.decode(v, "UTF-8")
            }
            if (params["v"] != "1") return null
            val secret = Base64.getUrlDecoder().decode(params.getValue("k"))
            if (secret.size < 16) return null
            QrInvite(
                sessionId = params.getValue("s").toULong(16).toLong(),
                mode = SessionMode.fromCode(params.getValue("m").single()) ?: return null,
                secret = secret,
                sessionName = params["n"].orEmpty(),
                transport = params["t"]?.let { t -> TransportKind.entries.firstOrNull { it.name == t } }
                    ?: TransportKind.NEARBY_CONNECTIONS,
            )
        }.getOrNull()
    }
}
