package com.etzito.zetzito.signaling

import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ConcurrentHashMap.newKeySet
import kotlin.math.*

private const val DIRECTORY_WINDOW_MS = 24L * 60L * 60L * 1000L
private const val DIRECTORY_CLOCK_SKEW_MS = 120_000L
private const val DIRECTORY_MAX_BODY = 16 * 1024
private const val DIRECTORY_AUTH_DOMAIN = "ZETZITO_DIRECTORY_V1"
private val directoryProfiles = ConcurrentHashMap<String, DirectoryProfile>()
private val directoryRequestIds = ConcurrentHashMap<String, Long>()
private val directoryRequestTimes = ConcurrentHashMap<String, ConcurrentLinkedDeque<Long>>()
private val directoryBlocks = ConcurrentHashMap<String, MutableSet<String>>()

private data class DirectoryProfile(
    val userId: String,
    val publicKey: String,
    val displayName: String,
    val age: Int,
    val countryCode: String,
    val city: String?,
    val geohash: String?,
    val showNearby: Boolean,
    val showCountry: Boolean,
    @Volatile var lastActiveAt: Long
)


private val directoryReports = ConcurrentLinkedDeque<JsonObject>()
private val directorySanctions = ConcurrentHashMap<String, JsonObject>()
private val directorySanctionHistory = ConcurrentLinkedDeque<JsonObject>()
private val directoryOwnerIds: Set<String> = System.getenv("ZETZITO_ADMIN_USER_IDS")
    .orEmpty().split(",").map { it.trim().lowercase() }
    .filter { it.matches(Regex("^[a-f0-9]{64}$")) }.toSet()
private val directoryModerators = ConcurrentHashMap<String, JsonObject>()
private val directoryModeratorInvites = ConcurrentHashMap<String, Long>()

private fun isDirectoryOwner(userId: String): Boolean = userId in directoryOwnerIds
private fun isDirectoryModerator(userId: String): Boolean = directoryModerators.containsKey(userId)
private fun canModerateDirectory(userId: String): Boolean =
    isDirectoryOwner(userId) || isDirectoryModerator(userId)

private fun sha256Hex(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

private val directoryStateLock = Any()
private val directoryStateFile = File(System.getenv("ZETZITO_DATA_DIR") ?: "data", "directory-state.json")

private fun loadDirectoryState() {
    if (!directoryStateFile.isFile) return
    runCatching {
        val root = Json.parseToJsonElement(directoryStateFile.readText()).jsonObject
        root["profiles"]?.jsonArray?.forEach { item ->
            val v = item.jsonObject
            val p = DirectoryProfile(
                userId = v["userId"]!!.jsonPrimitive.content,
                publicKey = v["publicKey"]!!.jsonPrimitive.content,
                displayName = v["displayName"]!!.jsonPrimitive.content,
                age = v["age"]!!.jsonPrimitive.int,
                countryCode = v["countryCode"]!!.jsonPrimitive.content,
                city = v["city"]?.jsonPrimitive?.contentOrNull,
                geohash = v["geohash"]?.jsonPrimitive?.contentOrNull,
                showNearby = v["showNearby"]?.jsonPrimitive?.booleanOrNull ?: false,
                showCountry = v["showCountry"]?.jsonPrimitive?.booleanOrNull ?: false,
                lastActiveAt = v["lastActiveAt"]!!.jsonPrimitive.long
            )
            val now = System.currentTimeMillis()
            if (p.userId.matches(Regex("^[a-f0-9]{64}$")) && p.age in 18..99 &&
                p.countryCode.matches(Regex("^[A-Z]{2}$")) && p.lastActiveAt <= now &&
                now - p.lastActiveAt < DIRECTORY_WINDOW_MS) directoryProfiles[p.userId] = p
        }
        root["blocks"]?.jsonObject?.forEach { (owner, targets) ->
            if (owner.matches(Regex("^[a-f0-9]{64}$"))) {
                val valid = targets.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
                    .filter { it.matches(Regex("^[a-f0-9]{64}$")) && it != owner }
                directoryBlocks[owner] = ConcurrentHashMap.newKeySet<String>().also { it.addAll(valid) }
            }
        }
        root["reports"]?.jsonArray?.forEach { item ->
            val r = item.jsonObject
            val submitted = r["submittedAt"]?.jsonPrimitive?.longOrNull ?: 0L
            if (System.currentTimeMillis() - submitted < 180L * 24 * 60 * 60 * 1000) directoryReports.addLast(r)
        }
        root["sanctions"]?.jsonArray?.forEach { item ->
            val sanction = item.jsonObject
            val target = sanction["targetUserId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val kind = sanction["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val expiry = sanction["expiresAt"]?.jsonPrimitive?.longOrNull
            if (target.matches(Regex("^[a-f0-9]{64}$")) && kind in setOf("WARNING", "SUSPENSION", "BAN") &&
                (expiry == null || expiry > System.currentTimeMillis())) directorySanctions[target] = sanction
        }
        root["sanctionHistory"]?.jsonArray?.forEach { item ->
            directorySanctionHistory.addLast(item.jsonObject)
        }
        root["moderators"]?.jsonArray?.forEach { item ->
            val moderator = item.jsonObject
            val id = moderator["userId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (id.matches(Regex("^[a-f0-9]{64}$")) && id !in directoryOwnerIds) directoryModerators[id] = moderator
        }
        root["moderatorInvites"]?.jsonArray?.forEach { item ->
            val invite = item.jsonObject
            val hash = invite["codeHash"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val expiresAt = invite["expiresAt"]?.jsonPrimitive?.longOrNull ?: 0L
            if (hash.matches(Regex("^[a-f0-9]{64}$")) && expiresAt > System.currentTimeMillis()) {
                directoryModeratorInvites[hash] = expiresAt
            }
        }
    }.onFailure { System.err.println("Could not load directory state: " + it.message) }
}

private fun persistDirectoryState() {
    synchronized(directoryStateLock) {
        runCatching {
            val profiles = JsonArray(directoryProfiles.values.map { p ->
                buildJsonObject {
                    put("userId", p.userId); put("publicKey", p.publicKey)
                    put("displayName", p.displayName); put("age", p.age)
                    put("countryCode", p.countryCode)
                    p.city?.let { put("city", it) }; p.geohash?.let { put("geohash", it) }
                    put("showNearby", p.showNearby); put("showCountry", p.showCountry)
                    put("lastActiveAt", p.lastActiveAt)
                }
            })
            val blocks = buildJsonObject {
                directoryBlocks.forEach { (owner, targets) ->
                    put(owner, JsonArray(targets.map { JsonPrimitive(it) }))
                }
            }
            val root = buildJsonObject {
                put("version", 1); put("profiles", profiles)
                put("blocks", blocks); put("reports", JsonArray(directoryReports.toList()))
                put("moderators", JsonArray(directoryModerators.values.toList()))
                put("moderatorInvites", JsonArray(directoryModeratorInvites.map { (hash, expiry) ->
                    buildJsonObject { put("codeHash", hash); put("expiresAt", expiry) }
                }))
                put("sanctions", JsonArray(directorySanctions.values.toList()))
                put("sanctionHistory", JsonArray(directorySanctionHistory.toList().takeLast(5000)))
            }
            directoryStateFile.parentFile?.mkdirs()
            val temp = File(directoryStateFile.parentFile, directoryStateFile.name + ".tmp")
            temp.writeText(root.toString())
            try {
                Files.move(temp.toPath(), directoryStateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(temp.toPath(), directoryStateFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }.onFailure { System.err.println("Could not persist directory state: " + it.message) }
    }
}

private val directoryStateInitialized = run { loadDirectoryState(); true }


fun Route.directoryRoutes() {
    route("/v1/directory") {
        post("/profile") {
            val raw = call.receiveText()
            if (raw.length > DIRECTORY_MAX_BODY) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val auth = authenticateDirectoryRequest(call, "POST", "/v1/directory/profile", raw) ?: return@post
            activeDirectorySanction(auth.first)?.let {
                return@post call.respondText("Account restricted: ${it["type"]?.jsonPrimitive?.contentOrNull}", status = io.ktor.http.HttpStatusCode.Forbidden)
            }
            val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@post call.respondText("Invalid JSON", status = io.ktor.http.HttpStatusCode.BadRequest)
            val displayName = body["displayName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val age = body["age"]?.jsonPrimitive?.intOrNull ?: 0
            val country = body["countryCode"]?.jsonPrimitive?.contentOrNull.orEmpty().uppercase()
            val city = body["city"]?.jsonPrimitive?.contentOrNull?.trim()?.take(80)
            val showNearby = body["showNearby"]?.jsonPrimitive?.booleanOrNull ?: false
            val showCountry = body["showCountry"]?.jsonPrimitive?.booleanOrNull ?: false
            val geohash = body["geohash"]?.jsonPrimitive?.contentOrNull
            if (displayName.isBlank() || displayName.length > 40 || age !in 18..99 ||
                (!showNearby && !showCountry) ||
                !country.matches(Regex("^[A-Z]{2}$")) ||
                (geohash != null && !geohash.matches(Regex("^[0123456789bcdefghjkmnpqrstuvwxyz]{4}$")))) {
                return@post call.respondText("Invalid public profile", status = io.ktor.http.HttpStatusCode.BadRequest)
            }
            if (directoryProfiles.size > 100_000 && !directoryProfiles.containsKey(auth.first)) {
                return@post call.respondText("Directory capacity reached", status = io.ktor.http.HttpStatusCode.ServiceUnavailable)
            }
            directoryProfiles[auth.first] = DirectoryProfile(
                userId = auth.first, publicKey = auth.second, displayName = displayName,
                age = age, countryCode = country, city = city, geohash = geohash,
                showNearby = showNearby && geohash != null, showCountry = showCountry,
                lastActiveAt = System.currentTimeMillis()
            )
            persistDirectoryState()
            call.respondText("{\"ok\":true}")
        }

        post("/heartbeat") {
            val raw = call.receiveText()
            if (raw.length > 1024) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val auth = authenticateDirectoryRequest(call, "POST", "/v1/directory/heartbeat", raw) ?: return@post
            activeDirectorySanction(auth.first)?.let {
                return@post call.respondText("Account restricted", status = io.ktor.http.HttpStatusCode.Forbidden)
            }
            val profile = directoryProfiles[auth.first]
                ?: return@post call.respondText("Profile not registered", status = io.ktor.http.HttpStatusCode.NotFound)
            profile.lastActiveAt = System.currentTimeMillis()
            persistDirectoryState()
            call.respondText("{\"ok\":true}")
        }

        delete("/profile") {
            val auth = authenticateDirectoryRequest(call, "DELETE", "/v1/directory/profile", "") ?: return@delete
            directoryProfiles.remove(auth.first)
            persistDirectoryState()
            call.respondText("{\"ok\":true}")
        }

        post("/block") {
            val raw = call.receiveText()
            if (raw.length > 1024) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val auth = authenticateDirectoryRequest(call, "POST", "/v1/directory/block", raw) ?: return@post
            val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@post call.respondText("Invalid JSON", status = io.ktor.http.HttpStatusCode.BadRequest)
            val target = body["targetUserId"]?.jsonPrimitive?.contentOrNull
                ?: return@post call.respondText("Missing target user", status = io.ktor.http.HttpStatusCode.BadRequest)
            if (!target.matches(Regex("^[a-f0-9]{64}$")) || target == auth.first) {
                return@post call.respondText("Invalid target user", status = io.ktor.http.HttpStatusCode.BadRequest)
            }
            directoryBlocks.computeIfAbsent(auth.first) { ConcurrentHashMap.newKeySet<String>() }.add(target)
            persistDirectoryState()
            revokeBlockedSessions(auth.first, target)
            call.respondText("{\"ok\":true}")
        }

        delete("/block") {
            val raw = call.receiveText()
            if (raw.length > 1024) return@delete call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val auth = authenticateDirectoryRequest(call, "DELETE", "/v1/directory/block", raw) ?: return@delete
            val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@delete call.respondText("Invalid JSON", status = io.ktor.http.HttpStatusCode.BadRequest)
            val target = body["targetUserId"]?.jsonPrimitive?.contentOrNull
                ?: return@delete call.respondText("Missing target user", status = io.ktor.http.HttpStatusCode.BadRequest)
            if (!target.matches(Regex("^[a-f0-9]{64}$")) || target == auth.first) {
                return@delete call.respondText("Invalid target user", status = io.ktor.http.HttpStatusCode.BadRequest)
            }
            directoryBlocks[auth.first]?.remove(target)
            persistDirectoryState()
            call.respondText("{\"ok\":true}")
        }


        post("/report") {
            val raw = call.receiveText()
            if (raw.length > 2048) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val auth = authenticateDirectoryRequest(call, "POST", "/v1/directory/report", raw) ?: return@post
            val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@post call.respondText("Invalid JSON", status = io.ktor.http.HttpStatusCode.BadRequest)
            val target = body["targetUserId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val reason = body["reason"]?.jsonPrimitive?.contentOrNull.orEmpty().uppercase()
            val details = body["details"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(500)
            val allowed = setOf("HARASSMENT", "SPAM", "UNDERAGE", "IMPERSONATION", "EXPLICIT_CONTENT", "OTHER")
            if (!target.matches(Regex("^[a-f0-9]{64}$")) || target == auth.first || reason !in allowed) {
                return@post call.respondText("Invalid report", status = io.ktor.http.HttpStatusCode.BadRequest)
            }
            val now = System.currentTimeMillis()
            val recent = directoryReports.count {
                it["reporterUserId"]?.jsonPrimitive?.contentOrNull == auth.first &&
                    now - (it["submittedAt"]?.jsonPrimitive?.longOrNull ?: 0L) < 24L * 60 * 60 * 1000
            }
            if (recent >= 5) return@post call.respondText("Report limit reached", status = io.ktor.http.HttpStatusCode.TooManyRequests)
            val reportId = java.util.UUID.randomUUID().toString()
            val report = buildJsonObject {
                put("reportId", reportId)
                put("reporterUserId", auth.first); put("targetUserId", target)
                put("reason", reason); if (details.isNotBlank()) put("details", details)
                put("submittedAt", now); put("status", "PENDING")
            }
            directoryReports.addLast(report)
            while (directoryReports.size > 10000) directoryReports.pollFirst()
            // Save first: an SMTP outage must never discard a safety report.
            persistDirectoryState()
            val targetProfile = directoryProfiles[target]
            val emailSent = withContext(Dispatchers.IO) {
                ReportEmailNotifier.send(
                    reportId = reportId,
                    reporterUserId = auth.first,
                    targetUserId = target,
                    targetDisplayName = targetProfile?.displayName,
                    targetAge = targetProfile?.age,
                    targetCountry = targetProfile?.countryCode,
                    reason = reason,
                    details = details,
                    submittedAt = now
                )
            }
            val response = buildJsonObject {
                put("ok", true)
                put("status", "received")
                put("emailSent", emailSent)
            }
            call.respondText(response.toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }


        // Moderator endpoints: access is granted only to device identities listed
        // in the server-side ZETZITO_ADMIN_USER_IDS environment variable.
        get("/admin/reports") {
            val status = call.request.queryParameters["status"]?.uppercase() ?: "PENDING"
            if (status !in setOf("PENDING", "REVIEWED", "DISMISSED", "ALL")) {
                return@get call.respondText("Invalid status", status = io.ktor.http.HttpStatusCode.BadRequest)
            }
            val auth = authenticateDirectoryRequest(call, "GET", "/v1/directory/admin/reports?status=$status", "") ?: return@get
            if (!canModerateDirectory(auth.first)) {
                return@get call.respondText("Administrator access required", status = io.ktor.http.HttpStatusCode.Forbidden)
            }
            val reports = directoryReports.toList().asReversed()
                .filter { status == "ALL" || (it["status"]?.jsonPrimitive?.contentOrNull ?: "PENDING") == status }
                .take(200)
            call.respondText(JsonArray(reports).toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }

        post("/admin/reports/{reportId}/review") {
            val raw = call.receiveText()
            if (raw.length > 2048) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val reportId = call.parameters["reportId"] ?: return@post call.respondText("Missing report ID", status = io.ktor.http.HttpStatusCode.BadRequest)
            if (!reportId.matches(Regex("^[A-Fa-f0-9-]{36}$"))) return@post call.respondText("Invalid report ID", status = io.ktor.http.HttpStatusCode.BadRequest)
            val path = "/v1/directory/admin/reports/$reportId/review"
            val auth = authenticateDirectoryRequest(call, "POST", path, raw) ?: return@post
            if (!canModerateDirectory(auth.first)) {
                return@post call.respondText("Administrator access required", status = io.ktor.http.HttpStatusCode.Forbidden)
            }
            val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@post call.respondText("Invalid JSON", status = io.ktor.http.HttpStatusCode.BadRequest)
            val resolution = body["resolution"]?.jsonPrimitive?.contentOrNull?.uppercase().orEmpty()
            val note = body["note"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(500)
            if (resolution !in setOf("REVIEWED", "DISMISSED")) {
                return@post call.respondText("Invalid resolution", status = io.ktor.http.HttpStatusCode.BadRequest)
            }
            val existing = directoryReports.firstOrNull {
                it["reportId"]?.jsonPrimitive?.contentOrNull == reportId
            } ?: return@post call.respondText("Report not found", status = io.ktor.http.HttpStatusCode.NotFound)
            val updated = JsonObject(existing.toMutableMap().apply {
                put("status", JsonPrimitive(resolution))
                put("reviewedAt", JsonPrimitive(System.currentTimeMillis()))
                put("moderatorUserId", JsonPrimitive(auth.first))
                if (note.isNotBlank()) put("moderatorNote", JsonPrimitive(note))
            })
            synchronized(directoryStateLock) {
                directoryReports.remove(existing)
                directoryReports.addLast(updated)
                persistDirectoryState()
            }
            call.respondText(buildJsonObject {
                put("ok", true)
                put("reportId", reportId)
                put("status", resolution)
            }.toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }



        get("/admin/sanctions") {
            val auth = authenticateDirectoryRequest(call, "GET", "/v1/directory/admin/sanctions", "") ?: return@get
            if (!canModerateDirectory(auth.first)) return@get call.respondText("Administrator access required", status = io.ktor.http.HttpStatusCode.Forbidden)
            val now = System.currentTimeMillis()
            directorySanctions.entries.removeIf { (_, value) ->
                val expiry = value["expiresAt"]?.jsonPrimitive?.longOrNull
                expiry != null && expiry <= now
            }
            call.respondText(JsonArray(directorySanctions.values.sortedByDescending {
                it["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L
            }).toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }

        post("/admin/sanctions/{userId}") {
            val raw = call.receiveText()
            if (raw.length > 2048) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val target = call.parameters["userId"] ?: return@post call.respondText("Missing user ID", status = io.ktor.http.HttpStatusCode.BadRequest)
            if (!target.matches(Regex("^[a-f0-9]{64}$"))) return@post call.respondText("Invalid user ID", status = io.ktor.http.HttpStatusCode.BadRequest)
            val path = "/v1/directory/admin/sanctions/$target"
            val auth = authenticateDirectoryRequest(call, "POST", path, raw) ?: return@post
            if (!canModerateDirectory(auth.first)) return@post call.respondText("Administrator access required", status = io.ktor.http.HttpStatusCode.Forbidden)
            if (target == auth.first || isDirectoryOwner(target)) return@post call.respondText("Cannot sanction this account", status = io.ktor.http.HttpStatusCode.Forbidden)
            val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@post call.respondText("Invalid JSON", status = io.ktor.http.HttpStatusCode.BadRequest)
            val type = body["type"]?.jsonPrimitive?.contentOrNull?.uppercase().orEmpty()
            val reason = body["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(500)
            val durationHours = body["durationHours"]?.jsonPrimitive?.intOrNull ?: 0
            val reportId = body["reportId"]?.jsonPrimitive?.contentOrNull?.take(36)
            if (type !in setOf("WARNING", "SUSPENSION", "BAN") || reason.isBlank() ||
                (type == "SUSPENSION" && durationHours !in 1..720) ||
                (type != "SUSPENSION" && durationHours != 0)) {
                return@post call.respondText("Invalid sanction", status = io.ktor.http.HttpStatusCode.BadRequest)
            }
            val now = System.currentTimeMillis()
            val sanction = buildJsonObject {
                put("sanctionId", java.util.UUID.randomUUID().toString())
                put("targetUserId", target); put("type", type); put("reason", reason)
                put("moderatorUserId", auth.first); put("createdAt", now)
                if (type == "SUSPENSION") put("expiresAt", now + durationHours * 60L * 60L * 1000L)
                if (reportId != null) put("reportId", reportId)
            }
            synchronized(directoryStateLock) {
                directorySanctions[target] = sanction
                directorySanctionHistory.addLast(sanction)
                while (directorySanctionHistory.size > 5000) directorySanctionHistory.pollFirst()
                if (type == "BAN" || type == "SUSPENSION") directoryProfiles.remove(target)
                persistDirectoryState()
            }
            if (type == "BAN" || type == "SUSPENSION") disconnectSanctionedPeer(target)
            call.respondText(sanction.toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }

        delete("/admin/sanctions/{userId}") {
            val target = call.parameters["userId"] ?: return@delete call.respondText("Missing user ID", status = io.ktor.http.HttpStatusCode.BadRequest)
            if (!target.matches(Regex("^[a-f0-9]{64}$"))) return@delete call.respondText("Invalid user ID", status = io.ktor.http.HttpStatusCode.BadRequest)
            val auth = authenticateDirectoryRequest(call, "DELETE", "/v1/directory/admin/sanctions/$target", "") ?: return@delete
            if (!canModerateDirectory(auth.first)) return@delete call.respondText("Administrator access required", status = io.ktor.http.HttpStatusCode.Forbidden)
            val removed = directorySanctions.remove(target)
                ?: return@delete call.respondText("Sanction not found", status = io.ktor.http.HttpStatusCode.NotFound)
            val lift = buildJsonObject {
                put("sanctionId", removed["sanctionId"] ?: JsonPrimitive(""))
                put("targetUserId", target); put("type", "LIFTED")
                put("moderatorUserId", auth.first); put("createdAt", System.currentTimeMillis())
            }
            directorySanctionHistory.addLast(lift)
            persistDirectoryState()
            call.respondText("{\"ok\":true}")
        }

        // Owner-only staff management. Moderator invitations are one-time,
        // expire after 24 hours, and are stored only as SHA-256 hashes.
        get("/admin/staff") {
            val auth = authenticateDirectoryRequest(call, "GET", "/v1/directory/admin/staff", "") ?: return@get
            if (!isDirectoryOwner(auth.first)) {
                return@get call.respondText("Owner access required", status = io.ktor.http.HttpStatusCode.Forbidden)
            }
            val staff = directoryModerators.values.sortedBy { it["addedAt"]?.jsonPrimitive?.longOrNull ?: 0L }
            call.respondText(JsonArray(staff).toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }

        post("/admin/staff/invites") {
            val raw = call.receiveText()
            if (raw.length > 512) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val auth = authenticateDirectoryRequest(call, "POST", "/v1/directory/admin/staff/invites", raw) ?: return@post
            if (!isDirectoryOwner(auth.first)) {
                return@post call.respondText("Owner access required", status = io.ktor.http.HttpStatusCode.Forbidden)
            }
            val bytes = ByteArray(24)
            java.security.SecureRandom().nextBytes(bytes)
            val code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            val expiresAt = System.currentTimeMillis() + 24L * 60 * 60 * 1000
            synchronized(directoryStateLock) {
                directoryModeratorInvites[sha256Hex(code)] = expiresAt
                directoryModeratorInvites.entries.removeIf { it.value <= System.currentTimeMillis() }
                persistDirectoryState()
            }
            call.respondText(buildJsonObject {
                put("code", code)
                put("expiresAt", expiresAt)
            }.toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }

        post("/admin/staff/accept") {
            val raw = call.receiveText()
            if (raw.length > 1024) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val auth = authenticateDirectoryRequest(call, "POST", "/v1/directory/admin/staff/accept", raw) ?: return@post
            if (isDirectoryOwner(auth.first) || isDirectoryModerator(auth.first)) {
                return@post call.respondText("Device already has staff access", status = io.ktor.http.HttpStatusCode.Conflict)
            }
            val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@post call.respondText("Invalid JSON", status = io.ktor.http.HttpStatusCode.BadRequest)
            val code = body["code"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (code.length !in 20..80) return@post call.respondText("Invalid invitation", status = io.ktor.http.HttpStatusCode.BadRequest)
            val hash = sha256Hex(code)
            val now = System.currentTimeMillis()
            val expiry = directoryModeratorInvites[hash]
                ?: return@post call.respondText("Invitation invalid or already used", status = io.ktor.http.HttpStatusCode.NotFound)
            if (expiry <= now) {
                directoryModeratorInvites.remove(hash)
                persistDirectoryState()
                return@post call.respondText("Invitation expired", status = io.ktor.http.HttpStatusCode.Gone)
            }
            val moderator = buildJsonObject {
                put("userId", auth.first)
                put("role", "MODERATOR")
                put("addedAt", now)
                put("addedBy", "OWNER_INVITATION")
            }
            val consumed = synchronized(directoryStateLock) {
                if (directoryModeratorInvites.remove(hash) == null) {
                    false
                } else {
                    directoryModerators[auth.first] = moderator
                    persistDirectoryState()
                    true
                }
            }
            if (!consumed) {
                return@post call.respondText("Invitation already used", status = io.ktor.http.HttpStatusCode.Conflict)
            }
            call.respondText("{\"ok\":true,\"role\":\"MODERATOR\"}")
        }

        delete("/admin/staff/{userId}") {
            val raw = ""
            val target = call.parameters["userId"] ?: return@delete call.respondText("Missing user ID", status = io.ktor.http.HttpStatusCode.BadRequest)
            if (!target.matches(Regex("^[a-f0-9]{64}$"))) return@delete call.respondText("Invalid user ID", status = io.ktor.http.HttpStatusCode.BadRequest)
            val auth = authenticateDirectoryRequest(call, "DELETE", "/v1/directory/admin/staff/$target", raw) ?: return@delete
            if (!isDirectoryOwner(auth.first)) {
                return@delete call.respondText("Owner access required", status = io.ktor.http.HttpStatusCode.Forbidden)
            }
            val removed = directoryModerators.remove(target)
            if (removed == null) return@delete call.respondText("Moderator not found", status = io.ktor.http.HttpStatusCode.NotFound)
            persistDirectoryState()
            call.respondText("{\"ok\":true}")
        }

        get("/country") {
            val code = call.request.queryParameters["code"]?.uppercase().orEmpty()
            if (!code.matches(Regex("^[A-Z]{2}$"))) return@get call.respondText("Invalid country", status = io.ktor.http.HttpStatusCode.BadRequest)
            val auth = authenticateDirectoryRequest(call, "GET", "/v1/directory/country?code=$code", "") ?: return@get
            activeDirectorySanction(auth.first)?.let { return@get call.respondText("Account restricted", status = io.ktor.http.HttpStatusCode.Forbidden) }
            val now = System.currentTimeMillis()
            pruneDirectory(now)
            val result = directoryProfiles.values.asSequence()
                .filter { it.userId != auth.first && !isDirectoryBlocked(auth.first, it.userId) && it.showCountry && it.countryCode == code && now - it.lastActiveAt in 0 until DIRECTORY_WINDOW_MS }
                .sortedByDescending { it.lastActiveAt }
                .take(100)
                .map { it.toJson(now, null) }
                .toList()
            call.respondText(JsonArray(result).toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }

        post("/nearby") {
            val raw = call.receiveText()
            if (raw.length > 2048) return@post call.respondText("Payload too large", status = io.ktor.http.HttpStatusCode.PayloadTooLarge)
            val auth = authenticateDirectoryRequest(call, "POST", "/v1/directory/nearby", raw) ?: return@post
            activeDirectorySanction(auth.first)?.let { return@post call.respondText("Account restricted", status = io.ktor.http.HttpStatusCode.Forbidden) }
            val body = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@post call.respondText("Invalid JSON", status = io.ktor.http.HttpStatusCode.BadRequest)
            val lat = body["latitude"]?.jsonPrimitive?.doubleOrNull
            val lon = body["longitude"]?.jsonPrimitive?.doubleOrNull
            val radius = body["radiusKm"]?.jsonPrimitive?.intOrNull ?: 25
            if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0 || radius !in 1..500) {
                return@post call.respondText("Invalid nearby query", status = io.ktor.http.HttpStatusCode.BadRequest)
            }
            val queryHash = encodeGeohash(lat, lon, 4)
            val queryCenter = decodeGeohashCenter(queryHash)
            val now = System.currentTimeMillis()
            pruneDirectory(now)
            val result = directoryProfiles.values.asSequence()
                .filter { it.userId != auth.first && !isDirectoryBlocked(auth.first, it.userId) && it.showNearby && it.geohash != null && now - it.lastActiveAt in 0 until DIRECTORY_WINDOW_MS }
                .mapNotNull { profile ->
                    val center = decodeGeohashCenter(profile.geohash!!)
                    val distance = haversineKm(queryCenter.first, queryCenter.second, center.first, center.second)
                    if (distance <= radius + 15.0) profile.toJson(now, distance.roundToInt()) else null
                }
                .sortedBy { it["approximateDistanceKm"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE }
                .take(50)
                .toList()
            call.respondText(JsonArray(result).toString(), contentType = io.ktor.http.ContentType.Application.Json)
        }
    }
}

private suspend fun authenticateDirectoryRequest(
    call: ApplicationCall,
    method: String,
    path: String,
    body: String
): Pair<String, String>? {
    val userId = call.request.headers["X-Zetzito-User"]
    val publicKey = call.request.headers["X-Zetzito-Public-Key"]
    val timestampText = call.request.headers["X-Zetzito-Timestamp"]
    val requestId = call.request.headers["X-Zetzito-Request-Id"]
    val signatureText = call.request.headers["X-Zetzito-Signature"]
    suspend fun reject(): Pair<String, String>? {
        call.respondText("Directory authentication failed", status = io.ktor.http.HttpStatusCode.Unauthorized)
        return null
    }
    if (userId == null || publicKey == null || timestampText == null || requestId == null || signatureText == null) return reject()
    if (!userId.matches(Regex("^[a-f0-9]{64}$")) || publicKey.length > 4096 ||
        requestId.length !in 16..80 || !requestId.matches(Regex("^[A-Za-z0-9-]+$"))) return reject()
    val timestamp = timestampText.toLongOrNull() ?: return reject()
    val now = System.currentTimeMillis()
    if (abs(now - timestamp) > DIRECTORY_CLOCK_SKEW_MS) return reject()
    val publicBytes = runCatching { Base64.getUrlDecoder().decode(publicKey) }.getOrNull() ?: return reject()
    val fingerprint = MessageDigest.getInstance("SHA-256").digest(publicBytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    if (fingerprint != userId) return reject()
    val bodyHash = MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    val signed = "$DIRECTORY_AUTH_DOMAIN|$method|$path|$timestamp|$requestId|$bodyHash".toByteArray()
    val verified = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicBytes))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key); update(signed); verify(Base64.getUrlDecoder().decode(signatureText))
        }
    }.getOrDefault(false)
    if (!verified) return reject()
    directoryRequestIds.entries.removeIf { it.value < now }
    val replayKey = "$userId:$requestId"
    if (directoryRequestIds.putIfAbsent(replayKey, now + DIRECTORY_CLOCK_SKEW_MS) != null) return reject()
    if (!allowDirectoryRequest(userId, now)) return reject()
    return userId to publicKey
}


internal fun activeDirectorySanction(userId: String): JsonObject? {
    val sanction = directorySanctions[userId] ?: return null
    val type = sanction["type"]?.jsonPrimitive?.contentOrNull ?: return null
    val expiry = sanction["expiresAt"]?.jsonPrimitive?.longOrNull
    if (type == "WARNING") return null
    if (expiry != null && expiry <= System.currentTimeMillis()) {
        directorySanctions.remove(userId, sanction)
        persistDirectoryState()
        return null
    }
    return sanction
}

internal fun isDirectoryBlocked(first: String, second: String): Boolean =
    directoryBlocks[first]?.contains(second) == true || directoryBlocks[second]?.contains(first) == true

private fun allowDirectoryRequest(userId: String, now: Long): Boolean {
    val times = directoryRequestTimes.computeIfAbsent(userId) { ConcurrentLinkedDeque() }
    while (true) {
        val oldest = times.peekFirst() ?: break
        if (now - oldest < 60_000L) break
        times.pollFirst()
    }
    if (times.size >= 120) return false
    times.addLast(now)
    return true
}

private fun pruneDirectory(now: Long) {
    val profilesRemoved = directoryProfiles.entries.removeIf {
        now - it.value.lastActiveAt >= DIRECTORY_WINDOW_MS || now < it.value.lastActiveAt
    }
    val reportsRemoved = directoryReports.removeIf {
        now - (it["submittedAt"]?.jsonPrimitive?.longOrNull ?: 0L) >= 180L * 24 * 60 * 60 * 1000
    }
    if (profilesRemoved || reportsRemoved) persistDirectoryState()
}

private fun DirectoryProfile.toJson(now: Long, distanceKm: Int?): JsonObject = buildJsonObject {
    put("userId", userId)
    put("publicKey", publicKey)
    put("displayName", displayName)
    put("age", age)
    put("countryCode", countryCode)
    city?.let { put("city", it) }
    distanceKm?.let { put("approximateDistanceKm", it) }
    put("lastActiveAtEpochMillis", lastActiveAt)
    put("presenceState", if (now - lastActiveAt <= 90_000L) "ONLINE" else "RECENTLY_ACTIVE")
}

private val geohashAlphabet = "0123456789bcdefghjkmnpqrstuvwxyz"
private fun encodeGeohash(latitude: Double, longitude: Double, precision: Int): String {
    var latMin = -90.0; var latMax = 90.0; var lonMin = -180.0; var lonMax = 180.0
    var even = true; var bit = 0; var ch = 0; val out = StringBuilder()
    while (out.length < precision) {
        if (even) {
            val mid = (lonMin + lonMax) / 2
            if (longitude >= mid) { ch = (ch shl 1) or 1; lonMin = mid } else { ch = ch shl 1; lonMax = mid }
        } else {
            val mid = (latMin + latMax) / 2
            if (latitude >= mid) { ch = (ch shl 1) or 1; latMin = mid } else { ch = ch shl 1; latMax = mid }
        }
        even = !even; bit++
        if (bit == 5) { out.append(geohashAlphabet[ch]); bit = 0; ch = 0 }
    }
    return out.toString()
}
private fun decodeGeohashCenter(hash: String): Pair<Double, Double> {
    var latMin = -90.0; var latMax = 90.0; var lonMin = -180.0; var lonMax = 180.0
    var even = true
    hash.forEach { c ->
        val value = geohashAlphabet.indexOf(c)
        for (mask in intArrayOf(16, 8, 4, 2, 1)) {
            if (even) { val mid = (lonMin + lonMax) / 2; if (value and mask != 0) lonMin = mid else lonMax = mid }
            else { val mid = (latMin + latMax) / 2; if (value and mask != 0) latMin = mid else latMax = mid }
            even = !even
        }
    }
    return (latMin + latMax) / 2 to (lonMin + lonMax) / 2
}
private fun haversineKm(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
    val r = 6371.0
    val dLat = Math.toRadians(bLat - aLat); val dLon = Math.toRadians(bLon - aLon)
    val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLon / 2).pow(2)
    return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
}
