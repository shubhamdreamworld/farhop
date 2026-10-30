package app.farhop.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the rule that an update never wipes the database (contacts, keys and messages live
 * nowhere else). Room's own classes cannot run on the JVM, so this checks the two things that
 * can be checked without a phone: what the builder asks for, and that every schema version is
 * frozen under `app/schemas/` for `MigrationTest` to replay.
 */
class MeshDatabaseSchemaTest {
    private val module: File = listOf(File("."), File("app")).first { File(it, "src/main/java/app/farhop/data/db/MeshDatabase.kt").exists() }
    private val source: String = File(module, "src/main/java/app/farhop/data/db/MeshDatabase.kt").readText()
    private val schemas = File(module, "schemas/app.farhop.data.db.MeshDatabase")

    @Test
    fun builderNeverAsksForAnUnscopedDestructiveMigration() {
        assertFalse(
            "fallbackToDestructiveMigration(…) wipes every table on any schema change; migrate instead",
            Regex("""fallbackToDestructiveMigration\s*\(""").containsMatchIn(source),
        )
        assertFalse(
            "fallbackToDestructiveMigrationOnDowngrade is a wipe too",
            source.contains("fallbackToDestructiveMigrationOnDowngrade"),
        )
        assertTrue("every hand-written migration must be registered", source.contains("addMigrations(*MIGRATIONS)"))
    }

    @Test
    fun scopedDestructiveFallbackCoversOnlyPreReleaseSchemas() {
        val calls = Regex("""fallbackToDestructiveMigrationFrom\s*\(([^)]*)\)""").findAll(source).toList()
        assertEquals("one scoped fallback, for the two development-only schemas", 1, calls.size)
        val versions = Regex("""\b(\d+)\b""").findAll(calls[0].groupValues[1]).map { it.groupValues[1].toInt() }.toList()
        assertEquals(listOf(1, 2), versions)
        assertTrue(versions.all { it < MeshDatabase.FIRST_SHIPPED_SCHEMA })
        // Versions 1 and 2 have no migration path (the auto-migration chain starts at 3), which is why
        // they may be dropped; the moment one is written for them, this fallback must go.
        assertFalse(source.contains("AutoMigration(from = 1,"))
        assertFalse(source.contains("AutoMigration(from = 2,"))
    }

    @Test
    fun everySchemaVersionIsFrozen() {
        assertTrue(source.contains("exportSchema = true"))
        for (v in 1..MeshDatabase.VERSION) {
            assertTrue("schemas/…/$v.json is missing; build once so Room writes it, then commit it", File(schemas, "$v.json").exists())
        }
        assertFalse("a schema newer than VERSION is checked in; bump VERSION", File(schemas, "${MeshDatabase.VERSION + 1}.json").exists())
        val latest = File(schemas, "${MeshDatabase.VERSION}.json").readText()
        assertTrue(Regex(""""version"\s*:\s*${MeshDatabase.VERSION}\b""").containsMatchIn(latest))
    }

    @Test
    fun everyVersionFromTheChainStartHasAPathToTheLatest() {
        val auto = Regex("""AutoMigration\(from = (\d+), to = (\d+)\)""").findAll(source).map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }.toList()
        val manual = Regex("""Migration\((\d+),\s*(\d+)\)""").findAll(source).map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }.toList()
        val steps = (auto + manual).toSet()
        for (from in 3 until MeshDatabase.VERSION) {
            assertTrue("no migration from schema $from to ${from + 1}", (from to from + 1) in steps)
        }
    }
}
