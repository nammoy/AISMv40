package com.app.aisheildme.namtran.tier3_negotiator.config

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentConfigDatabase
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeedParser
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeeder
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AssetConfigSource
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AgentConfigSeederTest {

    private lateinit var db: AgentConfigDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AgentConfigDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After fun tearDown() = db.close()

    @Test fun first_run_builds_the_database_and_it_round_trips() = runTest {
        val outcome = AgentConfigSeeder(db.dao(), RealSeed).seedIfNeeded()
        assertEquals(AgentConfigSeeder.Outcome.Rebuilt(RealSeed.rows.configVersion, previousVersion = null), outcome)
        assertEquals(RealSeed.rows, db.dao().loadAll())
        assertEquals(RealSeed.catalog, AgentCatalog.from(db.dao().loadAll()))
    }

    @Test fun nothing_is_rebuilt_when_the_files_are_unchanged() = runTest {
        val seeder = AgentConfigSeeder(db.dao(), RealSeed)
        seeder.seedIfNeeded()
        assertEquals(AgentConfigSeeder.Outcome.UpToDate(RealSeed.rows.configVersion), seeder.seedIfNeeded())
    }

    @Test fun an_edited_file_is_picked_up_even_without_a_version_bump() = runTest {
        val source = MapSource.copyOfReal()
        val seeder = AgentConfigSeeder(db.dao(), source)
        seeder.seedIfNeeded()

        source.files["agents/insurance.json"] = source.files.getValue("agents/insurance.json")
            .replace("file a new insurance claim", "start a new insurance claim")
        assertEquals(AgentConfigSeeder.Outcome.Rebuilt(RealSeed.rows.configVersion, previousVersion = RealSeed.rows.configVersion), seeder.seedIfNeeded())
        assertEquals("start a new insurance claim", AgentCatalog.from(db.dao().loadAll()).intent("INSURANCE.FILE_CLAIM")!!.description)
    }

    @Test fun broken_files_keep_the_previous_configuration_and_report_why() = runTest {
        val source = MapSource.copyOfReal()
        val provider = AgentCatalogProvider(db.dao(), source, AgentCatalogValidator())
        assertTrue(provider.get().issues.isEmpty())

        source.files["agents/retail.json"] = "{ not json"
        val reloaded = provider.reload()
        assertEquals(19, reloaded.catalog.intents.size)
        assertTrue(reloaded.errors.single().message.startsWith("Seed files not loaded: agents/retail.json:"))
        assertEquals(4, reloaded.catalog.agents.count { it.enabled })
    }

    @Test fun no_configuration_at_all_gives_an_empty_catalog_not_a_crash() = runTest {
        val provider = AgentCatalogProvider(db.dao(), MapSource.of(), AgentCatalogValidator())
        val loaded = provider.get()
        assertTrue(loaded.catalog.agents.isEmpty())
        assertTrue(loaded.errors.any { "manifest.json" in it.message })
        assertTrue(loaded.errors.any { it.message == "No enabled agents" })
    }

    @Test fun an_agent_that_fails_validation_is_switched_off() = runTest {
        val source = MapSource.copyOfReal()
        // The first time_range slot in banking.json is SPENDING_SUMMARY's.
        source.files["agents/banking.json"] = source.files.getValue("agents/banking.json")
            .replaceFirst("\"slots\": [\"time_range\"]", "\"slots\": [\"merchant\"]")
        val loaded = AgentCatalogProvider(db.dao(), source, AgentCatalogValidator()).get()
        assertTrue(loaded.errors.joinToString(), loaded.errors.any { it.agentCode == "BANKING" && "merchant" in it.message })
        assertEquals(listOf("HEALTHCARE", "RETAIL", "INSURANCE"), loaded.catalog.agents.filter { it.enabled }.map { it.code })
    }

    @Test fun the_seed_files_are_packaged_as_app_assets() = runTest {
        val assets = AssetConfigSource(ApplicationProvider.getApplicationContext())
        assertEquals(RealSeed.read(AgentConfigSeedParser.MANIFEST), assets.read(AgentConfigSeedParser.MANIFEST))
        val loaded = AgentCatalogProvider(db.dao(), assets, AgentCatalogValidator()).get()
        assertTrue(loaded.issues.joinToString("\n"), loaded.issues.isEmpty())
        assertEquals(19, loaded.catalog.intents.size)
    }
}
