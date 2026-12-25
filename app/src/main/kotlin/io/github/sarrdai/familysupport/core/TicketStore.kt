package io.github.sarrdai.familysupport.core

/** Minimal persistence abstraction, backed by SharedPreferences in the app. */
interface KeyValueStore {
    operator fun get(key: String): String?
    operator fun set(key: String, value: String?)
}

/**
 * Owns the current ticket of the sharing device and its lifetime. A ticket stays valid while a session
 * is running (the host keeps calling [extend]) and for [GRACE_PERIOD_MS] afterwards.
 */
class TicketStore(private val store: KeyValueStore, private val now: () -> Long = System::currentTimeMillis) {
    val currentToken: String? get() = store[TOKEN]

    val expiresAt: Long get() = store[EXPIRY]?.toLongOrNull() ?: 0

    /** Also rejects expiries implausibly far ahead, which happen when the clock was set back. */
    val isValid: Boolean get() = expiresAt - now() in 1..GRACE_PERIOD_MS

    fun getOrCreate(): SessionTicket = (if (isValid) SessionTicket.parse(currentToken) else null) ?: renew()

    /** Revokes the current ticket and issues a new one. */
    fun renew(): SessionTicket = SessionTicket.create().also {
        store[TOKEN] = it.token
        extend()
    }

    fun extend() {
        store[EXPIRY] = (now() + GRACE_PERIOD_MS).toString()
    }

    fun revoke() {
        store[TOKEN] = null
        store[EXPIRY] = null
    }

    companion object {
        const val GRACE_PERIOD_MS = 30 * 60_000L
        private const val TOKEN = "ticket"
        private const val EXPIRY = "ticket_expiry"
    }
}
