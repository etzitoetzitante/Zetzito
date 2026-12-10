package com.etzito.zetzito.signaling

import io.ktor.server.application.*
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.*
import io.ktor.server.response.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.withTimeout
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.time.Duration.Companion.seconds

private const val MAX_FRAME_CHARS = 64 * 1024
private const val ROOM_TTL_MILLIS = 2 * 60 * 1000L
private const val AUTH_DOMAIN = "ZETZITO_AUTH_V1"
private val json = Json { ignoreUnknownKeys = false }
private val random = SecureRandom()

private data class Peer(
    val userId: String,
    val socket: DefaultWebSocketServerSession
)

private data class Room(
    val sessionId: String,
    val initiatorId: String,
    val recipientId: String,
    val expiresAt: Long,
    @Volatile var accepted: Boolean = false
)

private val peers = ConcurrentHashMap<String, Peer>()
private val rooms = ConcurrentHashMap<String, Room>()
private val requestTimes = ConcurrentHashMap<String, ConcurrentLinkedDeque<Long>>()
private val seenMessageIds = ConcurrentHashMap<String, Long>()

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(Netty, host = "0.0.0.0", port = port) {
        install(WebSockets) {
            pingPeriod = 20.seconds
            timeout = 30.seconds
            maxFrameSize = MAX_FRAME_CHARS.toLong()
        }
        routing {
            get("/health") {
                call.respondText("Zetzito signaling service is running")
            }
            webSocket("/v1/signaling") {
                handleSignalingSocket()
            }
            directoryRoutes()
        }
    }.start(wait = true)
}

private suspend fun DefaultWebSocketServerSession.handleSignalingSocket() {
    val nonceBytes = ByteArray(32).also(random::nextBytes)
    val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes)
    send(Frame.Text(buildJsonObject {
        put("type", "AUTH_CHALLENGE")
        put("nonce", nonce)
        put("expiresInSeconds", 30)
    }.toString()))

    val authFrame = withTimeout(30_000L) { incoming.receiveCatching().getOrNull() } as? Frame.Text ?: run {
        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Authentication required"))
        return
    }
    if (authFrame.readText().length > 8 * 1024) {
        close(CloseReason(CloseReason.Codes.TOO_BIG, "Authentication frame too large"))
        return
    }
    val auth = parseObject(authFrame.readText()) ?: run {
        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Invalid authentication frame"))
        return
    }
    if (auth.string("type") != "AUTH" || !authenticate(auth, nonce)) {
        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Authentication failed"))
        return
    }

    val userId = auth.string("userId") ?: return
    val sanction = activeDirectorySanction(userId)
    if (sanction != null) {
        val type = sanction["type"]?.jsonPrimitive?.contentOrNull ?: "RESTRICTED"
        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Account restricted: $type"))
        return
    }
    val peer = Peer(userId, this)
    if (peers.putIfAbsent(userId, peer) != null) {
        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Device already connected"))
        return
    }
    send(Frame.Text(buildJsonObject {
        put("type", "AUTH_OK")
        put("userId", userId)
    }.toString()))

    try {
        for (frame in incoming) {
            if (frame !is Frame.Text) continue
            val raw = frame.readText()
            if (raw.length > MAX_FRAME_CHARS) {
                close(CloseReason(CloseReason.Codes.TOO_BIG, "Frame too large"))
                break
            }
            val message = parseObject(raw) ?: continue
            routeSignal(userId, message, raw)
        }
    } finally {
        peers.remove(userId, peer)
        rooms.entries.removeIf { (_, room) ->
            room.initiatorId == userId || room.recipientId == userId
        }
        requestTimes.remove(userId)
    }
}

private fun authenticate(auth: JsonObject, nonce: String): Boolean {
    return try {
        val userId = auth.string("userId") ?: return false
        val publicKeyText = auth.string("publicKey") ?: return false
        val signatureText = auth.string("signature") ?: return false
        if (!userId.matches(Regex("^[a-f0-9]{64}$")) ||
            publicKeyText.length > 4096 || signatureText.length > 1024) return false
        val publicKeyBytes = Base64.getUrlDecoder().decode(publicKeyText)
        val expectedId = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (expectedId != userId) return false
        val publicKey = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(publicKeyBytes))
        val signedText = "$AUTH_DOMAIN|$nonce|$userId".toByteArray(Charsets.UTF_8)
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update(signedText)
            verify(Base64.getUrlDecoder().decode(signatureText))
        }
    } catch (_: Exception) {
        false
    }
}

private suspend fun DefaultWebSocketServerSession.routeSignal(
    authenticatedUserId: String,
    message: JsonObject,
    raw: String
) {
    val type = message.string("type") ?: return
    val from = message.string("fromUserId") ?: return
    val to = message.string("toUserId") ?: return
    val sessionId = message.string("sessionId") ?: return
    if (from != authenticatedUserId || to == from ||
        from.length > 128 || to.length > 128 || sessionId.length > 128) return

    val now = System.currentTimeMillis()
    val issuedAt = message["issuedAtEpochMillis"]?.jsonPrimitive?.longOrNull ?: return
    val expiresAt = message["expiresAtEpochMillis"]?.jsonPrimitive?.longOrNull ?: return
    val messageId = message.string("messageId") ?: return
    if (messageId.isBlank() || messageId.length > 128 ||
        issuedAt > now + 30_000L || expiresAt <= now ||
        expiresAt <= issuedAt || expiresAt - issuedAt > ROOM_TTL_MILLIS) return
    rooms.entries.removeIf { it.value.expiresAt <= now }
    seenMessageIds.entries.removeIf { it.value <= now }
    if (seenMessageIds.putIfAbsent(messageId, expiresAt) != null) {
        sendError("REPLAYED_MESSAGE", "Signaling message was already received")
        return
    }
    if (isDirectoryBlocked(from, to)) {
        sendError("PEER_BLOCKED", "Signaling is disabled because one device has blocked the other")
        return
    }
    val recipient = peers[to]
    if (recipient == null) {
        sendError("PEER_UNAVAILABLE", "The other device is not connected")
        return
    }

    when (type) {
        "CONNECTION_REQUEST" -> {
            if (!allowRequest(from, now)) {
                sendError("RATE_LIMITED", "Too many connection requests")
                return
            }
            val room = Room(sessionId, from, to, now + ROOM_TTL_MILLIS)
            if (rooms.putIfAbsent(sessionId, room) != null) {
                sendError("SESSION_EXISTS", "Session identifier is already in use")
                return
            }
            recipient.socket.send(Frame.Text(raw))
        }
        "CONNECTION_ACCEPTED", "CONNECTION_REJECTED" -> {
            val room = rooms[sessionId] ?: return sendError("SESSION_EXPIRED", "Session expired")
            if (room.initiatorId != to || room.recipientId != from) return
            if (type == "CONNECTION_ACCEPTED") room.accepted = true
            recipient.socket.send(Frame.Text(raw))
            if (type == "CONNECTION_REJECTED") rooms.remove(sessionId, room)
        }
        "SDP_OFFER", "SDP_ANSWER", "ICE_CANDIDATE",
        "PEER_AUTH_CHALLENGE", "PEER_AUTH_RESPONSE" -> {
            val room = rooms[sessionId] ?: return sendError("SESSION_EXPIRED", "Session expired")
            val isParticipant = (room.initiatorId == from && room.recipientId == to) ||
                (room.recipientId == from && room.initiatorId == to)
            if (!room.accepted || !isParticipant || room.expiresAt <= now) return
            recipient.socket.send(Frame.Text(raw))
        }
        "DISCONNECT" -> {
            val room = rooms[sessionId] ?: return
            val isParticipant = (room.initiatorId == from && room.recipientId == to) ||
                (room.recipientId == from && room.initiatorId == to)
            if (isParticipant) {
                recipient.socket.send(Frame.Text(raw))
                rooms.remove(sessionId, room)
            }
        }
        else -> sendError("UNSUPPORTED_TYPE", "Unsupported signaling message")
    }
}

private fun allowRequest(userId: String, now: Long): Boolean {
    val times = requestTimes.computeIfAbsent(userId) { ConcurrentLinkedDeque() }
    while (true) {
        val oldest = times.peekFirst() ?: break
        if (now - oldest < 60_000L) break
        times.pollFirst()
    }
    if (times.size >= 10) return false
    times.addLast(now)
    return true
}

private suspend fun DefaultWebSocketServerSession.sendError(code: String, detail: String) {
    send(Frame.Text(buildJsonObject {
        put("type", "ERROR")
        put("code", code)
        put("detail", detail)
    }.toString()))
}

private fun parseObject(raw: String): JsonObject? = try {
    json.parseToJsonElement(raw).jsonObject
} catch (_: Exception) {
    null
}

private fun JsonObject.string(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull


/**
 * Remove pending rendezvous rooms as soon as a block is registered.
 * Existing direct WebRTC data channels cannot be remotely closed by this server;
 * clients must also close locally when their block list changes.
 */
internal suspend fun disconnectSanctionedPeer(userId: String) {
    val peer = peers.remove(userId)
    rooms.entries.removeIf { (_, room) ->
        room.initiatorId == userId || room.recipientId == userId
    }
    if (peer != null) {
        runCatching {
            peer.socket.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Account restricted by moderation"))
        }
    }
}

internal fun revokeBlockedSessions(firstUserId: String, secondUserId: String) {
    rooms.entries.removeIf { (_, room) ->
        (room.initiatorId == firstUserId && room.recipientId == secondUserId) ||
            (room.initiatorId == secondUserId && room.recipientId == firstUserId)
    }
}
