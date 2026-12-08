package com.etzito.zetzito.discovery

/**
 * Same-network discovery implementation will use Android NSD/mDNS.
 * Bluetooth LE and Wi-Fi Direct may be added as separate transports later.
 */
interface NearbyDiscoveryDataSource {
    suspend fun discover(radiusKm: Int, limit: Int): List<PublicDiscoveryProfile>
    suspend fun publish(profile: PublicDiscoveryProfile)
    suspend fun stopPublishing(userId: String)
}

/**
 * Internet discovery implementation will use Zetzito's minimal service.
 * It must exchange only public, consented profile data and short-lived
 * presence/signaling metadata, never chat history or private media.
 */
interface GlobalDiscoveryDataSource {
    suspend fun discoverByCountry(
        countryCode: String,
        limit: Int
    ): List<PublicDiscoveryProfile>

    suspend fun publishActivity(
        userId: String,
        lastActiveAtEpochMillis: Long
    )

    suspend fun stopPublishing(userId: String)
}
