# Mesh and relay

Status: **implemented** in `SessionManager` (Phase 5) and covered by multi-node JVM tests; not yet measured on phones. The frame header carries everything the relay
needs (`sourceId`, `sequence`, `hopLimit`, `hopCount`).

## 1. Goal

Extend coverage beyond one radio hop: `A → B → C`, where B receives A's audio and forwards it to C.
Relaying increases latency and battery use on B; it is a trade-off, not a free range multiplier.

## 2. Forwarding rules

On every received frame, a node:

1. **Decodes** the header; drops on error.
2. **Dedup:** looks up `(sourceId, sequence)` in a bounded cache (4096 entries, 10 s TTL;
   `DuplicateFilter`). Seen → drop. This alone prevents loops: a frame is forwarded at most once per node.
3. **Lateness:** relays forward regardless of age; each receiver's jitter buffer drops audio that
   arrives after its playout slot. Late audio is useless, so there is no retransmission.
4. **Delivers locally** if the node is a member of `sessionId`.
5. **Forwards** if the node is a relay and `hopLimit > 0`: decrements `hopLimit`, increments
   `hopCount` and sends to its other links **except the one it came from**. Relays first decrypt and verify the frame (they are members), so forged traffic dies at the first hop.
   Payload and authenticated header fields are untouched, so the AEAD tag stays valid.

```mermaid
flowchart TD
    R[Frame received on link L] --> D{Decodes?}
    D -- no --> X1[Drop]
    D -- yes --> S{Seen source,seq?}
    S -- yes --> X2[Drop duplicate]
    S -- no --> E{Decrypts and verifies?}
    E -- no --> X3[Drop]
    E -- yes --> M[Remember source,seq]
    M --> P[Deliver locally if member]
    M --> H{Relay and hopLimit > 0?}
    H -- no --> Z[Done]
    H -- yes --> F[hopLimit-1, hopCount+1<br/>send on all links except L]
```

## 3. Topologies

- **Both modes use the same tree.** Joiners attach to the host while it has free slots
  (`maxChildren` = 4); after that they attach to a member that re-advertises the session. Relays
  advertise their depth (max 3), free slots and battery bucket; joiners pick the shallowest, then the
  best-charged. Session frames use `hopLimit` 8, enough for leaf → host → leaf across a depth-3 tree.
  Flooding with duplicate suppression also tolerates accidental cycles.
- Audio from any speaker floods the whole tree (a promoted listener in a tour, any member in a
  walkie-talkie group); control messages addressed to the host travel the same way.
- **Wi-Fi Direct sessions are single-hop:** a phone can only belong to one P2P group, so relaying
  is switched off on that transport.

## 4. Relay selection (implemented)

- A member advertises the session only while ACTIVE, the user allows relaying, its depth is below
  3, it has free child slots, and its battery is at least 30 % or charging (`BatteryManager`).
- Advert score = `depth × 10 − batteryBucket × 2 − (3 if host)`; the joiner takes the lowest.
- A member whose parent link drops re-joins with its rejoin token, choosing only nodes **shallower**
  than itself so it can never attach to its own descendant. It gives up after 60 s.
- Link RTT is measured and shown, but not yet part of the score (no field data to tune it).

## 5. Limitations (stated up front)

- Each hop adds transport latency plus forwarding time; deep chains become unusable for
  conversation. Target ≤3 hops.
- A relay transmits for every child: battery drain grows with fan-out.
- Bluetooth-based hops have limited capacity, especially with headsets connected.
- Relays must stay powered and within range of both neighbours; walking groups reshape the tree
  constantly.
- **No coverage distance is promised.** Multi-hop range is whatever the measured per-hop range
  multiplied by a well-placed chain turns out to be in [TESTING.md](TESTING.md).
