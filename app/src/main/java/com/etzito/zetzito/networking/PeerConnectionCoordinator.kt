package com.etzito.zetzito.networking

import android.content.Context
import com.etzito.zetzito.security.DeviceIdentityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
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
    @Volatile private var remoteChallengeAnswered = false
    @Volatile private var localChallengeVerified = false

    /** Connect and send a request to the known remote device. */
    suspend fun startOutgoing(): String {
        initializeTransport()
        val activeDispatcher = checkNotNull(dispatcher)
        return activeDispatcher.requestConnection()
    }

    /** Connect to signaling and wait for a request from the known remote device. */
    suspend fun startListening() {
        initializeTransport()
    }

    /** Accept an incoming request after the user explicitly approves it. */
    suspend fun acceptIncoming() {
        check(!closed.get()) { "Peer coordinator is closed" }
        val activeDispatcher = checkNotNull(dispatcher) { "Signaling is not connected" }
        check(activeDispatcher.sessionId != null) { "There is no incoming request to accept" }
        activeDispatcher.acceptConnection()
        beginMutualAuthentication(activeDispatcher)
    }

    /** Reject an incoming request and release the session. */
    suspend fun rejectIncoming() {
        val activeDispatcher = dispatcher ?: return
        try { activeDispatcher.rejectConnection() } finally { close() }
    }

    /** Chat is blocked until both devices have verified each other's key. */
    fun sendMessage(message: String): Boolean {
        if (!authenticated || closed.get()) return false
        return peer?.sendMessage(message) ?: false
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

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        authenticated = false
        dispatcher?.close()
        dispatcher = null
        peer?.close()
        peer = null
        signalingClient.close()
        listener.onClosed()
    }

    private suspend fun initializeTransport() {
        check(!closed.get()) { "Peer coordinator is closed" }
        check(dispatcher == null) { "Peer coordinator has already been started" }
        require(serverUrl.startsWith("wss://", ignoreCase = true)) {
            "Signaling requires a secure wss:// URL"
        }
        require(iceServers.isNotEmpty()) { "At least one STUN/TURN server is required" }
        val connection = signalingClient.connect(serverUrl)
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
            scope.launch {
                try {
                    when (type) {
                        SessionDescription.Type.OFFER -> dispatcher?.sendOffer(sdp)
                        SessionDescription.Type.ANSWER -> dispatcher?.sendAnswer(sdp)
                        else -> listener.onError("Unsupported local SDP type")
                    }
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

        override fun onMessageReceived(message: String) {
            if (authenticated && !closed.get()) listener.onMessageReceived(message)
        }

        override fun onError(message: String) { listener.onError(message) }
    }

    private fun createSignalingListener() = object : WebRtcSignalingDispatcher.Listener {
        override fun onConnectionRequest(sessionId: String) {
            listener.onIncomingConnectionRequest(sessionId)
        }

        override fun onConnectionAccepted() {
            listener.onConnectionAccepted()
            val activeDispatcher = dispatcher ?: return
            scope.launch {
                try {
                    beginMutualAuthentication(activeDispatcher)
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

        override fun onPeerAuthMessage(type: SignalingMessageType, payload: JSONObject) {
            val activeDispatcher = dispatcher ?: return
            scope.launch {
                try {
                    when (type) {
                        SignalingMessageType.PEER_AUTH_CHALLENGE -> {
                            val response = authenticator.createResponse(
                                checkNotNull(activeDispatcher.sessionId), payload
                            )
                            activeDispatcher.sendPeerAuthResponse(response)
                            remoteChallengeAnswered = true
                            updateAuthenticationState()
                        }
                        SignalingMessageType.PEER_AUTH_RESPONSE -> {
                            val verified = authenticator.verifyResponse(
                                checkNotNull(activeDispatcher.sessionId), payload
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

    private suspend fun beginMutualAuthentication(activeDispatcher: WebRtcSignalingDispatcher) {
        if (localChallengeVerified || closed.get()) return
        val session = checkNotNull(activeDispatcher.sessionId) { "Signaling session is missing" }
        val challenge = authenticator.createChallenge(session)
        activeDispatcher.sendPeerAuthChallenge(challenge)
    }

    private fun updateAuthenticationState() {
        if (!authenticated && localChallengeVerified && remoteChallengeAnswered) {
            authenticated = true
            listener.onPeerAuthenticated()
        }
    }
}
