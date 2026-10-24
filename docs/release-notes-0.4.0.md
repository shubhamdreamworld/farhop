# Farhop 0.4.0

AI that works without internet, safety timers, and SOS that says where you are. Tested on two real phones over Bluetooth and Wi-Fi (a Motorola Edge 70 Pro with Gemini Nano and an OPPO without built-in AI).

**AI, on your phone or a friend's (new)**
- Long-press a message: **Translate to Hindi**, **Translate to English** or **Summarize**. The answer shows under the message.
- Your phone answers itself if it has Google's built-in Gemini Nano, or a model you downloaded in Settings → AI (Qwen2.5 1.5B recommended, or the smaller 0.5B; both can be installed and switched).
- A phone with neither asks a mutual friend's phone over the mesh — no internet. The friend must have switched on "Help friends with my phone's AI" (off by default), and Farhop must be open on their screen (Google allows Gemini Nano only in the foreground); until then the request waits safely. On the test phones: 1.4 s with the helper open, and answered 3 s after it came back on screen when it was minimised.
- Honest limit: the downloaded models are much weaker than Gemini Nano, especially Hindi → English.

**Safety (new, beta, off by default)**
- **Check-in timer:** set "I'm OK" for a time; if you don't confirm, your chosen contacts get an alert over the mesh (tested: alert 11 s after a 10 s timer; all-clear 1 s).
- **Fall detection:** a hard fall followed by stillness asks if you're OK, then alerts your chosen contacts. Only for yourself; nobody else is sensed.

**SOS**
- SOS now always says where you are: coordinates, accuracy (e.g. ±13 m) and how old the fix is, with **Open in maps** and **Copy**. If the position is missing it says why (for example, the phone's Location switch is off). Arrives in 1–3.5 s.
- Repeat SOS and check-in alerts can read GPS in the background.
- A friend's "SOS from <name>" is no longer replaced by an anonymous "SOS nearby".

**Under the hood**
- Phones no longer fall back to the slower summary ("sketch undecodable") because of old, expired messages.
- Relay copies are counted only after the radio confirms them, so room messages aren't lost when a link drops.
- The walkie no longer stays "busy" after the other side stops talking.
- Smart scanning (beta, Settings → Battery) learns how long to rest between background scans.
- Research mode (opt-in): a pseudonymous on-device mesh log, exported as a zip.

Everything except the optional model download works with no internet.
