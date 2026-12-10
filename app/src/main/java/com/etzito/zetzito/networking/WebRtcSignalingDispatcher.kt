package com.etzito.zetzito.networking

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.IceCandidate
import java.util.UUID

/**
 * Routes authenticated signaling envelopes between Ktor and one WebRTC peer.
 * It never transports chat text or media; those belong on the WebRTC data channel.
 * The caller remains responsible for peer-key verification before enabling chat.
 */
class WebRtcSignalingDispatcher(
    private val connection: SignalingConnection,
    private val localUserId: String,
    private val remoteUserId: String,
    private val peer: WebRtcPeerManager,
    private val scope: CoroutineScope,
    private val listener: Listener
) {
    interface Listener {
        fun onConnectionRequest(sessionId: String)
        fun onConnectionAccepted()
        fun onConnectionRejected()
        fun onPeerDisconnected()
        fun onPeerAuthMessage(type: SignalingMessageType, payload: JSONObject)
        fun onRemoteDescription(type: SignalingMessageType, sdp: String) = Unit
        fun onSignalingError(message: String)
        fun onClosed()
    }

    private var receiveJob: Job? = null
    @Volatile private var closed = false
    @Volatile private var activeSessionId: String? = null

    val sessionId: String? get() = activeSessionId

    /** Start exactly one receive loop after Ktor authentication succeeds. */
    fun start() {
        check(!closed) { "Signaling dispatcher is closed" }
        check(receiveJob == null) { "Signaling dispatcher already started" }
        receiveJob = scope.launch {
            try {
                while (!closed) {
                    val raw = connection.receiveText() ?: break
                    handleIncoming(raw)
                }
            } catch (error: Exception) {
                if (!closed) listener.onSignalingError(error.message ?: "Signaling connection failed")
            } finally {
                if (!closed) {
                    closed = true
                    peer.close()
                    listener.onClosed()
                }
            }
        }
    }

    suspend fun requestConnection(): String {
        check(activeSessionId == null) { "A signaling session is already active" }
        val newSessionId = UUID.randomUUID().toString()
        activeSessionId = newSessionId
        try {
            send(SignalingMessageType.CONNECTION_REQUEST)
            return newSessionId
        } catch (error: Exception) {
            activeSessionId = null
            throw error
        }
    }
    suspend fun acceptConnection() = send(SignalingMessageType.CONNECTION_ACCEPTED)
    suspend fun rejectConnection() = send(SignalingMessageType.CONNECTION_REJECTED)
    suspend fun sendOffer(sdp: String) = send(SignalingMessageType.SDP_OFFER, JSONObject().put("sdp", checkedSdp(sdp)))
    suspend fun sendAnswer(sdp: String) = send(SignalingMessageType.SDP_ANSWER, JSONObject().put("sdp", checkedSdp(sdp)))
    suspend fun sendIceCandidate(candidate: IceCandidate) = send(
        SignalingMessageType.ICE_CANDIDATE,
        JSONObject().put("sdpMid", candidate.sdpMid)
            .put("sdpMLineIndex", candidate.sdpMLineIndex)
            .put("candidate", candidate.sdp)
    )
    suspend fun sendPeerAuthChallenge(payload: JSONObject) = send(SignalingMessageType.PEER_AUTH_CHALLENGE, payload)
    suspend fun sendPeerAuthResponse(payload: JSONObject) = send(SignalingMessageType.PEER_AUTH_RESPONSE, payload)

    suspend fun disconnect() {
        if (closed) return
        try {
            send(SignalingMessageType.DISCONNECT)
        } finally {
            close()
            // Await socket shutdown before the owning Ktor client is disposed.
            runCatching { connection.close() }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        receiveJob?.cancel()
        receiveJob = null
        peer.close()
        scope.launch { connection.close() }
    }

    private suspend fun send(type: SignalingMessageType, payload: JSONObject = JSONObject()) {
        check(!closed) { "Signaling dispatcher is closed" }
        check(connection.authenticatedUserId == localUserId) { "Authenticated identity mismatch" }
        val now = System.currentTimeMillis()
        val currentSessionId = activeSessionId ?: error("No active signaling session")
        val message = SignalingMessage(
            messageId = UUID.randomUUID().toString(),
            sessionId = currentSessionId,
            fromUserId = localUserId,
            toUserId = remoteUserId,
            type = type,
            issuedAtEpochMillis = now,
            expiresAtEpochMillis = now + SignalingMessage.MAX_MESSAGE_LIFETIME_MILLIS,
            payload = payload
        )
        connection.sendText(message.toJson())
    }

    private fun handleIncoming(raw: String) {
        val message = try {
            val json = JSONObject(raw)
            if (json.optString("type") == "ERROR") {
                listener.onSignalingError(json.optString("detail", json.optString("code", "Server signaling error")))
                return
            }
            SignalingMessage.fromJson(raw)
        } catch (error: Exception) {
            listener.onSignalingError("Invalid signaling message: ${error.message ?: "parse error"}")
            return
        }
        if (!message.isFresh() || message.fromUserId != remoteUserId || message.toUserId != localUserId) {
            listener.onSignalingError("Ignored signaling message with invalid sender, recipient, session, or timestamp")
            return
        }
        if (message.type == SignalingMessageType.CONNECTION_REQUEST && activeSessionId == null) {
            activeSessionId = message.sessionId
        }
        if (message.sessionId != activeSessionId) {
            listener.onSignalingError("Ignored signaling message for an unexpected session")
            return
        }
        try {
            when (message.type) {
                SignalingMessageType.CONNECTION_REQUEST -> listener.onConnectionRequest(message.sessionId)
                SignalingMessageType.CONNECTION_ACCEPTED -> listener.onConnectionAccepted()
                SignalingMessageType.CONNECTION_REJECTED -> listener.onConnectionRejected()
                SignalingMessageType.SDP_OFFER -> {
                    val sdp = message.payload.getString("sdp")
                    listener.onRemoteDescription(message.type, sdp)
                    peer.acceptOffer(sdp)
                }
                SignalingMessageType.SDP_ANSWER -> {
                    val sdp = message.payload.getString("sdp")
                    listener.onRemoteDescription(message.type, sdp)
                    peer.acceptAnswer(sdp)
                }
                SignalingMessageType.ICE_CANDIDATE -> {
                    val candidate = IceCandidate(
                        message.payload.getString("sdpMid"),
                        message.payload.getInt("sdpMLineIndex"),
                        message.payload.getString("candidate")
                    )
                    peer.addRemoteIceCandidate(candidate)
                }
                SignalingMessageType.PEER_AUTH_CHALLENGE,
                SignalingMessageType.PEER_AUTH_RESPONSE -> listener.onPeerAuthMessage(message.type, message.payload)
                SignalingMessageType.DISCONNECT -> listener.onPeerDisconnected()
                SignalingMessageType.ERROR -> listener.onSignalingError(message.payload.optString("detail", "Remote signaling error"))
            }
        } catch (error: Exception) {
            listener.onSignalingError(error.message ?: "Could not process signaling message")
        }
    }

    private fun checkedSdp(sdp: String): String {
        require(sdp.isNotBlank() && sdp.length <= MAX_SDP_CHARS) { "Invalid or oversized SDP" }
        return sdp
    }

    companion object {
        private const val MAX_SDP_CHARS = 64 * 1024
    }
}