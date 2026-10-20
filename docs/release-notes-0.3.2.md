# Farhop 0.3.2

A reliability release. Every feature was run on two real phones over Bluetooth and Wi-Fi (texts, rooms, photos, voice notes, live walkie on screen and minimised, SOS, map pins, groups, delete, screens off and deep sleep), plus a background run with both screens off and a message every two minutes (38 of 38 delivered over 75 minutes, 2–5 s each).

**Crashes fixed**
- Sending an SOS closed the app (the Bluetooth beacon was one byte too big). The first SOS now goes out at once with the last known position, and again when a fresh GPS fix arrives.
- Screens could freeze and get killed by Android ("not responding"), and drained the battery while open: chat, rooms, people, radar, map, SOS, talk and walkie screens kept re-reading the database on every redraw.
- Leaving a room, deleting a chat or leaving a group could crash during a screen change.
- One failing background task can no longer take the whole app (and the mesh) down.

**Messages and voice**
- Walkie sent no voice about half the time, and about half of all message hand-offs were wrongly counted as failed.
- A message written while two phones stayed linked waited for the next reconnect; now it goes at once.
- A link that came up on one phone only ("half-open") could swallow messages for days. Both phones now notice within 20 s, relink, and resend anything not yet confirmed.
- A connected phone could be marked "not connected" after a late radio event, leaving messages "Queued" behind a "Direct link".

**Finding each other**
- First contact took 13 s instead of about a minute in the last field test: phones no longer call each other at the same moment, a stuck attempt is cut after 20 s, the radio repairs itself after three failures instead of six, and leftover radio state from a previous run is cleared on start.

**Radar and map**
- Names on the radar and map were drawn in the wrong colour (often invisible).
- Friends still show without your own GPS fix, and anyone linked by radio right now shows close in.
- SOS shows red on imported maps.

**Staying reachable**
- After a restart, or if the phone kills Farhop in the background, a notification says *Farhop is off — enter your passcode*, instead of leaving you silently unreachable.
