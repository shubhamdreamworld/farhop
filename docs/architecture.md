# Architecture

Farhop is five layers with one-way dependencies. Nothing above the transport
knows which radio is in use; nothing below the engine knows what a message is.

```
┌──────────────────────────────────────────────────────────────┐
│ UI (Compose)          Chats · Chat · Nearby · Talk · Contact · Settings
├──────────────────────────────────────────────────────────────┤
│ MessagesRepository    read side: decrypts bodies, joins conversations, message requests
│ PttEngine             AudioRecord → 20 ms frames → engine.sendVoice (or → Transcriber → engine.sendText)
├──────────────────────────────────────────────────────────────┤
│ MeshEngine            presence, LinkAuth, SessionChains, bundle store, spray routing, summaries, acks, voice, PowerPolicy
├──────────────────────────────────────────────────────────────┤
│ Transport             start/stop · setDiscovery · rotateName · connect · send(bytes) · events
│   └ NearbyTransport   Google Nearby Connections, Strategy.P2P_CLUSTER
├──────────────────────────────────────────────────────────────┤
│ Android               Bluetooth · BLE · Wi-Fi · Keystore · Room · AudioRecord/Track · SpeechRecognizer · BatteryManager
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
  database, transport, engine, PTT engine, and the `appForeground` flag.
- `MeshService` is a foreground service of type `connectedDevice`. It starts the
  engine, keeps it alive when the activity is backgrounded, posts private
  notifications, and feeds the engine battery level / charging / screen state
  from sticky broadcasts. Stopping the mesh stops the service.
- The engine consumes transport events sequentially on one coroutine, so link
  state needs only a small mutex; database work is suspend-based via Room.

## Power policy

The research behind this is in `reports/`: on phones the BLE *scan* is the
only continuously expensive thing a mesh does; advertising is below
measurement noise and crypto is <0.1 % of the radio budget. So:

| Tier | When | Scan schedule |
|---|---|---|
| ACTIVE | charging, app in foreground with screen on, "Reachable" mode, or a 10-min boost | continuous |
| BALANCED | screen on, app in background | 10 s on / 20 s off |
| BACKGROUND | screen off | 3 s on / 27 s off, rest ×1.5 per empty cycle up to 2 min |
| SAVER | battery ≤ 20 % or "Saver" mode | 3 s on / 57 s off, up to 5 min |
| ULTRA | battery ≤ 10 % | advertise only |

`PowerPolicy` is pure; `MeshEngine.powerLoop` applies it by toggling
`Transport.setDiscovery`, adds ±10 % jitter, resets the stretch the moment a
peer is found or a link exists, wakes early when inputs change, and re-rolls the
advertised name once per 15-minute presence epoch. Advertising never stops, so a
phone that *is* scanning can still find a resting one.

Every tier except ACTIVE also runs the transport in **low power** mode:
Nearby's `setLowPower(true)` on advertising, discovery and new connections,
which restricts the radio to Bluetooth Low Energy (no classic Bluetooth, no
Wi-Fi bandwidth upgrades) and `ConnectionType.NON_DISRUPTIVE` so the phone's
Wi-Fi is never flipped onto a hotspot. BLE moves text bundles fine; voice and
large transfers happen in ACTIVE (foreground or charging) where full radios are
allowed. What the app deliberately does *not* do: switch Bluetooth or Wi-Fi off
and on by itself — Android 10+ no longer lets apps do that, and with the radio
off there is no mesh to stay in.

## Data

| Table | Holds |
|---|---|
| `contacts` | peers we have met: name, signing/DH keys, KEM key + QR-bound hash, verified/blocked/accepted, how we met, avatar hue |
| `messages` | one row per text, body encrypted with the storage Keystore key, delivery state |
| `bundles` | every DTN bundle held (ours or carried): serialized frame, hops, spray copies, mode, expiry, origin, forward count |
| `handoffs` | (bundle, peer) pairs already offered, so a bundle is never re-sent to a peer; anonymous links use a per-session token |
| `encounters` | who we linked with and how much moved, pruned after 7 days |
| `chains` | per-contact forward-secret key chains: Keystore-wrapped key of the oldest retained period |

## Flows

**Link up** → transport `Connected` → PROBE exchange (pairwise presence tags, no
identity) → one of: sealed HELLO to a recognised contact / clear HELLO between two
discoverable strangers / RELAY_HELLO for an anonymous relay-only link → AUTH →
`SessionChains.establish` from the ephemeral root → SUMMARY exchange (Bloom of
held ids + Bloom of delivered ids) → `pushBundles`. Later `HAVE` frames record
handoffs and advance message state (SENT or RELAYED).

**Send text** → `MeshEngine.sendText` resolves the recipient's layers (chain
key if we ever linked, KEM key if we hold it), seals a padded bundle with
`copies = sprayCopies` → stores it (origin LOCAL) and a `messages` row (QUEUED)
→ `pushBundles` to every ready link: direct delivery first, then binary spray
(half the copies) to relaying peers that don't already have it.

**Receive bundle** → structural checks → dedup → if for us: resolve chain key,
open, store message (RECEIVED; a *request* if the sender is not accepted), send
signed ACK bundle back into the mesh → else if relaying is on and within
per-source / per-peer / untrusted-pool / global budgets: store with `hops+1`,
offer to other links immediately.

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

## Routing policy (v2)

Direct delivery first, then **binary Spray-and-Wait** (default 4 copies, max 8)
to relaying peers, bounded by `maxHops` (default 7), expiry, Bloom-filtered
offers, and the budgets above. This is the strategy the literature finds most
consistent on overhead, energy and latency for sparse human-mobility networks
(see `reports/`). Not yet implemented from the report: a PRoPHET-style
encounter-probability tie-breaker when several relays are available, and
multi-bundle fragmentation for payloads above 24 KB.
