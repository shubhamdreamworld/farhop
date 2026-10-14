# Wire protocol v1

Every datagram on a link is one CBOR-encoded `Frame`. Frames are at most
32 KiB (Nearby BYTES payload limit); bundles at most 24 KiB; text 4000 chars.

```
Frame { v: 1, t: type, hello?, auth?, bundle?, have?, voice? }
```

| `t` | Name | Scope | Purpose |
|---|---|---|---|
| 1 | HELLO | link | public keys, display name, 32-byte nonce, relay flag, capabilities |
| 2 | AUTH | link | Ed25519 proof of possession over both nonces and both keys |
| 3 | BUNDLE | end-to-end | an encrypted, signed DTN bundle |
| 4 | HAVE | link | "I now hold bundle *id*" — stops re-offers, drives delivery state |
| 5 | VOICE | link | one encrypted PTT frame |
| 6 | PING | link | reserved |

Frames of type 3–5 are ignored until the link is authenticated.

## Identity

- Signing key: Ed25519. Agreement key: X25519. Both generated on device.
- `nodeId = SHA-256(signPub)[0..16]`. Appears in bundle headers; is what relays route on.
- Fingerprint shown to users: full `SHA-256(signPub)` as 64 hex chars.
- Contact card (QR): `farhop://c?d=<base64url(CBOR ContactCard{name, signPub, dhPub})>`.

## Link authentication

```
A → B : Hello(signPubA, dhPubA, nameA, nonceA, relayA, capsA)
B → A : Hello(signPubB, dhPubB, nameB, nonceB, relayB, capsB)
A → B : Auth( Ed25519_A("farhop/auth/v1" ‖ nonceB ‖ nonceA ‖ signPubA ‖ signPubB) )
B → A : Auth( Ed25519_B("farhop/auth/v1" ‖ nonceA ‖ nonceB ‖ signPubB ‖ signPubA) )
```

The peer's nonce comes first in the signed string, so a signature is bound to
this link and cannot be replayed or reflected. A Hello whose signing key equals
our own (cloned install) or that belongs to a blocked contact ends the link.

Voice key for the link: `HKDF(X25519(dhPrivA, dhPubB), salt = nonce_low ‖ nonce_high, "farhop/voice/v1")`,
where nonces are ordered by comparing signing keys so both sides agree.

## Bundle

```
BundleHeader { id[16], src[16], srcDh[32], dst[16], created, expires, kind, maxHops }
Bundle       { h, hops, eph[32], ct, sig[64] }
Payload      { senderSignPub[32], senderName, text?, ackOf?[16], audio? }   (inside ct)
```

| kind | meaning |
|---|---|
| 1 | TEXT — a `text` body starting with `"🎙 "` (U+1F399, space) is a push-to-talk burst transcribed on the sender's phone; readers may strip the prefix and show a mic glyph, nothing else differs on the wire |
| 2 | ACK — `ackOf` names the delivered bundle; only the real recipient can produce it |
| 3 | VOICE_NOTE (reserved) |

### Sealing

```
eph   = fresh X25519 key pair
ss1   = X25519(eph.priv, dst.dhPub)
ss2   = X25519(sender.dhPriv, dst.dhPub)
key   = HKDF-SHA256(ss1 ‖ ss2, salt = h.id, info = "farhop/bundle/v1")
ct    = ChaCha20-Poly1305(key, nonce = 0¹², aad = CBOR(h), CBOR(payload))
sig   = Ed25519(sender.signPriv, CBOR(h) ‖ eph.pub ‖ ct)
```

The nonce is constant because the key is unique per bundle (fresh `eph`, random
128-bit `id` in the salt). `hops` is the only mutable field and is outside the
signature; relays increment it. `AAD = CBOR(h)` means a relay that edits
`expires`, `dst` or `maxHops` makes the bundle undecryptable.

### Opening (recipient only)

1. `h.dst == my nodeId`, key sizes sane.
2. Derive `key` with my `dhPriv`, `eph` and `h.srcDh`; AEAD-open with `aad = CBOR(h)`.
3. `SHA-256(payload.senderSignPub)[0..16] == h.src` — the claimed signer is the header's source.
4. `Ed25519.verify(payload.senderSignPub, CBOR(h) ‖ eph ‖ ct, sig)`.

Any failure → bundle dropped silently (no oracle to the relay).

### Relay rules (`MeshEngine.onBundle`)

- Reject if not well-formed: wrong sizes, `hops > maxHops`, `maxHops > 16`,
  expired, TTL > 14 days, `created` more than 6 h in the future.
- Dedup on `id`; reply HAVE.
- For us → open, store, ACK. Not for us → only if relaying is enabled,
  `hops+1 ≤ maxHops`, per-peer held bytes ≤ quota/4, and global quota can be met
  by evicting the oldest carried bundles.
- Never send a bundle back to the peer it came from, to its source, or to a peer
  that already has it (`handoffs`).

## Voice frame

```
VoiceFrame { talk: Int, seq: Long, flags: Int, codec: Int, ct }
nonce = talk(4 bytes BE) ‖ seq(8 bytes BE)
aad   = talk ‖ seq ‖ flags
```

`flags`: bit0 START, bit1 END. `codec`:

| codec | content of each frame (plaintext) | required `caps` entry |
|---|---|---|
| 1 | PCM16 mono 16 kHz, 20 ms (640 bytes) | `voice-pcm16` (every build) |
| 2 | one Opus packet, 16 kHz mono input, 20 ms, ~24 kbps | `voice-opus` |

A sender uses codec 2 only when the peer's Hello listed `voice-opus` and the
local encoder started; otherwise it sends codec 1. A burst never changes codec.
The codec id is not covered by the AEAD; a receiver that cannot decode the
advertised codec drops the burst. Opus is carried as raw packets (no Ogg):
the receiver configures its decoder with a fixed OpusHead (1 channel,
pre-skip 312, 16000 Hz, gain 0, mapping 0) and plays the decoder's native
48 kHz output.
Talk ids from the side with the lexicographically lower signing key have bit 31 = 0,
the other side bit 31 = 1, so the two directions never share a nonce under the
shared voice key. The receiver drops any frame whose `seq` is not greater than
the last accepted one for that `talk`.

## Delivery states

| state | set when |
|---|---|
| QUEUED | sealed and stored, no link had it yet |
| SENT_TO_PEER | handed to a link whose node id is the destination |
| RELAYED | handed to a relaying peer that is not the destination |
| DELIVERED | a valid ACK bundle from the destination was opened |
| EXPIRED | `expires` passed before DELIVERED |

"Sent" and "Carried by relay" are *transfer* facts; only "Delivered" is a recipient fact.
