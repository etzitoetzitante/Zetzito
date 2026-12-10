package com.etzito.zetzito.networking

import android.content.Context
import com.etzito.zetzito.security.DeviceIdentityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the complete one-to-one data-only connection lifecycle:
 * authenticated signaling -> request/accept -> SDP/ICE -> mutual device-key
 * proof -> WebRTC data channel. It does not persist messages or media.
 */
class PeerChatSessionController(
    context: Context,
    private val signalingUrl: String,
    private val remoteUserId: String,
    private val scope: CoroutineScope,
    private val listener: Listener,
    iceServers: List<PeerConnection.IceServer> = defaultIceServers()
) {
    interface Listener {
        fun onStatus(message: String)
        fun onIncomingRequest()
        fun onConnectionState(state: PeerConnection.PeerConnectionState)
        fun onDataChannelState(state: DataChannel.State)
        fun onAuthenticated()
        fun onMessage(message: String)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val identityManager = DeviceIdentityManager()
    private val identity by lazy { identityManager.getOrCreateIdentity() }
    private val closed = AtomicBoolean(false)
    private val random = SecureRandom()
    private val seenMessageIds = ConcurrentHashMap.newKeySet<String>()
    private val peer: WebRtcPeerManager
    private val signalingClient = KtorSignalingClient(identityManager = identityManager)
    @Volatile private var connection: SignalingConnection? = null
    @Volatile private var dispatcher: WebRtcSignalingDispatcher? = null
    @Volatile private var pendingChallenge: String? = null
    @Volatile private var authenticated = false

    init {
        require(remoteUserId.matches(Regex("^[a-f0-9]{64}$"))) { "Invalid remote device ID" }
        require(signalingUrl.startsWith("wss://", true)) { "Secure WSS signaling URL is required" }
        require(iceServers.isNotEmpty()) { "At least one STUN/TURN server is required" }
        peer = WebRtcPeerManager(appContext, iceServers, object : WebRtcPeerManager.Listener {
            override fun onLocalDescription(type: SessionDescription.Type, sdp: String) {
                scope.launch {
                    runCatching {
                        val active = dispatcher ?: error("Signaling is not ready")
                        if (type == SessionDescription.Type.OFFER) active.sendOffer(sdp)
                        else active.sendAnswer(sdp)
                    }.onFailure { listener.onError(it.message ?: "Could not send SDP") }
                }
            }

            override fun onLocalIceCandidate(candidate: IceCandidate) {
                scope.launch {
                    runCatching { dispatcher?.sendIceCandidate(candidate) }
                        .onFailure { listener.onError(it.message ?: "Could not send ICE candidate") }
                }
            }

            override fun onConnectionStateChanged(state: PeerConnection.PeerConnectionState) {
                listener.onConnectionState(state)
                if (state == PeerConnection.PeerConnectionState.FAILED) {
                    listener.onError("No fue posible establecer la conexión P2P. Puede requerirse un servidor TURN.")
                }
            }

            override fun onDataChannelStateChanged(state: DataChannel.State) {
                listener.onDataChannelState(state)
            }

            override fun onMessageReceived(message: String) {
                if (!authenticated) {
                    listener.onError("Se descartó un mensaje recibido antes de autenticar el otro dispositivo.")
                    return
                }
                try {
                    val envelope = JSONObject(message)
                    require(envelope.getInt("version") == CHAT_PROTOCOL_VERSION)
                    val messageId = envelope.getString("id")
                    val sentAt = envelope.getLong("sentAt")
                    val text = envelope.getString("text")
                    val now = System.currentTimeMillis()
                    require(messageId.length in 16..128)
                    require(kotlin.math.abs(now - sentAt) <= MESSAGE_MAX_AGE_MILLIS)
                    require(text.isNotBlank() && text.length <= MAX_CHAT_TEXT_CHARS)
                    if (seenMessageIds.add(messageId)) {
                        if (seenMessageIds.size > MAX_SEEN_MESSAGES) {
                            val iterator = seenMessageIds.iterator()
                            if (iterator.hasNext()) seenMessageIds.remove(iterator.next())
                        }
                        listener.onMessage(text)
                    }
                } catch (error: Exception) {
                    listener.onError("Mensaje P2P inválido: ${error.message ?: "formato incorrecto"}")
                }
            }

            override fun onError(message: String) {
                listener.onError(message)
            }
        })
    }

    /** Opens the authenticated signaling socket and waits for a peer request. */
    suspend fun prepare() {
        check(!closed.get()) { "Connection controller is closed" }
        check(connection == null) { "Signaling is already prepared" }
        listener.onStatus("Conectando al servicio seguro…")
        val socket = signalingClient.connect(signalingUrl)
        check(socket.authenticatedUserId == identity.userId) { "Local device identity mismatch" }
        connection = socket
        val route = WebRtcSignalingDispatcher(
            connection = socket,
            localUserId = identity.userId,
            remoteUserId = remoteUserId,
            peer = peer,
            scope = scope,
            listener = object : WebRtcSignalingDispatcher.Listener {
                override fun onConnectionRequest(sessionId: String) {
                    listener.onStatus("Solicitud de conexión recibida")
                    listener.onIncomingRequest()
                }

                override fun onConnectionAccepted() {
                    listener.onStatus("Solicitud aceptada; negociando conexión P2P…")
                    scope.launch {
                        issuePeerChallenge()
                        peer.createOffer()
                    }
                }

                override fun onConnectionRejected() {
                    listener.onStatus("La otra persona rechazó la conexión")
                }

                override fun onPeerDisconnected() {
                    listener.onStatus("La otra persona se desconectó")
                    authenticated = false
                }

                override fun onPeerAuthMessage(type: SignalingMessageType, payload: JSONObject) {
                    handlePeerAuthentication(type, payload)
                }

                override fun onSignalingError(message: String) {
                    listener.onError(message)
                }

                override fun onClosed() {
                    authenticated = false
                    listener.onStatus("Se cerró la señalización")
                }
            }
        )
        dispatcher = route
        route.start()
        listener.onStatus("Listo. Esperando solicitud de conexión.")
    }

    /** Called by the initiating device after prepare(). */
    suspend fun requestConnection() {
        checkReady()
        dispatcher!!.requestConnection()
        listener.onStatus("Solicitud enviada. Esperando aceptación…")
    }

    /** Called by the receiving device after onIncomingRequest(). */
    suspend fun acceptIncoming() {
        checkReady()
        dispatcher!!.acceptConnection()
        listener.onStatus("Solicitud aceptada. Verificando dispositivo…")
        issuePeerChallenge()
    }

    suspend fun rejectIncoming() {
        checkReady()
        dispatcher!!.rejectConnection()
        listener.onStatus("Solicitud rechazada")
    }

    fun sendMessage(message: String): Boolean {
        if (!authenticated || closed.get() || message.isBlank() || message.length > MAX_CHAT_TEXT_CHARS) return false
        val envelope = JSONObject()
            .put("version", CHAT_PROTOCOL_VERSION)
            .put("id", UUID.randomUUID().toString())
            .put("sentAt", System.currentTimeMillis())
            .put("text", message)
            .toString()
        return peer.sendMessage(envelope)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        authenticated = false
        val active = dispatcher
        if (active != null) {
            scope.launch {
                runCatching { active.disconnect() }
                signalingClient.close()
            }
        } else {
            peer.close()
            scope.launch {
                runCatching { connection?.close() }
                signalingClient.close()
            }
        }
        listener.onStatus("Conexión cerrada")
    }

    private suspend fun issuePeerChallenge() {
        val session = dispatcher?.sessionId ?: error("No active peer session")
        val nonceBytes = ByteArray(32).also(random::nextBytes)
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes)
        pendingChallenge = nonce
        val proof = peerProof(session, nonce, identity.userId)
        dispatcher?.sendPeerAuthChallenge(
            JSONObject()
                .put("nonce", nonce)
                .put("userId", identity.userId)
                .put("publicKey", identity.publicKeyBase64)
                .put("signature", identityManager.sign(proof))
        )
    }

    private fun handlePeerAuthentication(type: SignalingMessageType, payload: JSONObject) {
        try {
            val session = dispatcher?.sessionId ?: error("No active peer session")
            val nonce = payload.getString("nonce")
            require(nonce.length in 32..128) { "Invalid peer challenge nonce" }
            val claimedId = payload.getString("userId")
            val publicKey = payload.getString("publicKey")
            val signature = payload.getString("signature")
            require(claimedId == remoteUserId) { "Peer identity does not match the selected device" }
            require(fingerprint(publicKey) == remoteUserId) { "Peer public key fingerprint mismatch" }
            require(DeviceIdentityManager.verify(publicKey, peerProof(session, nonce, remoteUserId), signature)) {
                "Peer device signature is invalid"
            }

            when (type) {
                SignalingMessageType.PEER_AUTH_CHALLENGE -> {
                    scope.launch {
                        val response = JSONObject()
                            .put("nonce", nonce)
                            .put("userId", identity.userId)
                            .put("publicKey", identity.publicKeyBase64)
                            .put("signature", identityManager.sign(peerProof(session, nonce, identity.userId)))
                        dispatcher?.sendPeerAuthResponse(response)
                        markAuthenticated()
                    }
                }
                SignalingMessageType.PEER_AUTH_RESPONSE -> {
                    require(pendingChallenge == nonce) { "Unexpected or replayed peer authentication response" }
                    pendingChallenge = null
                    markAuthenticated()
                }
                else -> Unit
            }
        } catch (error: Exception) {
            authenticated = false
            listener.onError(error.message ?: "Peer authentication failed")
        }
    }

    private fun markAuthenticated() {
        if (authenticated || closed.get()) return
        authenticated = true
        listener.onAuthenticated()
        listener.onStatus("Dispositivo verificado. Canal P2P listo.")
    }

    private fun peerProof(sessionId: String, nonce: String, userId: String): ByteArray =
        "$PEER_AUTH_DOMAIN|$sessionId|$nonce|$userId".toByteArray(Charsets.UTF_8)

    private fun fingerprint(publicKeyBase64: String): String {
        val bytes = Base64.getUrlDecoder().decode(publicKeyBase64)
        return MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun checkReady() {
        check(!closed.get()) { "Connection controller is closed" }
        check(connection != null && dispatcher != null) { "Call prepare() first" }
    }

    companion object {
        private const val PEER_AUTH_DOMAIN = "ZETZITO_PEER_AUTH_V1"
        private const val CHAT_PROTOCOL_VERSION = 1
        private const val MAX_CHAT_TEXT_CHARS = 8192
        private const val MESSAGE_MAX_AGE_MILLIS = 5 * 60 * 1000L
        private const val MAX_SEEN_MESSAGES = 2048

        fun defaultIceServers(): List<PeerConnection.IceServer> = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )
    }
}
