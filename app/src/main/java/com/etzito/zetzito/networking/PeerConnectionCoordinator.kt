package com.etzito.zetzito.networking

import android.content.Context
import com.etzito.zetzito.security.DeviceIdentityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates one remote peer session: WSS signaling, WebRTC negotiation,
 * and mutual device-key authentication. The remote public key must come
 * from a trusted discovery result, never from an unauthenticated message.
 */
class PeerConnectionCoordinator(
    context: Context,
    private val serverUrl: String,
    private val remoteUserId: String,
    remotePublicKeyBase64: String,
    private val iceServers: List<PeerConnection.IceServer>,
    private val scope: CoroutineScope,
    private val listener: Listener,
    private val identityManager: DeviceIdentityManager = DeviceIdentityManager()
) {
    interface Listener {
        fun onIncomingConnectionRequest(sessionId: String)
        fun onConnectionAccepted()
        fun onConnectionRejected()
        fun onPeerAuthenticated()
        fun onPeerConnectionStateChanged(state: PeerConnection.PeerConnectionState)
        fun onDataChannelStateChanged(state: org.webrtc.DataChannel.State) = Unit
        fun onMessageReceived(message: String)
        fun onPeerDisconnected()
        fun onError(message: String)
        fun onClosed()
    }

    private val appContext = context.applicationContext
    private val expectedRemotePublicKey = remotePublicKeyBase64
    private val closed = AtomicBoolean(false)
    private val authenticator = PeerIdentityAuthenticator(
        identityManager, remoteUserId, expectedRemotePublicKey
    )
    private val signalingClient = KtorSignalingClient(identityManager = identityManager)
    @Volatile private var dispatcher: WebRtcSignalingDispatcher? = null
    @Volatile private var peer: WebRtcPeerManager? = null
    @Volatile private var authenticated = false
    @Volatile private var localUserId: String? = null
    @Volatile private var localIsInitiator = false
    @Volatile private var localOfferHash: String? = null
    @Volatile private var localAnswerHash: String? = null
    @Volatile private var remoteOfferHash: String? = null
    @Volatile private var remoteAnswerHash: String? = null
    @Volatile private var sdpTranscriptHash: String? = null
    @Volatile private var authenticationStarted = false
    private val receivedMessageIds = LinkedHashSet<String>()
    @Volatile private var remoteChallengeAnswered = false
    @Volatile private var localChallengeVerified = false

    /** Connect and send a request to the known remote device. */
    suspend fun startOutgoing(): String {
        localIsInitiator = true
        initializeTransport()
        val activeDispatcher = checkNotNull(dispatcher)
        return activeDispatcher.requestConnection()
    }

    /** Connect to signaling and wait for a request from the known remote device. */
    suspend fun startListening() {
        localIsInitiator = false
        initializeTransport()
    }

    /** Accept an incoming request after the user explicitly approves it. */
    suspend fun acceptIncoming() {
        check(!closed.get()) { "Peer coordinator is closed" }
        val activeDispatcher = checkNotNull(dispatcher) { "Signaling is not connected" }
        check(activeDispatcher.sessionId != null) { "There is no incoming request to accept" }
        activeDispatcher.acceptConnection()
    }

    /** Reject an incoming request and release the session. */
    suspend fun rejectIncoming() {
        val activeDispatcher = dispatcher ?: return
        try { activeDispatcher.rejectConnection() } finally { close() }
    }

    /** Chat is blocked until both devices have verified each other's key. */
    fun sendMessage(message: String): Boolean {
        if (!authenticated || closed.get()) return false
        val session = dispatcher?.sessionId ?: return false
        val localId = localUserId ?: return false
        return try {
            val envelope = ChatMessageEnvelope.create(session, localId, remoteUserId, message)
            peer?.sendMessage(envelope.toJson()) ?: false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun disconnect() {
        val activeDispatcher = dispatcher
        if (activeDispatcher != null) {
            try { activeDispatcher.disconnect() } catch (error: Exception) {
                listener.onError(error.message ?: "Could not disconnect signaling session")
            }
        }
        close()
    }

    /**
     * Call whenever the local block list changes. A blocked peer's direct
     * WebRTC channel is closed locally; the server separately rejects future
     * signaling and removes any pending rendezvous room.
     */
    fun enforceBlockList(blockedUserIds: Set<String>) {
        if (remoteUserId in blockedUserIds) close()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        authenticated = false
        synchronized(receivedMessageIds) { receivedMessageIds.clear() }
        val activeDispatcher = dispatcher
        val activePeer = peer
        dispatcher = null
        peer = null
        if (activeDispatcher != null) {
            scope.launch {
                runCatching { activeDispatcher.disconnect() }
                activePeer?.close()
                signalingClient.close()
                listener.onClosed()
            }
        } else {
            activePeer?.close()
            signalingClient.close()
            listener.onClosed()
        }
    }

    private suspend fun initializeTransport() {
        check(!closed.get()) { "Peer coordinator is closed" }
        check(dispatcher == null) { "Peer coordinator has already been started" }
        require(serverUrl.startsWith("wss://", ignoreCase = true)) {
            "Signaling requires a secure wss:// URL"
        }
        require(iceServers.isNotEmpty()) { "At least one STUN/TURN server is required" }
        val connection = signalingClient.connect(serverUrl)
        localUserId = connection.authenticatedUserId
        try {
            val peerManager = WebRtcPeerManager(appContext, iceServers, createPeerListener())
            val signalingDispatcher = WebRtcSignalingDispatcher(
                connection = connection,
                localUserId = connection.authenticatedUserId,
                remoteUserId = remoteUserId,
                peer = peerManager,
                scope = scope,
                listener = createSignalingListener()
            )
            peer = peerManager
            dispatcher = signalingDispatcher
            signalingDispatcher.start()
        } catch (error: Exception) {
            connection.close()
            signalingClient.close()
            throw error
        }
    }

    private fun createPeerListener() = object : WebRtcPeerManager.Listener {
        override fun onLocalDescription(type: SessionDescription.Type, sdp: String) {
            recordSdpDescription(type, sdp, isLocal = true)
            scope.launch {
                try {
                    when (type) {
                        SessionDescription.Type.OFFER -> dispatcher?.sendOffer(sdp)
                        SessionDescription.Type.ANSWER -> dispatcher?.sendAnswer(sdp)
                        else -> listener.onError("Unsupported local SDP type")
                    }
                    startMutualAuthenticationIfReady()
                } catch (error: Exception) {
                    listener.onError(error.message ?: "Could not send local SDP")
                }
            }
        }

        override fun onLocalIceCandidate(candidate: IceCandidate) {
            scope.launch {
                try { dispatcher?.sendIceCandidate(candidate) } catch (error: Exception) {
                    listener.onError(error.message ?: "Could not send ICE candidate")
                }
            }
        }

        override fun onConnectionStateChanged(state: PeerConnection.PeerConnectionState) {
            listener.onPeerConnectionStateChanged(state)
        }

        override fun onDataChannelStateChanged(state: org.webrtc.DataChannel.State) {
            listener.onDataChannelStateChanged(state)
        }

        override fun onMessageReceived(message: String) {
            if (!authenticated || closed.get()) return
            val session = dispatcher?.sessionId ?: return
            val localId = localUserId ?: return
            try {
                val envelope = ChatMessageEnvelope.parse(
                    raw = message,
                    expectedSessionId = session,
                    expectedSenderId = remoteUserId,
                    expectedRecipientId = localId
                )
                val isNew = synchronized(receivedMessageIds) {
                    if (!receivedMessageIds.add(envelope.messageId)) {
                        false
                    } else {
                        while (receivedMessageIds.size > MAX_REMEMBERED_MESSAGE_IDS) {
                            val iterator = receivedMessageIds.iterator()
                            if (iterator.hasNext()) {
                                iterator.next()
                                iterator.remove()
                            } else break
                        }
                        true
                    }
                }
                if (isNew) listener.onMessageReceived(envelope.text)
            } catch (error: Exception) {
                listener.onError(error.message ?: "Invalid peer chat message")
            }
        }

        override fun onError(message: String) { listener.onError(message) }
    }

    private fun createSignalingListener() = object : WebRtcSignalingDispatcher.Listener {
        override fun onConnectionRequest(sessionId: String) {
            listener.onIncomingConnectionRequest(sessionId)
        }

        override fun onConnectionAccepted() {
            listener.onConnectionAccepted()
            scope.launch {
                try {
                    peer?.createOffer()
                } catch (error: Exception) {
                    listener.onError(error.message ?: "Could not start peer negotiation")
                    close()
                }
            }
        }

        override fun onConnectionRejected() {
            listener.onConnectionRejected()
            close()
        }

        override fun onPeerDisconnected() {
            listener.onPeerDisconnected()
            close()
        }

        override fun onRemoteDescription(type: SignalingMessageType, sdp: String) {
            val descriptionType = when (type) {
                SignalingMessageType.SDP_OFFER -> SessionDescription.Type.OFFER
                SignalingMessageType.SDP_ANSWER -> SessionDescription.Type.ANSWER
                else -> return
            }
            recordSdpDescription(descriptionType, sdp, isLocal = false)
            startMutualAuthenticationIfReady()
        }

        override fun onPeerAuthMessage(type: SignalingMessageType, payload: JSONObject) {
            val activeDispatcher = dispatcher ?: return
            scope.launch {
                try {
                    val transcriptHash = checkNotNull(sdpTranscriptHash) {
                        "WebRTC SDP transcript is not ready for peer authentication"
                    }
                    when (type) {
                        SignalingMessageType.PEER_AUTH_CHALLENGE -> {
                            val response = authenticator.createResponse(
                                checkNotNull(activeDispatcher.sessionId), payload, transcriptHash
                            )
                            activeDispatcher.sendPeerAuthResponse(response)
                            remoteChallengeAnswered = true
                            updateAuthenticationState()
                        }
                        SignalingMessageType.PEER_AUTH_RESPONSE -> {
                            val verified = authenticator.verifyResponse(
                                checkNotNull(activeDispatcher.sessionId), payload, transcriptHash
                            )
                            if (!verified) throw SecurityException("Remote device identity verification failed")
                            localChallengeVerified = true
                            updateAuthenticationState()
                        }
                        else -> Unit
                    }
                } catch (error: Exception) {
                    listener.onError(error.message ?: "Peer authentication failed")
                    close()
                }
            }
        }

        override fun onSignalingError(message: String) { listener.onError(message) }
        override fun onClosed() {
            if (!closed.get()) {
                listener.onError("Signaling connection closed")
                close()
            }
        }
    }

    private fun recordSdpDescription(
        type: SessionDescription.Type,
        sdp: String,
        isLocal: Boolean
    ) {
        val hash = sha256Hex(sdp)
        synchronized(this) {
            when (type) {
                SessionDescription.Type.OFFER -> {
                    if (isLocal) localOfferHash = hash else remoteOfferHash = hash
                }
                SessionDescription.Type.ANSWER -> {
                    if (isLocal) localAnswerHash = hash else remoteAnswerHash = hash
                }
                else -> Unit
            }
            val offerHash = if (localIsInitiator) localOfferHash else remoteOfferHash
            val answerHash = if (localIsInitiator) remoteAnswerHash else localAnswerHash
            val session = dispatcher?.sessionId
            if (session != null && offerHash != null && answerHash != null) {
                sdpTranscriptHash = sha256Hex(
                    "ZETZITO_WEBRTC_DTLS_BINDING_V1|$session|${if (localIsInitiator) localUserId else remoteUserId}|$offerHash|$answerHash"
                )
            }
        }
    }

    /** Start signed peer authentication only after the local SDP has been relayed. */
    private fun startMutualAuthenticationIfReady() {
        val start = synchronized(this) {
            val transcript = sdpTranscriptHash
            val activeDispatcher = dispatcher
            if (!authenticationStarted && transcript != null && activeDispatcher?.sessionId != null) {
                authenticationStarted = true
                Pair(activeDispatcher, transcript)
            } else null
        } ?: return

        scope.launch {
            try {
                val session = checkNotNull(start.first.sessionId)
                val challenge = authenticator.createChallenge(session, start.second)
                start.first.sendPeerAuthChallenge(challenge)
            } catch (error: Exception) {
                listener.onError(error.message ?: "Could not authenticate the negotiated WebRTC connection")
                close()
            }
        }
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun updateAuthenticationState() {
        if (!authenticated && localChallengeVerified && remoteChallengeAnswered) {
            authenticated = true
            listener.onPeerAuthenticated()
        }
    }

    companion object {
        private const val MAX_REMEMBERED_MESSAGE_IDS = 256

        /** Public STUN bootstrap; production deployments should also provide authenticated TURN. */
        fun defaultIceServers(): List<PeerConnection.IceServer> = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()
        )
    }
}
