package com.app.aisheildme.namtran.tier3_negotiator.config.seed

import android.content.Context
import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentConfigDao
import java.security.MessageDigest

/** Seed files shipped in the APK under `assets/agent_config/`. */
class AssetConfigSource(private val context: Context) : AgentConfigSource {
    override fun read(path: String): String =
        context.assets.open("$ROOT/$path").bufferedReader(Charsets.UTF_8).use { it.readText() }

    companion object {
        const val ROOT = "agent_config"
    }
}

/**
 * Keeps the config database in step with the seed files. It rebuilds the database when the
 * manifest's `config_version` or the content of any seed file differs from what was loaded last
 * time (so an edited file is picked up even if someone forgot to bump the version), and otherwise
 * leaves it alone. A rebuild replaces everything in one transaction: a failure leaves the previous
 * configuration in place.
 */
class AgentConfigSeeder(
    private val dao: AgentConfigDao,
    private val source: AgentConfigSource,
) {
    sealed interface Outcome {
        val configVersion: Int

        data class UpToDate(override val configVersion: Int) : Outcome
        data class Rebuilt(override val configVersion: Int, val previousVersion: Int?) : Outcome
    }

    suspend fun seedIfNeeded(): Outcome {
        val manifest = AgentConfigSeedParser.readManifest(source)
        val hash = contentHash(manifest)
        val storedVersion = dao.meta(AgentConfigDao.META_CONFIG_VERSION)?.toIntOrNull()
        val storedHash = dao.meta(AgentConfigDao.META_CONTENT_HASH)
        if (storedVersion == manifest.configVersion && storedHash == hash) {
            return Outcome.UpToDate(manifest.configVersion)
        }
        val rows = AgentConfigSeedParser.parse(source)
        dao.replaceAll(rows, contentHash = hash)
        return Outcome.Rebuilt(rows.configVersion, storedVersion)
    }

    private fun contentHash(manifest: SeedManifest): String {
        val digest = MessageDigest.getInstance("SHA-256")
        (listOf(AgentConfigSeedParser.MANIFEST) + manifest.files).forEach { path ->
            digest.update(path.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(source.read(path).toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
