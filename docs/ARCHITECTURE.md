# Architecture

## 1. Goals that drive the structure

- Offline only: no server, no account, nothing leaves the local radio link.
- Transport, audio, session logic and UI are independent and separately testable.
- Pure-Kotlin core (protocol, session, floor control, relay, crypto framing) runs on the JVM so it
  can be unit-tested without a device.
- Every Android-specific piece (radios, audio hardware, services) sits behind an interface.

## 2. Layers

```mermaid
flowchart TB
    subgraph UI["UI (app, Jetpack Compose)"]
        Home[Home]
        Nearby[Nearby devices]
        Walkie[Walkie-Talkie]
        Tour[Tour Guide + QR]
        Settings[Settings / device info]
    end
    subgraph Domain["Session layer (pure Kotlin)"]
        Session[SessionManager]
        Floor[FloorController]
        Relay[Forwarding + DuplicateFilter]
        Crypto[EpochCipher, ECDH, ECDSA]
    end
    subgraph Link["Link layer (pure Kotlin)"]
        CM[ConnectionManager]
        Proto[Protocol: Frame / FrameCodec]
    end
    subgraph Transports["Transports (Android)"]
        NearbyT[NearbyTransport]
        WFD[WifiDirectTransport]
        BT[BleTransport]
    end
    subgraph Audio["Audio engine (Android)"]
        Capture[AudioRecord capture]
        Opus[Opus encode/decode]
        Jitter[Jitter buffer]
        Play[AudioTrack playback]
    end
    UI --> Domain
    UI --> CM
    Domain --> CM
    Domain <--> Audio
    CM --> Proto
    CM --> Transports
```

## 3. Modules (Gradle)

| Module | Type | Contents | Status |
|---|---|---|---|
| `:core:protocol` | Kotlin/JVM | Frame format, codec, HELLO/PONG payloads | ✅ |
| `:core:transport` | Kotlin/JVM | `Transport`, `ConnectionManager`, `StreamLinks` (socket link handshake), `SwitchableTransport` | ✅ |
| `:core:security` | Kotlin/JVM | P-256 ECDH/ECDSA, HKDF, AES-GCM, `EpochCipher`, `ReplayWindow` | ✅ |
| `:core:media` | Kotlin/JVM | `AudioProfile`, `AudioPacket`, `JitterBuffer`, `PcmMixer` | ✅ |
| `:core:session` | Kotlin/JVM | `SessionManager` (join, roster, roles, floor, re-key, host transfer, relay forwarding, reconnection), `FloorController`, adverts, QR invites | ✅ |
| `:core:audio` | Android library | libopus (NDK) + JNI, `AudioCapture`, `AudioPlayback`, `AudioRouter`, `AudioEngine` | ✅ |
| `:transport:nearby` | Android library | `NearbyTransport` (Google Nearby Connections, `P2P_CLUSTER`) | ✅ |
| `:transport:wifidirect` | Android library | `WifiDirectTransport` (DNS-SD + Group Owner TCP) | ✅ (not device-tested) |
| `:transport:ble` | Android library | `BleTransport` (BLE 5 extended advertising + L2CAP CoC) | ✅ (not device-tested) |
| `:app` | Android app | Compose UI, Hilt, `SessionController`, `SessionService`, Room, DataStore, CameraX/ZXing QR | ✅ |

Relay logic lives in `:core:session` rather than a separate module: forwarding needs the session key
to verify frames before passing them on.

## 4. Folder structure

```
BlueCom/
├── app/                                  Android application
│   └── src/main/java/com/bluecom/app/
│       ├── BlueComApplication.kt         @HiltAndroidApp
│       ├── MainActivity.kt
│       ├── di/AppModule.kt               Transport + ConnectionManager wiring
│       ├── data/UserPreferencesRepository.kt   node id + display name (DataStore)
│       ├── platform/                     DeviceCapabilities, NearbyPermissions
│       └── ui/                           theme, nav host, home, nearby, settings
├── core/
│   ├── protocol/                         Frame, FrameType, FrameCodec, payloads (+ tests)
│   └── transport/                        Transport, ConnectionManager, state (+ tests)
├── transport/
│   └── nearby/                           NearbyTransport
├── docs/                                 Architecture, protocol, security, testing, roadmap
└── gradle/libs.versions.toml             Single source of dependency versions
```

## 5. Connection abstraction

`Transport` (`core/transport/.../Transport.kt`) is deliberately small: discovery, link setup and
byte delivery. It knows nothing about sessions, audio or encryption.

```kotlin
interface Transport {
    val kind: TransportKind
    val events: Flow<TransportEvent>          // PeerFound/Lost, ConnectionInitiated, Connected,
                                              // ConnectionFailed, Disconnected, PayloadReceived
    fun capabilities(): TransportCapabilities // available?, max payload, datagram support, topologies
    suspend fun startAdvertising(localName: String): Result<Unit>
    suspend fun startDiscovery(): Result<Unit>
    suspend fun requestConnection(peer: PeerId, localName: String): Result<Unit>
    suspend fun acceptConnection(peer: PeerId): Result<Unit>
    suspend fun rejectConnection(peer: PeerId): Result<Unit>
    suspend fun disconnect(peer: PeerId)
    suspend fun send(peer: PeerId, bytes: ByteArray): Result<Unit>
    suspend fun stopAll()
    // + stopAdvertising / stopDiscovery
}
```

Design notes:

- `PeerId` is transport-scoped and may change after a reconnect. The stable identity is the
  64-bit **node id** exchanged in `HELLO`.
- `TransportCapabilities.supportsUnreliableDelivery` tells the audio layer whether late packets can
  simply be dropped by the network (UDP) or will arrive late in order (Nearby). The jitter buffer
  adapts its policy accordingly.
- `ConnectionManager` owns link state as a single `StateFlow<ConnectionState>`, performs the
  `HELLO` handshake, answers `PING` and measures RTT from `PONG`. RTT and ping loss are the only
  link-quality figures BlueCom shows, because they are measured, not guessed.
- Transport selection (Phase 5) happens **before** a session starts. A running session never
  switches transport silently.

## 6. Packet protocol (v1)

Every message on every transport is one **frame**: a fixed 32-byte big-endian header plus payload.

```
 0       1       2       3       4       5       6               8
+-------+-------+-------+-------+-------+-------+---------------+
| magic |version| type  | flags |hopLim |hopCnt | payloadLength |
| 0xBC  |  1    |       |       |  (m)  |  (m)  |    uint16     |
+-------+-------+-------+-------+-------+-------+---------------+
|                       sessionId (uint64)                      |  8
+---------------------------------------------------------------+
|                       sourceId  (uint64)                      | 16
+-------------------------------+-------------------------------+
|        sequence (uint32)      |     timestampMs (uint32)      | 24
+-------------------------------+-------------------------------+
|                    payload (0..4096 bytes)                    | 32
+---------------------------------------------------------------+
(m) = mutable in transit, excluded from authentication
```

| Field | Purpose |
|---|---|
| `magic`, `version` | Reject foreign/old traffic early. |
| `type` | `HELLO`, `PING`, `PONG`, `BYE`, `AUDIO`, `FLOOR_*`, `SESSION_CONTROL`, `KEY_EXCHANGE` (see `FrameType.kt`; values are stable). |
| `flags` | `ENCRYPTED` (bit 0), `PRIORITY` (reserved). Flags are authenticated, so relays never change them; a relayed frame is recognisable by `hopCount > 0`. |
| `hopLimit` | Remaining hops; a relay decrements and drops at 0. Loop/flood bound. |
| `hopCount` | Hops taken so far; used for latency accounting and relay choice. |
| `sessionId` | Random 64-bit id of the session; `0` for link-level frames before a session exists. |
| `sourceId` | Node id of the **original** sender (unchanged by relays). |
| `sequence` | Per-source counter. With `sourceId` it uniquely names a frame (dedup, replay window, AEAD nonce). |
| `timestampMs` | Sender's monotonic clock, truncated. Used for RTT echo and for packet age/expiry measured relative to the first frame seen from that source (clocks are not synchronised). |

**Forwarding history.** Instead of carrying a growing path list in every audio packet (costly at
50 packets/s), loop prevention uses `(sourceId, sequence)` duplicate suppression at every node,
plus `hopLimit`. The previous hop is known from the link the frame arrived on. See
[MESH_AND_RELAY.md](MESH_AND_RELAY.md).

**Overhead.** One 20 ms Opus frame at 24 kbit/s is ~60 bytes; with the 32-byte header and a
16-byte AEAD tag that is ~108 bytes per frame, ≈43 kbit/s on the wire. Packing two 20 ms frames
per packet (40 ms) roughly halves header overhead at the cost of 20 ms extra latency; this is a
profile setting to evaluate in Phase 2.

### Link handshake (Phase 1, implemented)

```mermaid
sequenceDiagram
    participant A as Phone A (discovering)
    participant B as Phone B (advertising)
    B->>B: startAdvertising(name)
    A->>A: startDiscovery()
    B-->>A: PeerFound(B)
    A->>B: requestConnection
    Note over A,B: Nearby key exchange; both show the same auth code
    A->>A: user accepts (codes match)
    B->>B: user accepts (codes match)
    A-->>B: Connected
    A->>B: HELLO(nodeId, displayName)
    B->>A: HELLO(nodeId, displayName)
    A->>B: PING(seq, t0)
    B->>A: PONG(seq, t0)
    A->>A: RTT = now - t0
```

### Audio packet flow (Phase 2+)

```mermaid
flowchart LR
    Mic[AudioRecord 16/48 kHz] --> Frm[20 ms frames]
    Frm --> Enc[Opus encode]
    Enc --> Seal[AEAD seal<br/>nonce = source,seq]
    Seal --> Hdr[Frame header]
    Hdr --> Tx[Transport.send]
    Tx -. radio .-> Rx[Transport event]
    Rx --> Dup[Dedup + replay check]
    Dup --> Open[AEAD open]
    Open --> JB[Jitter buffer]
    JB --> Dec[Opus decode / PLC]
    Dec --> Spk[AudioTrack]
    Dup -. relay node .-> Fwd[Forward with hopLimit-1]
```

## 7. Dependency injection and lifecycles

- Hilt `SingletonComponent` owns `Transport` and `ConnectionManager`, so links survive screen
  changes. A foreground service will own them in Phase 3 so links also survive backgrounding.
- An application-scoped `CoroutineScope(SupervisorJob() + Dispatchers.Default)` collects
  transport events.
- ViewModels only translate UI intents into `ConnectionManager` calls and expose its `StateFlow`.

## 8. Identity and privacy

- Node id: random 64-bit value from `SecureRandom`, generated on first launch, stored in DataStore,
  excluded from backups so it is never cloned to another phone.
- Display name: user-chosen, default `BlueCom-XXXX`. No phone number, account or location is
  collected. Audio is never stored by default.

## 9. Known platform limitations (summary)

See [NETWORK_TRANSPORTS.md](NETWORK_TRANSPORTS.md#3-android-os-constraints-that-shape-the-design) for detail.

- Nearby Connections requires Google Play services.
- Nearby has no datagram mode, so audio sees head-of-line blocking on loss.
- Auracast broadcast cannot be started by third-party apps.
- Wi-Fi Aware and LE Audio are present only on some devices.
- OEM battery managers may stop background radios; a foreground service is required.
