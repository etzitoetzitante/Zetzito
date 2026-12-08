# Zetzito

**Zetzito** is an open-source Android social discovery and dating app concept focused on LGBTQ+ adults.

The project is being designed around privacy, user-controlled media, local conversation history, and direct device-to-device communication.

> **Project status:** Early development. Features and architecture described here are goals, not claims that they are already implemented.

## Product principles

- **Adults only:** intended for people aged 18 and over.
- **Recent activity discovery:** show profiles that have been active within the previous 24 hours; inactive profiles should stop appearing until their owners become active again.
- **Local-first conversations:** keep each person's conversation history on their own device.
- **User-hosted media:** profile photos, albums, and shared media should be served from the owner's device while they are online, not stored in a central media bucket.
- **Privacy and control:** users should be able to control what they share, block accounts, report abuse, and revoke access to shared content.
- **Community later:** a broader social feed/community feature is planned for a later phase.

## Android project

| Setting | Value |
| --- | --- |
| Application name | Zetzito |
| Application ID | `com.etzito.zetzito` |
| Language | Kotlin |
| UI | Jetpack Compose + Material 3 |
| Minimum Android version | Android 8.0 (API 26) |
| Local conversation storage | AES-GCM encrypted SharedPreferences with Android Keystore key |
| Preferences | DataStore (planned) |
| Device-to-device transport | WebRTC peer coordinator foundation (not yet UI-wired or device-tested) |

## Important architecture note

Zetzito aims to avoid centralized storage for photos, videos, and conversations. Device-to-device communication across the public internet still requires peers to discover one another and establish connections. Signaling, NAT traversal, offline message delivery, and abuse prevention are active design topics. The project will document these decisions before treating the peer-to-peer design as production-ready.

## Repository layout

```text
Zetzito/
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       └── java/com/etzito/zetzito/
│           └── MainActivity.kt
├── signaling-server/             # Ktor signaling + in-memory discovery directory
│   ├── build.gradle.kts
│   ├── Dockerfile
│   └── src/main/kotlin/
├── docs/
│   ├── ARCHITECTURE.md
│   └── DISCOVERY-ARCHITECTURE.md
├── .gitignore
├── build.gradle.kts
├── gradle.properties
├── LICENSE
└── settings.gradle.kts
```

## Build

Open or clone this repository in an Android development environment that supports Android Gradle projects, allow Gradle sync to complete, then run the `app` configuration on an Android device or emulator.

The Android app is intended to be developed and tested from Android using CodeAssist where supported. The standalone signaling server is a separate JVM project under `signaling-server/`; it is not included in the Android Gradle settings and must be built/deployed independently. The server is an early, untested foundation and must not be exposed publicly until TLS, authentication integration, and security review are complete.

## Contributing

Contributions, bug reports, and thoughtful architecture discussions are welcome. Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request.

## License

Zetzito is distributed under the Apache License 2.0. See [LICENSE](LICENSE).

## Signaling server (early development)

The standalone Ktor server source is in `signaling-server/`. It provides a WebSocket rendezvous endpoint and in-memory short-lived sessions only. It does not store chats or media, and it does not yet establish WebRTC connections. Build its container from the repository root with:

```bash
docker build -t zetzito-signaling ./signaling-server
```

See [docs/DISCOVERY-ARCHITECTURE.md](docs/DISCOVERY-ARCHITECTURE.md) for the current protocol, security boundaries, and deployment limitations.
## Global discovery directory (prototype)

The separate Ktor service now contains authenticated directory routes for
publishing a public profile, refreshing activity, removing a listing, finding
profiles by country, and searching by approximate distance. The Android
`GlobalDirectoryClient` implements the client contract and signs each request
with the device identity key.

This is still an in-memory prototype: records disappear on server restart,
and the directory has not been deployed or tested end-to-end. Nearby location
is coarsened to a geohash cell; exact coordinates are not stored. Do not expose
the service publicly until persistent retention rules, moderation, blocking,
rate limits, TLS deployment, and security review are complete.
