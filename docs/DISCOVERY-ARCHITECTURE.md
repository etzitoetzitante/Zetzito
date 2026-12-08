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

## Device identity foundation

`DeviceIdentityManager.kt` creates a device-local P-256 elliptic-curve key pair in Android Keystore:
- The private key is non-exportable and remains on the device.
- The public key is encoded as URL-safe Base64 and can be shared for peer authentication.
- The pseudonymous device ID is the SHA-256 fingerprint of the encoded public key.
- The device can sign protocol challenges; peers can verify signatures with the public key.

This is a **device identity**, not a full Zetzito account identity. A person using multiple phones will currently have separate device IDs. Account linking, recovery, key rotation, and device revocation must be designed before cross-device account support is introduced.

The identity manager is not yet wired into login, discovery, or signaling. No network requests are made by this class.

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

## Same-Wi-Fi discovery transport

`NsdLocalDiscoveryDataSource.kt` is the first Android NSD/mDNS transport:
- Devices can advertise a consented public discovery card and public signing key on the same Wi-Fi/LAN.
- Discovery resolves peers and returns only public profile fields; no exact location is included.
- Advertising requires a public key and an explicit caller action.
- A temporary TCP endpoint is opened for a future authenticated handshake. At this stage it accepts and closes sockets; it does not send messages or media.
- Discovery runs as a short foreground call and is not a background-presence guarantee.
- This transport does not discover devices across the internet or across different Wi-Fi networks.

The initial controls are available in Profile → Preferences: announce this device, search the same Wi-Fi, and stop announcing. Publishing checks profile visibility, activity visibility, and an 18+ profile. The advertiser is closed when the Preferences screen leaves composition. This UI and transport have not yet been compiled or tested on two physical Android devices. Android local-network restrictions may vary by OS version and device vendor.

## Current code foundation

- `DiscoveryModels.kt`: scopes, preferences, public profile card, and presence state.
- `PresencePolicy.kt`: 24-hour eligibility policy separated from reachability.
- `DiscoveryRepository.kt`: common repository contract.
- `DiscoveryDataSources.kt`: local and global transport contracts.
- `NsdLocalDiscoveryDataSource.kt`: initial same-Wi-Fi NSD advertiser/browser with public-key fingerprint and 24-hour eligibility checks.

No live discovery, signaling, backend, or P2P connection is active yet.

## Remote connection implementation foundation

The Android app now declares:
- Ktor Client with the OkHttp engine and WebSockets for a future secure signaling connection.
- The native Android WebRTC SDK (io.github.webrtc-sdk:android) for peer connections and data channels.

These dependencies are foundations only. No signaling URL, server, STUN/TURN credentials, peer connection, or remote chat transport is configured yet. The app must not show remote users as reachable until a live session lease confirms it.

### Planned remote handshake

1. The client opens a TLS-protected WebSocket to the Zetzito signaling service using Ktor.
2. The service forwards only rendezvous messages: connection request/acceptance, SDP offer/answer, and ICE candidates.
3. Both users explicitly accept the connection.
4. Each device signs a fresh challenge with its Android Keystore identity; the peer verifies the signature against the discovered public key. Nonces, expiry, replay protection, and timeouts are mandatory.
5. WebRTC uses ICE with STUN and authenticated TURN credentials. Direct peer-to-peer is preferred; TURN relays packets when NAT/firewall rules prevent a direct path.
6. Text chat is sent over an authenticated WebRTC DataChannel. Message history stays local on each device.

TURN is a relay, so a fallback connection may traverse infrastructure even though no conversation database is used. TURN credentials must be short-lived and must never be hardcoded in the APK. STUN/TURN operators can observe connection metadata such as IP addresses; document this clearly.

### Deployment boundary

Ktor Client is part of the Android app. The signaling service is a separate deployment (for example, a small Ktor Server process on a host controlled by the project). Ktor signaling is not a substitute for STUN/TURN. A coturn deployment or managed ICE service is needed for reliable connectivity across restrictive networks. The service should authenticate clients, authorize each peer pair, enforce rate limits, expire rooms quickly, and avoid logging SDP/ICE payloads longer than operationally necessary.

The selected dependency versions are intentionally conservative for the repository's current Kotlin 2.0.21 toolchain. Re-evaluate them together before upgrading Kotlin or Android Gradle Plugin.

## Ktor signaling client foundation

`networking/KtorSignalingClient.kt` provides a secure-WebSocket-only Ktor client and a small active-session wrapper for text signaling frames. The client rejects non-WSS URLs and limits frame/message sizes. It is transport scaffolding only: there is no production signaling endpoint, authentication handshake, automatic reconnect, or active peer routing yet.

`networking/SignalingProtocol.kt` defines protocol version 1 and a short-lived signaling envelope for connection requests, acceptance/rejection, SDP, ICE, peer-authentication challenges/responses, disconnects, and errors. It is not a chat message format. Incoming messages must be checked for freshness, session membership, sender/recipient authorization, expected state transitions, and cryptographic replay protection before use.

Do not place chat text, album metadata, image bytes, video bytes, passwords, private keys, or long-lived TURN credentials in signaling payloads. SDP and ICE can expose network metadata; retain them only as long as needed for negotiation and do not log them.

**Current implementation status:** the Android client and protocol envelope exist, but no signaling server is deployed and no WebRTC peer connection is created. The next implementation step is a minimal Ktor Server WebSocket rendezvous service with authenticated device sessions, explicit invite/accept routing, short-lived rooms, rate limits, and no persistent chat storage.