package com.app.aisheildme.namtran.tier3_negotiator.router

import javax.inject.Inject

/** The four industries the negotiator has agents for. */
enum class Industry { HEALTHCARE, BANKING, RETAIL, INSURANCE }

/**
 * Where a user message goes: an industry, an intent within it, the slots pulled out of the text,
 * and how sure the router is (0..1). [Route.UNKNOWN] means nothing matched.
 */
data class Route(
    val industry: Industry?,
    val intent: String,
    val slots: Map<String, String> = emptyMap(),
    val confidence: Float,
) {
    val isUnknown: Boolean get() = industry == null || intent == UNKNOWN_INTENT

    companion object {
        const val UNKNOWN_INTENT = "UNKNOWN"
        val UNKNOWN = Route(industry = null, intent = UNKNOWN_INTENT, confidence = 0f)
    }
}

/** Maps what the user typed to a [Route]. Week 2 adds the rule router, week 3 the Gemini Nano router. */
fun interface IntentRouter {
    suspend fun route(text: String): Route
}

/** Routes everything to [Route.UNKNOWN]. Kept for tests that need a router with no opinions. */
class StubRouter @Inject constructor() : IntentRouter {
    override suspend fun route(text: String): Route = Route.UNKNOWN
}
