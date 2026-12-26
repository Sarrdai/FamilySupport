package io.github.sarrdai.familysupport.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Largest control message either side accepts. */
const val MAX_CONTROL_BYTES = 256 * 1024

/**
 * [Join] (commitment), [Pending] (key) and [Reveal] (key) form the [KeyExchange]. [Accepted] tells that the user has
 * let the supporter in. [Offer], [Answer] and [Ice] are signed with the resulting [SecureSession].
 */
enum class SignalKind { Join, Pending, Reveal, Accepted, Busy, Offer, Answer, Ice, Bye }

/**
 * Message exchanged through the signaling server, always encrypted with the ticket key.
 * [connection] is a random id chosen by the supporter per attempt; stale messages are dropped by it.
 */
data class SignalMessage(
    val kind: SignalKind,
    val connection: String,
    val sdp: String? = null,
    val mid: String? = null,
    val mLine: Int = 0,
    val commitment: String? = null,
    val key: String? = null,
    val signature: String? = null,
) {
    fun toJson(): String = JSONObject()
        .put("kind", kind.name).put("connection", connection)
        .putOpt("sdp", sdp).putOpt("mid", mid).put("mLine", mLine)
        .putOpt("commitment", commitment).putOpt("key", key).putOpt("signature", signature).toString()

    companion object {
        fun parse(json: String): SignalMessage? = parseOrNull {
            val o = JSONObject(json)
            SignalMessage(
                SignalKind.valueOf(o.getString("kind")), o.getString("connection"),
                o.stringOrNull("sdp"), o.stringOrNull("mid"), o.optInt("mLine"),
                o.stringOrNull("commitment"), o.stringOrNull("key"), o.stringOrNull("signature"),
            )
        }
    }
}

enum class RemoteKey { Back, Home, Recents, Notifications, Enter, Backspace }

/** Point of a stroke; [x] and [y] are fractions of the remote display, [t] is milliseconds since gesture start. */
data class GesturePoint(val x: Float, val y: Float, val t: Int)

typealias Stroke = List<GesturePoint>

/** Message exchanged over the direct peer-to-peer data channel. */
sealed interface ControlMessage {
    data class Gesture(val strokes: List<Stroke>) : ControlMessage
    data class Touch(val points: List<TouchPoint>) : ControlMessage
    data class Key(val key: RemoteKey) : ControlMessage
    data class Text(val text: String) : ControlMessage
    data class Status(val controlEnabled: Boolean) : ControlMessage
    data object Bye : ControlMessage

    fun toJson(): String {
        val o = JSONObject()
        when (this) {
            is Gesture -> o.put("kind", "gesture").put("strokes", JSONArray(strokes.map { stroke ->
                // Flat x, y, t triples keep long swipes small.
                JSONArray().apply { stroke.forEach { put(it.x.toDouble()).put(it.y.toDouble()).put(it.t) } }
            }))
            is Touch -> o.put("kind", "touch").put("points", JSONArray().apply {
                points.forEach { put(it.pointer).put(it.action.ordinal).put(it.x.toDouble()).put(it.y.toDouble()).put(it.t) }
            })
            is Key -> o.put("kind", "key").put("key", key.name)
            is Text -> o.put("kind", "text").put("text", text)
            is Status -> o.put("kind", "status").put("controlEnabled", controlEnabled)
            Bye -> o.put("kind", "bye")
        }
        return o.toString()
    }

    companion object {
        fun parse(json: String): ControlMessage? = parseOrNull {
            val o = JSONObject(json)
            when (o.getString("kind")) {
                "gesture" -> Gesture(o.getJSONArray("strokes").let { strokes ->
                    List(strokes.length()) { i ->
                        val values = strokes.getJSONArray(i)
                        List(values.length() / 3) { p ->
                            GesturePoint(
                                values.getDouble(p * 3).toFloat(), values.getDouble(p * 3 + 1).toFloat(), values.getInt(p * 3 + 2),
                            )
                        }
                    }
                })
                "touch" -> Touch(o.getJSONArray("points").let { values ->
                    List(values.length() / 5) { i ->
                        val at = i * 5
                        TouchPoint(
                            values.getInt(at), TouchAction.entries.getOrNull(values.getInt(at + 1)) ?: return@parseOrNull null,
                            values.getDouble(at + 2).toFloat(), values.getDouble(at + 3).toFloat(), values.getInt(at + 4),
                        )
                    }
                })
                "key" -> Key(RemoteKey.valueOf(o.getString("key")))
                "text" -> Text(o.getString("text"))
                "status" -> Status(o.getBoolean("controlEnabled"))
                "bye" -> Bye
                else -> null
            }
        }
    }
}

private fun JSONObject.stringOrNull(name: String): String? = if (isNull(name)) null else getString(name)

private inline fun <T> parseOrNull(block: () -> T?): T? = try {
    block()
} catch (_: JSONException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
