package app.farhop.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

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
    ],
    version = 4,
    exportSchema = true,
    autoMigrations = [androidx.room.AutoMigration(from = 3, to = 4)],
)
abstract class MeshDatabase : RoomDatabase() {
    abstract fun contacts(): ContactDao
    abstract fun messages(): MessageDao
    abstract fun bundles(): BundleDao
    abstract fun handoffs(): HandoffDao
    abstract fun encounters(): EncounterDao
    abstract fun chains(): ChainDao
    abstract fun groups(): GroupDao

    companion object {
        fun build(context: Context): MeshDatabase =
            Room.databaseBuilder(context.applicationContext, MeshDatabase::class.java, "mesh.db")
                // Pre-release: schema changes wipe local data rather than migrate.
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
