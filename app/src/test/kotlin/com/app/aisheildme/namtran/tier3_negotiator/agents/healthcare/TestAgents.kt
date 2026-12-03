package com.app.aisheildme.namtran.tier3_negotiator.agents.healthcare

import com.app.aisheildme.namtran.tier3_negotiator.agents.GenericAgent
import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool

/** Agents as the app builds them from the real seed files, for JVM tests. */
object TestAgents {
    /** The Healthcare agent: healthcare.json's workflows run on [tools] (usually [HealthTools.all]). */
    fun healthcare(tools: Map<String, AgentTool>): GenericAgent =
        GenericAgent(RealSeed.catalog, RealSeed.catalog.agent("HEALTHCARE")!!, tools)
}
