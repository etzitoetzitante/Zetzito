package com.etzito.zetzito.discovery

/**
 * Contract implemented by the local and global discovery data sources.
 * Implementations must enforce consent, blocking, country scope, and the
 * 24-hour eligibility policy before returning profiles.
 */
interface DiscoveryRepository {
    suspend fun findNearby(
        radiusKm: Int,
        limit: Int = 50
    ): List<PublicDiscoveryProfile>

    suspend fun findInCountry(
        countryCode: String,
        limit: Int = 100
    ): List<PublicDiscoveryProfile>

    suspend fun publishActivity(
        userId: String,
        lastActiveAtEpochMillis: Long
    )

    suspend fun stopPublishing(userId: String)
}
