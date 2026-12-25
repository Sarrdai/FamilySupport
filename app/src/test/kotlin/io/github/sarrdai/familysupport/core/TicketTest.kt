package io.github.sarrdai.familysupport.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TicketTest {
    private var now = 1_800_000_000_000L
    private val values = mutableMapOf<String, String?>()
    private val store = TicketStore(object : KeyValueStore {
        override fun get(key: String) = values[key]
        override fun set(key: String, value: String?) { values[key] = value }
    }) { now }

    private fun advanceMinutes(minutes: Int) { now += minutes * 60_000L }

    @Test
    fun linkRoundTrips() {
        val ticket = SessionTicket.create()
        val link = ticket.toLink("https://example.com/FamilySupport/")
        for (text in listOf(ticket.token, link, "familysupport://join/${ticket.token}", "Hilf mir:\n$link\nDanke!", " ${ticket.token}\n")) {
            val parsed = SessionTicket.parse(text)!!
            assertEquals(ticket.hostPeerId, parsed.hostPeerId)
            assertArrayEquals(ticket.deriveKey(), parsed.deriveKey())
        }
    }

    @Test
    fun rejectsForeignText() {
        for (text in listOf(null, "", "hello world", "https://example.com/#tooshort", "https://example.com/#" + "A".repeat(32)))
            assertNull(SessionTicket.parse(text))
    }

    /** Expected values computed with an independent HKDF implementation. */
    @Test
    fun derivationIsStable() {
        val ticket = SessionTicket.parse("AAECAwQFBgcICQoLDA0ODw")!!
        assertEquals("fs-6f71a6fb365d658e38ea55fb27291dab", ticket.hostPeerId)
        assertEquals("963455a42249de2b646fbef7064d54fe2b8b8f3d3d9d0f3a9b82617ba8f22a99", ticket.deriveKey().toHex())
    }

    @Test
    fun expiresHalfAnHourAfterLastActivity() {
        val token = store.getOrCreate().token
        advanceMinutes(29)
        assertEquals(token, store.getOrCreate().token)
        store.extend()
        advanceMinutes(29)
        assertEquals(token, store.getOrCreate().token)
        advanceMinutes(2)
        assertFalse(store.isValid)
        assertNotEquals(token, store.getOrCreate().token)
    }

    @Test
    fun renewAndRevokeInvalidateTheOldTicket() {
        val token = store.getOrCreate().token
        assertNotEquals(token, store.renew().token)
        store.revoke()
        assertFalse(store.isValid)
    }

    @Test
    fun clockSetBackInvalidatesTheTicket() {
        store.getOrCreate()
        advanceMinutes(-24 * 60)
        assertFalse(store.isValid)
    }
}
