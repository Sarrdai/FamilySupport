package io.github.sarrdai.familysupport.core

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The secret carried by a QR code or link. Both the rendezvous id on the signaling server and the
 * encryption key are derived from it, so the server never learns anything that would let it join.
 */
class SessionTicket private constructor(private val secret: ByteArray) {
    val token: String = Base64.getUrlEncoder().withoutPadding().encodeToString(secret)

    /** Id under which the sharing device registers at the signaling server. */
    val hostPeerId: String = "fs-" + derive("host-peer-id", 16).toHex()

    /** Proves ownership of [hostPeerId] to the signaling server. */
    val hostClientToken: String get() = derive("host-client-token", 16).toHex()

    fun deriveKey(): ByteArray = derive("signaling-key", 32)

    /** Makes the keys of a session depend on the link as well. */
    val sessionSalt: ByteArray by lazy { derive("session-salt", 32) }

    /** The token is placed in the fragment because browsers never send that to the web server. */
    fun toLink(joinPageUrl: String) = "$joinPageUrl#$token"

    private fun derive(purpose: String, length: Int): ByteArray =
        hkdf(ByteArray(32), secret, "familysupport/v1/$purpose").copyOf(length)

    companion object {
        private const val SECRET_LENGTH = 16
        private const val TOKEN = "[A-Za-z0-9_-]{22}"
        private val bareToken = Regex(TOKEN)
        private val link = Regex("""(?:familysupport://join/|https://[^\s#]+#)($TOKEN)(?![A-Za-z0-9_-])""")

        fun create() = SessionTicket(ByteArray(SECRET_LENGTH).also(SecureRandom()::nextBytes))

        /** Accepts a bare token, an app link, a web link, or a chat message containing one of the links. */
        fun parse(text: String?): SessionTicket? {
            if (text == null || text.length > 4096) return null
            val token = link.find(text)?.groupValues?.get(1) ?: text.trim().takeIf(bareToken::matches) ?: return null
            return SessionTicket(Base64.getUrlDecoder().decode(token))
        }
    }
}

/** HKDF-SHA256 (RFC 5869), limited to a single output block of 32 bytes. */
internal fun hkdf(salt: ByteArray, secret: ByteArray, info: String): ByteArray {
    fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }
    return hmac(hmac(salt, secret), info.toByteArray() + 1)
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

fun randomHex(bytes: Int): String = ByteArray(bytes).also(SecureRandom()::nextBytes).toHex()
