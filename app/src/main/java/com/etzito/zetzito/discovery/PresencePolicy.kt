package com.etzito.zetzito.discovery

/**
 * Product policy for profile eligibility.
 *
 * Eligibility is based on recent activity; it does not guarantee that the
 * device is currently reachable. Reachability is checked independently.
 */
object PresencePolicy {
    const val DISCOVERABLE_WINDOW_MILLIS: Long = 24L * 60L * 60L * 1000L

    fun isDiscoverable(
        lastActiveAtEpochMillis: Long,
        nowEpochMillis: Long
    ): Boolean {
        if (lastActiveAtEpochMillis <= 0L || nowEpochMillis < lastActiveAtEpochMillis) {
            return false
        }
        return nowEpochMillis - lastActiveAtEpochMillis < DISCOVERABLE_WINDOW_MILLIS
    }

    fun presenceState(
        lastActiveAtEpochMillis: Long,
        nowEpochMillis: Long,
        onlineHeartbeatWindowMillis: Long
    ): PresenceState {
        if (!isDiscoverable(lastActiveAtEpochMillis, nowEpochMillis)) {
            return PresenceState.OFFLINE
        }
        val ageMillis = nowEpochMillis - lastActiveAtEpochMillis
        return if (ageMillis <= onlineHeartbeatWindowMillis) {
            PresenceState.ONLINE
        } else {
            PresenceState.RECENTLY_ACTIVE
        }
    }
}
