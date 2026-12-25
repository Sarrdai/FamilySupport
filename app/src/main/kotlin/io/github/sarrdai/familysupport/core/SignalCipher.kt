package io.github.sarrdai.familysupport.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class PeerRole { Host, Supporter }

/**
 * Authenticated encryption of signaling messages. As the DTLS fingerprints travel inside these messages,
 * a malicious signaling server can neither read them nor place itself between the two devices.
 */
class SignalCipher(ticket: SessionTicket, role: PeerRole) {
    private val key = SecretKeySpec(ticket.deriveKey(), "AES")

    // Binding the direction prevents the server from reflecting our own messages back to us.
    private val outbound = (if (role == PeerRole.Host) HOST_TO_SUPPORTER else SUPPORTER_TO_HOST).toByteArray()
    private val inbound = (if (role == PeerRole.Host) SUPPORTER_TO_HOST else HOST_TO_SUPPORTER).toByteArray()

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
        const val HOST_TO_SUPPORTER = "host>supporter"
        const val SUPPORTER_TO_HOST = "supporter>host"
    }
}
