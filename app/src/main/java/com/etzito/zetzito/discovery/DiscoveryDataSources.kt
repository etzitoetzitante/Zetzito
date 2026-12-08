package com.etzito.zetzito.discovery

/**
 * Same-network discovery implementation will use Android NSD/mDNS.
 * This finds devices on the local network; it does not calculate geographic
 * distance and is not the source for city-wide nearby results.
 */
interface NearbyDiscoveryDataSource {
    suspend fun discoverOnLocalNetwork(limit: Int): List<PublicDiscoveryProfile>
    suspend fun publishOnLocalNetwork(profile: PublicDiscoveryProfile)
    suspend fun stopPublishing(userId: String)
}

/**
 * Internet discovery implementation will use Zetzito's minimal service.
 * Nearby-by-distance queries and country-scoped queries both use this source.
 * It must exchange only public, consented profile data and short-lived
 * presence/signaling metadata, never chat history or private media.
 *
 * Distance search requires explicit location consent and coarse location
 * processing. Precise coordinates must not be exposed in public results.
 */
interface GlobalDiscoveryDataSource {
    suspend fun discoverNearbyByDistance(
        radiusKm: Int,
        limit: Int
    ): List<PublicDiscoveryProfile>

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
