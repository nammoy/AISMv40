package com.app.aisheildme.namtran.tier3_negotiator.router

import javax.inject.Inject

/**
 * The agent a route goes to: an `agent_registry.agent_code`. Until step 2.0f this was an enum of the
 * four industries; now any agent defined in the catalog can be routed to, so adding an agent needs
 * no code change. The four built-in agents keep their constants.
 */
@JvmInline
value class Industry(val name: String) {
    override fun toString(): String = name

    companion object {
        val HEALTHCARE = Industry("HEALTHCARE")
        val BANKING = Industry("BANKING")
        val RETAIL = Industry("RETAIL")
        val INSURANCE = Industry("INSURANCE")

        /** The built-in agents (others come from the catalog). */
        val entries: List<Industry> = listOf(HEALTHCARE, BANKING, RETAIL, INSURANCE)
    }
}

/** Which stage of routing produced a [Route]. */
enum class RouteSource {
    /** The rule router was confident enough on its own. */
    RULES,

    /** The rules were unsure and Gemini Nano decided. */
    NANO,

    /** The rules were unsure and Nano could not help (not ready, too slow or invalid), so the rules' answer stands. */
    RULES_FALLBACK,
}

/**
 * Where a user message goes: an industry, an intent within it, the slots pulled out of the text,
 * and how sure the router is (0..1). [Route.UNKNOWN] means nothing matched. [source] and [note]
 * say how the route was reached; they are for display and diagnostics and never change what an
 * agent does.
 */
data class Route(
    val industry: Industry?,
    val intent: String,
    val slots: Map<String, String> = emptyMap(),
    val confidence: Float,
    val source: RouteSource = RouteSource.RULES,
    val note: String? = null,
) {
    val isUnknown: Boolean get() = industry == null || intent == UNKNOWN_INTENT

    companion object {
        const val UNKNOWN_INTENT = "UNKNOWN"
        val UNKNOWN = Route(industry = null, intent = UNKNOWN_INTENT, confidence = 0f)
    }
}

/** Maps what the user typed to a [Route]. The app uses [HybridRouter]: rules first, Gemini Nano when unsure. */
fun interface IntentRouter {
    suspend fun route(text: String): Route
}

/** Routes everything to [Route.UNKNOWN]. Kept for tests that need a router with no opinions. */
class StubRouter @Inject constructor() : IntentRouter {
    override suspend fun route(text: String): Route = Route.UNKNOWN
}
