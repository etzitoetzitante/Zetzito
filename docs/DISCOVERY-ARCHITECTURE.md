# Zetzito — Hybrid Discovery Architecture

**Status:** Android discovery and signaling foundations exist; a standalone in-memory Ktor rendezvous server has been added. Deployment, client authentication wiring, and WebRTC peer transport remain incomplete.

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

Current status: same-Wi-Fi NSD discovery, an in-memory authenticated global directory prototype, the Android directory client and first Discover UI integration, the standalone signaling-server source, the authenticated Ktor WebSocket client, WebRTC peer transport, a peer-session coordinator, and peer-key authentication primitives exist in the repository. The directory and signaling services are not deployed; the peer coordinator is not yet connected to the Compose chat UI and has not been tested between physical devices.

## Remote connection implementation foundation

The Android app now declares:
- Ktor Client with the OkHttp engine and WebSockets for a future secure signaling connection.
- The native Android WebRTC SDK (io.github.webrtc-sdk:android) for peer connections and data channels.

The Ktor and WebRTC client foundations, peer-session coordinator, and a first Compose chat connection flow now exist. The chat UI derives a WSS signaling endpoint from the configured HTTPS directory base URL. It currently uses a public STUN bootstrap only; no TURN server or credentials are configured. The global directory and signaling service remain undeployed; no production endpoint is configured. The app must not show remote users as reachable until a live session lease confirms it.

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

`networking/KtorSignalingClient.kt` provides a secure-WebSocket-only Ktor client, performs the device-key challenge handshake, and exposes an active-session wrapper for text signaling frames. The client rejects non-WSS URLs and limits frame/message sizes. There is no production signaling endpoint or automatic reconnect.

`networking/SignalingProtocol.kt` defines protocol version 1 and a short-lived signaling envelope for connection requests, acceptance/rejection, SDP, ICE, peer-authentication challenges/responses, disconnects, and errors. It is not a chat message format. Incoming messages must be checked for freshness, session membership, sender/recipient authorization, expected state transitions, and cryptographic replay protection before use.

Do not place chat text, album metadata, image bytes, video bytes, passwords, private keys, or long-lived TURN credentials in signaling payloads. SDP and ICE can expose network metadata; retain them only as long as needed for negotiation and do not log them.

**Current implementation status:** `signaling-server/` now contains a standalone Ktor Server project with a WebSocket rendezvous endpoint at `/v1/signaling`, a `/health` route, Android-Keystore-compatible ECDSA challenge verification, in-memory peer sessions, explicit request/accept/reject routing, short-lived rooms, frame limits, nonce-based ECDSA device authentication, message expiry/replay-ID checks, and a basic per-device request rate limit. It is not deployed, has not been built or penetration-tested, and is not production-ready. The Android `KtorSignalingClient.connect()` expects the challenge, signs it with `DeviceIdentityManager`, and waits for `AUTH_OK`. It has not yet been tested against a deployed server. WebRTC peer negotiation and chat protocol code now exist, but no live remote chat is active.
### Standalone signaling server

The server is deliberately kept outside the Android Gradle settings so it does not interfere with CodeAssist's Android app sync. It can be built/deployed independently from `signaling-server/`.

- WebSocket endpoint: `/v1/signaling` (must be exposed over `wss://` behind TLS in deployment).
- Health endpoint: `/health`.
- Authentication: server sends a random nonce; the device must return its SHA-256 public-key fingerprint and an ECDSA signature over `ZETZITO_AUTH_V1|<nonce>|<userId>` using its Android Keystore key.
- Routing: only authenticated sender identities may relay; connection requests are explicitly accepted/rejected; SDP/ICE and peer-auth messages are relayed only for accepted, unexpired rooms.
- State: peers and rooms are in memory only. Restarting the process drops all sessions. This first version is single-instance and does not provide a durable directory, account registration, push notifications, or offline delivery.
- Rate limiting is process-local and basic; production deployment still needs stronger distributed abuse controls, TLS, monitoring, origin policy, operational secrets, and privacy/legal review.

Build the server from the repository root with `docker build -t zetzito-signaling ./signaling-server`. Run it with a platform-provided `PORT` (defaults to 8080). Do not expose the plain HTTP/WebSocket listener directly to the public internet; terminate TLS at a trusted reverse proxy or hosting platform and configure the app with the resulting `wss://` URL.

**Important:** the server code has not been compiled or tested in this environment. Treat this as an implementation draft until a real build and security review succeed.
### Client authentication handshake

The Android Ktor client and server use the same signed challenge format: the server sends `AUTH_CHALLENGE` with a random URL-safe Base64 nonce; Android signs the UTF-8 bytes `ZETZITO_AUTH_V1|<nonce>|<userId>` using the private key held by Android Keystore; the client sends `AUTH` with `userId`, `publicKey`, and `signature`; the server recomputes the SHA-256 fingerprint and verifies the ECDSA signature before returning `AUTH_OK`.

The handshake prevents a client from simply claiming another device ID without its private key. It does not create a human account, prove a real-world identity, or replace TLS. The server must be exposed only through HTTPS/WSS with TLS termination.
## WebRTC data-channel foundation

`networking/WebRtcPeerManager.kt` adds a data-only WebRTC peer manager. It initializes `PeerConnectionFactory`, accepts caller-provided ICE servers, creates an ordered `zetzito-chat-v1` DataChannel for the offerer, accepts remote offers and answers, emits local SDP and ICE callbacks, accepts remote ICE candidates, and sends/receives bounded UTF-8 text messages.

This class intentionally does not request camera or microphone permissions and does not transmit media. The caller must:

1. Supply valid STUN/TURN `PeerConnection.IceServer` entries (never hardcode long-lived TURN credentials).
2. Bind `Listener` callbacks to the authenticated signaling session and relay SDP/ICE messages only to the authorized peer/session.
3. Use `PeerIdentityAuthenticator` in both directions and require successful peer verification before enabling chat messages.
4. The peer manager queues remote ICE candidates that arrive before the remote SDP has been set.
5. Persist received chat messages locally and enforce blocking, consent, rate limits, and message-size policy at the application layer.

The peer manager is wired to the signaling dispatcher and peer-authentication flow through `PeerConnectionCoordinator`, and the Compose Chats screen now calls that coordinator. The UI lets each device share its device ID and public key, then either wait for an incoming request or initiate one. A request must be explicitly accepted. Text messages are persisted through the existing encrypted local chat store. The flow still needs an Android build and physical-device testing. A successful DataChannel connection is not proof of the remote human's identity; the application-level peer challenge is mandatory.

### Peer identity authentication primitive

`networking/PeerIdentityAuthenticator.kt` now creates fresh 256-bit challenges bound to the signaling session and both device IDs. The responding device signs the canonical challenge fields with its Android Keystore key. The verifier checks the response against the public key and device ID obtained from the trusted discovery record, and consumes the pending challenge after successful verification. Each side must initiate and verify its own challenge for mutual authentication.

The helper is wired into `PeerConnectionCoordinator`, which requires mutual verification before allowing chat sends or delivering received text to its listener. The coordinator also hashes the exact SDP offer and answer and includes that transcript hash in each signed peer challenge. This binds the identity proof to the negotiated WebRTC DTLS fingerprints, so a signaling relay that tampers with the SDP causes authentication to fail. The Compose Chats screen exposes this connection flow, but it still needs two-device end-to-end testing.


### Coordinated peer sessions

`networking/PeerConnectionCoordinator.kt` now provides the application-level orchestration for one known remote device. It connects through the authenticated WSS client, starts the signaling dispatcher, handles outgoing requests or incoming requests, accepts/rejects incoming requests, relays local SDP and ICE callbacks, and performs mutual peer-key challenge/response. Its `sendMessage` method refuses to send until both devices have verified the expected public key from discovery.

The Compose Chats screen now connects to this coordinator. For the first manual connection flow, users exchange the device ID and URL-safe public key out of band; the coordinator checks that the public-key fingerprint matches the supplied device ID and performs mutual signed challenges. The UI derives WSS from the configured HTTPS base URL and currently supplies a public STUN server. TURN is still required for reliable connections on restrictive NATs and is not configured. The coordinator and UI still need a successful build and two-device end-to-end testing. The live session is foreground-only: leaving the Chats screen closes the connection.

### Encrypted local conversation history

`security/EncryptedLocalChatStore.kt` encrypts the local conversation JSON using AES-256-GCM with a key held by Android Keystore. The existing local chat persistence now uses this store and migrates the previous plaintext SharedPreferences payload on successful read. The encryption key is device-local; clearing app data or losing the Android Keystore key can make the encrypted history unrecoverable. This protects data at rest on the device, not messages from a compromised/unlocked device or recipient copies.


### Peer-to-peer chat envelope

`networking/ChatMessageProtocol.kt` defines a versioned JSON envelope for direct DataChannel text messages. Each message carries a random message ID, session ID, sender and recipient device IDs, timestamp, and bounded text body. The coordinator validates the expected session and participants, rejects stale/future messages, and suppresses recently seen message IDs. Message bodies remain on the WebRTC channel and are not routed through the signaling server. The coordinator's listener is now wired to the Compose Chats screen, which stores sent and received message history in `EncryptedLocalChatStore`. The DataChannel carries bounded text envelopes only; media and album transfer are not implemented by this flow.


## Global directory API foundation

The standalone Ktor server now includes a first in-memory directory API in
`DirectoryRoutes.kt`:

- `POST /v1/directory/profile`: publishes a consented public card for the
  authenticated device. The server derives identity from the public-key
  fingerprint and rejects profiles under 18.
- `POST /v1/directory/heartbeat`: refreshes server-side activity time; the
  client cannot choose or backdate the activity timestamp.
- `GET /v1/directory/country?code=MX`: returns up to 100 opted-in profiles in
  the requested ISO country.
- `POST /v1/directory/nearby`: accepts a coarse location query and radius,
  returning approximate distances for opted-in profiles.
- `DELETE /v1/directory/profile`: removes the authenticated device's listing.
- `POST /v1/directory/block` and `DELETE /v1/directory/block`: block or unblock a device ID. Country and nearby searches hide profiles when either side has blocked the other.

Directory HTTP calls use proof-of-possession signatures from the device
Keystore. Each request signs the HTTP method, canonical path, timestamp,
random request ID, and SHA-256 body digest. The server checks the public-key
fingerprint, a short clock-skew window, and request-ID replay.

Location privacy: profile publication stores only a four-character geohash,
not latitude/longitude. The Android client coarsens a nearby query before
sending it; the server converts it to a geohash cell and computes distance
between cell centres. This is deliberately approximate (cell resolution is
roughly tens of kilometres and the query adds a tolerance), not navigation
accuracy. The precise location must never be displayed or logged by the app.

Android implementation: `GlobalDirectoryClient.kt` implements the global
discovery data-source contract, signs requests, parses public cards, publishes
profiles, refreshes heartbeat, and removes a listing. Nearby lookup requires
an explicit location provider supplied by the caller; the class itself does
not request location permission.

**Persistence and safety-report foundation:** public directory profiles,
device block lists, and pending safety reports are now written to an atomic
JSON state file. Set `ZETZITO_DATA_DIR` to a persistent writable directory on
the host; the default is `./data`. Profiles remain eligible for discovery for
24 hours after the last server heartbeat. Expired profiles are pruned during
directory searches and are excluded when state is loaded after a restart.
Pending reports are retained for up to 180 days, capped at 10,000 records, and
each device may submit at most five reports in a rolling 24-hour window.
The authenticated `POST /v1/directory/report` endpoint accepts a target device
ID, a reason code, and optional bounded details.

This is report intake, **not a complete moderation operation**: there is no
moderator dashboard, review API, appeal process, automated enforcement, or
staff workflow yet. Do not promise users that a report has been reviewed or
acted upon. The JSON state file is not encrypted; protect host storage and
backups, and do not put secrets in report details. The file-backed store is a
single-instance prototype, not a multi-node database. Nearby search still
scans the in-memory directory.

Block lists are persisted and checked by both directory searches and the
signaling server. Registering a block removes pending signaling rooms and
prevents new signaling messages between the pair. A server cannot forcibly
close an already-established direct WebRTC data channel; both Android
clients must also close local peer sessions when their block state changes.
`PeerConnectionCoordinator.enforceBlockList()` now provides that local close
hook, but the coordinator is not yet connected to the Compose chat UI. The
app-side reporting screen still stores demo reports locally; the new network
report method is available but is not yet wired to a real remote profile
report action.

Do not deploy publicly until TLS, durable storage/backup policy, a protected
moderator workflow, distributed rate limits, privacy controls, abuse defenses,
monitoring, and independent security review are complete. The Android client
and server have not yet been compiled together or tested against a deployed
HTTPS endpoint.


## Administrator moderation section

The Android profile area exposes an **Administración** entry only when the
configured HTTPS directory server confirms that the current device identity is
authorized. The server is the authority; changing local preferences or editing
the APK cannot grant administrator access.

Configure the comma-separated owner allowlist on the server host:

- `ZETZITO_ADMIN_USER_IDS` — SHA-256 device identity fingerprints for the
  initial owner account(s). Values must be 64-character lowercase hexadecimal
  IDs. Do not put this value in the Android app or commit it as a client-side
  secret.

The owner can create a one-time moderator invitation from the Administration
screen. The invitation contains 192 bits of random data, expires after 24 hours,
and is stored server-side only as a SHA-256 hash. The invited person enters the
code in Preferences on their own device; the server binds the moderator role
to that device's authenticated Keystore identity. Share invitation codes only
through a trusted private channel. A code is displayed only once and should be
treated as a credential.

Roles:

- **Owner:** bootstrap identity from `ZETZITO_ADMIN_USER_IDS`; can review
  reports, invite moderators, list staff, and revoke moderator access.
- **Moderator:** can view and process reports, but cannot invite, list, or
  revoke staff. Moderator access can be revoked by the owner.

Moderator assignments and unexpired invitation hashes are persisted in
`directory-state.json`. If a moderator loses their device identity or
reinstalls the app, the owner must revoke the old identity and issue a new
invitation for the replacement device.

The authenticated moderator API is:

- `GET /v1/directory/admin/reports?status=PENDING` — returns up to 200 newest
  reports. Supported filters: `PENDING`, `REVIEWED`, `DISMISSED`, `ALL`.
- `POST /v1/directory/admin/reports/{reportId}/review` — accepts
  `{"resolution":"REVIEWED"}` or `{"resolution":"DISMISSED"}`, plus an
  optional bounded moderator note.
- `GET /v1/directory/admin/staff` — owner-only staff list.
- `POST /v1/directory/admin/staff/invites` — owner-only, creates a 24-hour
  one-time moderator code.
- `POST /v1/directory/admin/staff/accept` — redeems a code on the current
  signed-in device.
- `DELETE /v1/directory/admin/staff/{userId}` — owner-only revocation.

Every request uses the device's Keystore-backed ECDSA signature. The
server checks owner identities against `ZETZITO_ADMIN_USER_IDS` and
moderator identities against the persisted staff registry. Unauthorized
devices receive HTTP 403. The moderation screen can list reports, mark them reviewed, or dismiss
them. Authorized moderators can also issue:

- **WARNING:** a recorded warning that does not block access.
- **SUSPENSION:** temporary restriction from publishing/discovery and
  signaling, with a duration from 1 hour to 30 days.
- **BAN:** a permanent restriction until an authorized moderator lifts it.

Active restrictions are checked by directory profile publication, heartbeat,
discovery queries, and signaling authentication. A suspension or ban removes
the user's public directory profile. Lifting a restriction is recorded in the
moderation history. Sanction records retain the moderator device ID, reason,
timestamp, optional report reference, and expiry when applicable. This is
device-identity enforcement, not a legal-identity or account-level system,
and it cannot remotely erase content already saved by other users.

The current version does not delete content, send user-facing moderation
notices, or provide an appeals workflow. Marking a report reviewed is an
administrative record, not proof that a violation was confirmed or that
enforcement occurred.

The current identity is device-specific. Reinstalling the app or changing
devices may create a different fingerprint; update the server allowlist only
after verifying the new identity through a trusted process. Treat report
details and reporter/target pseudonymous IDs as sensitive moderation data.
Before public launch, add a dedicated owner enrollment/recovery process,
stronger audit logging, pagination, staff roles, retention controls, and an
independent security review.

## Safety report email notifications

Real directory profiles expose a **Denunciar** action in their discovery
card. The reporter selects a reason and the Android client submits the target
device ID and reason to the authenticated `POST /v1/directory/report` route.
The server saves the report first, then attempts to send a plain-text email to
`etzitoetzitante@gmail.com`. The notification includes a report folio, date,
reason, target profile name/age/country when available, pseudonymous device
IDs, and optional details. It does not include exact location, private
albums, or chat contents.

SMTP configuration is read only from the server environment:

- `SMTP_HOST` — SMTP hostname (Gmail: `smtp.gmail.com`)
- `SMTP_PORT` — `587` for STARTTLS or `465` for implicit TLS
- `SMTP_USERNAME` — SMTP account username
- `SMTP_PASSWORD` — provider password or app password
- `SMTP_FROM` — optional sender address; defaults to SMTP username
- `REPORT_EMAIL_TO` — optional recipient override; defaults to
  `etzitoetzitante@gmail.com`

For Gmail SMTP, use an app password from an account with two-step
verification enabled; never use or commit the normal account password.
Configure these as private environment variables/secrets on the server host.
Never put SMTP credentials in GitHub source, Android resources, or the APK.

The API response contains `emailSent`. If SMTP is not configured or the
provider is unavailable, the report remains saved as `PENDING` and the
Android UI tells the reporter email delivery is pending. This first version
attempts delivery during the request; it has no durable email retry queue or
moderator dashboard. A successful SMTP send means the provider accepted the
message, not a guarantee it reached the inbox rather than spam.

## Android Discover UI integration

The Android app now has a first UI integration for the directory:

- Discover exposes country search and nearby search actions.
- Country search uses the device locale's ISO country code (falls back to MX).
- Nearby search requests only `ACCESS_COARSE_LOCATION`; it reads an available last-known network/passive location and sends a coarsened query through the directory client. If Android has no last-known fix, the search reports an error instead of silently requesting precise location.
- Public directory cards are filtered against the local blocked-profile list and the 24-hour discovery policy. Users can block a returned profile from its card. Likes for remote profiles use the device/profile ID as a key.
- Preferences stores the directory HTTPS base URL locally. It is intentionally blank by default; no production URL is configured or implied.
- Preferences includes explicit opt-ins for country visibility and nearby visibility, plus a Publish action. Publishing requires an 18+ profile, profile visibility, activity visibility, and at least one visibility opt-in.
- On app launch, if the user previously opted into directory visibility, the client attempts a heartbeat. This is foreground/app-open refresh only; it is not yet a guaranteed background heartbeat or push presence service.

The directory is still not deployed. Leave the URL blank until an official HTTPS endpoint is provisioned and verified. The Android UI has not yet been compiled in CodeAssist or tested end-to-end against a live directory server.
