package io.github.sarrdai.familysupport.core

import org.json.JSONObject

/**
 * Carries an encrypted message in the "metadata" of a PeerJS offer, the field PeerJS provides for application data.
 *
 * The public PeerJS server disconnects clients whose messages are not complete PeerJS messages, so the remaining
 * fields have to be present although we do not use them. It also limits messages to somewhat more than 16 KiB.
 */
object PeerJsEnvelope {
    private const val CONNECTION = "dc_familysupport"
    private const val EMPTY_SDP = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n"

    fun wrap(destination: String, cipherText: String): String = JSONObject()
        .put("type", "OFFER")
        .put("dst", destination)
        .put(
            "payload",
            JSONObject()
                .put("sdp", JSONObject().put("type", "offer").put("sdp", EMPTY_SDP))
                .put("type", "data")
                .put("connectionId", CONNECTION)
                .put("label", CONNECTION)
                .put("reliable", true)
                .put("serialization", "binary")
                .put("metadata", JSONObject().put("c", cipherText)),
        ).toString()

    fun unwrap(envelope: JSONObject): String? =
        envelope.optJSONObject("payload")?.optJSONObject("metadata")?.optString("c")?.takeIf { it.isNotEmpty() }
}
