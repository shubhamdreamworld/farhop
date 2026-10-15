# Walkie mode — design

The owner asked whether "the full smartphone through the app becomes a walkie
talkie". This note is the answer in engineering terms: what the phone does,
which control does it, and where the code lives. The rule throughout is one
switch, one obvious control, zero setup.

## What the person sees

| Want | Do | Where |
|---|---|---|
| Phone becomes a walkie-talkie | Settings → Voice → **Walkie mode** switch | one sentence under it: "Hold the volume-down key to talk, even with the screen off or from a headset button." |
| Talk | hold the volume-down key (or the big button); tap once to keep the channel open, tap again to stop | anywhere in Farhop, lock screen, headset button |
| Pick who hears me | tap the channel name on the Walkie screen: friends and groups in one list | Walkie screen; the last channel is remembered |
| See what is going on with gloves on | Walkie screen: huge name, state ring, battery, link bars | Talk tab → **Open walkie** (full screen, stays on, works in landscape) |
| Hear what I just missed | **Replay** (last 20 s received) | Walkie screen |
| Noisy place | **Speaker / Earpiece** chip and **Loud** chip | Walkie screen |
| Hands-free | Settings → Voice → **Voice-activated (VOX)** + sensitivity slider, off by default | Settings |
| Radio feel | roger beep on release (toggle, on by default), chime when someone starts talking, buzz on key down / key up, "Busy" when someone else holds the channel | automatic |

## One key rule, everywhere

Every hardware control (volume key in the app, headset / Bluetooth media
button, the notification button) obeys the same rule so the help text is one
sentence:

* **Hold** → transmit while held.
* **Tap** (under 400 ms) → transmit until the next tap, at most 60 s.

The notification's button cannot sense a hold, so it is the tap rule only
("Talk" / "Stop"). The logic is `audio/WalkieKeyLogic.kt` (pure Kotlin,
unit-tested); the Android inputs are `MainActivity.onKeyDown/onKeyUp` (volume
key, only while Walkie mode is on, so volume works normally otherwise), a
platform `MediaSession` for `KEYCODE_HEADSETHOOK` / `MEDIA_PLAY_PAUSE` /
`MEDIA_PLAY` / `MEDIA_STOP`, and `MeshService.ACTION_TALK_TOGGLE` for the
notification.

## Channels = groups

A channel is an existing group. Transmitting to a channel sends the same
encrypted frames to every member that currently has a direct, mutual link
(each link has its own voice key, so `PttEngine` just fans the frame out to a
list of endpoints — no new protocol, nothing under `mesh/` or `protocol/`
changes). Members out of range do not hear it live; after release the burst
can be sent as a group text through the mesh exactly like a normal group
message ("Send as message"). A single friend is a channel of one.

## Where the code lives

```
audio/WalkiePrefs.kt        own DataStore file ("walkie") so data/ is untouched
audio/WalkieKeyLogic.kt     tap/hold/latch state machine         (tested)
audio/VoxGate.kt            threshold + hang-over gate           (tested)
audio/ReplayBuffer.kt       20 s PCM ring of the last reception  (tested)
audio/LinkQuality.kt        0..4 bars from frame loss + age      (tested)
audio/Tones.kt              roger / chime / busy beeps, generated, no assets
audio/AudioRoute.kt         speaker / earpiece / loud (max volume, restored after)
audio/WalkieController.kt   the one object the UI, activity, service and media
                            session talk to; owns target, key logic, VOX, tones
audio/PttEngine.kt          + fan-out to N endpoints, + VOX capture, + replay,
                            + per-burst quality, + chime hook
ui/walkie/WalkieScreen.kt   the full-screen layout
ui/talk/TalkScreen.kt       "Open walkie" entry
ui/settings/SettingsScreen  Walkie mode switch + sub-options
service/MeshService.kt      MINIMAL: notification Talk/Stop action, public
                            visibility while Walkie mode is on, microphone
                            foreground type so capture works screen-off
```

## Background and lock-screen capture

Android 14+ only lets a microphone foreground service *start* while the app is
visible. `MeshService` therefore re-promotes itself with the microphone type
whenever Walkie mode is on and the app is in the foreground; once promoted,
capture keeps working with the screen off or from the lock screen. If the
service was never promoted (Walkie mode turned on, app killed, service
restarted from the background), the headset button still works as soon as the
app has been opened once.

## Guard-rails kept

* Theme tokens only (`MaterialTheme.farhop`), glow only on live elements,
  touch targets ≥ 48 dp (Walkie buttons are 56–220 dp), animations ≤ 250 ms.
* Half-duplex stays: while someone is talking the key gives a busy buzz and
  does nothing; no barge-in.
* Every latch has a 60 s cut-off; VOX stops 700 ms after speech ends and is
  off by default with a clear label.
* Privacy: the mesh notification only becomes visible on the lock screen while
  Walkie mode is on, and it shows the channel name, never message content.
