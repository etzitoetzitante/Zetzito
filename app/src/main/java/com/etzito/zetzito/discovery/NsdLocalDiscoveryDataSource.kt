package com.etzito.zetzito.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Base64
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay

/**
 * Same-Wi-Fi discovery using Android Network Service Discovery (DNS-SD/mDNS).
 *
 * This first transport version advertises only a consented public discovery
 * card and its public signing key. The TCP socket is a temporary reachable
 * endpoint for a later authenticated handshake; it currently closes accepted
 * connections and does not carry chat or media.
 */
class NsdLocalDiscoveryDataSource(
    context: Context
) : NearbyDiscoveryDataSource, AutoCloseable {

    companion object {
        private const val SERVICE_TYPE = "_zetzito._tcp."
        private const val DISCOVERY_WINDOW_MILLIS = 5_000L
    }

    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(NsdManager::class.java)
        ?: throw IllegalStateException("Android NSD service is unavailable")

    private data class PublishedService(
        val listener: NsdManager.RegistrationListener,
        val serverSocket: ServerSocket,
        val acceptThread: Thread
    )

    private val published = ConcurrentHashMap<String, PublishedService>()

    override suspend fun discoverOnLocalNetwork(limit: Int): List<PublicDiscoveryProfile> {
        if (limit <= 0) return emptyList()

        val found = Collections.synchronizedMap(
            LinkedHashMap<String, PublicDiscoveryProfile>()
        )

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType != SERVICE_TYPE) return
                try {
                    nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit

                        override fun onServiceResolved(info: NsdServiceInfo) {
                            profileFrom(info)?.let { profile ->
                                synchronized(found) {
                                    if (found.size < limit) found[profile.userId] = profile
                                }
                            }
                        }
                    })
                } catch (_: Exception) {
                    // A peer may disappear while its service is being resolved.
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                // The next discovery pass refreshes the complete local result set.
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                try { nsdManager.stopServiceDiscovery(this) } catch (_: Exception) { }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                try { nsdManager.stopServiceDiscovery(this) } catch (_: Exception) { }
            }
        }

        nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            delay(DISCOVERY_WINDOW_MILLIS)
        } finally {
            try { nsdManager.stopServiceDiscovery(listener) } catch (_: Exception) { }
        }
        return synchronized(found) { found.values.take(limit).toList() }
    }

    override suspend fun publishOnLocalNetwork(profile: PublicDiscoveryProfile) {
        val publicKey = requireNotNull(profile.publicKeyBase64?.takeIf { it.isNotBlank() }) {
            "A public signing key is required before advertising this device"
        }
        stopPublishing(profile.userId)

        val serverSocket = ServerSocket(0)
        val acceptThread = Thread {
            while (!serverSocket.isClosed) {
                try {
                    serverSocket.accept().use { /* Authenticated transport is a later step. */ }
                } catch (_: Exception) {
                    if (!serverSocket.isClosed) continue
                }
            }
        }.apply {
            name = "Zetzito-Nsd-Endpoint"
            isDaemon = true
            start()
        }

        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "Zetzito-" + profile.userId.take(12)
            serviceType = SERVICE_TYPE
            port = serverSocket.localPort
            setAttribute("uid", profile.userId)
            setAttribute("name", profile.displayName.take(48))
            setAttribute("age", profile.age.toString())
            setAttribute("country", profile.countryCode)
            setAttribute("active", profile.lastActiveAtEpochMillis.toString())
            setAttribute("pubkey", publicKey)
            profile.city?.takeIf { it.isNotBlank() }?.let { setAttribute("city", it.take(48)) }
        }

        val registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                published.remove(profile.userId)?.let { closePublished(it) }
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }

        published[profile.userId] = PublishedService(registrationListener, serverSocket, acceptThread)
        try {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (error: Exception) {
            published.remove(profile.userId)?.let { closePublished(it) }
            throw error
        }
    }

    override suspend fun stopPublishing(userId: String) {
        published.remove(userId)?.let { service ->
            try { nsdManager.unregisterService(service.listener) } catch (_: Exception) { }
            closePublished(service)
        }
    }

    override fun close() {
        published.keys.toList().forEach { userId ->
            published.remove(userId)?.let { service ->
                try { nsdManager.unregisterService(service.listener) } catch (_: Exception) { }
                closePublished(service)
            }
        }
    }

    private fun closePublished(service: PublishedService) {
        try { service.serverSocket.close() } catch (_: Exception) { }
        service.acceptThread.interrupt()
    }

    private fun profileFrom(info: NsdServiceInfo): PublicDiscoveryProfile? {
        return try {
            fun attribute(name: String): String? =
                info.attributes[name]?.toString(Charsets.UTF_8)

            val userId = attribute("uid") ?: return null
            val publicKey = attribute("pubkey") ?: return null
            val displayName = attribute("name") ?: return null
            val age = attribute("age")?.toIntOrNull() ?: return null
            val countryCode = attribute("country") ?: return null
            val lastActive = attribute("active")?.toLongOrNull() ?: return null
            val publicKeyBytes = Base64.decode(
                publicKey,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val expectedUserId = MessageDigest.getInstance("SHA-256")
                .digest(publicKeyBytes)
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            if (!userId.equals(expectedUserId, ignoreCase = true)) return null
            if (!PresencePolicy.isDiscoverable(lastActive, System.currentTimeMillis())) return null

            PublicDiscoveryProfile(
                userId = userId,
                displayName = displayName,
                age = age,
                city = attribute("city"),
                countryCode = countryCode,
                approximateDistanceKm = null,
                lastActiveAtEpochMillis = lastActive,
                presenceState = PresenceState.RECENTLY_ACTIVE,
                publicKeyBase64 = publicKey
            )
        } catch (_: Exception) {
            null
        }
    }
}
