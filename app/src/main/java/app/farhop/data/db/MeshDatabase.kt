package app.farhop.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        ContactEntity::class,
        MessageEntity::class,
        BundleEntity::class,
        HandoffEntity::class,
        EncounterEntity::class,
        SessionChainEntity::class,
        GroupEntity::class,
        GroupMemberEntity::class,
        GroupDeliveryEntity::class,
        MediaEntity::class,
        MediaChunkEntity::class,
        ChannelEntity::class,
        WaypointEntity::class,
        SosEventEntity::class,
    ],
    version = MeshDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [androidx.room.AutoMigration(from = 3, to = 4), androidx.room.AutoMigration(from = 4, to = 5), androidx.room.AutoMigration(from = 5, to = 6), androidx.room.AutoMigration(from = 6, to = 7), androidx.room.AutoMigration(from = 7, to = 8)],
)
abstract class MeshDatabase : RoomDatabase() {
    abstract fun contacts(): ContactDao
    abstract fun messages(): MessageDao
    abstract fun media(): MediaDao
    abstract fun channels(): ChannelDao
    abstract fun waypoints(): WaypointDao
    abstract fun sos(): SosDao
    abstract fun bundles(): BundleDao
    abstract fun handoffs(): HandoffDao
    abstract fun encounters(): EncounterDao
    abstract fun chains(): ChainDao
    abstract fun groups(): GroupDao

    companion object {
        const val NAME = "mesh.db"

        /**
         * The schema version. Every version's schema is frozen under `app/schemas/` (Room writes it
         * at build time, `exportSchema = true`), and every change needs a path from the previous
         * version: an `@AutoMigration` above when Room can work it out (new table, new nullable
         * column), or a hand-written [Migration] in [MIGRATIONS] when it cannot (renames, type
         * changes, data moves). `MigrationTest` (androidTest) runs the whole chain against the
         * frozen schemas; `MeshDatabaseSchemaTest` (unit) checks this file keeps those rules.
         */
        const val VERSION = 8

        /**
         * The oldest schema a build anyone installed has written. 0.1.0 (the first release) shipped
         * at schema 5; versions 1 and 2 only ever existed on the development phones on 2026-10-15
         * and have no migration path, so a database at one of those two versions may be dropped.
         * Nothing at [FIRST_SHIPPED_SCHEMA] or later may ever be dropped.
         */
        const val FIRST_SHIPPED_SCHEMA = 5

        /**
         * Hand-written migrations, in order. Empty today: 3→8 are auto-migrations. When a change
         * needs one, add `object : Migration(8, 9) { override fun migrate(db) { … } }` here, bump
         * [VERSION], build once so Room writes `schemas/…/9.json`, and extend `MigrationTest`.
         */
        val MIGRATIONS: Array<Migration> = emptyArray()

        /**
         * Opens the SQLCipher-encrypted database with a key derived from the
         * vault's data key. Every table — contacts, keys, groups, bundles — is
         * ciphertext on disk; without the passcode the file is noise.
         *
         * Contacts, keys and messages live only here (there are no backups), so an update must
         * never wipe it: there is no destructive fallback. A schema change without a migration
         * path makes Room refuse to open the database (an [IllegalStateException] at start), which
         * is loud in testing instead of silent data loss on a user's phone.
         */
        fun build(context: Context, key: ByteArray): MeshDatabase = configure(
            Room.databaseBuilder(context.applicationContext, MeshDatabase::class.java, NAME)
                .openHelperFactory(SupportOpenHelperFactory(key)),
        ).build()

        /** The migration policy, shared by the app and the tests. */
        fun configure(builder: Builder<MeshDatabase>): Builder<MeshDatabase> = builder
            .addMigrations(*MIGRATIONS)
            // Pre-release schemas only (see FIRST_SHIPPED_SCHEMA); never a shipped one.
            .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1, 2)
    }
}
