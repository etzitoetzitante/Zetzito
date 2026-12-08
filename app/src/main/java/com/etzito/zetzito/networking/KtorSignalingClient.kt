package com.etzito.zetzito.networking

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

/**
 * Minimal WebSocket transport for the future Zetzito signaling service.
 * It transports signaling frames only; it is not a chat or media store.
 * A production caller must authenticate the socket and validate every
 * received message against the active peer/session before acting on it.
 */
class KtorSignalingClient(
    private val httpClient: HttpClient = createHttpClient()
) {

    suspend fun connect(serverUrl: String): SignalingConnection {
        require(serverUrl.startsWith("wss://", ignoreCase = true)) {
            "Signaling requires a secure wss:// URL"
        }
        val session = httpClient.webSocketSession(urlString = serverUrl)
        check(session.isActive) { "Could not establish signaling session" }
        return SignalingConnection(session)
    }

    fun close() {
        httpClient.close()
    }

    companion object {
        private fun createHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(WebSockets) {
                pingIntervalMillis = 20_000
                maxFrameSize = 64 * 1024
            }
        }
    }
}

/** One active signaling socket. Close it when the call/session ends. */
class SignalingConnection internal constructor(
    private val session: WebSocketSession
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
