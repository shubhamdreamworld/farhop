# Farhop — work log (handoff notes)

Last updated: 2026-10-30 (clone E:\meeraventures\apps\farhop on the 16 GB PC; see "30 Oct 2026" below). Before that 2026-10-25 (end of day). Written so another agent or Claude account can take over mid-task.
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
JAVA_HOME=/d/tools/jdk17 ./gradlew :app:testDebugUnitTest              # 150 unit tests, all passing (30 Oct 2026; on this PC JAVA_HOME="/c/Program Files/Microsoft/jdk-17.0.20.8-hotspot")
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
| 852b9ac | **AI over the mesh v1:** tier A (Gemini Nano, Motorola) helps tier C (OPPO) with sealed AI_REQUEST/AI_RESPONSE bundles, mutual friends only, answered while the helper's Farhop is on screen; tier B = a Qwen2.5 model downloaded into Farhop (MediaPipe). OPPO asking Motorola: 1.4 s end to end |
| 190950c | Summaries describe only unexpired bundles (fixes "sketch undecodable" between same-build phones) |
| d24b0fa | **Check-in timer and fall detection (beta)**, for the user themselves, off by default |
| c66a3d0 | SOS position: says why it is missing, shows it properly, keeps the friend's alert |
| 3ba2f55 | **Readable Hindi from the downloaded Qwen models** (`ByteLevel.repair` for byte-level BPE pieces and lost lead bytes, `trimRepeats` for loops), both models selectable in Settings → AI with a tick on installed ones and "Recommended" on the default, and the **benchmark** (docs/research-mode.md, "On-device AI benchmark"). 139 unit tests pass |

## State on 2026-10-25 (end of day)

- **Both models are on the OPPO**, SHA-256 checked against Hugging Face, in `/sdcard/Android/data/app.farhop.debug/files/models/`: `qwen2.5-0.5b-instruct-q8.task` (546,660,344 bytes, `e608953f…2fd2`) and `qwen2.5-1.5b-instruct-q8.task` (1,597,913,616 bytes, `8d867a7c…42e0`). No partial download is left on the PC; nothing needs resuming.
- **Benchmark (OPPO, `AiModelTest -e ai bench`, 5 messages each way):** 1.5B first 8.3 s with loading, warm median 4.4 s, max 11.0 s, gist kept in about half; 0.5B first 5.6 s, warm median 2.9 s, max 4.7 s, Hindi→English refused or invented 5 of 5. **Default stays Qwen2.5 1.5B** (quality first). English→Hindi now comes out as real Devanagari with both models (verified on the OPPO with the code of 3ba2f55).
- Both phones: `svc power stayon false` set, phone lock file deleted. Both are on campus Wi-Fi (IITRPR) with internet; the Motorola also has mobile data on.
- **Owner action needed:** the system **Location** switch is OFF on both phones. Turn it on (Settings → Location) on both, or SOS and check-in alerts carry no position.

### Uncommitted work in progress (not built yet)

Internet-free model install, started after the owner's "all communication should be internet free". The working tree has it (the committed tree does not):
- `protocol/Wire.kt`: `BundleKind.MODEL_OFFER = 19`, `MODEL_ACCEPT = 20` (priority 1), `Payload.model: ModelOffer { spec, bytes, sha256, token[16], decline }`.
- `mesh/MeshEngine.kt`: `ModelOfferEvent`, the `modelOffers` flow, `deliver()` passes MODEL_OFFER/ACCEPT from mutual friends only, `sendModelOffer()` (1 copy, 10 min TTL).
- `transport/NearbyTransport.kt`: `pause()` / `resume()` lend the Nearby radio to another strategy (links drop, every call is ignored until resume, the mesh restarts if it was running).
- `ai/LocalModel.kt`: `LocalModelSpec.bytes` + `sha256` (the published files), `identify()`, `byName()`, public `fileOf()`, `install(input, total, expected)` (copy + SHA-256, keeps only a known file), `importFrom(uri)`, an `installing` progress flow, downloads also verified by SHA-256, `sha256Hex()`.
- `ai/ModelShare.kt` (new, untracked): offer → accept → both phones `nearby.pause()` → a separate `P2P_POINT_TO_POINT` + `ConnectionType.DISRUPTIVE` link on the service `app.farhop.model.v1` (endpoint names = 16 hex of SHA-256(token, "S"/"R"), strangers rejected) → one FILE payload → the receiver hashes it and installs only the exact known file → "ok"/"bad" back → `nearby.resume()`. Stall watchdog 90 s, link timeout 60 s.
- **Not done yet:** the wiring in `AppContainer` (`val modelShare by lazy { ModelShare(app, scope, nearby, localModel) { engine } }`, plus `e.modelOffers.collect { modelShare.onEvent(it) }` in `engineLazy`); the UI (Settings → AI: "Import model file" with `ActivityResultContracts.OpenDocument` and `ownActivityInFront = true`; "Share model with a nearby friend" with a picker of linked mutual friends; a progress line; a global offer dialog in `FarhopApp`, because the Motorola's AI card hides the model section); unit tests (`identify`, `tag`, a `ModelOffer` CBOR round trip, a refused unknown file); an instrumented `ModelShareTest`; docs (protocol.md v2.4, README).


## 30 Oct 2026 — database safety, internet audit, docs (this PC, no phone)

Done on the `E:\meeraventures\apps\farhop` clone (committed locally, not pushed; no keystore here,
so only a debug APK was built). See `CHANGELOG.md`.

- **Data-loss fix.** `MeshDatabase.build` asked for `fallbackToDestructiveMigration(dropAllTables =
  true)`: the next schema change without an auto-migration would have wiped contacts, keys and
  messages on every phone. Removed. Schemas 1–8 were already frozen in `app/schemas/`; 3→8 are
  auto-migrations; `MeshDatabase.MIGRATIONS` holds hand-written ones from now on. Only schemas 1
  and 2 (dev phones, 15 Oct, before 0.1.0 shipped at schema 5) keep a scoped
  `fallbackToDestructiveMigrationFrom(true, 1, 2)`. Tests: `MeshDatabaseSchemaTest` (unit, 4) and
  `MigrationTest` (androidTest, `room-testing`, schemas served as test assets) — **run
  `:app:connectedDebugAndroidTest` on a phone once**; it has not run here.
- **Lint:** 0 errors now (two `MissingPermission` errors fixed with explicit checks in
  `MeshService` and `NetworkDoctor`); 55 warnings, 7 hints remain.
- **Merged manifest / internet:** `INTERNET` comes from MapLibre and Google's
  `transport-backend-cct`, `ACCESS_NETWORK_STATE` from MapLibre and `play-services-nearby`. The
  Firelog transport (`com.google.android.datatransport:*`) is a direct dependency of
  `play-services-code-scanner`, `mlkit:common`, `vision-common` and `genai-prompt`. **Not
  excluded** (ML Kit start-up references it; a crash in the QR scanner or tier A could not be
  checked without a phone). Written up in README "What touches the internet"; the owner decides
  whether to replace the Code Scanner with ZXing (already in the APK) and make Gemini Nano
  optional, which would remove it.
- **`ai/ModelShare.kt` is NOT here.** The phone-to-phone model sharing described under
  "Uncommitted work in progress" above (ModelShare.kt, the `MODEL_OFFER`/`MODEL_ACCEPT` kinds in
  `Wire.kt`, `NearbyTransport.pause()/resume()`, the `LocalModel.install/importFrom` changes) was
  never committed and exists only in the working tree on the owner's other machine (`D:\farhop`).
  It was deliberately **not re-implemented** here, to avoid two diverging versions: commit it
  there first, then pull.
- **Codec2 / low-bitrate voice over BLE L2CAP: Later** (owner's decision, 30 Oct). Marked in
  README "What is deliberately not here yet" and in `docs/feature-research-2026-10.md` #5.
- **Hindi BPE (item 1 below):** looked at again. "िजिटल" loses its consonant because the engine
  dropped the whole token that carried "ड" — the byte is absent from the output, so no decoder
  can put it back; `ByteLevel.repair` is correct for what it receives. Left as is. A model-side
  fix (a different `.task` build or a repetition/temperature setting) is the only route.
- **README "What touches the internet"** written from the merged manifest and the code (item 6
  below), without the airplane-mode citation: that run has not happened.

## 30 Oct 2026 (later) — Google's Firelog transport removed; own QR scanner; 0.4.2 (this PC, no phone)

Owner's decision: the brand promise "no telemetry" must be literally true. Committed locally on
`main`, not pushed. See `CHANGELOG.md` 0.4.2 and README "What touches the internet".

- **Code Scanner → own scanner.** `play-services-code-scanner` removed (took `mlkit:common` 18.11.0
  via it, `vision-common`, `barcode-scanning-common` and the `com.google.mlkit.vision.DEPENDENCIES`
  manifest hint with it). New `ui/qr/ScanActivity.kt` (CameraX 1.6.2 `PreviewView` + `ImageAnalysis`,
  back camera, 1280×720 analysis, KEEP_ONLY_LATEST) and `ui/qr/QrDecoder.kt` (ZXing `QRCodeReader`
  on the Y plane, `ALSO_INVERTED`). `Qr.scan(context)` keeps its signature; the result goes through
  `ScanActivity.pending` (a `CompletableDeferred`). New `ScanResult.CameraDenied`; both callers
  (`AddFriendSheet`, `ContactScreen`) say how to allow the camera. Manifest: `CAMERA` permission,
  `camera.any required=false`, the activity (`Theme.Farhop`). `ownActivityInFront` is still set so
  the auto-lock does not fire on return.
- **Gemini Nano without the transport.** `configurations.all { exclude(group =
  "com.google.android.datatransport") }` plus the no-op stub in
  `app/src/main/java/com/google/android/datatransport/` (11 Java files; what ML Kit calls was read
  from `javap -c` of `mlkit_common.zzsp/zzsm/zzsn` and `mlkit_genai_prompt.zzavi/zzave/zzavh`: only
  `TransportRuntime.initialize/getInstance/newFactory(Destination)`, `CCTDestination.INSTANCE
  .getSupportedEncodings()`, `Encoding.of`, `TransportFactory.getTransport(4 args)`,
  `Transport.send`, `Event.ofTelemetry`; no cast to a transport internal). `firebase-components`
  (ML Kit DI, 13 classes) and `firebase-encoders*` (ML Kit's own record serialisation, 210 + 252
  classes) are not transport-only and stay. R8: `-keep class com.google.android.datatransport.** { *; }`.
- **Verified here:** 150 unit tests pass (143 + `TransportStubTest` 4 + `QrZxingTest` 3);
  `lintDebug` 0 errors / 55 warnings; `lintVitalRelease` passes inside `assembleRelease`; release
  tree has 0 `datatransport|firelog|code-scanner` lines; release `classes.dex`: `firebaselogging`
  0, `transport-backend-cct` 0, `clearcut` 0, Code Scanner names 0, `firelog` 3 (ML Kit's
  `enableFirelog` / `firelogEventType` option names), `com/google/android/datatransport/` = the 14
  stub class names only; merged release manifest: no transport service/receiver, `INTERNET` from
  MapLibre only, `CAMERA` added (ours). Debug APK 274.7 MB, unsigned release 96.1 MB.
- **Not verified (no phone):** the scanner on a real camera (both Add-friend and Contact → Scan
  theirs, and a trip pack), and that Gemini Nano on the Motorola still answers with the stub (the
  bytecode says it will; a first-use crash would show in logcat as `NoSuchMethodError` /
  `NoClassDefFoundError` under `com.google.android.datatransport`).
- **0.4.2 / versionCode 8**, `docs/release-notes-0.4.2.md`. New signing key (see README "Build").

## To do next (tomorrow), in this order

1. **Hindi BPE fix:** done and committed (3ba2f55), verified on the OPPO. One open point: a few vowel signs still lose their consonant when the engine drops a whole token (e.g. "िजिटल"). Leave it unless a better fix is obvious.
2. **1.5B download + benchmark + default:** done (both models on the OPPO, hashes checked; the default is 1.5B). Optional: extend the bench to 10 messages each way (it has 5 + 5 now) and re-run it once; maybe try a better prompt for Hindi→English.
3. **Model switching check on the OPPO:** not run yet. Add an `AiModelTest -e ai switch` test: Settings → Built-in AI → tap "Qwen2.5 0.5B", check `localModel.spec`, the "✓" and no "Recommended."; translate once; tap "Qwen2.5 1.5B", check "Recommended."; translate once (no reinstall).
4. **Internet-free model import + phone-to-phone sharing:** finish the uncommitted work above. Then test sharing OPPO → Motorola with the 0.5B (record the time, the MB/s, and whether Nearby reported HIGH bandwidth), and the import with a copy of a model plus a random file that must be refused. Keep the online download as an optional third way, and keep the INTERNET permission (DownloadManager needs it).
5. **All two-phone suites on both phones:** `:app:testDebugUnitTest`, then TwoPhoneTest, AiMeshTest, SafetyTest and SosTest, all green. Then an **airplane-mode run** of TwoPhoneTest and AiMeshTest with no internet: mobile data off, Wi-Fi not joined to any network, Bluetooth and Wi-Fi radios on. Changing those phone settings: the owner does it, or gives an explicit go-ahead in chat, and they are restored afterwards.
6. **README "what touches the internet":** only the optional model download (Settings → AI → Download) and Google's own Play services / AICore updates for Gemini Nano. Everything else (messages, voice, walkie, SOS, AI over the mesh, model import and sharing) works with the internet off; cite the airplane-mode run.
7. **Owner action:** turn **Location** on on both phones.
8. Update this file and commit.

## Later

From `docs/feature-research-2026-10.md`:
- An on-device contact predictor (routing groundwork for paper #1).
- RL / bandit routing compared on real phones.
- Offline "Find My" through mesh sightings.
- An SMS / internet gateway.
- Smaller voice notes (Opus at 6–8 kbps).
- A day-long research data collection, with smart scanning on one phone and off on the other.

## Related projects on this machine

- `D:\dhaal`: the Dhaal browser (its own `WORKLOG.md`).
- `D:\tunewell`: the Tunewell music player.
- `D:\apps-site`: a website for Tunewell and Dhaal (not deployed).
