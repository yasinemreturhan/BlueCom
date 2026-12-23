# Testing

## 1. Automated tests (status 2026-11-03)

| Level | Module | Tests | What it covers | Result |
|---|---|---|---|---|
| JVM unit | `:core:protocol` | 9 | Frame encode/decode, malformed input, AAD, HELLO/PONG payloads | pass |
| JVM unit | `:core:transport` | 16 | ConnectionManager lifecycle, HELLO, RTT, clock offset, auto-accept, sequence bump; StreamLinks handshake/codes/reject over pipes | pass |
| JVM unit | `:core:media` | 13 | AudioPacket codec, jitter buffer (reorder, loss/FEC, late, underrun, burst trimming, index wrap), mixer | pass |
| JVM unit | `:core:security` | 7 | ECDH, HKDF (RFC 5869 vector), AES-GCM tamper detection, ECDSA, replay window, epoch grace | pass |
| JVM unit | `:core:session` | 7 | Advert/QR/message codecs, floor rules, duplicate filter | pass |
| JVM integration | `:core:session` | 16 | Several phones in one JVM (real ConnectionManager + SessionManager + crypto over an in-memory radio): join, floor, priority override, talk limit, PIN/QR/open admission, lock, remove + re-key + ban, mute, tour roles and speak requests, relay tree with audio both ways, reconnection, host gone, close, host transfer, leave, adaptive profile, relay adverts | pass |
| Instrumentation | `:core:audio` | 2 | Real libopus on device: bitrate budget for all profiles, decoded signal level, PLC and FEC | pass (Android 15 emulator, x86_64) |
| Instrumentation | `:app` | 1 | Home screen shows both modes and navigates | pass (Android 15 emulator) |

The in-memory radio (`MemoryNetwork`) lives only in test sources. It follows Nearby semantics
(both sides accept, reliable ordered delivery, local disconnect not reported locally) and can
simulate link loss and out-of-range pairs. It is never shipped as a "simulated" transport.

Run everything: `./gradlew test` and, with a device or emulator attached, `./gradlew connectedDebugAndroidTest`.

## 2. Manual checks done on the emulator (single device)

Android 15 emulator (`google_apis` x86_64), 2026-11-03:

- App launches; Home, Walkie-Talkie lobby, session screen, QR dialog, close confirmation render.
- **Finding:** Nearby discovery failed with `MISSING_PERMISSION_ACCESS_COARSE_LOCATION` on API 35
  although the Nearby setup guide limits location to API ≤ 32. Fixed: location is now requested on
  every version (`NearbyPermissions.kt`, manifest).
- Creating a group starts Nearby advertising (log: BLE, Bluetooth Classic and Wi-Fi LAN mediums),
  starts the foreground service and takes audio focus; closing ends the session and stops the service.
- Holding push-to-talk on a single device did not crash. (No second device, so nothing was received.)

A single emulator cannot validate radio range, multi-phone sessions, real microphone/speaker
latency, Bluetooth headsets or battery drain.

## 3. Acceptance tests on physical phones (not run yet)

Preconditions on every phone: airplane mode on, then Bluetooth and Wi-Fi switched back on (no
network joined), no SIM or mobile data off.

### 3.1 Two phones — link (Phase 1)

| # | Step | Expected |
|---|---|---|
| 1 | Both: Nearby devices → grant permissions | Permission card disappears |
| 2 | B: **Be visible**; A: **Search** | B appears on A |
| 3 | A: **Connect** | Same 4-digit code on both |
| 4 | Accept on both | Connected; HELLO in log; Ping shows RTT |

### 3.2 Walkie-Talkie (Phases 2–3)

| # | Step | Expected |
|---|---|---|
| 1 | A: Walkie-Talkie → Create group | Session screen, "Channel is free" |
| 2 | B, C: Walkie-Talkie → join A's group | All three listed |
| 3 | B holds the talk button and speaks | A and C hear B; "B is speaking" everywhere |
| 4 | C presses while B talks | "Someone else is speaking" |
| 5 | A (host) taps "Interrupt (priority)" | A takes over |
| 6 | Lock the screen on C, B talks | C still hears (foreground service) |
| 7 | Connect a Bluetooth headset on B, select it | Audio and mic through the headset |
| 8 | Walk B out of range and back | B shows Reconnecting, then Connected |
| 9 | A removes C | C sees "removed"; A and B keep talking |

### 3.3 Tour Guide (Phase 4)

| # | Step | Expected |
|---|---|---|
| 1 | Guide: Tour Guide → Start tour; show QR | QR dialog |
| 2 | Listeners scan QR | They join without PIN; listener count grows |
| 3 | Guide: Start speaking | All listeners hear; no time limit |
| 4 | Listener: Ask to speak; guide: Allow | Listener can push to talk |
| 5 | Guide: Make host on another phone, then leave | Session continues under the new host |

### 3.4 Relay (Phase 5)

With `maxChildren` reached on the host (default 4), the fifth joiner attaches to a relay. Check
"Connected through relay hops: 1" on that phone and that audio flows both ways.

Record results here:

| Date | Test | Phones (model, Android) | Transport | Result | Discovery (s) | Join (s) | RTT p50/p95 (ms) | Mouth-to-ear (ms) | Loss % | Notes |
|---|---|---|---|---|---|---|---|---|---|---|
| | | | | | | | | | | |

## 4. Distance and environment

For each transport and environment at 10 / 30 / 50 / 100 / 200 m: connects?, discovery time,
RTT p50/p95 (from the Nearby screen), audio loss % (session screen "Measured audio quality").
A distance counts as supported only if it passes repeatedly. Note phone models, cases, body
position, weather and crowd density.

| Transport | Environment | Distance | Connects? | Discovery (s) | RTT p50/p95 | Audio loss % | Notes |
|---|---|---|---|---|---|---|---|
| | open outdoor | 10 m | | | | | |

## 5. Performance metrics

| Metric | Method |
|---|---|
| Mouth-to-ear latency | Click recorded by a third device next to both phones; measure offset |
| Network + buffer delay | Session screen statistics (direct neighbours only; clock offset from PING) |
| Packet loss / late frames | Jitter-buffer counters per sender |
| Battery drain / hour | `dumpsys batterystats --reset`, 1 h session, then read the report |
| CPU / memory | Android Studio profiler, `dumpsys meminfo com.bluecom.app` |
| Max stable participants | Add listeners until loss > 5 % or disconnects occur |

No performance figure goes into the README or UI until it appears in these tables.
