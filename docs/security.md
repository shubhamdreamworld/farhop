# Security notes

This is the implementation-side companion to the project's threat register and
to the research report in `reports/`. Each control names where it lives so a
reviewer can find it.

## Goals and non-goals

**Goal.** An attacker who records all radio traffic, runs malicious relay phones,
sits between two phones at first contact, or later steals a phone should not be
able to read message contents or voice, forge a message from a contact, learn
who a stranger's contacts are, or make a relay's claim look like delivery —
unless they compromise an endpoint while the keys are live.

**Not claimed.** Hiding *that* two people communicate from a relay that carries
their mail (headers name `src`/`dst` node ids), resisting jamming, surviving a
rooted or malware-infected phone, or any claim before an independent review.

## Controls

| Threat | Control | Where |
|---|---|---|
| Eavesdropping on any radio | every payload is end-to-end AEAD-encrypted before it reaches the transport; Nearby's own link encryption is a bonus, not relied on | `BundleCodec`, `MeshEngine.sendVoice` |
| Relay reads message | relays never hold recipient keys; `ct` is opaque; AAD-bound header | `BundleCodec.seal/open` |
| Relay modifies message or header | AEAD tag + header-as-AAD + Ed25519 signature over header‖eph‖ct; `mode`/`chain`/`kem` are inside the signed header so no layer can be stripped | `BundleCodec.open`, `BundleCodecTest.hybridPostQuantumRoundTrip` |
| Phone stolen later ("record now, steal later") | per-contact forward-secret chains: period keys below `today − TTL − 1` are erased, so old bundles cannot be reopened even with the long-term X25519 key; a fresh chain per direct link gives post-compromise recovery | `SessionChains`, `BundleCodecTest.ratchetLayerGivesForwardSecrecy` |
| Future quantum attack on recorded traffic | hybrid X25519 + ML-KEM-768 (FIPS 203): the bundle key mixes a KEM shared secret whenever the recipient's KEM key is known; stripping the PQ layer breaks the AAD | `Crypto.Kem`, `BundleCodec` |
| Stranger learns who I am or who I know | PROBE carries only HMAC tags under pairwise keys, padded to a multiple of 8; identity Hello is sealed to the matched contact; strangers get RELAY_HELLO; advertised name is random and re-rolled every 15 min | `Presence`, `MeshEngine.onProbe`, `PresenceAndBloomTest` |
| Strangers messaging me uninvited | discoverable is **off** by default; when on, introductions land as *message requests* with silent notifications until accepted | `MeshSettings.discoverable`, `ContactEntity.accepted`, `ChatScreen` |
| Replay of an old bundle | dedup on 128-bit random `id`, retention 24 h after settling; Bloom "have" sets stop re-offers | `MeshEngine.onBundle/onSummary` |
| Replay / reorder of voice frames | strictly increasing `seq` per `talk`, nonce = talk‖seq, direction bit in talk id | `MeshEngine.onVoice`, `LinkAuth.talkIdBase` |
| Impersonating a nearby phone | app-layer challenge–response over both nonces, both keys and the ephemeral key; endpoint names and Nearby digits are ignored | `LinkAuth`, `LinkAuthTest` |
| MITM on first contact | fingerprint + QR contact card binding signing, DH and KEM-hash; "verified" badge; a card whose key differs from a known contact is refused (`KeyMismatch`); a Hello whose KEM key does not match the scanned hash is ignored and flagged | `MessagesRepository.importCard`, `MeshEngine.upsertContactFromHello` |
| Forged sender | payload carries the signer's key; `SHA-256(key)[0..16]` must equal header `src`, then signature must verify | `BundleCodec.open` |
| Relay lies about delivery | DELIVERED only on a signed ACK bundle sealed *by the destination*; gossip of delivered ids can only retire bundles we carry for others | `MeshEngine.deliver`, `onSummary` |
| Flooding / storage exhaustion | global quota (64 MB default), per-peer ¼, per-source budgets by trust tier (200 / 20), untrusted sources ≤ ¼ pool, eviction most-forwarded → soonest-expiring → oldest, 24 KiB bundle cap, 14-day TTL cap, binary spray (default 4 copies) instead of flooding | `MeshEngine.onBundle/makeRoom`, `BundleDao.evictionCandidates` |
| Hop/time/copies manipulation | `hops ≤ maxHops ≤ 16`, `copies ∈ 1..8`, future `created` rejected beyond 6 h skew, `expires` inside the AAD, probe epoch within ±2 | `BundleCodec.isWellFormed`, `MeshEngine.onProbe` |
| Message sizes leak content type | payload padded to 256…16384 B buckets inside the AEAD | `BundleCodec.padded` |
| Malformed packets | CBOR decode in try/catch, size caps before decode, all key/sig/tag lengths checked before any crypto; parse before forward | `Wire.decode`, `isWellFormed` |
| Phone stolen, extracted or imaged | **Vault**: passcode → Argon2id (64 MiB, 3 passes) → KEK; the random data key (DEK) is sealed by the KEK *and* by a hardware-bound Keystore key, so it needs both this phone and the passcode. The whole Room database is SQLCipher-encrypted (AES-256-CBC + HMAC-SHA512) under HKDF(DEK); the identity file, chain keys and message bodies are sealed under a second HKDF(DEK) key. Without the passcode the files are noise, and off-device brute force is impossible | `Vault`, `MeshDatabase.build`, `IdentityStore`, `SessionChains` |
| Passcode guessing on the device | 5 misses in a row erase everything (identity, DB, settings, cache); the counter persists across process kills; 30 s / 60 s delays after the 3rd / 4th miss; trivial passcodes (111111, 123456…) refused | `Vault.unlock`, `LockScreen`, `SetPasscodeScreen` |
| Someone picks up the unlocked phone | screen lock after a configurable idle time (default 5 min; "Right away" available) and "Lock now"; the mesh keeps running underneath, keys stay in RAM | `MainActivity.onStart`, `Vault.lockUi` |
| Private keys on disk | identity blob (incl. ML-KEM key) sealed by the vault; pre-passcode installs are migrated from the old Keystore-only wrapper on first unlock | `IdentityStore.migrateFrom` |
| Message history on disk | SQLCipher database + per-body sealing under the vault field key | `MessagesRepository`, `MessageEntity.bodyEnc` |
| Backups / device transfer | `allowBackup=false`, data-extraction rules exclude everything | `AndroidManifest`, `data_extraction_rules.xml` |
| Notifications | default "New message" with no sender; requests are silent and generic | `MeshService.notifyIncoming` |
| Screenshots | optional `FLAG_SECURE` | `MainActivity` |
| Logs | `MeshLog` only; ids truncated to 6 hex; no plaintext, keys, or audio anywhere | `util/MeshLog` |
| Exported components | none exported except the launcher activity | `AndroidManifest` |
| Cloned identity | a Hello carrying our own signing key is refused | `MeshEngine.onHelloFrame` |
| Blocked peers | links refused at Hello; bundles from them dropped at delivery; no presence tags announced for them | `MeshEngine` |
| Battery-drain attack (keep me scanning) | discovery is duty-cycled by the power policy regardless of what peers do; a found peer only resets the stretch, it cannot force continuous scanning | `PowerPolicy`, `MeshEngine.powerLoop` |

## What the passcode does *not* do

- A forgotten passcode is unrecoverable by design; the only path is erase.
- After a reboot the mesh cannot run until the passcode has been entered once
  (the keys are not on disk in usable form). While the process lives, keys
  are in RAM: a rooted, running phone can still read them, as with any messenger.
- Android's own lock screen and verified boot are still the first line; the
  vault assumes the device may be imaged.

## Known gaps (ordered by priority)

1. **Independent review.** `BundleCodec`, `Presence`, `LinkAuth` and
   `SessionChains` compose only standard primitives (X25519, ML-KEM-768,
   Ed25519, HKDF/HMAC-SHA256, ChaCha20-Poly1305) but the composition is
   project-specific. No public security claim before a cryptographer has read
   `docs/protocol.md` against the code.
2. **Relay metadata.** Headers expose `src`, `dst` and `srcDh` to relays. The
   research report's recommendation (per-contact rotating recipient tags +
   trial detection) is the next privacy step; it costs bandwidth on every link.
3. **Forward secrecy only after a direct meeting.** A contact added purely by
   QR or heard from through relays has no chain yet, so mail to them is
   STATIC(+PQ) only until the two phones link once. The chat header says which
   layers apply.
4. **No Ed25519 → ML-DSA.** Signatures stay classical (ML-DSA-65 signatures are
   3.3 KB, too big for BLE-sized bundles). PQ protects confidentiality, not
   future forgery.
5. **Rooted devices** are not detected.
6. **Nearby Connections energy** is unmeasured; the policy can only toggle
   discovery, not scan windows. Measure with `dumpsys batterystats` on real
   phones (see the report) before promising a daily figure.

## Test plan mapping

| Test from the brief | Status |
|---|---|
| Capture traffic during text → unreadable | by construction; `BundleCodecTest.relayCannotOpen` |
| Modify one packet → rejected | `tamperedCiphertextIsRejected`, `tamperedHeaderIsRejected`, PQ strip in `hybridPostQuantumRoundTrip` |
| Replay old message → rejected | dedup table + Bloom; needs instrumentation test on two devices |
| Replace a contact's key → warned/blocked | `importCard` → `KeyMismatch`; KEM hash mismatch flagged |
| Malicious relay → cannot decrypt | `relayCannotOpen`; stolen-phone case `ratchetLayerGivesForwardSecrecy` |
| Stranger learns contacts → no | `PresenceAndBloomTest.contactsRecogniseEachOtherAcrossAdjacentEpochs`, `paddingHidesContactCount` |
| Malformed / oversized packets → no crash | `Wire.decode` guards + `isWellFormed`; add fuzzing |
| Flood relay queue → quotas hold | budgets in `onBundle`; needs device test |
| Copy app DB from locked device → bodies protected | Keystore-wrapped `bodyEnc`, chain keys wrapped |
| Logs/notifications leak nothing | by policy; grep release logs |
| Battery over a day | `PowerAndChainTest` covers the policy; the number itself needs a phone and batterystats |
