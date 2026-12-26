package io.github.sarrdai.familysupport.core

import org.junit.Assert.assertTrue
import org.json.JSONObject
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageTest {
    private val ticket = SessionTicket.create()
    private val host = SignalCipher(ticket, PeerRole.Host)
    private val supporter = SignalCipher(ticket, PeerRole.Supporter)
    private val message = SignalMessage(SignalKind.Offer, "c1", sdp = "v=0\r\n", mid = "0", mLine = 1)

    @Test
    fun otherSideCanDecrypt() {
        assertEquals(message, supporter.decrypt(host.encrypt(message)))
        val minimal = SignalMessage(SignalKind.Join, "c2")
        assertEquals(minimal, host.decrypt(supporter.encrypt(minimal)))
    }

    @Test
    fun rejectsReflectionForeignKeysAndTampering() {
        val packet = host.encrypt(message)
        assertNull(host.decrypt(packet))
        assertNull(SignalCipher(SessionTicket.create(), PeerRole.Supporter).decrypt(packet))
        val bytes = Base64.getDecoder().decode(packet)
        bytes[15] = (bytes[15].toInt() xor 1).toByte()
        assertNull(supporter.decrypt(Base64.getEncoder().encodeToString(bytes)))
        for (garbage in listOf("", "AAAA", "not base64!")) assertNull(host.decrypt(garbage))
    }

    @Test
    fun controlMessagesRoundTrip() {
        val messages = listOf(
            ControlMessage.Gesture(listOf(listOf(GesturePoint(0.5f, 0.25f, 0), GesturePoint(0.75f, 0.25f, 80)), listOf(GesturePoint(1f, 0f, 5)))),
            ControlMessage.Touch(listOf(TouchPoint(0, TouchAction.Down, 0.5f, 0.25f, 0), TouchPoint(3, TouchAction.Up, 1f, 0f, 90))),
            ControlMessage.Key(RemoteKey.Back), ControlMessage.Text("Grüße \"😀\"\n"),
            ControlMessage.Status(true), ControlMessage.Status(false), ControlMessage.Bye,
        )
        for (m in messages) assertEquals(m, ControlMessage.parse(m.toJson()))
    }

    @Test
    fun invalidControlMessagesAreIgnored() {
        for (json in listOf("", "garbage", "{}", """{"kind":"nope"}""", """{"kind":"key","key":"Power"}""", """{"kind":"gesture","strokes":[["x",1,2]]}""", """{"kind":"touch","points":[0,7,0,0,0]}"""))
            assertNull(ControlMessage.parse(json))
    }

    @Test
    fun envelopeIsCompletePeerJsOffer() {
        val envelope = JSONObject(PeerJsEnvelope.wrap("fs-1", "secret"))
        assertEquals("OFFER", envelope.getString("type"))
        assertEquals("fs-1", envelope.getString("dst"))
        val payload = envelope.getJSONObject("payload")
        assertEquals("offer", payload.getJSONObject("sdp").getString("type"))
        for (field in listOf("type", "connectionId", "label", "reliable", "serialization")) assertTrue(field, payload.has(field))
        assertEquals("secret", PeerJsEnvelope.unwrap(envelope))
        assertNull(PeerJsEnvelope.unwrap(JSONObject("""{"payload":{"c":"old"}}""")))
    }
}
