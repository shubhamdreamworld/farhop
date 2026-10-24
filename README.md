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
- **Push-to-talk** — half-duplex, Opus (~24 kbps via the platform MediaCodec, no NDK) when
  both phones support it, PCM16 @ 16 kHz otherwise; 20 ms frames, each encrypted and
  sequence-checked with a per-link voice key.
- **Voice-to-text when out of range** — pick a contact with no direct link, hold to
  speak (up to 60 s) and the burst is transcribed *on your phone* by Android's own
  on-device recogniser, then sent as an ordinary encrypted text bundle ("🎙 …") that
  rides the mesh like any message. After a live burst, "Send as message" does the same
  on demand. No cloud API, no bundled model, nothing uploaded. See the support note below.
- **Private presence** — phones recognise contacts through pairwise rotating tags
  (HMAC over a 15-minute epoch, padded so even the count is hidden); strangers see a
  random name and random tags, and only carry sealed bundles. *Discoverable* is off
  by default; when on, introductions arrive as message requests.
- **Forward secrecy + post-quantum** — every direct link seeds a per-contact one-way
  key chain (Briar-style period rotation; old period keys are erased) and every
  bundle to a contact whose ML-KEM-768 key is known carries a hybrid X25519 + ML-KEM
  encapsulation. Payloads are bucket-padded. The chat header shows which layers apply.
- **Battery policy** — scanning is duty-cycled by battery, charging, screen and
  foreground state (continuous → 10/20 s → 3/27 s stretching to 2 min → 3/57 s to
  5 min → advertise-only), with a 10-minute "reachable now" boost. Advertising, which
  costs almost nothing, never stops.
- **Spray-and-wait routing** — bundles carry a copy budget (default 4) halved at every
  hand-off instead of flooding; peers exchange Bloom filters of what they hold and what
  was delivered; eviction prefers most-forwarded, then soonest-expiring; per-source
  budgets are tiered by trust.
- **On-device AI, shared over the mesh** — long-press a message → *Translate to Hindi* /
  *Translate to English*. It runs on this phone when it has a model; otherwise it is asked of a
  linked friend's phone that has one, as a sealed bundle, and the answer appears under the
  message with who answered and how long it took (see "On-device AI" below).
- **Check-in timer and fall detection (beta)** — for the person holding the phone, off until
  used: if an "I'm OK" timer runs out, or a hard fall is followed by a minute without an
  answer, the friends ticked in Settings → Safety get an alert over the mesh with the last
  known position. The phone rings for a minute first. Motion is never stored or sent.
- **Privacy defaults** — private notifications, no backups, no location, optional
  screenshot blocking, encrypted message bodies at rest.

### Offline voice-to-text: which phones

Farhop does not ship a speech model. It uses `android.speech.SpeechRecognizer`'s
on-device recogniser with `EXTRA_PREFER_OFFLINE`, feeding it the captured PCM over a
pipe (`RecognizerIntent.EXTRA_AUDIO_SOURCE`). That means:

| Android | Status |
|---|---|
| 10–12 (API 29–32) | **Not available.** Captured audio cannot be fed to the recogniser (the audio-source extra is API 33+). Out-of-range contacts can still be messaged by typing. |
| 13+ (API 33+) | Works when the phone has an on-device recogniser (`SpeechRecognizer.isOnDeviceRecognitionAvailable`). Pixels and most phones with Google's "Speech Services" have one; the language pack may need a one-time download (Settings → Voice → Download). Phones without Google services, and some vendor builds, report "not on this phone". |

Settings → Voice shows the real status for the chosen language ("Voice-to-text
language", default: device locale). Recognition quality and language coverage are
whatever the phone's recogniser provides; the transcript is never edited by Farhop.
Verified so far: the support query, language picker and download request on an
Android 14 (Google APIs) emulator, which reports on-device recognition present but
no language pack it can fetch. The transcription path itself has not yet been
exercised on a physical Android 13+ phone with a pack installed.

### On-device AI: which phones

Three tiers, in this order. Nothing ever goes to a server.

| Tier | What answers | Phones |
|---|---|---|
| A | **Gemini Nano** built into the phone (Android AICore, ML Kit Prompt API) | Phones that ship it: Pixel 9 and later, Motorola Edge 70 Pro (tested, `nano-v4-fast`), recent Galaxy S. Nothing to download in Farhop. |
| B | A **model downloaded into Farhop** (Settings → On-device AI → Download), run by Google's MediaPipe LLM Inference on the CPU | Any phone with about 2 GB of free memory (4–8 GB phones). Qwen2.5 1.5B (1.5 GB) or Qwen2.5 0.5B (0.5 GB), both Apache-2.0, from `litert-community` on Hugging Face. The download is the only time Farhop uses the internet. |
| C | A **mutual friend's phone** that is tier A or B and has "Help friends with my phone's AI" on | Any phone, while that friend is linked |

Honest limits:
- **The helper must have Farhop open on its screen.** AICore refuses apps in the background,
  and a downloaded model is too heavy to run unseen. A friend's request waits on the helper
  (in memory, not across a restart) until Farhop is opened there; the asker sees
  "Asked Alpha's phone… It answers when Farhop is open there."
- The helper's phone reads the text it translates. The menu says whose phone will do it before
  anything is sent, and only mutual friends can ask or answer.
- Gemini Nano exists only on some phones; Farhop does not install it. Gemma 3 1B translates
  Hindi better than Qwen2.5 but is gated on Hugging Face (a sign-in and the Gemma Terms of Use),
  so Farhop cannot download it for you.
- Small models translate short field messages well enough to understand, not perfectly; names
  and numbers usually survive. Results are kept in memory for this run of the app (v1).

Measured on the test phones (2026-10-25): Bravo (OPPO, no AI) asking Alpha (Motorola, Gemini
Nano) over the radio: **1.4 s** end to end with Alpha on screen; with Alpha minimised the request
waited until Farhop was opened there and was answered 3 s later.

## Research

`reports/Offline mesh messenger techniques.md` is the literature review this
design follows (DTN routing, interruption-tolerant transfer, low-bitrate voice,
asynchronous PQ/forward-secret messaging, relay-abuse defences, battery,
private identification), with the raw cited notes in `research_notes/`.

## What is deliberately not here yet

- PRoPHET tie-breaking between relays and multi-bundle fragmentation (>24 KB payloads)
- Rotating recipient tags to hide `dst` from relays (see `docs/security.md`)
- AI answers while the helper's Farhop is closed (AICore does not allow it), or a helper queue that survives a restart
- A bundled speech model (whisper.cpp or similar) for phones without on-device recognition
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
├── audio/       PttEngine (capture, playback, jitter buffer), codecs, Transcriber (on-device STT)
├── data/        Room entities/DAOs, settings, read-side repository
├── service/     foreground MeshService
└── ui/          Compose screens, theme, components
docs/
├── architecture.md
├── protocol.md
└── security.md
```
