package com.app.aisheildme.namtran.tier3_negotiator.config

import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentConfigRows
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeedParser
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSource
import java.io.File

/** The real seed files, read straight from the source tree (JVM tests run in the module directory). */
object RealSeed : AgentConfigSource {
    private val root = File("src/main/assets/agent_config")

    override fun read(path: String): String = File(root, path).readText()

    val rows: AgentConfigRows by lazy { AgentConfigSeedParser.parse(this) }
    val catalog: AgentCatalog by lazy { AgentCatalog.from(rows) }
}

/** Seed files held in memory; [files] can be changed between loads. */
class MapSource(val files: MutableMap<String, String>) : AgentConfigSource {
    override fun read(path: String): String = files[path] ?: throw java.io.FileNotFoundException(path)

    companion object {
        fun of(vararg files: Pair<String, String>) = MapSource(mutableMapOf(*files))

        /** A copy of the real seed files, to change in a test. */
        fun copyOfReal(): MapSource {
            val manifest = RealSeed.read(AgentConfigSeedParser.MANIFEST)
            val paths = listOf(AgentConfigSeedParser.MANIFEST) + AgentConfigSeedParser.readManifest(RealSeed).files
            return MapSource(paths.associateWith { if (it == AgentConfigSeedParser.MANIFEST) manifest else RealSeed.read(it) }.toMutableMap())
        }
    }
}
