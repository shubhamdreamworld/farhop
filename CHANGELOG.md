# Changelog

Release notes for each shipped version are in `docs/release-notes-<version>.md`; this file
carries what has changed since the last one.

## 0.4.2 (versionCode 8, schema 8) — 30 October 2026

**0.4.2 is signed with a new key; uninstall the previous version before installing.** (The old
signing key is on another machine; the owner chose a fresh key for this and later builds.)

### Privacy
- **Google's usage-reporting transport is out of the APK.** Up to 0.4.0 the build carried
  `com.google.android.datatransport:transport-{api,runtime,backend-cct}` ("Firelog"), pulled in by
  the Play-services Code Scanner and by ML Kit (Gemini Nano), through which those libraries report
  their use to Google. Now: the Code Scanner is gone (below), the transport is excluded from every
  configuration, and the eleven classes ML Kit still calls by name at start-up are provided by a
  no-op stub (`app/src/main/java/com/google/android/datatransport/`) with no network, storage or
  scheduling code at all (`TransportStubTest`: ML Kit's exact call sequence completes; no
  `java.net` / `android.net` / HTTP reference anywhere in the package). The release dependency
  tree has no `datatransport` entry; in the release APK the only `datatransport` names are the
  stub's, `firebaselogging` / `transport-backend-cct` / `clearcut` / Code Scanner strings are 0,
  and the three remaining `firelog` strings are ML Kit's own option names (`enableFirelog`,
  `firelogEventType`). ML Kit's `firebase-components` and `firebase-encoders*` stay: they are its
  dependency injection and record serialisation, not transport. README "What touches the
  internet" is rewritten accordingly.
- **The QR scanner is Farhop's own** (`ui/qr/ScanActivity.kt`, `QrDecoder.kt`): a CameraX
  viewfinder and ZXing (`com.google.zxing:core`, already used to draw the codes) read the code on
  the phone. The Play-services Code Scanner (`play-services-code-scanner`, which also brought
  `mlkit:common`, `vision-common`, `barcode-scanning-common`) is removed, as is the
  `com.google.mlkit.vision.DEPENDENCIES` manifest hint. Same flow as before (Add a friend → Scan
  their code; a contact's Scan theirs; trip packs); one visible change: Farhop asks for the
  **Camera** permission the first time you scan, and says what to do if you refuse it.
  `QrZxingTest` draws a contact card and a trip pack as QR codes and reads them back through the
  decoder, including a 960×720 camera-sized frame.

### Fixed
- **An app update can no longer wipe the database.** `MeshDatabase.build` asked Room for
  `fallbackToDestructiveMigration(dropAllTables = true)`, so any schema change without a
  migration path silently dropped every table: contacts, keys, groups, messages, bundles. The
  fallback is gone. Schemas 3→8 were already auto-migrations; every version's schema has been
  frozen under `app/schemas/` since the first build (`exportSchema = true`), and
  `MeshDatabase.MIGRATIONS` is where hand-written ones go from now on. Only the two
  development-only schemas (1 and 2, from 2026-10-15, before 0.1.0 shipped at schema 5) may
  still be dropped, by an explicitly scoped `fallbackToDestructiveMigrationFrom(…, 1, 2)`.
- `MigrationTest` (androidTest, `androidx.room:room-testing`) replays the chain from every
  frozen schema to the latest and checks a 0.1.0 contact survives; `MeshDatabaseSchemaTest`
  (unit) fails the build if an unscoped destructive fallback comes back, if a schema version
  is not frozen, or if a version has no path to the next.

### Documentation
- README: "What touches the internet", written from the merged debug manifest and the
  network calls in the code (only the optional model download and Google's own Play
  services / AICore traffic).
- Codec2 / low-bitrate voice over BLE L2CAP marked **Later** (owner's decision, 30 Oct 2026)
  in the README and `docs/feature-research-2026-10.md`; not being built.
- `ai/ModelShare.kt` (phone-to-phone model sharing) is noted as pending the owner's other
  machine; it was never committed and is not re-implemented here.

## 0.4.0 and earlier
See `docs/release-notes-0.4.0.md`, `0.3.2`, `0.3.1`, `0.3.0`, `0.2.1`, `0.2.0`, `0.1.0`.
