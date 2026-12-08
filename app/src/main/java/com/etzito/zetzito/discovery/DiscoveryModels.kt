package com.etzito.zetzito.discovery

/**
 * Discovery modes exposed by the product.
 * Nearby results are ranked by approximate distance; global results are
 * initially restricted to the user's selected country.
 */
enum class DiscoveryScope {
    NEARBY,
    COUNTRY
}

enum class PresenceState {
    ONLINE,
    RECENTLY_ACTIVE,
    OFFLINE
}

/**
 * Preferences for discovery. The country code is ISO 3166-1 alpha-2.
 * Precise coordinates must never be exposed in a public profile card.
 */
data class DiscoveryPreferences(
    val nearbyRadiusKm: Int = 25,
    val countryCode: String? = null,
    val showNearby: Boolean = true,
    val showCountry: Boolean = true,
    val allowBackgroundDiscovery: Boolean = false
) {
    init {
        require(nearbyRadiusKm in 1..500)
        require(countryCode == null || countryCode.matches(Regex("^[A-Z]{2}$")))
    }
}

/**
 * Safe, display-oriented information returned by discovery.
 * distanceKm is approximate and should be omitted when the user has
 * disabled distance visibility or when the location is unavailable.
 */
data class PublicDiscoveryProfile(
    val userId: String,
    val displayName: String,
    val age: Int,
    val city: String?,
    val countryCode: String,
    val approximateDistanceKm: Int?,
    val lastActiveAtEpochMillis: Long,
    val presenceState: PresenceState,
    /** Public signing key advertised for later peer authentication. */
    val publicKeyBase64: String? = null
) {
    init {
        require(userId.isNotBlank())
        require(displayName.isNotBlank())
        require(age >= 18)
        require(countryCode.matches(Regex("^[A-Z]{2}$")))
        require(approximateDistanceKm == null || approximateDistanceKm >= 0)
    }
}
