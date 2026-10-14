# Architecture

Farhop is five layers with one-way dependencies. Nothing above the transport
knows which radio is in use; nothing below the engine knows what a message is.

```
┌──────────────────────────────────────────────────────────────┐
│ UI (Compose)          Chats · Chat · Nearby · Talk · Contact · Settings
├──────────────────────────────────────────────────────────────┤
│ MessagesRepository    read side: decrypts bodies, joins conversations
│ PttEngine             AudioRecord → 20 ms frames → engine.sendVoice (or → Transcriber → engine.sendText)
├──────────────────────────────────────────────────────────────┤
│ MeshEngine            links, LinkAuth, bundle store, routing, acks, voice frames
├──────────────────────────────────────────────────────────────┤
│ Transport             start/stop · connect · send(bytes) · events
│   └ NearbyTransport   Google Nearby Connections, Strategy.P2P_CLUSTER
├──────────────────────────────────────────────────────────────┤
│ Android               Bluetooth · BLE · Wi-Fi · Keystore · Room · AudioRecord/Track · SpeechRecognizer
└──────────────────────────────────────────────────────────────┘
```

## Why Nearby Connections first

The project brief names Wi-Fi Direct as the primary link. Raw Wi-Fi Direct on
Android is a poor fit for a *mesh*: a phone can normally be in one P2P group at
a time, group-owner negotiation differs between vendors, and there is no
multi-link topology. Nearby Connections in `P2P_CLUSTER` mode gives every phone
several simultaneous links, chooses Bluetooth/BLE/Wi-Fi underneath, and handles
the vendor quirks. Its cost is a Google Play Services dependency, which is why
everything sits behind the `Transport` interface: a Wi-Fi Direct or Bluetooth
RFCOMM transport can be added for Play-less devices without touching the engine.

## Process model

- `AppContainer` (in `MeshApp`) holds the singletons: keystores, identity store,
  database, transport, engine, PTT engine.
- `MeshService` is a foreground service of type `connectedDevice`. It starts the
  engine, keeps discovery alive when the activity is backgrounded, and posts
  private notifications for incoming messages. Stopping the mesh stops the service.
- The engine consumes transport events sequentially on one coroutine, so link
  state needs only a small mutex; database work is suspend-based via Room.

## Data

| Table | Holds |
|---|---|
| `contacts` | peers we have met: name, both public keys, verified/blocked, stable avatar hue |
| `messages` | one row per text, body encrypted with the storage Keystore key, delivery state |
| `bundles` | every DTN bundle held (ours or carried), its serialized frame, hops, expiry, origin |
| `handoffs` | (bundle, peer) pairs already offered, so a bundle is never re-sent to a peer |
| `encounters` | who we linked with and how much moved, pruned after 7 days |

## Flows

**Send text** → `MeshEngine.sendText` seals a bundle for the contact → stores it
(origin LOCAL) and a `messages` row (QUEUED) → `pushBundles` to every authenticated
link: direct delivery first, then relay candidates if the peer relays.

**Link up** → transport `Connected` → Hello exchange → Auth exchange →
`authenticated` → contact upsert → `pushBundles`. Later `HAVE` frames from the
peer record handoffs and advance message state (SENT or RELAYED).

**Receive bundle** → structural checks → dedup → if for us: open, store message
(RECEIVED), send signed ACK bundle back into the mesh → else if relaying is on
and within quota: store with `hops+1`, offer to other links immediately.

**Voice** → `PttEngine` reads 20 ms PCM frames, runs them through an `AudioCodec`
(`OpusCodec` over MediaCodec when the peer advertised `voice-opus` and the encoder
started, else `PcmCodec`) and calls `engine.sendVoice`, which AEAD-seals each packet
with the link's voice key and a (talkId, seq) nonce. The receiver verifies, enforces
increasing seq per talk burst, decodes (Opus comes out at 48 kHz) and streams to
`AudioTrack`. A receiver without an Opus decoder drops the burst and logs once.

**Voice when out of range** → audio is far too large to relay (a 10 s Opus burst is
~30 KB against the 24 KB bundle cap, and relays would carry it blind), so the burst
becomes text instead. `PttEngine` keeps the first 60 s of every burst's PCM
(`BurstBuffer`, `lastBurst`). For a contact with no authenticated link the Talk screen
calls `startRecording(contactId)`: capture only, no frames sent, and on release
`sendLastBurstAsText()` runs. After a live burst the same call is behind the
"Send as message" chip. `Transcriber` wraps Android's on-device
`SpeechRecognizer` (API 33+: `createOnDeviceSpeechRecognizer`, `EXTRA_PREFER_OFFLINE`,
PCM pushed through a `ParcelFileDescriptor` pipe via `EXTRA_AUDIO_SOURCE`, all
recogniser calls on the main thread) and returns the best hypothesis, `""` for
silence, or `null` when recognition is unavailable or failed. The transcript goes out
as a normal TEXT bundle whose body starts with `VoiceText.PREFIX` ("🎙 "), so old
builds display it unchanged and new builds draw a mic glyph. On API 29–32 the
`EXTRA_AUDIO_SOURCE` path does not exist, so `Transcriber.available()` is false and
the Talk screen says so instead of recording. The language comes from
`MeshSettings.voiceTextLanguage` (BCP-47, "" = device locale);
`Transcriber.support()` asks the recogniser whether that language is installed,
downloadable or unsupported, which Settings → Voice shows as a pill.

## Routing policy (v1)

Direct delivery first, then epidemic-style hand-off to any relaying peer, bounded
by `maxHops`, expiry, a global storage quota and a per-peer quota (¼ of global).
No geographic or probabilistic routing yet: measure delivery success on real
walks first, then consider spray-and-wait.
