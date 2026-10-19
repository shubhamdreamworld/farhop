# Farhop 0.3.1

**Fixes**
- Messages could be lost right after a link came up: every radio now waits for the engine before it starts delivering events. Found by the new on-device two-phone test suite (11 tests: pairing, friend requests, text with delivery receipts, photo with lost slices, voice note, delete for everyone, rooms, SOS, radar ping, link drop and recovery).
- SOS no longer crashes on Android 10 and 11 phones, and it waits for the location permission before firing so the first call carries a position.
- Hold to talk on the Field tab now talks to the friend picked on the Talk tab instead of bouncing back.
- Detail logs stay on in release builds so field problems can be traced.

**Easier to use**
- "Nearby" is now **People**, with one switch: *Let new people find me*.
- A **Farhop is off · Turn on** banner appears above the tabs whenever the mesh is stopped.
- Chats shows friend requests and chats first; rooms last.
- Settings is grouped as Privacy, Voice, Field, Battery, Security and Advanced, each row one sentence.
- Help, onboarding and the field checklist use the same plain words.
