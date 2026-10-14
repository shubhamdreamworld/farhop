# Farhop

**Voice and messages that hop phone to phone. No SIM, no server, no account.**

Farhop is an Android app for talking when there is no network: push-to-talk
voice and encrypted text between nearby phones, plus store-carry-forward
relaying so a message can reach someone far beyond radio range by riding on
other Farhop phones until it meets its recipient.

| | |
|---|---|
| Platform | Android 10+ (API 29), Kotlin, Jetpack Compose |
| Radios | Bluetooth, BLE, Wi-Fi Direct/hotspot/LAN via Google Nearby Connections (P2P cluster) |
| Crypto | X25519 · Ed25519 · HKDF-SHA256 · ChaCha20-Poly1305 (Bouncy Castle), Android Keystore for keys at rest |
| Storage | Room/SQLite with field-level encryption, DataStore for settings |
| Wire format | CBOR (kotlinx.serialization) |
| DTN model | Encounter-based store-carry-forward inspired by RFC 9171 |

## What works today

- **Identity** — Ed25519 + X25519 key pair generated on first launch, wrapped by
  an Android Keystore AES-GCM key. Fingerprint and QR contact card for in-person verification.
- **Discovery & links** — phones running Farhop find each other and link automatically;
  every link is mutually authenticated at the app layer (challenge–response signatures),
  independent of whatever Nearby does underneath.
- **End-to-end encrypted text** — each message is sealed for one recipient as a signed
  DTN *bundle*. Relays store and forward bundles they cannot read.
- **Store-carry-forward** — bundles for people out of range wait locally and are handed
  to any linked phone that relays; hop limits, expiry, deduplication, per-peer and
  global storage quotas, eviction.
- **Honest delivery states** — Queued → Sent / Carried by relay → **Delivered** only when
  a signed acknowledgement from the real recipient comes back.
- **Push-to-talk** — half-duplex, PCM16 @ 16 kHz in 20 ms frames, each frame encrypted
  and sequence-checked with a per-link voice key.
- **Privacy defaults** — private notifications, no backups, no location, optional
  screenshot blocking, encrypted message bodies at rest.

## What is deliberately not here yet

- Opus codec (PCM keeps the first version dependency-free; `audio/` is written to swap it in)
- Double-Ratchet forward secrecy for bundles (see `docs/security.md`)
- Group chat, voice notes over DTN, background relaying with the app closed
- Raw Wi-Fi Direct / RFCOMM transports (the `Transport` interface is ready for them)

## Build

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Needs JDK 17+ and the Android SDK (compileSdk 36). Install on **two or more physical
phones** — the emulator has no Bluetooth/Wi-Fi peers.

## Layout

```
app/src/main/java/app/farhop/
├── identity/    local keys, node ids, fingerprints
├── security/    crypto primitives, Keystore wrapper
├── protocol/    CBOR wire types, bundle sealing/opening
├── transport/   Transport interface, NearbyTransport
├── mesh/        MeshEngine (links, auth, DTN routing, voice frames), LinkAuth
├── audio/       PttEngine (capture, playback, jitter buffer)
├── data/        Room entities/DAOs, settings, read-side repository
├── service/     foreground MeshService
└── ui/          Compose screens, theme, components
docs/
├── architecture.md
├── protocol.md
└── security.md
```
