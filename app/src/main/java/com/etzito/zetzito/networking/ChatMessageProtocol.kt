package com.etzito.zetzito.networking

import org.json.JSONObject
import java.util.UUID

/** Versioned, bounded text-chat envelope for the authenticated WebRTC channel. */
data class ChatMessageEnvelope(
    val messageId: String,
    val sessionId: String,
    val senderId: String,
    val recipientId: String,
    val sentAtEpochMillis: Long,
    val text: String
) {
    fun toJson(): String = JSONObject()
        .put("version", PROTOCOL_VERSION)
        .put("messageId", messageId)
        .put("sessionId", sessionId)
        .put("senderId", senderId)
        .put("recipientId", recipientId)
        .put("sentAtEpochMillis", sentAtEpochMillis)
        .put("text", text)
        .toString()

    companion object {
        const val PROTOCOL_VERSION = 1
        const val MAX_TEXT_CHARS = 8 * 1024
        const val MAX_ENVELOPE_CHARS = 40 * 1024
        private const val MAX_CLOCK_SKEW_MILLIS = 2 * 60 * 1000L
        private const val MAX_MESSAGE_AGE_MILLIS = 24 * 60 * 60 * 1000L

        fun create(sessionId: String, senderId: String, recipientId: String, text: String): ChatMessageEnvelope {
            require(sessionId.isNotBlank() && sessionId.length <= 128)
            require(senderId.isNotBlank() && recipientId.isNotBlank() && senderId != recipientId)
            require(text.isNotBlank() && text.length <= MAX_TEXT_CHARS)
            return ChatMessageEnvelope(
                messageId = UUID.randomUUID().toString(),
                sessionId = sessionId,
                senderId = senderId,
                recipientId = recipientId,
                sentAtEpochMillis = System.currentTimeMillis(),
                text = text
            )
        }

        fun parse(
            raw: String,
            expectedSessionId: String,
            expectedSenderId: String,
            expectedRecipientId: String,
            nowEpochMillis: Long = System.currentTimeMillis()
        ): ChatMessageEnvelope {
            require(raw.length <= MAX_ENVELOPE_CHARS) { "Chat envelope is too large" }
            val json = JSONObject(raw)
            require(json.getInt("version") == PROTOCOL_VERSION) { "Unsupported chat protocol version" }
            val envelope = ChatMessageEnvelope(
                messageId = json.getString("messageId"),
                sessionId = json.getString("sessionId"),
                senderId = json.getString("senderId"),
                recipientId = json.getString("recipientId"),
                sentAtEpochMillis = json.getLong("sentAtEpochMillis"),
                text = json.getString("text")
            )
            require(envelope.messageId.length in 1..128)
            require(envelope.sessionId == expectedSessionId)
            require(envelope.senderId == expectedSenderId)
            require(envelope.recipientId == expectedRecipientId)
            require(envelope.text.isNotBlank() && envelope.text.length <= MAX_TEXT_CHARS)
            require(envelope.sentAtEpochMillis <= nowEpochMillis + MAX_CLOCK_SKEW_MILLIS)
            require(nowEpochMillis - envelope.sentAtEpochMillis <= MAX_MESSAGE_AGE_MILLIS)
            return envelope
        }
    }
}
