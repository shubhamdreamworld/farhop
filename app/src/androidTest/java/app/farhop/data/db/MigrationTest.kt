package app.farhop.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Replays the migration chain against the frozen schemas in `app/schemas/` (served to this test
 * as assets, see `app/build.gradle.kts`). It opens a plain SQLite file, not a SQLCipher one: the
 * migrations are the same SQL either way, and the cipher is not what is under test.
 *
 * When a schema change lands: bump `MeshDatabase.VERSION`, add the migration (auto or in
 * `MeshDatabase.MIGRATIONS`), build once so Room writes the new `N.json`, then add a test here
 * that puts a row into the previous version and reads it back after `runMigrationsAndValidate`.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), MeshDatabase::class.java)

    /** The auto-migration chain starts at schema 3 (1 and 2 never shipped). */
    @Test
    fun chainFromFirstMigratableSchemaToLatest() {
        helper.createDatabase(TEST_DB, 3).close()
        helper.runMigrationsAndValidate(TEST_DB, MeshDatabase.VERSION, true, *MeshDatabase.MIGRATIONS).close()
    }

    /** What a phone that installed 0.1.0 (schema 5) and never updated carries today. */
    @Test
    fun contactSurvivesFromFirstShippedSchema() {
        helper.createDatabase(TEST_DB, MeshDatabase.FIRST_SHIPPED_SCHEMA).use { db ->
            // Columns of `contacts` at schema 5, from schemas/…/5.json.
            db.execSQL(
                "INSERT INTO contacts (nodeId, name, signPub, dhPub, verified, blocked, firstSeenAt, lastSeenAt, hue, consentMine, consentTheirs, metVia, statusAt) " +
                    "VALUES ('a1', 'Alpha', x'02', x'03', 1, 0, 1, 1, 0.5, 1, 1, 0, 0)",
            )
        }
        helper.runMigrationsAndValidate(TEST_DB, MeshDatabase.VERSION, true, *MeshDatabase.MIGRATIONS).use { db ->
            db.query("SELECT name, starred FROM contacts").use { c ->
                c.moveToFirst()
                assertEquals("Alpha", c.getString(0))
            }
        }
    }

    /** Every frozen version from the chain start upgrades to the latest. */
    @Test
    fun everyFrozenVersionUpgrades() {
        for (v in 3 until MeshDatabase.VERSION) {
            val name = "$TEST_DB-$v"
            helper.createDatabase(name, v).close()
            helper.runMigrationsAndValidate(name, MeshDatabase.VERSION, true, *MeshDatabase.MIGRATIONS).close()
        }
    }

    private companion object {
        const val TEST_DB = "migration-test.db"
    }
}
