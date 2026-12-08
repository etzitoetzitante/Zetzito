package com.etzito.zetzito.networking

import org.json.JSONException
import org.json.JSONObject

/** Message types allowed on the rendezvous channel. No chat or media payloads. */
enum class SignalingMessageType {
    CONNECTION_REQUEST,
    CONNECTION_ACCEPTED,
    CONNECTION_REJECTED,
    SDP_OFFER,
    SDP_ANSWER,
    ICE_CANDIDATE,
    PEER_AUTH_CHALLENGE,
    PEER_AUTH_RESPONSE,
    DISCONNECT,
    ERROR
}

/**
 * Versioned signaling envelope. Payload fields depend on [type] and must be
 * validated by the handler. Timestamps are checked to limit stale/replayed
 * signaling messages; cryptographic replay protection is still required.
 */
data class SignalingMessage(
    val messageId: String,
    val sessionId: String,
    val fromUserId: String,
    val toUserId: String,
    val type: SignalingMessageType,
    val issuedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val payload: JSONObject
) {
    init {
        require(messageId.isNotBlank() && messageId.length <= 128)
        require(sessionId.isNotBlank() && sessionId.length <= 128)
        require(fromUserId.isNotBlank() && fromUserId.length <= 128)
        require(toUserId.isNotBlank() && toUserId.length <= 128)
        require(expiresAtEpochMillis > issuedAtEpochMillis)
        require(expiresAtEpochMillis - issuedAtEpochMillis <= MAX_MESSAGE_LIFETIME_MILLIS)
    }

    fun toJson(): String = JSONObject()
        .put("version", PROTOCOL_VERSION)
        .put("messageId", messageId)
        .put("sessionId", sessionId)
        .put("fromUserId", fromUserId)
        .put("toUserId", toUserId)
        .put("type", type.name)
        .put("issuedAtEpochMillis", issuedAtEpochMillis)
        .put("expiresAtEpochMillis", expiresAtEpochMillis)
        .put("payload", payload)
        .toString()

    fun isFresh(nowEpochMillis: Long = System.currentTimeMillis()): Boolean =
        issuedAtEpochMillis <= nowEpochMillis + CLOCK_SKEW_TOLERANCE_MILLIS &&
            expiresAtEpochMillis > nowEpochMillis

    companion object {
        const val PROTOCOL_VERSION = 1
        const val MAX_MESSAGE_LIFETIME_MILLIS = 2 * 60 * 1000L
        private const val CLOCK_SKEW_TOLERANCE_MILLIS = 30_000L

        @Throws(JSONException::class, IllegalArgumentException::class)
        fun fromJson(raw: String): SignalingMessage {
            require(raw.length <= 64 * 1024) { "Signaling message is too large" }
            val json = JSONObject(raw)
            require(json.getInt("version") == PROTOCOL_VERSION) {
                "Unsupported signaling protocol version"
            }
            return SignalingMessage(
                messageId = json.getString("messageId"),
                sessionId = json.getString("sessionId"),
                fromUserId = json.getString("fromUserId"),
                toUserId = json.getString("toUserId"),
                type = SignalingMessageType.valueOf(json.getString("type")),
                issuedAtEpochMillis = json.getLong("issuedAtEpochMillis"),
                expiresAtEpochMillis = json.getLong("expiresAtEpochMillis"),
                payload = json.getJSONObject("payload")
            )
        }
    }
}
