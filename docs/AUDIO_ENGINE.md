# Audio engine

Status: **implemented** (Phase 2); latency not yet measured on phones. The engine lives in `:core:audio`, has no UI
dependencies and talks to the session layer through two interfaces:

```kotlin
interface AudioSource { val frames: Flow<EncodedFrame> ; fun start(); fun stop() }   // mic → Opus
interface AudioSink   { fun submit(frame: ReceivedFrame); fun start(); fun stop() }   // Opus → speaker
```

## 1. Pipeline

```mermaid
flowchart LR
    subgraph Capture
      AR[AudioRecord<br/>VOICE_COMMUNICATION] --> FX[AEC / NS / AGC<br/>platform effects if available]
      FX --> F20[20 ms PCM frames]
      F20 --> ENC[Opus encoder]
    end
    ENC --> PKT[Packetizer<br/>seq + timestamp]
    PKT --> NET[(Session / transport)]
    NET --> JB[Adaptive jitter buffer<br/>per source]
    subgraph Playback
      JB --> DEC[Opus decoder<br/>PLC / FEC on loss]
      DEC --> MIX[Mixer / gain]
      MIX --> AT[AudioTrack<br/>USAGE_VOICE_COMMUNICATION]
    end
```

## 2. Decisions

| Topic | Decision | Reason |
|---|---|---|
| Codec | Opus, VOIP application mode | Designed for speech at low bitrates; built-in PLC and in-band FEC |
| Opus implementation | Bundle libopus via NDK (CMake), JNI wrapper | Identical behaviour on every device. Android's `MediaCodec` Opus **encoder** only exists from API 29 and varies by vendor; kept as a fallback option |
| Frame size | 20 ms | Standard trade-off between latency and overhead |
| Sample rate | Capture always 48 kHz; the profile caps Opus bandwidth (wideband for Low/Balanced, fullband for High) | RNNoise needs 48 kHz; the bandwidth cap keeps each profile's bitrate |
| Capture source | `MediaRecorder.AudioSource.VOICE_COMMUNICATION` | Enables the platform's voice processing path on most devices |
| Effects | `AcousticEchoCanceler` and `AutomaticGainControl` when `isAvailable()`; noise reduction per setting: Off, System (`NoiseSuppressor`), Strong (RNNoise 0.2, default) | Platform effects are vendor-dependent; RNNoise behaves the same everywhere. Only one suppressor runs at a time to avoid artefacts |
| Playback | `AudioTrack` low-latency mode (`PERFORMANCE_MODE_LOW_LATENCY`, API 26+) | Smallest output buffer |
| Audio focus | `AUDIOFOCUS_GAIN_TRANSIENT` while receiving, `MODE_IN_COMMUNICATION` while in a session | Duck other apps; route to earpiece/headset correctly |
| Routing | `AudioManager.setCommunicationDevice` (API 31+), SCO APIs below | Bluetooth headset, wired headset, speaker, earpiece selection |

## 3. Profiles

| Profile | Sample rate | Bitrate | FEC | Packet | Use |
|---|---|---|---|---|---|
| Low bandwidth | 16 kHz | 12 kbit/s | on | 40 ms (2 frames) | Bluetooth links, relays, many listeners |
| Balanced (default) | 16 kHz | 24 kbit/s | on | 20 ms | Walkie-talkie |
| High quality | 48 kHz | 48 kbit/s | on | 20 ms | Tour guide over Wi-Fi mediums |

Adaptive bitrate: receivers report loss and late-frame ratio in `SESSION_CONTROL`; the speaker
steps down a profile when loss persists, and up again after a stable period.

## 4. Jitter buffer

- Per-source queue ordered by `sequence`.
- Target delay adapts between 40 ms and 200 ms from observed inter-arrival jitter.
- Missing frame at playout time → Opus PLC (or FEC from the next packet if present).
- Frames older than the playout point are dropped (no retransmission; latency beats completeness).
- Nearby delivers reliably and in order, so a loss shows up as a *burst of late frames*, not a gap.
  On reliable transports the buffer discards the backlog after a stall to resynchronise instead
  of playing stale audio.

## 5. Latency budget (targets, to be measured)

| Stage | Target |
|---|---|
| Capture buffer | 10–20 ms |
| Frame accumulation | 20 ms |
| Encode | < 2 ms |
| Network (one hop) | measured |
| Jitter buffer | 40–200 ms adaptive |
| Decode + output buffer | 10–30 ms |
| **Mouth-to-ear target** | **< 250 ms one hop** — only claimed once measured |

Measurement method: loopback with a reference tone/click recorded on a third device, plus
in-app timestamps (capture time vs. playout time on a shared monotonic reference via PING offset).

## 6. Interruptions

- Phone call / other app takes focus → stop playback and transmission, release floor.
- Bluetooth headset disconnects → fall back to the previous route, notify the user.
- Wired headset unplugged (`ACTION_AUDIO_BECOMING_NOISY`) → pause playback to avoid blasting the
  speaker.
- Microphone permission revoked → stop transmitting, show reason.
- Background → continues only inside the foreground service with `microphone` type (Phase 3).

## 7. Storage

Audio is processed in memory only. Nothing is written to disk unless a future, explicit,
user-enabled recording feature is added.
