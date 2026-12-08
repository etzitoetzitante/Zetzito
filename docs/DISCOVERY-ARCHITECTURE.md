# Zetzito — Hybrid Discovery Architecture

**Status:** Initial implementation foundation. Network transports and backend are not implemented yet.

## Product decisions

- Nearby discovery is distance-based and uses approximate distance in kilometres.
- Global discovery initially shows profiles from the same country.
- Profiles are eligible for discovery for 24 hours after their owner's last activity.
- Background discovery is opt-in and must respect Android execution limits and notification/foreground-service requirements.
- Local discovery and global discovery are separate sources behind common repository contracts.

## Separation of concerns

### Nearby discovery

Distance-based nearby results (for example, within 5, 25, or 50 km) will come from the global location-aware directory. This requires explicit location consent and coarse location processing; precise coordinates must not be exposed in public profile cards.

Android Network Service Discovery (NSD/mDNS) is a separate same-local-network discovery transport for local testing and direct connection bootstrap. It does not calculate geographic distance and cannot provide city-wide discovery. Bluetooth Low Energy and Wi-Fi Direct remain optional transports for later evaluation.

Country-scoped global discovery and nearby-by-distance discovery both use the global service, with different query filters.

### Global discovery

A minimal Zetzito service will provide:
- Public, consented discovery profile fields.
- Country-scoped search.
- Short-lived presence records and session leases.
- WebRTC signaling rendezvous.
- Authentication, rate limiting, blocking, and abuse controls.

The service must not store private albums, profile media files, or conversation history. Public profile data and presence metadata are still personal data; collection, retention, access, and deletion rules must be documented.

### Presence and reachability

These are different concepts:
- **Discoverability:** the user's last activity is within the 24-hour product window.
- **Reachability:** the device currently has an active session and can accept a connection.

A recently active profile may remain discoverable even while its device is unreachable. The UI must not label that user as online unless a fresh heartbeat/session lease confirms it.

Presence records should expire automatically. A heartbeat/session lease is preferable to trusting a timestamp that a client can set arbitrarily.

## Android background behavior

Background discovery is best-effort, not guaranteed. Android may stop processes and restrict background network activity.

The implementation must:
- Make background availability explicitly opt-in.
- Use a foreground service with a visible notification when continuous discovery is genuinely needed and permitted.
- Declare only the foreground-service types and permissions required by the chosen implementation and target SDK.
- Handle notification permission where applicable.
- Stop advertising and discovery when the user disables the feature, logs out, blocks a peer, or revokes profile visibility.
- Avoid claiming that a user is online solely because a periodic background task ran.

WorkManager may refresh stale state opportunistically, but periodic work is not a real-time presence mechanism.

## P2P connection flow

1. User A discovers a consented public profile.
2. A sends a connection request through signaling.
3. User B explicitly accepts.
4. Both devices authenticate peer identity and negotiate WebRTC ICE candidates.
5. STUN assists direct connectivity; TURN may relay traffic if direct connectivity fails.
6. Messages and media use the peer connection when available.

WebRTC transport encryption alone does not replace application-level identity verification, access control, or a documented end-to-end encryption design.

## Privacy boundaries

- Never publish precise coordinates in public profile cards.
- Approximate distance is computed or coarsened before it is shown.
- Country code is a user-consented discovery scope, not proof of physical location.
- Never expose private album metadata to discovery.
- Blocking and profile visibility must be enforced by the service as well as the client.
- Local message history remains on each participant's device.
- Revoking access cannot erase files already copied by another user.

## Current code foundation

- `DiscoveryModels.kt`: scopes, preferences, public profile card, and presence state.
- `PresencePolicy.kt`: 24-hour eligibility policy separated from reachability.
- `DiscoveryRepository.kt`: common repository contract.
- `DiscoveryDataSources.kt`: local and global transport contracts.

No live discovery, signaling, backend, or P2P connection is active yet.
