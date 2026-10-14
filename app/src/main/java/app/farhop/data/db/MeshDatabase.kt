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
    ],
    version = 1,
    exportSchema = true,
)
abstract class MeshDatabase : RoomDatabase() {
    abstract fun contacts(): ContactDao
    abstract fun messages(): MessageDao
    abstract fun bundles(): BundleDao
    abstract fun handoffs(): HandoffDao
    abstract fun encounters(): EncounterDao

    companion object {
        fun build(context: Context): MeshDatabase =
            Room.databaseBuilder(context.applicationContext, MeshDatabase::class.java, "mesh.db")
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
