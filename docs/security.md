# Security notes

This is the implementation-side companion to the project's threat register.
Each control names where it lives so a reviewer can find it.

## Goals and non-goals

**Goal.** An attacker who records all radio traffic, runs malicious relay phones,
or sits between two phones at first contact should not be able to read message
contents or voice, forge a message from a contact, or make a relay's claim look
like delivery — unless they compromise an endpoint.

**Not claimed.** Hiding *that* two people communicate, resisting jamming,
surviving a rooted or malware-infected phone, or forward secrecy against a
later theft of the recipient's long-term X25519 key (see "Known gaps").

## Controls

| Threat | Control | Where |
|---|---|---|
| Eavesdropping on any radio | every payload is end-to-end AEAD-encrypted before it reaches the transport; Nearby's own link encryption is a bonus, not relied on | `BundleCodec`, `MeshEngine.sendVoice` |
| Relay reads message | relays never hold recipient keys; `ct` is opaque; AAD-bound header | `BundleCodec.seal/open` |
| Relay modifies message or header | AEAD tag + header-as-AAD + Ed25519 signature over header‖eph‖ct | `BundleCodec.open` |
| Replay of an old bundle | dedup on 128-bit random `id` in the `bundles` table, retention 24 h after settling | `MeshEngine.onBundle` |
| Replay / reorder of voice frames | strictly increasing `seq` per `talk`, nonce = talk‖seq, direction bit in talk id | `MeshEngine.onVoice`, `LinkAuth.talkIdBase` |
| Impersonating a nearby phone | app-layer challenge–response (`LinkAuth`); endpoint names and Nearby digits are ignored | `MeshEngine.onHello/onAuth` |
| MITM on first contact | fingerprint + QR contact card; "verified" badge; a card whose key differs from a known contact is refused (`KeyMismatch`) | `ContactScreen`, `MessagesRepository.importCard` |
| Forged sender | payload carries the signer's key; `SHA-256(key)[0..16]` must equal header `src`, then signature must verify | `BundleCodec.open` |
| Relay lies about delivery | DELIVERED only on a signed ACK bundle sealed *by the destination* for the sender | `MeshEngine.deliver` (ACK branch) |
| Storage exhaustion | global quota (default 64 MB), per-peer quota = ¼, oldest-carried eviction, 24 KiB bundle cap, 14-day TTL cap | `MeshEngine.onBundle/makeRoom`, `BundleCodec.isWellFormed` |
| Hop/time manipulation | `hops ≤ maxHops ≤ 16`, future `created` rejected beyond 6 h skew, `expires` is inside the AAD | `BundleCodec.isWellFormed` |
| Malformed packets | CBOR decode in try/catch, size caps before decode, all key/sig lengths checked before any crypto | `Wire.decode`, `isWellFormed` |
| Private keys on disk | identity blob wrapped by Android Keystore AES-GCM key (hardware-backed where available); Settings shows the real security level | `KeystoreWrap`, `IdentityStore` |
| Message history on disk | bodies encrypted at rest with a second Keystore key | `MessagesRepository`, `MessageEntity.bodyEnc` |
| Backups / device transfer | `allowBackup=false`, data-extraction rules exclude everything | `AndroidManifest`, `data_extraction_rules.xml` |
| Notifications | default "New message" with no sender; opt-in to show names | `MeshService.notifyIncoming` |
| Screenshots | optional `FLAG_SECURE` | `MainActivity` |
| Logs | `MeshLog` only; ids truncated to 6 hex; no plaintext, keys, or audio anywhere | `util/MeshLog` |
| Exported components | none exported except the launcher activity | `AndroidManifest` |
| Cloned identity | a Hello carrying our own signing key is refused | `MeshEngine.onHello` |
| Blocked peers | links refused at Hello; bundles from them dropped at delivery | `MeshEngine.onHello/deliver` |

## Known gaps (ordered by priority)

1. **No forward secrecy against recipient key loss.** Bundle keys are fresh per
   message (ephemeral on the sender side), but all of them are derivable from the
   recipient's long-term X25519 key. The fix is a ratcheting session layer; the
   blocker is out-of-order, days-late delivery in DTN. Candidate: per-contact
   pre-key bundles exchanged in Hello/QR, consumed one per message, refreshed on
   each encounter.
2. **Metadata.** Headers expose `src`, `dst` and `srcDh` to relays. Hiding them
   means flooding everything to everyone and trial-decrypting; left for a
   documented "high privacy" mode.
3. **Independent review.** The composition in `BundleCodec`/`LinkAuth` uses only
   standard primitives but is still a project-specific protocol. It must be
   reviewed before any security claim is made publicly.
4. **Post-quantum.** Not addressed. A hybrid X25519+ML-KEM agreement would slot
   into `deriveKey` once a reviewed Kotlin/JVM implementation is chosen.
5. **Rooted devices** are not detected.

## Test plan mapping

| Test from the brief | Status |
|---|---|
| Capture traffic during text → unreadable | by construction; unit-tested in `BundleCodecTest.relayCannotOpen` |
| Modify one packet → rejected | `BundleCodecTest.tamperedCiphertextIsRejected`, `tamperedHeaderIsRejected` |
| Replay old message → rejected | dedup table; needs instrumentation test on two devices |
| Replace a contact's key → warned/blocked | `importCard` → `KeyMismatch`; UI shows warning |
| Malicious relay → cannot decrypt | `BundleCodecTest.relayCannotOpen` |
| Malformed / oversized packets → no crash | `Wire.decode` guards + `isWellFormed`; add fuzzing |
| Flood relay queue → quotas hold | `makeRoom`, per-peer quota; needs device test |
| Copy app DB from locked device → bodies protected | Keystore-wrapped `bodyEnc` |
| Logs/notifications leak nothing | by policy; grep release logs |
