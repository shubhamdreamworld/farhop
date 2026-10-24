# Farhop — work log (handoff notes)

Last updated: 2026-10-25. Written so another agent or Claude account can take over mid-task.
Read this first, then `README.md`, `docs/feature-research-2026-10.md` and `docs/research-mode.md`.

## What Farhop is

An offline Android mesh messenger and walkie-talkie: Nearby Connections (Bluetooth/Wi-Fi) plus
Wi-Fi Aware, store-carry-forward DTN bundles, end-to-end encryption with forward secrecy and
post-quantum (ML-KEM), and no server or account. Kotlin + Compose, minSdk 29.

The owner is doing PhD research on top of it: learned routing on real phones, gossip learning,
and tiered on-device AI over the mesh.

## Ground rules (owner's standing instructions)

- **Never `git push` or run `gh` from the Bash tool.** The `gh` account there is the wrong one (pindgrid). Push or pull only from the owner's terminal tabs (`mcp__terminal__run_in_terminal`; there `gh` = shubhamdreamworld). Repo: `shubhamdreamworld/farhop` (private).
- **Test on the owner's real phones over USB, not the emulator.**
- **Farhop's passcode:** the debug apps use the `pin` in `app/src/androidTest/java/app/farhop/field/TwoPhoneTest.kt`. Unlocking takes a few seconds; wait before retrying, because **5 wrong tries erase the app**. Never tap "Forgot it? Erase".
- **No surveillance features:** no keystroke inference, and no sensing of people who haven't consented.

## Build and test

```
JAVA_HOME=/d/tools/jdk17 ./gradlew :app:testDebugUnitTest              # 110 unit tests, all passing
JAVA_HOME=/d/tools/jdk17 ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

**Two-phone field test** (real radios). Install both APKs with `adb install -r -g`, then run on both phones at once:

```
adb -s ZA223NJWQQ       shell am instrument -w -e role A -e class app.farhop.field.TwoPhoneTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
adb -s MN8XRKXSEUOVU8Z9 shell am instrument -w -e role B -e class app.farhop.field.TwoPhoneTest app.farhop.debug.test/androidx.test.runner.AndroidJUnitRunner
```

Step timings are logged under the logcat tag `TWOPHONE`. Use `svc power stayon true` while testing, and `false` afterwards.

**Devices:**

| Phone | Serial | Android | Role | Notes |
|---|---|---|---|---|
| Motorola Edge 70 Pro | `ZA223NJWQQ` | 16 | A "Alpha" | Has Google AICore with Gemini Nano (`nano-v4-fast`, 8,192 tokens): the tier-A "smart" phone. USB; wireless pairing also done, but its port changes. |
| OPPO CPH2251 | `MN8XRKXSEUOVU8Z9` | 13 | B "Bravo" | Tier C (no built-in AI) |

On 2026-10-25 the owner had every Farhop package uninstalled on both phones. Only `app.farhop.debug` and `.debug.test` are installed now. Research mode is on with study code `TEST-0001`.

## Done (committed locally, not pushed)

| Commit | What |
|---|---|
| e4877ba | **Research mode:** an opt-in, pseudonymous on-device event log, exported as a zip with a ONE simulator trace (`app/farhop/research/`, `docs/research-mode.md`) |
| d95ffa1 | **Smart scanning (beta):** Thompson sampling over a Poisson arrival model picks the background scan rest period (`mesh/ScanLearner.kt`, Settings → Battery, off by default) |
| 4876132 | **Two bug fixes found on real phones:** (1) relay (spray) copies were counted as handed over before the radio confirmed, so room messages were lost when a link dropped; (2) the walkie END marker overtook the last audio frames, so the listener stayed "busy" and could not talk back |
| 21e286e | Notes from the first two-phone run: all steps pass, 54 of 54 bundles matched across both phones' logs, median receipt 1.9 s |

## In progress: AI over the mesh (tier A helps tier C)

**Verified so far:**
- The ML Kit Prompt API dependency (`com.google.mlkit:genai-prompt:1.0.0-beta4`) is added.
- `app/src/androidTest/java/app/farhop/ai/AiProbeTest.kt` runs on the Motorola: Gemini Nano is AVAILABLE and translated a field message into Hindi in 2.5 s.

**Key finding:** AICore refuses requests from apps in the background ("ErrorCode 30: Background usage is blocked"). So a helper phone can only answer while Farhop is open on its screen. Requests should therefore wait as sealed DTN bundles until the helper's app is in the foreground.

**Planned v1 design (not written yet):**
- **Protocol** (`protocol/Wire.kt`):
  - `BundleKind.AI_REQUEST = 17` and `AI_RESPONSE = 18`, both at priority 2.
  - An optional `Payload.ai: AiJob` field: id, task, text, target language, result, error, model, ms. The CBOR decoder already ignores unknown keys, so this stays compatible.
- **`app/farhop/ai/MeshAi.kt`:**
  - The Gemini Nano status, and `runLocal(task, text, target)`.
  - A queue of friends' requests, drained while `AppContainer.appForeground` is true.
- **Engine:**
  - Turn `localCaps` into a provider and add the `ai1` capability when Nano is available and the new setting "Help friends with my phone's AI" is on (default off).
  - In `deliver()`, handle `AI_REQUEST` and `AI_RESPONSE` from **mutual friends only**.
  - Add `sendAiRequest` and `sendAiResponse`, sealed to that friend with copies = 1.
- **UI:** in `ui/chat/ChatScreen.kt`, the `Bubble` long-press menu gets "Translate to Hindi" and "Translate to English". Run locally if this phone has AI, otherwise send to a linked friend whose `peerCaps` contain `ai1`. Show the result under the bubble (in memory for v1).
- **Research log:** `ai_request` and `ai_response` events (local or remote, latency).
- **Test:** the OPPO asks the Motorola to translate. The Motorola must have Farhop in the foreground; `ActivityScenario.launch(MainActivity)` does that in a test.

## Next, after the AI feature

From `docs/feature-research-2026-10.md`:
- An on-device contact predictor (routing groundwork for paper #1).
- RL / bandit routing compared on real phones.
- Offline "Find My" through mesh sightings.
- An SMS / internet gateway.
- Fall detection and a check-in timer.
- Smaller voice notes (Opus at 6–8 kbps).
- A day-long research data collection, with smart scanning on one phone and off on the other.

**A side observation to look into:** "sketch undecodable; falling back to Bloom" shows up even between two phones running the same build. Probably the sketch overflows when a phone holds many bundles, but this hasn't been confirmed.

## Related projects on this machine

- `D:\dhaal`: the Dhaal browser (its own `WORKLOG.md`).
- `D:\tunewell`: the Tunewell music player.
- `D:\apps-site`: a website for Tunewell and Dhaal (not deployed).
