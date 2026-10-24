package app.farhop.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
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
    version = 8,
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
         * Opens the SQLCipher-encrypted database with a key derived from the
         * vault's data key. Every table — contacts, keys, groups, bundles — is
         * ciphertext on disk; without the passcode the file is noise.
         */
        fun build(context: Context, key: ByteArray): MeshDatabase {
            System.loadLibrary("sqlcipher")
            return Room.databaseBuilder(context.applicationContext, MeshDatabase::class.java, NAME)
                .openHelperFactory(SupportOpenHelperFactory(key))
                // Pre-release: schema changes without an auto-migration wipe local data.
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}
