# Zetzito — Initial Architecture

**Status:** Draft; decisions may change as prototypes and threat modelling progress.

## 1. Product scope

The first release is an Android app for LGBTQ+ adults (18+), focused on profiles, discovery, likes, and private conversations. A social community/feed is explicitly deferred.

## 2. Recent-activity discovery

A profile should be eligible for discovery only while its owner has been active within the previous 24 hours.

This is a product rule, not yet a complete network protocol. A decentralized system needs a way for devices to discover currently reachable peers and verify freshness without silently creating a central directory of users.

## 3. Local-first data

- Conversation history is stored separately on each participant's device.
- Local persistence should use Room.
- App preferences should use DataStore.
- Media files should remain in app-controlled local storage unless the user explicitly exports or saves them elsewhere.
- Users must be able to delete local conversation data and cached media.

Local-only history means messages cannot be delivered while both peers are unreachable unless a future design explicitly adds a relay or store-and-forward mechanism. Such a mechanism would need a privacy review and must not be assumed to exist.

## 4. User-hosted media

The intended model is for a device to serve the profile media and albums its owner has chosen to share while online. The owner should be able to stop sharing or revoke access.

The app must not imply that revocation can erase copies that another person has already downloaded, captured, or otherwise saved.

## 5. Peer-to-peer connectivity

WebRTC is being evaluated for direct communication and data transfer. Before implementation is considered complete, the project must decide and document:

- Peer discovery and rendezvous.
- Signaling exchange.
- STUN/TURN and NAT traversal behavior.
- Authentication of peer identities and device keys.
- End-to-end encryption and key verification.
- Reconnection and offline message behavior.
- Rate limits, spam resistance, blocking, and reporting.
- What metadata is visible to peers and network infrastructure.

A direct connection does not automatically eliminate all infrastructure or guarantee end-to-end privacy. The implementation must be reviewed and tested before making such claims.

## 6. Security and safety baseline

- Adults-only onboarding and age-gating.
- Explicit consent before sharing location, profile fields, albums, or media.
- Approximate location by default; never expose precise coordinates without a clear opt-in.
- Block and report controls.
- Safe handling and validation of incoming files.
- No secrets or personal data in logs.
- Secure local storage for sensitive information.
- Clear controls for deleting the account/profile and local data.

## 7. Planned Android stack

- Kotlin
- Jetpack Compose and Material 3
- Minimum SDK 26
- Room for local persistence
- DataStore for preferences
- WebRTC under evaluation for peer connectivity

## 8. Deferred scope

The social community/feed is not part of the initial implementation. Premium features such as advanced filters and seeing who liked a profile will be designed after core privacy, discovery, and messaging behavior is established.
