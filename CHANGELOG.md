# Changelog

Release notes for each shipped version are in `docs/release-notes-<version>.md`; this file
carries what has changed since the last one.

## Unreleased (after 0.4.0, schema 8)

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
