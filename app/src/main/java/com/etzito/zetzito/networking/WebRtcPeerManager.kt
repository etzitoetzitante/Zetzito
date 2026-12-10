package com.etzito.zetzito.networking

import android.content.Context
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Data-only WebRTC peer transport. It deliberately creates no camera or
 * microphone tracks. Signaling, peer identity verification, and TURN
 * credential acquisition are supplied by the application layer.
 */
class WebRtcPeerManager(
    context: Context,
    iceServers: List<PeerConnection.IceServer>,
    private val listener: Listener
) {

    interface Listener {
        fun onLocalDescription(type: SessionDescription.Type, sdp: String)
        fun onLocalIceCandidate(candidate: IceCandidate)
        fun onConnectionStateChanged(state: PeerConnection.PeerConnectionState)
        fun onDataChannelStateChanged(state: DataChannel.State) = Unit
        fun onMessageReceived(message: String)
        fun onError(message: String)
    }

    private val closed = AtomicBoolean(false)
    private val factory: PeerConnectionFactory
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var dataChannelRegistered = false
    private var remoteDescriptionSet = false
    private val pendingRemoteCandidates = mutableListOf<IceCandidate>()

    init {
        require(iceServers.isNotEmpty()) {
            "At least one STUN/TURN ICE server must be configured"
        }
        initializeFactory(context.applicationContext)
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        createPeerConnection(iceServers)
    }

    /** Call on the initiating device after creating the manager. */
    fun createOffer() {
        checkOpen()
        if (dataChannel == null) {
            val init = DataChannel.Init().apply {
                ordered = true
                negotiated = false
            }
            dataChannel = peerConnection?.createDataChannel(CHAT_CHANNEL_LABEL, init)
            registerDataChannel()
        }
        peerConnection?.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(description: SessionDescription) {
                peerConnection?.setLocalDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() {
                        listener.onLocalDescription(description.type, description.description)
                    }
                    override fun onCreateFailure(error: String) = listener.onError(error)
                    override fun onSetFailure(error: String) = listener.onError(error)
                }, description)
            }
            override fun onCreateFailure(error: String) = listener.onError(error)
        }, MediaConstraints()) ?: listener.onError("Peer connection is unavailable")
    }

    /** Call on the receiving device with the offer received through signaling. */
    fun acceptOffer(sdp: String) {
        checkOpen()
        setRemoteDescription(SessionDescription.Type.OFFER, sdp) {
            peerConnection?.createAnswer(object : SdpObserverAdapter() {
                override fun onCreateSuccess(description: SessionDescription) {
                    peerConnection?.setLocalDescription(object : SdpObserverAdapter() {
                        override fun onSetSuccess() {
                            listener.onLocalDescription(description.type, description.description)
                        }
                        override fun onCreateFailure(error: String) = listener.onError(error)
                        override fun onSetFailure(error: String) = listener.onError(error)
                    }, description)
                }
                override fun onCreateFailure(error: String) = listener.onError(error)
            }, MediaConstraints()) ?: listener.onError("Peer connection is unavailable")
        }
    }

    /** Call on the initiating device with the answer received through signaling. */
    fun acceptAnswer(sdp: String) {
        checkOpen()
        setRemoteDescription(SessionDescription.Type.ANSWER, sdp)
    }

    /** Add a remote ICE candidate received through the signaling service. */
    fun addRemoteIceCandidate(candidate: IceCandidate) {
        checkOpen()
        if (!remoteDescriptionSet) {
            if (pendingRemoteCandidates.size >= MAX_PENDING_ICE_CANDIDATES) {
                listener.onError("Too many ICE candidates waiting for remote SDP")
                return
            }
            pendingRemoteCandidates.add(candidate)
            return
        }
        val added = peerConnection?.addIceCandidate(candidate) ?: false
        if (!added) listener.onError("Could not add remote ICE candidate")
    }

    /** Send a UTF-8 text message over the peer-to-peer data channel. */
    fun sendMessage(message: String): Boolean {
        checkOpen()
        if (message.isBlank() || message.length > MAX_CHAT_MESSAGE_CHARS) return false
        val channel = dataChannel ?: return false
        if (channel.state() != DataChannel.State.OPEN) return false
        val bytes = message.toByteArray(Charset.forName("UTF-8"))
        return channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { dataChannel?.unregisterObserver() } catch (_: Exception) { }
        try { dataChannel?.close() } catch (_: Exception) { }
        dataChannel = null
        try { peerConnection?.close() } catch (_: Exception) { }
        try { peerConnection?.dispose() } catch (_: Exception) { }
        peerConnection = null
        pendingRemoteCandidates.clear()
        try { factory.dispose() } catch (_: Exception) { }
    }

    private fun createPeerConnection(iceServers: List<PeerConnection.IceServer>) {
        val configuration = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        peerConnection = factory.createPeerConnection(configuration, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidate(candidate: IceCandidate) {
                listener.onLocalIceCandidate(candidate)
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
            override fun onAddStream(stream: org.webrtc.MediaStream) = Unit
            override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) {
                if (dataChannel == null) dataChannel = channel
                registerDataChannel()
            }
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: org.webrtc.RtpReceiver, streams: Array<out org.webrtc.MediaStream>) = Unit
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                listener.onConnectionStateChanged(newState)
            }
        }) ?: throw IllegalStateException("Could not create WebRTC peer connection")
    }

    private fun registerDataChannel() {
        val channel = dataChannel ?: return
        if (dataChannelRegistered) return
        dataChannelRegistered = true
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() {
                listener.onDataChannelStateChanged(channel.state())
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (buffer.binary || buffer.data.remaining() > MAX_CHAT_MESSAGE_CHARS * 4) {
                    listener.onError("Unsupported or oversized data-channel message")
                    return
                }
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                listener.onMessageReceived(String(bytes, Charsets.UTF_8))
            }
        })
    }

    private fun setRemoteDescription(
        type: SessionDescription.Type,
        sdp: String,
        onSuccess: () -> Unit = {}
    ) {
        require(sdp.isNotBlank() && sdp.length <= MAX_SDP_CHARS) { "Invalid or oversized SDP" }
        val description = SessionDescription(type, sdp)
        peerConnection?.setRemoteDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                remoteDescriptionSet = true
                val queued = pendingRemoteCandidates.toList()
                pendingRemoteCandidates.clear()
                queued.forEach { candidate ->
                    val added = peerConnection?.addIceCandidate(candidate) ?: false
                    if (!added) listener.onError("Could not add queued remote ICE candidate")
                }
                onSuccess()
            }
            override fun onCreateFailure(error: String) = listener.onError(error)
            override fun onSetFailure(error: String) = listener.onError(error)
        }, description) ?: listener.onError("Peer connection is unavailable")
    }

    private fun checkOpen() {
        check(!closed.get()) { "WebRTC peer manager is closed" }
    }

    private abstract class SdpObserverAdapter : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String) = Unit
        override fun onSetFailure(error: String) = Unit
    }

    companion object {
        private const val CHAT_CHANNEL_LABEL = "zetzito-chat-v1"
        private const val MAX_CHAT_MESSAGE_CHARS = ChatMessageEnvelope.MAX_ENVELOPE_CHARS
        private const val MAX_SDP_CHARS = 64 * 1024
        private const val MAX_PENDING_ICE_CANDIDATES = 256
        @Volatile private var factoryInitialized = false

        @Synchronized
        private fun initializeFactory(context: Context) {
            if (factoryInitialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions()
            )
            factoryInitialized = true
        }
    }
}
