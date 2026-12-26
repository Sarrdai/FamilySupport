package io.github.sarrdai.familysupport.core

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One side of a key exchange that also protects against people who know the link.
 *
 * 1. The supporter sends [commitment], a hash of its key.
 * 2. The host answers with its [publicKey].
 * 3. The supporter reveals its [publicKey], which has to match the commitment.
 *
 * Both devices compute [SecureSession.code] from the two keys. Somebody in between needs a different pair of keys
 * with each device and has to settle on them before the code is known, so the codes agree only by chance (1:10000).
 * A key pair must therefore never be used for a second attempt, and the number of attempts has to be limited.
 */
class KeyExchange(private val ticket: SessionTicket, private val role: PeerRole) {
    private val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    val publicKey: String = Base64.getEncoder().encodeToString(keyPair.public.encoded)
    val commitment: String = commitmentOf(publicKey)

    /** Returns null if [otherKey] is not a valid key. */
    fun agree(otherKey: String): SecureSession? = try {
        val otherPublic = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(otherKey)))
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(keyPair.private)
            doPhase(otherPublic, true)
            generateSecret()
        }
        val isHost = role == PeerRole.Host
        SecureSession(ticket, role, shared, if (isHost) otherKey else publicKey, if (isHost) publicKey else otherKey)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        fun commitmentOf(publicKey: String): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(publicKey.toByteArray()))
    }
}

/**
 * Result of a [KeyExchange]. Signs the connection details, which contain the DTLS fingerprints, so that picture
 * and control can only flow between the two devices whose codes were compared.
 */
class SecureSession(ticket: SessionTicket, private val role: PeerRole, shared: ByteArray, supporterKey: String, hostKey: String) {
    /** Four digits that are equal on both devices unless somebody sits in between. */
    val code: String
    private val key: SecretKeySpec

    init {
        fun derive(purpose: String) = hkdf(ticket.sessionSalt, shared, "familysupport/v2/$purpose\n$supporterKey\n$hostKey")
        key = SecretKeySpec(derive("signature"), "HmacSHA256")
        val number = ByteBuffer.wrap(derive("code")).int.toUInt() % 10_000u
        code = "%04d".format(Locale.ROOT, number.toInt())
    }

    fun sign(message: SignalMessage) = message.copy(signature = Base64.getEncoder().encodeToString(signature(message, role)))

    /** Whether [message] was signed by the other device. */
    fun verify(message: SignalMessage): Boolean = try {
        val other = if (role == PeerRole.Host) PeerRole.Supporter else PeerRole.Host
        MessageDigest.isEqual(signature(message, other), Base64.getDecoder().decode(message.signature.orEmpty()))
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun signature(message: SignalMessage, sender: PeerRole): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(key)
        doFinal("${sender.direction}\n${message.kind.name}\n${message.connection}\n${message.sdp.orEmpty()}".toByteArray())
    }
}
