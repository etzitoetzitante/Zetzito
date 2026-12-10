package com.etzito.zetzito.discovery

import com.etzito.zetzito.security.DeviceIdentityManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * Authenticated client for Zetzito's minimal public discovery directory.
 *
 * Only consented public profile fields and a four-character geohash are
 * published. Exact coordinates are used transiently for a nearby query and
 * are never included in a profile card or stored by the directory.
 */
class GlobalDirectoryClient(
    private val serverBaseUrl: String,
    private val identityManager: DeviceIdentityManager = DeviceIdentityManager(),
    private val httpClient: HttpClient = HttpClient(OkHttp),
    private val locationProvider: (suspend () -> Pair<Double, Double>?)? = null
) : GlobalDiscoveryDataSource, AutoCloseable {

    init {
        require(serverBaseUrl.startsWith("https://", ignoreCase = true)) {
            "Global directory requires HTTPS"
        }
    }

    suspend fun publishProfile(
        profile: PublicDiscoveryProfile,
        showNearby: Boolean,
        showCountry: Boolean,
        latitude: Double? = null,
        longitude: Double? = null
    ) = withContext(Dispatchers.IO) {
        val identity = identityManager.getOrCreateIdentity()
        require(profile.userId == identity.userId) { "Profile identity does not match this device" }
        require(profile.age >= 18)
        require(profile.displayName.length <= 40)
        require(profile.countryCode.matches(Regex("^[A-Z]{2}$")))
        val geohash = if (showNearby && latitude != null && longitude != null) {
            require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
            encodeGeohash(latitude, longitude, 4)
        } else null
        val body = JSONObject()
            .put("displayName", profile.displayName)
            .put("age", profile.age)
            .put("countryCode", profile.countryCode)
            .put("showNearby", showNearby && geohash != null)
            .put("showCountry", showCountry)
            .apply { geohash?.let { put("geohash", it) } }
            .toString()
        signedRequest(HttpMethod.Post, "/v1/directory/profile", body)
    }

    override suspend fun discoverNearbyByDistance(
        radiusKm: Int,
        limit: Int
    ): List<PublicDiscoveryProfile> {
        require(radiusKm in 1..500)
        require(limit in 1..50)
        val location = locationProvider?.invoke()
            ?: throw IllegalStateException("Nearby discovery requires location permission and an available location provider")
        return discoverNearby(location.first, location.second, radiusKm, limit)
    }

    suspend fun discoverNearby(
        latitude: Double,
        longitude: Double,
        radiusKm: Int = 25,
        limit: Int = 50
    ): List<PublicDiscoveryProfile> {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0)
        require(radiusKm in 1..500 && limit in 1..50)
        // Coarsen the query location before sending it; the server also reduces
        // it to a geohash cell and never stores the request coordinates.
        val coarseLat = kotlin.math.round(latitude * 20.0) / 20.0
        val coarseLon = kotlin.math.round(longitude * 20.0) / 20.0
        val body = JSONObject()
            .put("latitude", coarseLat)
            .put("longitude", coarseLon)
            .put("radiusKm", radiusKm)
            .toString()
        return parseProfiles(signedRequest(HttpMethod.Post, "/v1/directory/nearby", body))
            .take(limit)
    }

    override suspend fun discoverByCountry(
        countryCode: String,
        limit: Int
    ): List<PublicDiscoveryProfile> {
        require(countryCode.matches(Regex("^[A-Z]{2}$")))
        require(limit in 1..100)
        return parseProfiles(signedRequest(
            HttpMethod.Get,
            "/v1/directory/country?code=$countryCode",
            ""
        )).take(limit)
    }

    suspend fun blockProfile(targetUserId: String) {
        require(targetUserId.matches(Regex("^[a-f0-9]{64}$")))
        val body = JSONObject().put("targetUserId", targetUserId).toString()
        signedRequest(HttpMethod.Post, "/v1/directory/block", body)
    }

    suspend fun unblockProfile(targetUserId: String) {
        require(targetUserId.matches(Regex("^[a-f0-9]{64}$")))
        val body = JSONObject().put("targetUserId", targetUserId).toString()
        signedRequest(HttpMethod.Delete, "/v1/directory/block", body)
    }

    suspend fun submitReport(targetUserId: String, reason: String, details: String? = null): Boolean {
        require(targetUserId.matches(Regex("^[a-f0-9]{64}$")))
        val normalizedReason = reason.uppercase()
        require(normalizedReason in setOf("HARASSMENT", "SPAM", "UNDERAGE", "IMPERSONATION", "EXPLICIT_CONTENT", "OTHER"))
        val body = JSONObject()
            .put("targetUserId", targetUserId)
            .put("reason", normalizedReason)
            .apply { details?.trim()?.take(500)?.takeIf { it.isNotBlank() }?.let { put("details", it) } }
            .toString()
        val response = signedRequest(HttpMethod.Post, "/v1/directory/report", body)
        return JSONObject(response).optBoolean("emailSent", false)
    }


    /**
     * Moderator-only queue. The server checks the signed device identity against
     * its ZETZITO_ADMIN_USER_IDS allowlist; the app cannot grant itself access.
     */
    suspend fun fetchModerationReports(status: String = "PENDING"): List<JSONObject> {
        val normalized = status.uppercase()
        require(normalized in setOf("PENDING", "REVIEWED", "DISMISSED", "ALL"))
        val response = signedRequest(
            HttpMethod.Get,
            "/v1/directory/admin/reports?status=$normalized",
            ""
        )
        val array = JSONArray(response)
        return buildList {
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { add(it) }
            }
        }
    }

    suspend fun reviewModerationReport(
        reportId: String,
        resolution: String,
        note: String? = null
    ) {
        require(reportId.matches(Regex("^[A-Fa-f0-9-]{36}$")))
        val normalized = resolution.uppercase()
        require(normalized in setOf("REVIEWED", "DISMISSED"))
        val body = JSONObject()
            .put("resolution", normalized)
            .apply { note?.trim()?.take(500)?.takeIf { it.isNotBlank() }?.let { put("note", it) } }
            .toString()
        signedRequest(
            HttpMethod.Post,
            "/v1/directory/admin/reports/$reportId/review",
            body
        )
    }

    suspend fun checkAdministratorAccess(): Boolean =
        runCatching { fetchModerationReports("ALL"); true }.getOrDefault(false)

    suspend fun checkOwnerAccess(): Boolean =
        runCatching {
            signedRequest(HttpMethod.Get, "/v1/directory/admin/staff", "")
            true
        }.getOrDefault(false)

    suspend fun fetchModerators(): List<JSONObject> {
        val array = JSONArray(signedRequest(HttpMethod.Get, "/v1/directory/admin/staff", ""))
        return buildList {
            for (index in 0 until array.length()) array.optJSONObject(index)?.let { add(it) }
        }
    }

    suspend fun createModeratorInvite(): Pair<String, Long> {
        val response = JSONObject(signedRequest(
            HttpMethod.Post,
            "/v1/directory/admin/staff/invites",
            "{}"
        ))
        return response.getString("code") to response.getLong("expiresAt")
    }

    suspend fun acceptModeratorInvite(code: String) {
        require(code.trim().length in 20..80)
        val body = JSONObject().put("code", code.trim()).toString()
        signedRequest(HttpMethod.Post, "/v1/directory/admin/staff/accept", body)
    }

    suspend fun revokeModerator(userId: String) {
        require(userId.matches(Regex("^[a-f0-9]{64}$")))
        signedRequest(HttpMethod.Delete, "/v1/directory/admin/staff/$userId", "")
    }

    suspend fun fetchActiveSanctions(): List<JSONObject> {
        val array = JSONArray(signedRequest(HttpMethod.Get, "/v1/directory/admin/sanctions", ""))
        return buildList {
            for (index in 0 until array.length()) array.optJSONObject(index)?.let { add(it) }
        }
    }

    suspend fun applySanction(
        userId: String,
        type: String,
        reason: String,
        durationHours: Int = 0,
        reportId: String? = null
    ) {
        require(userId.matches(Regex("^[a-f0-9]{64}$")))
        val normalized = type.uppercase()
        require(normalized in setOf("WARNING", "SUSPENSION", "BAN"))
        require(reason.isNotBlank() && reason.length <= 500)
        require(if (normalized == "SUSPENSION") durationHours in 1..720 else durationHours == 0)
        val body = JSONObject()
            .put("type", normalized)
            .put("reason", reason.trim())
            .put("durationHours", durationHours)
            .apply { reportId?.let { put("reportId", it) } }
            .toString()
        signedRequest(HttpMethod.Post, "/v1/directory/admin/sanctions/$userId", body)
    }

    suspend fun liftSanction(userId: String) {
        require(userId.matches(Regex("^[a-f0-9]{64}$")))
        signedRequest(HttpMethod.Delete, "/v1/directory/admin/sanctions/$userId", "")
    }

    override suspend fun publishActivity(userId: String, lastActiveAtEpochMillis: Long) {
        val identity = identityManager.getOrCreateIdentity()
        require(userId == identity.userId) { "Cannot publish activity for another device" }
        signedRequest(HttpMethod.Post, "/v1/directory/heartbeat", "{}")
    }

    override suspend fun stopPublishing(userId: String) {
        val identity = identityManager.getOrCreateIdentity()
        require(userId == identity.userId) { "Cannot remove another device profile" }
        signedRequest(HttpMethod.Delete, "/v1/directory/profile", "")
    }

    private suspend fun signedRequest(method: HttpMethod, path: String, body: String): String {
        val identity = identityManager.getOrCreateIdentity()
        val timestamp = System.currentTimeMillis()
        val requestId = UUID.randomUUID().toString()
        val bodyHash = sha256Hex(body.toByteArray(Charsets.UTF_8))
        val signedText = "ZETZITO_DIRECTORY_V1|${method.value}|$path|$timestamp|$requestId|$bodyHash"
        val signature = identityManager.sign(signedText.toByteArray(Charsets.UTF_8))
        val response = httpClient.request(serverBaseUrl.trimEnd('/') + path) {
            this.method = method
            header("X-Zetzito-User", identity.userId)
            header("X-Zetzito-Public-Key", identity.publicKeyBase64)
            header("X-Zetzito-Timestamp", timestamp.toString())
            header("X-Zetzito-Request-Id", requestId)
            header("X-Zetzito-Signature", signature)
            if (body.isNotEmpty()) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw IllegalStateException("Directory request failed (${response.status.value}): ${text.take(200)}")
        }
        return text
    }

    private fun parseProfiles(raw: String): List<PublicDiscoveryProfile> {
        val array = JSONArray(raw)
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val state = runCatching {
                    PresenceState.valueOf(item.optString("presenceState", "RECENTLY_ACTIVE"))
                }.getOrDefault(PresenceState.RECENTLY_ACTIVE)
                val name = item.optString("displayName").takeIf { it.isNotBlank() } ?: continue
                val country = item.optString("countryCode").takeIf { it.matches(Regex("^[A-Z]{2}$")) } ?: continue
                val userId = item.optString("userId").takeIf { it.matches(Regex("^[a-f0-9]{64}$")) } ?: continue
                val age = item.optInt("age", 0)
                if (age < 18) continue
                add(PublicDiscoveryProfile(
                    userId = userId,
                    displayName = name,
                    age = age,
                    city = item.optString("city").takeIf { it.isNotBlank() },
                    countryCode = country,
                    approximateDistanceKm = if (item.has("approximateDistanceKm")) item.optInt("approximateDistanceKm") else null,
                    lastActiveAtEpochMillis = item.optLong("lastActiveAtEpochMillis", 0L),
                    presenceState = state,
                    publicKeyBase64 = item.optString("publicKey").takeIf { it.isNotBlank() }
                ))
            }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun encodeGeohash(latitude: Double, longitude: Double, precision: Int): String {
        val alphabet = "0123456789bcdefghjkmnpqrstuvwxyz"
        var latMin = -90.0
        var latMax = 90.0
        var lonMin = -180.0
        var lonMax = 180.0
        var even = true
        var bit = 0
        var ch = 0
        val output = StringBuilder()
        while (output.length < precision) {
            if (even) {
                val middle = (lonMin + lonMax) / 2
                if (longitude >= middle) { ch = (ch shl 1) or 1; lonMin = middle }
                else { ch = ch shl 1; lonMax = middle }
            } else {
                val middle = (latMin + latMax) / 2
                if (latitude >= middle) { ch = (ch shl 1) or 1; latMin = middle }
                else { ch = ch shl 1; latMax = middle }
            }
            even = !even
            bit++
            if (bit == 5) {
                output.append(alphabet[ch])
                bit = 0
                ch = 0
            }
        }
        return output.toString()
    }

    override fun close() {
        httpClient.close()
    }
}
