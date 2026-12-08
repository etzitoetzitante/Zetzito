package com.etzito.zetzito.discovery

/**
 * Combines the internet directory with same-LAN discovery behind the product
 * repository contract. Country discovery is always global; nearby discovery
 * uses the distance-aware global directory and may be supplemented by LAN
 * peers without claiming that LAN presence represents geographic distance.
 */
class HybridDiscoveryRepository(
    private val global: GlobalDiscoveryDataSource,
    private val local: NearbyDiscoveryDataSource
) : DiscoveryRepository {

    override suspend fun findNearby(
        radiusKm: Int,
        limit: Int
    ): List<PublicDiscoveryProfile> {
        require(radiusKm in 1..500)
        require(limit in 1..100)
        val remote = global.discoverNearbyByDistance(radiusKm, limit)
        val localPeers = local.discoverOnLocalNetwork(limit)
        return (remote + localPeers)
            .distinctBy { it.userId }
            .take(limit)
    }

    override suspend fun findInCountry(
        countryCode: String,
        limit: Int
    ): List<PublicDiscoveryProfile> {
        require(countryCode.matches(Regex("^[A-Z]{2}$")))
        require(limit in 1..100)
        return global.discoverByCountry(countryCode, limit)
            .distinctBy { it.userId }
            .take(limit)
    }

    override suspend fun publishActivity(
        userId: String,
        lastActiveAtEpochMillis: Long
    ) {
        // The server assigns the authoritative heartbeat timestamp.
        global.publishActivity(userId, lastActiveAtEpochMillis)
    }

    override suspend fun stopPublishing(userId: String) {
        global.stopPublishing(userId)
        local.stopPublishing(userId)
    }
}
