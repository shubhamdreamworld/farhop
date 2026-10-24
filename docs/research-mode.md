# Research mode

An opt-in, on-device log of how the mesh behaves on real phones: links, routing, scanning
and battery. It provides the data for studying learned routing, contact prediction and
energy-aware discovery (see `feature-research-2026-10.md`). It is off by default.

**Turn it on:** Settings → Advanced → Research mode. A consent screen explains what is
recorded before anything is written.

## What is recorded, and what is not

| Recorded | Never recorded |
|---|---|
| Link up / authenticated / anonymous / down, duration, bundles sent and received per link, radio (Nearby or Wi-Fi Aware) | Message text, photos, voice, file contents |
| Discovery events and duty-cycle windows (power tier, on/off times) | Names, keys, phone numbers |
| Bundle created (kind, size, copies, time to live, max hops) | Location |
| Hand-offs (to the destination or a relay, copies given, hops, radio confirmation) | Raw node, endpoint or bundle ids |
| Receptions (for me, duplicate, carried or not), deliveries (hops, delay), signed receipts (hops, delay), evictions | |
| Battery %, charging, screen, foreground (at most once a minute) | |
| App version, Android SDK, device model | |

**Pseudonyms.** Every id is replaced by HMAC-SHA256(study key, id), truncated to 12 bytes.
- The study key comes from the **study code** (Settings shows it; you can change it).
- Phones that enter the same code get matching pseudonyms, so their logs merge into one mesh-wide trace.
- Without the code, a pseudonym cannot be mapped back to a phone.
- Changing the code starts a fresh pseudonym space.

**Storage.** Daily `events-YYYYMMDD.ndjson` files in app-private storage.
- Capped at 64 MB; the oldest days are removed first.
- Excluded from backups, like all Farhop data.
- Wiped by Delete log and by Erase everything.

**Nothing is sent anywhere.** Export builds a zip, and the user shares it through the normal Android share sheet.

## Export contents

```
events/events-YYYYMMDD.ndjson   one JSON object per line: {"t": epoch ms, "e": event, ...}
one_connections.txt             ONE simulator StandardEventsReader trace ("<s> CONN 0 <peer> up|down"), this phone = host 0
metadata.json                   schema, app/Android version, device model, own pseudonym, study code fingerprint
README.txt                      field reference
```

The full field reference is in `README.txt` inside the export (and in `ResearchLog.kt`).

## Running a study

1. Pick a study code and give it to every participant. Each one sets it in Settings → Research mode → Study code.
2. Participants turn on research mode and use Farhop normally (or follow a script: walk, meet, send messages).
3. At the end, each participant taps Export and sends you the zip.
4. Merge: concatenate the `events/` files.
   - Pseudonyms match across phones, and `self` events say which pseudonym wrote which file.
   - Align clocks using pairs of `link_auth` events that two phones logged for the same link.
5. For the ONE simulator, renumber the hosts across phones' `one_connections.txt` using each file's `# host map` line.

## Known limits

- Times come from each phone's own clock (no NTP sync offline).
- Nearby Connections doesn't expose signal strength, so there's no RSSI yet.
- Only this phone's view is logged. A link seen from both ends appears in both phones' logs, which is what makes clock alignment possible.

## First two-phone run (2026-10-25)

Motorola Edge 70 Pro (Android 16, "Alpha") and OPPO CPH2251 (Android 13, "Bravo"), study code
TEST-0001, the full `TwoPhoneTest` (texts, room, photo, voice note, walkie on screen and minimised,
SOS, map, group, delete, deep sleep). All steps passed.

- **Pseudonyms line up:** each phone's `self` pseudonym equals the `peer` the other logged.
- **Nothing lost:** all 54 distinct bundles Alpha handed over appear in Bravo's `received` events, and every hand-off was radio-confirmed.
- **Receipt delay:** median 1.9 s (0.7–3.6 s, n = 13).

An earlier run on the same phones found two bugs, both now fixed:
- **Lost relay copies:** Bravo's log showed its link to Alpha dropping twice while Alpha logged no link-down, and a room message handed to Bravo was never `received`. Relay (spray) copies were counted as given before the radio confirmed delivery.
- **Walkie stuck busy:** the walkie END marker overtook the last audio frames, so the listener heard 54 of about 150 frames and then stayed "busy".
