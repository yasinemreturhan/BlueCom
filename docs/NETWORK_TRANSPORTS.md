# Network transports: feasibility and comparison

This document answers "what can actually carry voice between Android phones with no SIM, no
Wi-Fi access point and no internet?" It separates four concerns that are often blurred:

| Concern | Question |
|---|---|
| **Discovery** | How does a phone learn that another BlueCom phone is nearby? |
| **Link establishment** | How is a bidirectional channel set up, and who must approve it? |
| **Audio transport** | Can the channel carry ~16–40 kbit/s of voice with low, stable latency? |
| **Group distribution** | How does one stream reach many listeners? |

> **No range figures in this document are promises.** Radio range depends on the phone's antenna,
> transmit power, body blocking, walls, interference and OS power management. Every distance claim
> in BlueCom must come from the measured results in [TESTING.md](TESTING.md).

## 1. Candidates

### Bluetooth Classic (BR/EDR, RFCOMM)

- **Discovery:** inquiry scan, slow (≈10 s) and requires the other phone to be *discoverable*,
  which Android limits to a user-approved window (default 120 s, max 300 s via
  `ACTION_REQUEST_DISCOVERABLE`). Poor UX for groups.
- **Link:** `listenUsingInsecureRfcommWithServiceRecord` allows a link without pairing, but some
  OEM stacks still show pairing prompts. Each link is an L2CAP/RFCOMM socket.
- **Audio:** stream sockets with ample bandwidth for Opus. Latency is usually acceptable but
  Bluetooth retransmissions add jitter.
- **Group:** a Bluetooth piconet has at most 7 active peripherals per central; real phones are often
  unstable well before that, especially while also driving a Bluetooth headset (which shares the
  same radio and airtime).
- **Verdict:** usable fallback for 1:1 or very small groups, not a group-broadcast backbone.

### Bluetooth Low Energy (BLE)

- **Discovery:** excellent. Low-power advertising and scanning; this is what Nearby Connections
  and most proximity apps use for discovery.
- **Link:** GATT is low throughput and high overhead. **L2CAP connection-oriented channels**
  (`BluetoothDevice.createInsecureL2capChannel`, API 29+) give a socket-like stream with much
  better throughput.
- **Audio:** feasible for one low-bitrate Opus stream per link over L2CAP CoC; jitter depends on
  connection interval negotiation, which the app cannot fully control.
- **Group:** controller limits on concurrent connections vary by chipset; must be measured.
- **Verdict:** best *discovery* primitive; acceptable 1:1 low-bitrate *audio* fallback.

### Wi-Fi Direct (Wi-Fi P2P)

- **Discovery:** `WifiP2pManager.discoverPeers/discoverServices`. Slower and less reliable than BLE;
  service discovery behaviour differs a lot between OEMs.
- **Link:** forms a P2P group; one phone becomes Group Owner (GO) with an IP subnet
  (typically `192.168.49.x`). On many devices the **first** connection shows a system
  invitation dialog that the user must accept. The app cannot suppress it.
- **Audio:** high bandwidth, low latency over UDP/TCP sockets inside the group. Unreliable UDP is
  possible, which is ideal for real-time audio.
- **Group:** one GO, several clients. The client limit is set by the chipset/driver and is not
  exposed by the API; must be measured. Concurrent use with a normal Wi-Fi connection depends on
  the chipset (STA+P2P concurrency).
- **Verdict:** best raw-socket transport for small-to-medium groups on devices without Google Play
  services, at the cost of rougher setup UX.

### Wi-Fi Aware (NAN)

- **Discovery + link:** publish/subscribe discovery and per-peer data paths (NDP) without an
  access point. Excellent design for this use case.
- **Support:** requires `FEATURE_WIFI_AWARE` (API 26+), present mainly on recent flagship/mid-range
  phones. The number of concurrent data paths is hardware-limited and often small.
- **Verdict:** optional high-quality transport when *both* phones support it. Never a requirement.

### Google Nearby Connections

- A Play-services library that **combines** the above: BLE/Bluetooth for discovery, and Bluetooth,
  BLE, Wi-Fi hotspot or Wi-Fi LAN for data, upgrading bandwidth transparently after connecting.
- **Works fully offline** (no internet or account), but **requires Google Play services** on the
  device. Unavailable on Huawei/HMS devices, de-Googled ROMs, and some regional builds.
- **Strategies:**
  - `P2P_CLUSTER`: M-to-N, any device may connect to any other; lower bandwidth mediums.
  - `P2P_STAR`: 1-to-N hub and spokes; allows Wi-Fi hotspot upgrade for higher bandwidth.
  - `P2P_POINT_TO_POINT`: 1-to-1, highest bandwidth.
- **Link:** both sides must accept; Nearby exposes a short **authentication code** derived from its
  key exchange so users can compare it. Payloads are encrypted by Nearby on the link.
- **Audio:** `BYTES` payloads (max `ConnectionsClient.MAX_BYTES_DATA_SIZE`, 32 KiB) are delivered
  **reliably and in order**. There is no datagram mode, so a lost packet delays the ones behind it
  (head-of-line blocking). The jitter buffer must tolerate this; see [AUDIO_ENGINE.md](AUDIO_ENGINE.md).
- **Group:** the number of simultaneous connections per device is bounded by the underlying
  medium (Bluetooth limits apply in `P2P_CLUSTER`; hotspot client limits in `P2P_STAR`).
- **Verdict:** best first transport: least setup friction, broadest coverage among phones with
  Play services, OS-level medium selection. Chosen for Phase 1.

### Bluetooth LE Audio / Auracast

- Auracast is LE Audio **broadcast**: one source, unlimited receivers, standardized LC3 codec.
- **Critical limitation:** Android's broadcast *source* APIs (`BluetoothLeBroadcast`) are
  **system APIs**. A normal Play-Store app **cannot** start an Auracast broadcast. Android 13+
  exposes only public *capability queries*: `BluetoothAdapter.isLeAudioSupported()`,
  `isLeAudioBroadcastSourceSupported()`, `isLeAudioBroadcastAssistantSupported()`.
- Some phones ship a **system-level "audio sharing"** feature that broadcasts the phone's audio
  output to LE Audio earbuds. BlueCom cannot start it, but a guide could enable it manually so
  that BlueCom's playback reaches LE Audio earbuds or hearing aids.
- Receivers are **LE Audio earbuds/hearing aids/speakers**, not other phones running BlueCom.
- **Verdict:** not an in-app transport. Documented as an optional, hardware-dependent extension
  for Tour Guide listeners who own LE Audio receivers. BlueCom reports the capability honestly in
  *Settings → This phone*.

## 2. Comparison

All numbers are **orders of magnitude for planning**, not measurements. "Measure" means the value is
device-specific and must be filled in from [TESTING.md](TESTING.md).

| | Bluetooth Classic | BLE (L2CAP CoC) | Wi-Fi Direct | Wi-Fi Aware | Nearby Connections | LE Audio / Auracast |
|---|---|---|---|---|---|---|
| App can use it | Yes | Yes (API 29+ for CoC) | Yes | Yes, if hardware supports | Yes, if Play services | **No** (source is system API) |
| Discovery quality | Poor | Excellent | Fair | Good | Excellent | n/a |
| User prompts | Discoverability window; sometimes pairing | None beyond permissions | GO invitation dialog on many devices | None beyond permissions | In-app accept on both sides | System UI |
| Bandwidth for Opus voice | Ample | Enough for 1–2 streams | Ample | Ample | Ample after upgrade | Built-in (LC3) |
| Datagram (unreliable) mode | No | No | Yes (UDP) | Yes (UDP) | No | n/a |
| Concurrent peers per phone | ≤7 by spec, fewer in practice | Measure | Measure (driver-limited) | Measure (often small) | Bounded by medium | Unlimited receivers |
| Device coverage | Almost all | Almost all | Most | Minority | Phones with Play services | Few recent phones + LE Audio receivers |
| Battery | Moderate | Low | High | Moderate | Varies with medium | Low (receiver side) |

## 3. Android OS constraints that shape the design

- **Runtime permissions:** Android 12+ needs `BLUETOOTH_SCAN/ADVERTISE/CONNECT`; Android 13+ needs
  `NEARBY_WIFI_DEVICES`. **Measured:** on an Android 15 emulator Nearby discovery failed with
  `MISSING_PERMISSION_ACCESS_COARSE_LOCATION` even though the Nearby guide limits location to
  API ≤ 32, so BlueCom requests location on every version. Location services may also need to be on.
  See `NearbyPermissions.kt`.
- **Background limits:** scanning and microphone capture in the background need a foreground
  service with the correct type (`connectedDevice`, `microphone`) and a visible notification
  (Phase 3). Since Android 11, microphone access from a foreground service started in the
  background is blocked; since Android 14, every foreground service must declare its type.
- **OEM power management:** aggressive battery savers on some brands stop Bluetooth scanning or
  kill services. Mitigation: foreground service, battery-optimisation guidance, reconnection.
- **Shared radio:** Bluetooth headsets share airtime with Bluetooth data links. Expect lower
  capacity and higher jitter when a Bluetooth headset is in use; Wi-Fi mediums avoid this.
- **No raw RSSI from Nearby:** Nearby does not expose signal strength. BlueCom reports *measured*
  round-trip time and loss instead and never fabricates signal bars or distances.

## 4. Decision

```mermaid
flowchart TD
    A[Start session] --> B{Google Play services<br/>on all phones?}
    B -- yes --> C[Nearby Connections]
    C --> C2[P2P_CLUSTER, both modes:<br/>host + relay tree]
    B -- no --> D{Wi-Fi Direct<br/>supported?}
    D -- yes --> E[Wi-Fi Direct group, TCP, single hop]
    D -- no --> F[BLE 5 extended adverts + L2CAP CoC<br/>Android 10+, small groups]
    G[Wi-Fi Aware] -. not implemented .-> H[future option]
```

1. **Implemented:** Nearby Connections (`P2P_CLUSTER` for both modes, because `P2P_STAR` does not let a
   spoke also act as a hub, which the relay tree needs; the cost is losing the Wi-Fi hotspot
   bandwidth upgrade that only STAR offers).
2. **Implemented:** Wi-Fi Direct (DNS-SD discovery, Group Owner TCP sockets). A phone can only be in
   one group, so relaying is off on this transport. The first connection may show a system dialog.
3. **Implemented:** BLE (extended advertising carries the L2CAP PSM and session advert; L2CAP CoC
   streams). Needs Android 10+ and a BLE 5 controller. **Not implemented:** Bluetooth Classic RFCOMM
   (discovery would require renaming the user's Bluetooth device) and Wi-Fi Aware.
4. **Automatic** picks Nearby, then Wi-Fi Direct, then BLE, by availability on this phone. QR
   invites carry the host's transport so joiners switch to it.
5. A session is pinned to one transport for its lifetime. The app does **not** silently switch
   transports mid-session; a change means an explicit, visible re-join.

## 5. Tour Guide at 10 / 20 / 50 / 100 listeners

| Architecture | Practical size | Latency | Bandwidth at host | Battery (host) | Hardware needs | Reliability notes |
|---|---|---|---|---|---|---|
| Direct one-to-many (Nearby STAR) | Small; bounded by hotspot client limit — measure | Lowest (1 hop) | N × stream | High | Play services | Host is single point of failure |
| Wi-Fi Direct group | Small–medium; driver-limited — measure | Low | N × stream (unicast) or 1 × (broadcast UDP, not guaranteed) | High | Wi-Fi Direct | Group invitation UX; OEM variance |
| Nearby CLUSTER mesh | Small | Grows per hop | Spread across nodes | Moderate | Play services | Bluetooth-bound, limited capacity |
| LE Audio / Auracast | Unlimited receivers | Low | 1 × stream | Low | Host phone with system audio sharing + LE Audio receivers | Outside app control |
| **Relay tree (chosen)** | 50+ plausible; must be measured | +1 hop each level | Each node forwards to k children | Spread; battery-aware relay choice | Same as base transport | Relays can drop; children must re-parent |
| Hybrid (tree + optional Auracast) | Largest | Mixed | Mixed | Mixed | Mixed | Most complex |

**Recommendation:** the host serves a first ring of listeners directly; selected listeners with good
battery and link quality become relays that each serve a small number of further listeners
(fan-out k ≈ 3–5, to be tuned by measurement). Hop limit keeps the tree shallow (≤3 levels in
practice) so latency stays bounded. 100 listeners is a target to test, not a promise.
