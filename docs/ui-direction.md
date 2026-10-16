# Farhop UI direction — "26th-century", still one-tap simple

Research pass (2026-10-15, ~30 min) over Briar, Bridgefy, Meshtastic (app + MUI), Signal, Zello and
stock/Dribbble-style "sci-fi HUD" concepts. The aim was to find what those apps get right
about presence, push-to-talk, consent/trust states and dark accent-glow themes, and to adopt
only the pieces that keep Farhop trivially usable for someone who has never heard the word
"mesh".

## What the references taught us

| App / source | Takeaway |
|---|---|
| Meshtastic (MUI, node map, "nodes per hop") | Presence is a *picture*, not a list: nodes on a map/radar, brightness = closeness, hop count visible at a glance. Lists are secondary. |
| Bridgefy | A single number in the corner ("N people around you") is the fastest reassurance that the radio is alive. Unknown people are visibly different from contacts. |
| Zello | One huge circular PTT button; the **ring colour** is the state machine (idle / transmitting / receiving / busy). Must be readable with gloves. |
| Briar | Users expect "linked over Bluetooth" to show as *online* immediately; message state must be a glyph, not a toast. Gaps in Briar's UI are the things to avoid. |
| Signal | Message requests get an explicit accept step; "verified" is a mark the *user* sets, visually separate from any system badge; a key change blocks sending until re-verified. |
| Sci-fi HUD concepts | Near-black surfaces, one electric accent, thin hairlines, circular radar as hero element, glow only on what is *live*. The failure mode is decoration that hides affordances. |

## The 8 patterns Farhop adopts

1. **Void palette + two accents.** Surfaces are near-black blue-blacks (`#05080F → #1E2A48`). One electric accent (ion cyan `#2EF2FF`) means *live / direct / now*. One warm accent (solar amber `#FFB547`) means *waiting / carried by relay / needs you*. Violet stays reserved for *verified in person*, rose for danger. Nothing else gets colour, so colour is always meaning.
2. **Glow = alive.** Active elements (linked avatars, the status capsule, the selected tab, the PTT button while held) get a soft radial glow in their state colour. Idle things never glow. Glow is drawn behind the element so touch targets and text contrast are unchanged.
3. **Radar is the Nearby hero.** You are the centre. Linked phones orbit on the inner ring, phones still connecting on the outer ring. Dot brightness encodes trust: friends bright with a glow, recognised-but-not-yet-friends medium, relay-only links dim amber on the rim. Dots drift slowly (one orbit per minute) so the picture reads as live; the sweep keeps rotating only while the mesh is on. Tapping a dot opens that person.
4. **Zello-style PTT ring.** One 176 dp circle. Ring colour is the state: grey idle, cyan transmitting, amber recording-for-text, violet receiving. While held, a second ring pulses outward (900 ms loop) and the halo follows the mic level. The caption under the button says in words what will happen when you let go.
5. **Protection glyphs on bubbles.** Every outgoing bubble carries a tiny glyph row for how it is sealed: 🔒 static (sealed for this contact), ↻ ratchet (forward secret), ⬡ PQ (post-quantum). The chat header lock line spells the same thing out in plain English. Glyphs are 11 dp, muted, never red: they inform, they do not alarm. (They reflect the current sealing mode for the contact; per-message mode is not persisted and the data layer is out of scope here.)
6. **Consent states are banners with one obvious button.** "Wants to be friends → Accept / Block", "Waiting for them", "Not friends yet → Add friend". Amber tint, title + one sentence, buttons ≥48 dp. The composer explains itself when disabled.
7. **Short, interruptible motion.** All transitions ≤250 ms (nav 180/220, sheets default, state fades 200). Ambient loops (sweep, pulse, breathing dot) are paused when the system animator scale is 0 ("Remove animations"), so the UI is identical for reduced-motion users minus the movement.
8. **HUD chrome without HUD clutter.** Hairline card borders with a brighter top edge, section labels as tiny spaced capitals with a leading tick, monospace only for fingerprints and handles. No decorative corner brackets, no scan-lines, no text under 11 sp. Every existing feature stays reachable in the same number of taps.

## Walkie mode (added 2026-10-16)

The phone *is* the radio once **Settings → Voice → Walkie mode** is on; the Walkie screen
(Talk → Open walkie) is only the picture of it. See `docs/walkie-design.md` for the engineering.

- **One hardware rule.** Hold the talk key (volume-down, or volume-up if chosen) to talk; tap it
  to keep talking until the next tap (60 s cut-off). The same rule drives a headset / Bluetooth
  button and the notification's *Talk / Stop* button on the lock screen.
- **Channels are groups.** The channel name at the top of the Walkie screen is a friend or a
  group; tap it to pick. A group channel reaches every member in range at once, sealed per link.
  The last channel is remembered.
- **Glove layout.** Button 52 % of the shorter screen side, channel name 36 sp, caption in
  capitals, chips 56 dp tall, battery and four link bars top-right. Screen stays on; the layout
  turns sideways in landscape (info left, button right).
- **State is the ring, again.** Grey idle · cyan transmitting · amber recording-for-text or VOX
  armed · violet receiving / replay. Glow only while live. "BUSY" flashes amber when a key is
  pressed while someone else holds the channel; nothing transmits (no barge-in).
- **Radio sounds** (one toggle): roger beep on release, chime when a reception starts, two low
  buzzes for busy, plus haptic click on key-down and tick on key-up.
- **Replay** plays the last 20 s received. **Speaker / Earpiece** and **Loud** (speaker at full
  volume, restored afterwards) are chips on the Walkie screen because noisy places need them in
  one tap. **VOX** and its sensitivity slider live in Settings, off by default, clearly labelled.

## Guard-rails (what did *not* change)

- Plain English everywhere; no protocol words in primary text.
- Touch targets ≥48 dp (tabs, keypad keys 74 dp, action tiles, sheet rows).
- Tap counts: Chats→chat 1, Add friend 1, Nearby→person 1, Talk→hold 1, Settings→anything ≤2.
- No changes under `mesh/`, `protocol/`, `security/`, `data/`, `transport/`. Walkie mode touched
  `service/MeshService.kt` only for the notification's Talk/Stop button and the microphone
  foreground type; the wire protocol and crypto are untouched.

## Sources

- https://meshtastic.org/docs/software/meshtastic-ui/ · https://meshtastic.org/docs/software/android/user/
- https://blog.bridgefy.me/blog/how-does-the-bridgefy-app-work/
- https://support.zello.com/zw/using-the-ptt-button · https://vp0.com/blogs/zello-walkie-talkie-push-to-talk-ui
- https://code.briarproject.org/briar/briar/-/issues/2068
- https://support.signal.org/hc/articles/360007060632 · https://signal.org/blog/verified-safety-number-updates/
- https://proandroiddev.com/making-basicmarquee-modifier-more-accessible-8b3737307dee (reduced motion via `ANIMATOR_DURATION_SCALE`)
