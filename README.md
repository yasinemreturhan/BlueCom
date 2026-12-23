# BlueCom

Offline voice communication between nearby Android phones. No SIM, no Wi-Fi network, no
internet, no account.

- **Walkie-Talkie:** push-to-talk among a group, one speaker at a time, host-arbitrated.
- **Tour Guide:** one guide speaks to many listeners; listeners join by QR code or nearby discovery
  and can ask to speak.

The interface follows a chat-app design language: a chat-list home screen with avatars, and an
in-call screen with a large active-speaker avatar, participant list and a rounded control bar
(speaker, hold-to-talk, end).

## Status

Current version: **0.8.0** (min Android 8.0 / API 26). All six roadmap phases are implemented, build cleanly and pass their automated tests:
- 68 JVM tests, including multi-phone protocol scenarios over an in-memory radio.
- On-device libopus and UI tests on an Android 15 emulator.

**Nothing has been verified on physical phones yet.** Real radio links, multi-phone sessions,
range, latency and battery use still need the field tests in [docs/TESTING.md](docs/TESTING.md).
Wi-Fi Direct and BLE transports are written but have never run on hardware.

## What is in it

| Area | Implementation |
|---|---|
| Radios | Google Nearby Connections (primary), Wi-Fi Direct, Bluetooth LE (L2CAP); chosen before a session, never switched silently |
| Audio | libopus 1.5.2 (NDK), 20 ms frames, 3 profiles, adaptive jitter buffer with PLC/FEC, platform AEC/NS/AGC, speaker/earpiece/headset/Bluetooth routing |
| Sessions | Join handshake (P-256 ECDH), AES-256-GCM session key, signed host messages, floor control with priority override and talk limit, roles, mute/remove/lock/transfer host, re-key on removal |
| Range | Relay tree: members re-advertise the session; battery-aware; reconnection with rejoin tokens |
| Noise | RNNoise 0.2 neural background-noise suppression on the sending phone (Off / System / Strong) |
| App | Jetpack Compose (Material 3, chat-style theme, light/dark, English/Turkish), Hilt, foreground service, Room (recent sessions), DataStore, QR via ZXing + CameraX |

## Build

Requirements: JDK 17+, Android SDK with `platforms;android-37.0`, NDK `29.0.14206865`, CMake `3.31.6`.

```bash
./gradlew assembleDebug               # app/build/outputs/apk/debug/app-debug.apk
./gradlew test                        # all JVM unit + protocol integration tests
./gradlew lint
./gradlew connectedDebugAndroidTest   # needs a device or emulator
```

Create `local.properties` with `sdk.dir=<path to Android SDK>` if `ANDROID_HOME` is not set.

## Try it

1. Install the APK on two or more phones (Google Play services needed for the default radio).
2. Turn on airplane mode, then turn Bluetooth and Wi-Fi back on (no network needed).
3. Phone A: Walkie-Talkie → Create group. Phone B: Walkie-Talkie → tap the group → Join.
4. Hold the round button to talk.

For a tour: the guide taps Tour Guide → Start tour → QR icon; listeners use "Join with QR code".

## Documentation

| Document | Contents |
|---|---|
| [ARCHITECTURE.md](docs/ARCHITECTURE.md) | Layers, modules, connection abstraction, packet protocol, diagrams |
| [NETWORK_TRANSPORTS.md](docs/NETWORK_TRANSPORTS.md) | Feasibility, transport comparison, Android limits, group architectures |
| [AUDIO_ENGINE.md](docs/AUDIO_ENGINE.md) | Capture → Opus → jitter buffer → playback, profiles, latency budget |
| [MESH_AND_RELAY.md](docs/MESH_AND_RELAY.md) | Forwarding, loop prevention, relay selection, limits |
| [SECURITY.md](docs/SECURITY.md) | Threat model, join handshake, encryption, re-keying, known weaknesses |
| [TESTING.md](docs/TESTING.md) | Test inventory, emulator findings, field test plan and result tables |
| [DEVELOPMENT_ROADMAP.md](docs/DEVELOPMENT_ROADMAP.md) | Phase status, what is not implemented, open questions |

## Honest limits

- Nearby Connections needs Google Play services. Phones without it use Wi-Fi Direct (single hop)
  or BLE (Android 10+ with a BLE 5 controller).
- Nearby requires location permission for scanning even on Android 13+ (seen on Android 15).
- Range and latency are not specified anywhere until measured.
- Android apps cannot start an Auracast (LE Audio) broadcast.
- PIN admission can be brute-forced offline by someone who impersonates the host; QR admission cannot.
- If the host's phone disappears without handing over, the session ends for everyone after 60 s.

## License

BlueCom is released under the [Apache License 2.0](LICENSE).

It bundles Opus and RNNoise (both BSD-3-Clause) and uses other open-source libraries and
Google Play services; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and
[third_party/README.md](third_party/README.md) for details.
