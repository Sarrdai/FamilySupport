package io.github.sarrdai.familysupport.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** [direction] is bound to everything a side sends, which prevents reflecting its own messages back to it. */
enum class PeerRole(val direction: String) { Host("host>supporter"), Supporter("supporter>host") }

/**
 * Authenticated encryption of signaling messages, so that the server and everybody else without the link can neither
 * read nor forge them. [SecureSession] protects against those who do have the link.
 */
class SignalCipher(ticket: SessionTicket, role: PeerRole) {
    private val key = SecretKeySpec(ticket.deriveKey(), "AES")

    private val outbound = role.direction.toByteArray()
    private val inbound = (if (role == PeerRole.Host) PeerRole.Supporter else PeerRole.Host).direction.toByteArray()

    fun encrypt(message: SignalMessage): String {
        val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)
        val sealed = cipher(Cipher.ENCRYPT_MODE, nonce, outbound).doFinal(message.toJson().toByteArray())
        return Base64.getEncoder().encodeToString(nonce + sealed)
    }

    /** Returns null for anything that was not produced by the other side with the same ticket. */
    fun decrypt(packet: String): SignalMessage? = try {
        val bytes = Base64.getDecoder().decode(packet)
        val nonce = bytes.copyOf(NONCE_BYTES)
        val plain = cipher(Cipher.DECRYPT_MODE, nonce, inbound).doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
        SignalMessage.parse(plain.decodeToString())
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun cipher(mode: Int, nonce: ByteArray, direction: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(direction)
        }

    private companion object {
        const val NONCE_BYTES = 12
    }
}
