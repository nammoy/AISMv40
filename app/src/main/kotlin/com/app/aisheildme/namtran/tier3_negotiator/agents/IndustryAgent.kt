package com.app.aisheildme.namtran.tier3_negotiator.agents

import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskHandler
import com.app.aisheildme.namtran.tier3_negotiator.router.Industry
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentKey
import com.app.aisheildme.namtran.tier3_negotiator.router.Route

/**
 * One agent per industry. It declares the intents it handles (by name; the agent catalog defines them); for each it declares the vault data
 * it reads ([TaskHandler.needs]), and it reads only what the policy gate allowed.
 */
interface IndustryAgent : TaskHandler {
    val industry: Industry
    val intents: Set<IntentKey>

    fun handles(route: Route): Boolean =
        route.industry == industry && intents.any { it.name == route.intent }
}
