package com.etzito.zetzito.networking

import com.etzito.zetzito.security.DeviceIdentityManager
import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Mutual device authentication for one signaling session.
 * A challenge is bound to both device IDs and the session ID. The expected
 * remote public key must come from an already trusted discovery record.
 */
class PeerIdentityAuthenticator(
    private val identityManager: DeviceIdentityManager,
    private val expectedRemoteUserId: String,
    private val expectedRemotePublicKeyBase64: String
) {
    private val localIdentity by lazy { identityManager.getOrCreateIdentity() }

    init {
        require(expectedRemoteUserId.matches(Regex("^[a-f0-9]{64}$"))) {
            "Expected peer ID is invalid"
        }
        val publicKeyBytes = Base64.decode(
            expectedRemotePublicKeyBase64,
            Base64.URL_SAFE or Base64.NO_WRAP
        )
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        require(fingerprint == expectedRemoteUserId) {
            "Expected peer public key does not match its device ID"
        }
    }
    private val pendingChallenges = ConcurrentHashMap<String, PendingChallenge>()
    private val consumedRemoteNonces = LinkedHashSet<String>()

    data class PendingChallenge(
        val sessionId: String,
        val nonce: String,
        val issuedAt: Long,
        val expiresAt: Long,
        val transcriptHash: String
    )

    /** Create a fresh challenge to authenticate the remote device. */
    @Synchronized
    fun createChallenge(sessionId: String, transcriptHash: String): JSONObject {
        require(sessionId.isNotBlank() && sessionId.length <= 128)
        require(transcriptHash.matches(Regex("^[a-f0-9]{64}$")))
        val identity = localIdentity
        val nonceBytes = ByteArray(NONCE_BYTES).also(secureRandom::nextBytes)
        val nonce = Base64.encodeToString(nonceBytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val now = System.currentTimeMillis()
        val expiresAt = now + CHALLENGE_LIFETIME_MILLIS
        pendingChallenges[sessionId] = PendingChallenge(sessionId, nonce, now, expiresAt, transcriptHash)
        return JSONObject()
            .put("sessionId", sessionId)
            .put("challengerId", identity.userId)
            .put("responderId", expectedRemoteUserId)
            .put("nonce", nonce)
            .put("issuedAt", now)
            .put("expiresAt", expiresAt)
            .put("transcriptHash", transcriptHash)
    }

    /** Sign a valid challenge received from the expected remote device. */
    @Synchronized
    fun createResponse(sessionId: String, challenge: JSONObject, expectedTranscriptHash: String): JSONObject {
        val local = localIdentity
        val challengerId = challenge.getString("challengerId")
        val responderId = challenge.getString("responderId")
        val nonce = challenge.getString("nonce")
        val issuedAt = challenge.getLong("issuedAt")
        val expiresAt = challenge.getLong("expiresAt")
        val transcriptHash = challenge.getString("transcriptHash")
        require(challenge.getString("sessionId") == sessionId) { "Peer challenge session mismatch" }
        validateChallenge(sessionId, challengerId, responderId, nonce, issuedAt, expiresAt, transcriptHash)
        require(transcriptHash == expectedTranscriptHash) { "Peer challenge is not bound to this WebRTC negotiation" }
        require(challengerId == expectedRemoteUserId) { "Unexpected peer challenge sender" }
        require(responderId == local.userId) { "Peer challenge targets another device" }
        require(consumedRemoteNonces.add(nonce)) { "Peer challenge has already been used" }
        trimConsumedNonces()
        val signedBytes = canonicalBytes(sessionId, challengerId, responderId, nonce, issuedAt, expiresAt, transcriptHash)
        val signature = identityManager.sign(signedBytes)
        return JSONObject()
            .put("sessionId", sessionId)
            .put("challengerId", challengerId)
            .put("responderId", responderId)
            .put("nonce", nonce)
            .put("issuedAt", issuedAt)
            .put("expiresAt", expiresAt)
            .put("transcriptHash", transcriptHash)
            .put("userId", local.userId)
            .put("signature", signature)
    }

    /** Verify the response to this device's outstanding challenge. */
    @Synchronized
    fun verifyResponse(sessionId: String, response: JSONObject, expectedTranscriptHash: String): Boolean {
        val pending = pendingChallenges[sessionId] ?: return false
        return try {
            val challengerId = response.getString("challengerId")
            val responderId = response.getString("responderId")
            val nonce = response.getString("nonce")
            val issuedAt = response.getLong("issuedAt")
            val expiresAt = response.getLong("expiresAt")
            val transcriptHash = response.getString("transcriptHash")
            val userId = response.getString("userId")
            val signature = response.getString("signature")
            if (response.getString("sessionId") != sessionId ||
                challengerId != localIdentity.userId ||
                responderId != expectedRemoteUserId ||
                userId != expectedRemoteUserId ||
                nonce != pending.nonce || issuedAt != pending.issuedAt ||
                expiresAt != pending.expiresAt || transcriptHash != pending.transcriptHash ||
                transcriptHash != expectedTranscriptHash || expiresAt <= System.currentTimeMillis()) {
                return false
            }
            val valid = DeviceIdentityManager.verify(
                expectedRemotePublicKeyBase64,
                canonicalBytes(sessionId, challengerId, responderId, nonce, issuedAt, expiresAt, transcriptHash),
                signature
            )
            if (valid) pendingChallenges.remove(sessionId)
            valid
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun clear(sessionId: String) {
        pendingChallenges.remove(sessionId)
    }

    private fun validateChallenge(
        sessionId: String,
        challengerId: String,
        responderId: String,
        nonce: String,
        issuedAt: Long,
        expiresAt: Long,
        transcriptHash: String
    ) {
        val now = System.currentTimeMillis()
        require(sessionId.isNotBlank() && sessionId.length <= 128)
        require(challengerId == expectedRemoteUserId)
        require(responderId == localIdentity.userId)
        require(nonce.length in 32..128)
        require(issuedAt <= now + CLOCK_SKEW_MILLIS && expiresAt > now)
        require(expiresAt > issuedAt && expiresAt - issuedAt <= CHALLENGE_LIFETIME_MILLIS)
        require(transcriptHash.matches(Regex("^[a-f0-9]{64}$")))
    }

    private fun trimConsumedNonces() {
        while (consumedRemoteNonces.size > MAX_CONSUMED_NONCES) {
            val iterator = consumedRemoteNonces.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else break
        }
    }

    private fun canonicalBytes(
        sessionId: String,
        challengerId: String,
        responderId: String,
        nonce: String,
        issuedAt: Long,
        expiresAt: Long,
        transcriptHash: String
    ): ByteArray =
        "$SIGNATURE_DOMAIN|$sessionId|$challengerId|$responderId|$nonce|$issuedAt|$expiresAt|$transcriptHash"
            .toByteArray(Charsets.UTF_8)

    companion object {
        private const val SIGNATURE_DOMAIN = "ZETZITO_PEER_AUTH_V1"
        private const val NONCE_BYTES = 32
        private const val CHALLENGE_LIFETIME_MILLIS = 60_000L
        private const val CLOCK_SKEW_MILLIS = 10_000L
        private const val MAX_CONSUMED_NONCES = 64
        private val secureRandom = SecureRandom()
    }
}
