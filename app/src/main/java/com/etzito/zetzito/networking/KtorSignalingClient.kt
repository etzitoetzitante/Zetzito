package com.etzito.zetzito.networking

import com.etzito.zetzito.security.DeviceIdentityManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Secure WebSocket transport for Zetzito's signaling rendezvous service.
 * The first server challenge is signed with the device's Android Keystore
 * identity. Only signaling frames are transported; no chat/media is stored.
 */
class KtorSignalingClient(
    private val httpClient: HttpClient = createHttpClient(),
    private val identityManager: DeviceIdentityManager = DeviceIdentityManager()
) {

    suspend fun connect(serverUrl: String): SignalingConnection {
        require(serverUrl.startsWith("wss://", ignoreCase = true)) {
            "Signaling requires a secure wss:// URL"
        }
        val session = httpClient.webSocketSession(urlString = serverUrl)
        try {
            check(session.isActive) { "Could not establish signaling session" }
            val challengeFrame = withTimeout(AUTH_TIMEOUT_MILLIS) {
                session.incoming.receiveCatching().getOrNull()
            } as? Frame.Text ?: error("Signaling server did not send an authentication challenge")
            val challenge = JSONObject(challengeFrame.readText())
            require(challenge.optString("type") == "AUTH_CHALLENGE") {
                "Unexpected signaling authentication challenge"
            }
            val nonce = challenge.getString("nonce")
            require(nonce.length in 32..128) { "Invalid signaling nonce" }

            val identity = identityManager.getOrCreateIdentity()
            val signedChallenge = "$AUTH_DOMAIN|$nonce|${identity.userId}"
                .toByteArray(Charsets.UTF_8)
            val signature = identityManager.sign(signedChallenge)
            val authFrame = JSONObject()
                .put("type", "AUTH")
                .put("userId", identity.userId)
                .put("publicKey", identity.publicKeyBase64)
                .put("signature", signature)
                .toString()
            session.send(Frame.Text(authFrame))

            val resultFrame = withTimeout(AUTH_TIMEOUT_MILLIS) {
                session.incoming.receiveCatching().getOrNull()
            } as? Frame.Text ?: error("Signaling server closed before authentication completed")
            val result = JSONObject(resultFrame.readText())
            check(result.optString("type") == "AUTH_OK" &&
                result.optString("userId") == identity.userId) {
                "Signaling server rejected device authentication"
            }
            return SignalingConnection(session, identity.userId)
        } catch (error: Exception) {
            if (session.isActive) {
                session.close(CloseReason(CloseReason.Codes.NORMAL, "Authentication failed"))
            }
            throw error
        }
    }

    fun close() {
        httpClient.close()
    }

    companion object {
        private const val AUTH_DOMAIN = "ZETZITO_AUTH_V1"
        private const val AUTH_TIMEOUT_MILLIS = 30_000L

        private fun createHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(WebSockets) {
                pingIntervalMillis = 20_000
                maxFrameSize = 64 * 1024
            }
        }
    }
}

/** One authenticated signaling socket. Close it when the session ends. */
class SignalingConnection internal constructor(
    private val session: WebSocketSession,
    val authenticatedUserId: String
) {

    suspend fun sendText(message: String) {
        require(message.isNotBlank()) { "Signaling message cannot be blank" }
        require(message.length <= MAX_MESSAGE_CHARS) { "Signaling message is too large" }
        check(session.isActive) { "Signaling session is not active" }
        session.send(Frame.Text(message))
    }

    /** Returns null when the server closes the socket. */
    suspend fun receiveText(): String? {
        while (session.isActive) {
            val frame = session.incoming.receiveCatching().getOrNull() ?: return null
            when (frame) {
                is Frame.Text -> return frame.readText().takeIf { it.length <= MAX_MESSAGE_CHARS }
                is Frame.Close -> return null
                else -> Unit
            }
        }
        return null
    }

    suspend fun close() {
        if (session.isActive) {
            session.close(CloseReason(CloseReason.Codes.NORMAL, "Zetzito session ended"))
        }
    }

    private companion object {
        const val MAX_MESSAGE_CHARS = 64 * 1024
    }
}
