package io.github.sarrdai.familysupport.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyExchangeTest {
    private val ticket = SessionTicket.parse("AAECAwQFBgcICQoLDA0ODw")!!
    private val offer = SignalMessage(SignalKind.Offer, "c1", sdp = "v=0")

    @Test
    fun bothSidesAgree() {
        val host = KeyExchange(ticket, PeerRole.Host)
        val supporter = KeyExchange(ticket, PeerRole.Supporter)
        val hostSession = host.agree(supporter.publicKey)!!
        val supporterSession = supporter.agree(host.publicKey)!!
        assertEquals(hostSession.code, supporterSession.code)
        assertTrue(Regex("[0-9]{4}").matches(hostSession.code))
        val signed = SignalMessage.parse(hostSession.sign(offer).toJson())!!
        assertTrue(supporterSession.verify(signed))
        assertFalse("reflected", hostSession.verify(signed))
        for (forged in listOf(offer, signed.copy(sdp = "v=1"), signed.copy(connection = "c2"), signed.copy(kind = SignalKind.Ice), signed.copy(signature = "%")))
            assertFalse(supporterSession.verify(forged))
    }

    /** Somebody who knows the link and talks to both devices cannot pass on their messages. */
    @Test
    fun somebodyInBetweenIsNoticed() {
        val host = KeyExchange(ticket, PeerRole.Host)
        val supporter = KeyExchange(ticket, PeerRole.Supporter)
        val hostSession = host.agree(KeyExchange(ticket, PeerRole.Supporter).publicKey)!!
        val supporterSession = supporter.agree(KeyExchange(ticket, PeerRole.Host).publicKey)!!
        assertFalse(supporterSession.verify(hostSession.sign(offer)))
    }

    @Test
    fun rejectsInvalidKeys() {
        for (key in listOf("", "%", "AAAA")) assertNull(KeyExchange(ticket, PeerRole.Host).agree(key))
    }

    /** Same reference values as in web-test/core.test.mjs. */
    @Test
    fun derivationMatchesTheWebVersion() {
        val session = SecureSession(ticket, PeerRole.Host, ByteArray(32) { 7 }, "supporter-key", "host-key")
        assertEquals("8056", session.code)
        assertEquals("GAXegz1tDB1r8gx0rF6Ed1BITbNHGRY6WXKljatCDvY=", session.sign(offer).signature)
        assertEquals("bc0xRQfIYQC4iGRySruoVBBho065NNvAlUDp+Sc21LM=", KeyExchange.commitmentOf("supporter-key"))
    }
}
