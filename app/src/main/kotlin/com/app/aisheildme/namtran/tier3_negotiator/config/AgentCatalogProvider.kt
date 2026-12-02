package com.app.aisheildme.namtran.tier3_negotiator.config

import android.util.Log
import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentConfigDao
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeeder
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The catalog the app runs with, what loading it found, and where it came from. */
data class LoadedCatalog(
    /** Agents with an ERROR issue are already switched off here. */
    val catalog: AgentCatalog,
    val issues: List<CatalogIssue>,
    val seed: AgentConfigSeeder.Outcome?,
) {
    val errors: List<CatalogIssue> get() = issues.filter { it.severity == CatalogIssue.Severity.ERROR }
}

/**
 * Loads the agent catalog once per process: brings the config database up to date with the seed
 * files, reads it, validates it, and switches off any agent with errors. Never throws: if the seed
 * files are broken it keeps the previously loaded configuration, and if there is none it returns
 * an empty catalog, reporting the problem either way.
 */
class AgentCatalogProvider(
    private val dao: AgentConfigDao,
    private val source: AgentConfigSource,
    private val validator: AgentCatalogValidator,
) {
    private val mutex = Mutex()

    @Volatile
    private var loaded: LoadedCatalog? = null

    suspend fun get(): LoadedCatalog = loaded ?: mutex.withLock { loaded ?: load().also { loaded = it } }

    /** Forgets the loaded catalog so the next [get] checks the seed files again (Agent Lab). */
    suspend fun reload(): LoadedCatalog = mutex.withLock { load().also { loaded = it } }

    private suspend fun load(): LoadedCatalog {
        val issues = mutableListOf<CatalogIssue>()
        val seed = try {
            AgentConfigSeeder(dao, source).seedIfNeeded()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Agent config seed failed", e)
            issues += CatalogIssue(CatalogIssue.Severity.ERROR, null, "Seed files not loaded: ${e.message}")
            null
        }

        val catalog = try {
            AgentCatalog.from(dao.loadAll())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Agent config read failed", e)
            issues += CatalogIssue(CatalogIssue.Severity.ERROR, null, "Config database unreadable: ${e.message}")
            AgentCatalog.EMPTY
        }

        issues += validator.validate(catalog)
        issues.forEach { Log.w(TAG, it.toString()) }
        return LoadedCatalog(catalog.disabling(AgentCatalogValidator.failingAgents(issues)), issues, seed)
    }

    private companion object {
        const val TAG = "AgentCatalog"
    }
}
