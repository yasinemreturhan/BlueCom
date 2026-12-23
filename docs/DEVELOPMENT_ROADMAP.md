# Development roadmap

Every phase below is **implemented and builds cleanly with all automated tests passing**. What is
still missing everywhere is **verification on physical phones**: no two-phone, multi-phone, distance,
latency or battery test has been run yet. See [TESTING.md](TESTING.md) for the exact status.

## Phase 1 — Foundation ✅ (device test pending)

- [x] Feasibility analysis, transport comparison, architecture, protocol, security model
- [x] Multi-module Gradle project (AGP 9.5, Kotlin 2.4, compileSdk 37, targetSdk 36, minSdk 26)
- [x] Frame codec, `Transport` interface, `ConnectionManager` (HELLO, PING/PONG RTT + clock offset)
- [x] `NearbyTransport`; runtime permissions; capability report; Material 3 UI, EN/TR
- [ ] Two-phone discovery/connection test

## Phase 2 — Audio engine ✅ (device test pending)

- [x] `:core:audio` with libopus 1.5.2 built from source via NDK/CMake, JNI wrapper
- [x] AudioRecord capture (VOICE_COMMUNICATION) with AEC/NS/AGC when available
- [x] AudioTrack low-latency playback at 48 kHz, per-sender decode and mixing
- [x] Packetizer (`AudioPacket`), adaptive jitter buffer with PLC/FEC and backlog trimming
- [x] Audio focus, communication-device routing (speaker/earpiece/wired/Bluetooth/USB), headset unplug
- [x] Opus verified on an Android 15 emulator (bitrate budget, decode, PLC, FEC)
- [ ] Mouth-to-ear latency and loss measured between two phones

## Phase 3 — Walkie-Talkie ✅ (device test pending)

- [x] `:core:session`: create/join, roster, roles (host/admin/speaker/listener)
- [x] Host-arbitrated floor control: request/grant/release/deny, 60 s talk limit, admin priority override
- [x] `:core:security`: P-256 ECDH join handshake, AES-256-GCM session key, ECDSA-signed host messages, replay window
- [x] PIN and open admission, re-key on removal, voluntary leave
- [x] Push-to-talk UI (hold, or tap-to-toggle with TalkBack), current speaker, mic level, participant list
- [x] Foreground service (`connectedDevice` + `microphone`), notification with Leave action
- [x] Reconnection with rejoin token after link loss
- [x] Recent sessions (Room), audio/transport/relay settings (DataStore)
- [ ] Multi-phone test, Bluetooth headset test, screen-locked/background test

## Phase 4 — Tour Guide ✅ (device test pending)

- [x] Host/listener roles; guide broadcast toggle (no talk limit for the guide)
- [x] QR invite (on-device generation with ZXing; CameraX scanning, decoded on device)
- [x] Request to speak, promote to speaker, mute, remove (+ re-key), lock, transfer host, close
- [x] Listener volume, mute and output selection
- [ ] 10 and 20 listener tests

## Phase 5 — Relay, mesh, more transports ✅ (device test pending)

- [x] Duplicate suppression, hop limit, forwarding of authenticated-but-opaque frames
- [x] Relay tree: members re-advertise the session with depth/free slots/battery; joiners pick the best entry
- [x] Battery-aware relaying (off below 30 % unless charging; user opt-out)
- [x] Re-parenting on link loss, only to shallower nodes (no loops)
- [x] `WifiDirectTransport` (DNS-SD discovery, Group Owner TCP sockets) — single hop only
- [x] `BleTransport` (BLE 5 extended advertising + L2CAP CoC, Android 10+)
- [x] Transport selection before a session (`SwitchableTransport`); QR carries the host's transport
- [ ] 50-listener test, multi-hop latency, Wi-Fi Direct and BLE on real hardware

## Phase 6 — Optimisation and MVP (partly)

- [x] Adaptive bitrate: host steps the session profile down at >8 % reported loss, up below 2 %
- [x] Release build with R8 and resource shrinking
- [ ] Latency/battery optimisation from measurements (needs devices)
- [ ] Multi-manufacturer, distance and environment test pass
- [ ] Accessibility audit with TalkBack on device
- [ ] Signed release build

## Not implemented (by design or out of reach)

- **Auracast broadcast from the app** — Android exposes no public API for apps to start one.
- **Wi-Fi Aware transport** — capability is reported; transport not written.
- **Bluetooth Classic RFCOMM transport** — superseded by the BLE L2CAP transport; discovery over
  Classic would require changing the user's Bluetooth name.
- **PAKE for PIN admission** — see [SECURITY.md](SECURITY.md#3-joining) for the resulting limit.
- **Automatic host migration** when the host phone dies without transferring — the session ends
  for members after the reconnect timeout.

## Open questions / TODO

- [ ] Measure Nearby `P2P_CLUSTER` bandwidth with 4 children per relay on mid-range phones; tune `maxChildren`.
- [ ] Measure Wi-Fi Direct group client limit on target phones.
- [ ] Decide whether targetSdk moves to 37 after reviewing its behaviour changes.
- [ ] Consider a PAKE (CPace) once a maintained JVM/Android implementation is chosen.
