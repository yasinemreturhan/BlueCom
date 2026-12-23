# Security model

Implemented in `:core:security` (primitives) and `SessionManager` (protocol). All primitives come
from the platform JCA so they behave the same on Android API 26+ and the JVM test suite.

## 1. Threats considered

| Threat | Example | Mitigation |
|---|---|---|
| Eavesdropping | A stranger runs BlueCom nearby and listens | All session frames AES-256-GCM encrypted with the session key; key given only to admitted members |
| Unauthorized join | Someone connects to a private group | Admission proof bound to the key exchange (QR secret, PIN, or rejoin token); lock; ban list |
| Man-in-the-middle at link setup | Attacker relays between two phones | Nearby / StreamLinks show a 4-digit code derived from the link key exchange; QR admission proves knowledge of the host's secret |
| Replay | Captured audio re-sent later | Duplicate filter plus per-sender 64-frame sliding replay window, checked after decryption |
| Tampering by a relay | A relay alters audio or headers | AEAD with the immutable 32-byte header as associated data; relays may only change hop fields |
| Member impersonating the host | Forged "removed"/roster/floor grants | Roster, floor grants, close and host change are ECDSA-signed by the host key |
| Removed member keeps listening | Kicked user still has the key | Re-key: new session key sent to each remaining member under their pairwise key; banned id rejected on rejoin |
| Restart replay window confusion | A rejoining phone reuses sequence numbers | Random per-process starting sequence and a `minSequence` floor in the welcome message |

Out of scope: a compromised phone, radio jamming, traffic analysis (who talks when, sizes).

## 2. Keys and algorithms

| Item | Algorithm | Lifetime |
|---|---|---|
| Join key exchange | ECDH P-256 (ephemeral both sides) | Per join |
| Key derivation | HKDF-SHA256 | — |
| Pairwise member key | HKDF(ECDH ‖ admission key, salt = transcript) | Per membership; used for welcome, re-key, handover |
| Session key | 256-bit random, AES-256-GCM, 96-bit random nonce | Per epoch; previous epoch accepted for 5 s after a re-key |
| Host signing key | ECDSA P-256 / SHA-256 | Per session (new key on host transfer) |
| Link codes | SHA-256 of the link ECDH secret, 4 digits | Per link (socket transports; Nearby computes its own) |

**Why P-256 and not X25519:** Android exposes X25519 only from API 33; minSdk is 26.
**Why random nonces:** sequence numbers restart when the app restarts while the session key may
survive (rejoin), so `source‖sequence` nonces could repeat. Random 96-bit nonces are safe for far
more frames than a session produces (NIST limit 2³² messages per key).

## 3. Joining

```mermaid
sequenceDiagram
    participant J as Joiner
    participant H as Host
    J->>H: JOIN_REQUEST(ephJ, nonceJ, credential type, name)
    H->>J: JOIN_CHALLENGE(ephH, nonceH)
    Note over J,H: T = SHA256(session, ids, ephJ, ephH, nonces)<br/>shared = ECDH, adm = HKDF(credential)
    J->>H: JOIN_PROOF(HMAC(adm, "joiner" ‖ T))
    H->>J: JOIN_ACCEPT(AES-GCM_memberKey(welcome), aad = T)
    Note over J: memberKey = HKDF(shared ‖ adm, T).<br/>Only a host that knows adm can produce a welcome that opens.
    H-->>J: signed ROSTER (includes J)
```

Admission keys (`adm`):

| Credential | Source | Strength |
|---|---|---|
| QR secret | 128-bit random secret in the QR code | Strong; also authenticates the host to the joiner |
| PIN | 4–8 digits | **Weak against an active attacker:** someone who impersonates the host to a joiner receives an HMAC over the transcript and can brute-force the PIN offline. A passive listener learns nothing. Use QR for anything sensitive. A PAKE (CPace) would remove this; not implemented yet. |
| Open | Constant | Anyone in range may join (host can lock, remove and ban) |
| Rejoin token | 128-bit random token issued in the welcome | Strong; allows reconnection even when locked |

Joins are rejected when the session is locked (except rejoins), the node is banned, the session is
full, or a PIN is required but not supplied. The welcome carries the session key, the host signing
key, a rejoin token, the joiner's role, a `minSequence` floor and the roster version to accept.

## 4. Frame protection

- Every session frame except `KEY_EXCHANGE` carries `FLAG_ENCRYPTED` and a payload of
  `epoch (u32) ‖ nonce ‖ ciphertext ‖ tag`. `KEY_EXCHANGE` frames are plaintext at the frame level;
  their secret parts (welcome, re-key, handover) are sealed individually with the member key.
- **Associated data:** the 32-byte header with `hopLimit` and `hopCount` zeroed. Relays change only
  those two bytes, so they can forward without decrypting — but relays *are* members, and they do
  decrypt and verify before forwarding so forged frames are dropped at the first hop.
- **Host-signed messages** (roster, floor grant, close, host change) prepend a marker and carry an
  ECDSA signature over `sessionId ‖ sourceId ‖ sequence ‖ type ‖ body`; receivers also require
  `sourceId == host`.
- **Audio acceptance:** receivers play audio only from the current floor holder (500 ms grace after
  a hand-over) and never from muted members.
- Unencrypted audio is never accepted; there is no development switch for it.

## 5. Re-keying and host transfer

- **Removal:** the host bans the node, generates epoch n+1 and sends it to each remaining member
  under their pairwise key. The previous epoch stays decryptable for 5 s so in-flight frames survive.
- **Host transfer:** the old host sends the new host a handover (session key, a *new* signing key
  pair, join secret, PIN, member keys, rejoin tokens, ban list) under the new host's member key, then
  broadcasts a `HOST_CHANGED` signed with the old key that names the new signing public key.

## 6. Link layer

- **Nearby Connections** encrypts each link itself (UKEY2) and exposes a short code.
- **Wi-Fi Direct / BLE** links use `StreamLinks`: both ends exchange ephemeral P-256 keys and show a
  4-digit code from the ECDH secret before accepting. The stream itself is not encrypted; display
  names and link control (`HELLO`, `PING`) are therefore visible to a nearby sniffer on those
  transports. All session content is encrypted as described above.

## 7. Privacy

- No account, phone number, email or location is collected. Location permission is requested only
  because Android and Nearby require it for radio scanning; the app never reads a location.
- No audio is recorded or stored. Recent sessions store only name, mode, role and time.
- Nothing is sent over the internet. The `INTERNET` permission exists only for local Wi-Fi Direct sockets.
- Node id and preferences are excluded from cloud backup and device transfer.
