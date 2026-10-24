# Wire protocol v2

Every datagram on a link is one CBOR-encoded `Frame`. Frames are at most
32 KiB (Nearby BYTES payload limit); bundles at most 24 KiB; text 4000 chars.
v1 frames are rejected (nothing was deployed on v1).

```
Frame { v: 2, t: type, probe?, hello?, helloEnc?, auth?, relayHello?, summary?, bundle?, have?, voice?, caps? }
```

| `t` | Name | Scope | Purpose |
|---|---|---|---|
| 1 | PROBE | link | private presence tags + 32-byte nonce + open/relay flags; reveals no identity |
| 2 | HELLO | link | identity material — clear (`hello`, both sides discoverable) or sealed to the matched contact (`helloEnc`) |
| 3 | AUTH | link | Ed25519 proof of possession over both nonces, both keys and our ephemeral key |
| 4 | RELAY_HELLO | link | "let's just move bundles": an anonymous relay-only link |
| 5 | SUMMARY | link | Bloom filter of held bundle ids + Bloom filter of delivered ids |
| 6 | BUNDLE | end-to-end | an encrypted, signed DTN bundle |
| 7 | HAVE | link | "I now hold bundle *id*" — stops re-offers, drives delivery state |
| 8 | VOICE | link | one encrypted PTT frame (identified links only) |
| 9 | PING | link | `caps`: the sender's capabilities now, replacing its Hello `caps` for this link (v2.3); builds before v2.3 ignore PING |

SUMMARY/BUNDLE/HAVE need a *ready* link (authenticated or anonymous); VOICE needs an authenticated one.

## Identity

- Signing key Ed25519, agreement key X25519, encapsulation key ML-KEM-768 (1184 B). All generated on device.
- `nodeId = SHA-256(signPub)[0..16]`. Appears in bundle headers; is what relays route on.
- Fingerprint shown to users: full `SHA-256(signPub)` as 64 hex chars.
- Contact card (QR): `farhop://c?d=<base64url(CBOR ContactCard{v:2, name, signPub, dhPub, kemHash})>`.
  The KEM key is too large for a reliable QR, so the card binds `SHA-256(kemPub)`;
  the key itself arrives in the first Hello and is checked against the hash.
- The advertised Nearby endpoint name is 8 random hex chars, re-rolled every 15-minute epoch.

## Private presence (PROBE)

```
K_pair  = HKDF(X25519(myDh, theirDh), "", "farhop/pair/v1")              identical on both sides
tag(e)  = HMAC-SHA256(K_pair, "farhop/presence/v1" ‖ e)[0..8]           e = unix_ms / 15 min
Probe   { epoch, nonce[32], tags = ‖ tag(e), tag(e−1) for every unblocked contact, open, relay }
```

Tags are shuffled and padded with random ones to a multiple of 8 (max 512), so
a stranger sees neither who we know nor how many. The receiver computes
`tag(e−1), tag(e), tag(e+1)` for each of its own contacts and intersects.

| Outcome | Next frame |
|---|---|
| a tag matched contact C | `helloEnc` = ChaCha20-Poly1305(K_hello, nonce = stream‖0, aad = nonceMine‖nonceTheirs, CBOR(HelloBody)) with `K_hello = HKDF(K_pair, nonce_low‖nonce_high, "farhop/hello/v1")`; `stream` = 1 for the lower signing key, 2 for the other |
| no match, both `open` | clear `hello` (a stranger introduction → contact stored as a *message request*) |
| no match, both `relay` | `RELAY_HELLO{session[8]}` → anonymous link, bundles only |
| otherwise | disconnect |

Tags are announced only for contacts the user has *chosen* (consentMine), so a
mere request cannot be used to follow a phone around. Three cases make the
handshake work even when only one side has chosen the other:

* **They matched us, we did not match them** (we hold their keys but have not
  consented): their `helloEnc` is opened by trying every unblocked contact's
  `K_pair` (one AEAD open each); on success we answer with our own `helloEnc`.
* **Intro tags** — A scanned B's card, so B holds nothing of A's. For every
  contact still waiting for an answer A also announces
  `introTag(e) = HMAC(HKDF(B.dhPub, "", "farhop/intro/v1"), "farhop/intro/v1" ‖ e ‖ nonce)[0..8]`.
  Anyone holding B's card could compute it, so it reveals nothing B did not
  hand out; B recognises its own key and answers that one link with a clear
  `hello` even when hidden.
* **Hidden phones still answer people who know them**: a clear `hello` from an
  existing contact (or from someone who called us by our card) is accepted
  without *Be discoverable*; only true strangers are turned away.

A link that neither identified nor became a relay link within 6 s is dropped.

## Link authentication

```
HelloBody { signPub, dhPub, kemPub, ephPub, name, relay, caps }
A → B : Auth( Ed25519_A("farhop/auth/v2" ‖ nonceB ‖ nonceA ‖ signPubA ‖ signPubB ‖ ephPubA) )
B → A : Auth( Ed25519_B("farhop/auth/v2" ‖ nonceA ‖ nonceB ‖ signPubB ‖ signPubA ‖ ephPubB) )
shared = X25519(ephA, ephB) ‖ X25519(staticA, staticB)
salt   = nonce_low ‖ nonce_high                       (ordered by signing key)
voice  = HKDF(shared, salt, "farhop/voice/v2")
root   = HKDF(shared, salt, "farhop/root/v2")         → SessionChains.establish
```

The peer's nonce comes first, so a signature is bound to this link and cannot
be replayed or reflected; the ephemeral key is signed so the root is bound to
the authenticated identity. A Hello whose signing key equals our own (cloned
install) or that belongs to a blocked contact ends the link; a sealed Hello
whose signing key differs from the matched contact's ends the link.

## Forward-secret chains

```
chainId = HKDF(root, "", "farhop/chain-id/v1")[0..4]
K_0     = HKDF(root, "", "farhop/chain/v1")       period_0 = unix_ms / 24 h at the handshake
K_{p+1} = HKDF(K_p, "", "farhop/chain-next/v1")
```

Stored per chain: only the key of the oldest retained period (`today − TTL − 1`),
derived forward on demand; `advance()` moves that floor once a minute. A later
theft of the phone cannot recover keys below the floor, so bundles sealed
before it stay sealed even with the long-term X25519 key in hand. Each new
authenticated link makes a fresh chain (post-compromise recovery); superseded
chains are kept TTL + 2 days so in-flight mail still opens.

## Bundle

```
BundleHeader { id[16], src[16], srcDh[32], dst[16], created, expires, kind, maxHops,
               mode, chain?[4], period, kem?[1088] }
Bundle       { h, hops, copies, eph[32], ct, sig[64] }
Payload      { senderSignPub[32], senderName, text?, ackOf?[16], audio?, pad?, …, ai? }   (inside ct)
```

| `mode` bit | meaning |
|---|---|
| 1 STATIC | X25519 ephemeral-static + static-static (always) |
| 2 RATCHET | `chain`/`period` name a per-contact chain key mixed into the bundle key |
| 4 PQ | `kem` is an ML-KEM-768 ciphertext to the recipient's KEM key |

| kind | meaning |
|---|---|
| 1 | TEXT — a `text` body starting with `"🎙 "` is a push-to-talk burst transcribed on the sender's phone |
| 2 | ACK — `ackOf` names the delivered bundle; only the real recipient can produce it |
| 3 | VOICE_NOTE (reserved) |

### Sealing

```
eph    = fresh X25519 key pair
ss1    = X25519(eph.priv, dst.dhPub)
ss2    = X25519(sender.dhPriv, dst.dhPub)
K_p    = chain key for the current period            if RATCHET
ss_pq  = ML-KEM-768.Encaps(dst.kemPub) → (ss, kem)   if PQ
key    = HKDF-SHA256(ss1 ‖ ss2 ‖ [K_p] ‖ [ss_pq], salt = h.id, info = "farhop/bundle/v2/" ‖ mode)
ct     = ChaCha20-Poly1305(key, nonce = 0¹², aad = CBOR(h), CBOR(payload + pad))
sig    = Ed25519(sender.signPriv, CBOR(h) ‖ eph.pub ‖ ct)
```

`pad` is random filler that rounds the serialized payload up to the next bucket
(256 … 16384 B) so ciphertext length says little about content. The nonce is
constant because the key is unique per bundle. `hops` and `copies` are the only
mutable fields and sit outside the signature; `mode`, `chain`, `period` and `kem`
are inside the signed, AAD-bound header, so a relay cannot strip a layer.

### Opening (recipient only)

1. `h.dst == my nodeId`, key sizes sane, STATIC bit set.
2. RATCHET → look up `(chain, period)`; unknown chain or an erased period → drop.
3. PQ → decapsulate `kem` with my KEM private key.
4. Derive `key`, AEAD-open with `aad = CBOR(h)`.
5. `SHA-256(payload.senderSignPub)[0..16] == h.src`, then `Ed25519.verify(... CBOR(h) ‖ eph ‖ ct, sig)`.

Any failure → bundle dropped silently (no oracle to the relay).

### Routing: binary Spray-and-Wait

The source sets `copies = L` (default 4, max 8). Handing a bundle to a relay
gives it `⌊copies/2⌋` and keeps the rest; a bundle down to 1 copy is only ever
delivered to its destination ("wait" phase). Delivery to the destination always
sends regardless of copies. Offers skip ids the peer's SUMMARY Bloom says it
already holds.

### Relay rules (`MeshEngine.onBundle`)

- Reject if not well-formed: wrong sizes, `hops > maxHops`, `maxHops > 16`,
  `copies ∉ 1..8`, expired, TTL > 14 days, `created` more than 6 h in the future,
  mode/field mismatch.
- Dedup on `id`; reply HAVE.
- For us → open, store, ACK. Not for us → only if relaying is enabled,
  `hops+1 ≤ maxHops`, per-source budget not exceeded (200 carried bundles for
  verified/accepted contacts, 20 for anyone else), untrusted sources together
  ≤ ¼ of the quota, per-peer held bytes ≤ ¼ of the quota, and the global quota
  can be met by evicting carried bundles (most-forwarded first, then
  soonest-to-expire, then oldest).
- Never send a bundle back to the peer it came from, to its source, or to a peer
  that already has it (`handoffs` or SUMMARY).
- A peer's *delivered* Bloom may retire bundles we carry for others; our own
  messages become DELIVERED only through a signed ACK we open.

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

## v2.1: exact reconciliation, rateless media, confirmed chains

| Addition | Where | Wire |
|---|---|---|
| Sketch | `Summary.sketch` | 128 cells × (count i32 ‖ idXor[16] ‖ check u32) = 3,072 bytes; IBLT with 4 hashes (`SHA-256(id ‖ 0x10+i)` → cell, `SHA-256(id ‖ 0x7F)` → check). Receiver computes `mine − theirs` and peels; undecodable → Bloom fallback. |
| Repair symbol | `MediaChunk.seed` | `index ≥ chunks`, `data` = Σ coef[i]·slice[i] over GF(256) (poly 0x11D), `coef = xorshift32(seed)` bytes, never all zero. Plain slices keep `seed = null`. Receiver solves by Gaussian elimination from any K independent symbols. |
| CHAIN_PING | `BundleKind = 16` | Sent after AUTH, sealed with the new chain, `maxHops = 0`, 10-min TTL; the ACK carries `hops`. A chain is used for sealing only once confirmed (opened a bundle sealed with it, or got an ACK for one). |

See docs/reconciliation-and-coding.md for the reasoning.

## v2.2: Wi-Fi Aware links, trip packs

**Wi-Fi Aware transport** (`transport/WifiAwareTransport.kt`, opt-in "Fast Wi-Fi links"): both phones publish and subscribe the Aware service `farhop` with the same rotating name Nearby uses as service-specific info. A subscriber that sees a publisher sends the Aware message `H:<name>`; the publisher opens a `ServerSocket` and requests a data path to that peer with the port and the app PSK; the subscriber requests the path with the PSK, reads the publisher's IPv6 + port from the network capabilities and connects. Over the socket every message is `u32 length ‖ bytes` carrying the ordinary Wire frames (≤ 32 KiB). Endpoint ids are `aw:<hash>`; `MultiTransport` merges them with Nearby's. The application-layer handshake and sealing are unchanged: the PSK only stops casual sniffing.

**Trip pack** (`protocol/TripPack.kt`): `farhop://trip?d=<base64url(deflate-raw(CBOR TripPack))>`, at most 2,000 deflated bytes so it fits one byte-mode QR. `TripPack { v, name, channels[{name, passphrase, hours}], groups[{id, name, creator, members[MemberCard]}], star[nodeId hex], shareLocation?, sosListen?, nightMode? }`. Applying a pack joins the channels, stores the groups (joined) and adds unknown members as contacts *without consent*, stars listed friends and applies the settings. It cannot create consent.

**APK sideload** (`sideload/SideloadServer.kt`): a local-only hotspot plus an HTTP server on port 8787 that answers `/` (a plain page) and `/Farhop.apk` (this phone's installed base APK). See docs/sideload.md.

## v2.3: AI over the mesh, capability updates, personal alerts

**Tiers.** A phone with Gemini Nano built in (AICore) is tier A and announces `ai1`; a phone
with a model downloaded into Farhop (MediaPipe LLM Inference, a Qwen2.5 `.task`) is tier B
and announces `ai2`; a phone with neither is tier C. A phone announces one of them only when
that model is ready **and** the user turned on "Help friends with my phone's AI" (default off).
Built-in beats downloaded on both sides: a helper answers with its best ready model, and an
asker prefers an `ai1` friend over an `ai2` one.

| kind | name | payload | sealed for | copies | TTL | priority |
|---|---|---|---|---|---|---|
| 17 | AI_REQUEST | `ai` = AiJob{id[8], task, text ≤ 2000, target} | the helper (a mutual friend) | 1 | 6 h | 2 |
| 18 | AI_RESPONSE | `ai` = AiJob{id, task, text "", target, result? | error?, model, ms, tier, waitedMs} | the asker | 1 | 6 h | 2 |

```
AiJob { id, task, text, target?, result?, error?, model?, ms?, tier?, waitedMs? }
task:   1 TRANSLATE (target ∈ {"Hindi", "English"}), 2 EXPLAIN, 3 SUMMARIZE
tier:   1 built-in (Gemini Nano), 2 downloaded model
```

- `Payload.ai` is optional. CBOR is decoded with `ignoreUnknownKeys`, so builds without it read
  the rest of the payload and drop kinds 17/18 in `deliver` (unknown kind); relays carry them
  like any sealed bundle. `AiWireTest` checks both directions.
- **Mutual friends only**, both ways: a request or a response from anyone else (or a blocked
  friend) is dropped (`MeshEngine.aiAllowed`). A helper also refuses a job that is not
  `isServable` (unknown task, empty or too long text, a target outside the fixed list: the
  prompt is built only from words the helper chose), answering with an `error`.
- **Only on screen.** AICore refuses background callers ("ErrorCode 30: Background usage is
  blocked"), and a downloaded model is too heavy to run unseen, so a helper keeps friends'
  jobs in memory (at most 20, 5 per friend; more get `error: "busy"`) and answers them when
  Farhop comes to the foreground. `waitedMs` says how long a job waited for that. A job
  interrupted by leaving the screen stays queued. The queue is not persisted (v1): if Android
  kills the helper's process, the asker sees no answer and can ask again.
- The helper sees the text it is asked to translate (that is the service); the asker's menu
  names the helper ("on Alpha's phone") before anything is sent. Nothing is stored on the helper.
- Error strings are fixed words; a model's own error text never goes back (it could echo the prompt).

**Capability updates.** Capabilities used to travel only in Hello. When they change on a
running link (the user turns AI sharing on, Nano finishes installing, a model is downloaded),
the phone sends `PING { caps }` on every identified link; the receiver keeps at most 16 tokens of
`[A-Za-z0-9_-]{1,32}` and shows them as the link's `peerCaps`.

**Personal alerts.** The check-in timer and fall detection send an ordinary SOS parcel
(kind 13, `SosBody` with a note such as "Missed check-in: …" and the last known position) sealed
to each friend the user chose, 8 copies, 16 hops, but **not** on the universal channel. "I'm OK"
after an alert sends `SosBody{cancel: true}` to the same friends.

**Summaries describe only unexpired bundles.** The Bloom filters and the sketch cover held and
delivered bundles whose `expires` is still in the future (`Reconcile.live`). Before, delivered
rows (kept 15 days for dedup) stayed in the sketch after expiry while the sender's copy left it
(state EXPIRED), so every expired bundle two phones once exchanged counted as a difference and
the sketch soon became undecodable for good. Builds before this fix send the old sets; between
an old and a new phone the sketch simply falls back to Bloom more often, as before.
