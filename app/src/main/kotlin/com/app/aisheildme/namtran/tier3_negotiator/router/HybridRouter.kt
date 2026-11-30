package com.app.aisheildme.namtran.tier3_negotiator.router

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The app's router. The rules answer first; when they are confident ([RuleRouter.CONFIDENT] or
 * more) the model is never called. Otherwise Gemini Nano decides, and if Nano is not ready, too
 * slow or gives an invalid reply, the rules' answer stands. Routing therefore always works, with
 * or without the model.
 *
 * Nano's answers are cached for the last [CACHE_SIZE] messages, so routing the same text twice
 * (for example a screen previewing a route, then submitting it) costs one model call.
 */
@Singleton
class HybridRouter @Inject constructor(
    private val rules: RuleRouter,
    private val nano: NanoRouter,
) : IntentRouter {

    private val cache = object : LinkedHashMap<String, Route>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Route>?) = size > CACHE_SIZE
    }
    private val cacheLock = Mutex()

    override suspend fun route(text: String): Route {
        val ruled = rules.classify(text)
        if (ruled.confidence >= RuleRouter.CONFIDENT) return ruled.copy(source = RouteSource.RULES)

        val key = text.trim().lowercase()
        cacheLock.withLock { cache[key] }?.let { return it }

        val outcome = nano.route(text)
        val nanoRoute = outcome.route
        val chosen = when {
            nanoRoute == null ->
                ruled.copy(source = RouteSource.RULES_FALLBACK, note = outcome.note)
            nanoRoute.isUnknown && !ruled.isUnknown ->
                // Nano found nothing but the rules had a (tied) guess: keep the guess, flagged as unsure.
                ruled.copy(source = RouteSource.RULES_FALLBACK, note = "Gemini Nano found no intent; kept the rules' guess")
            else ->
                nanoRoute.copy(source = RouteSource.NANO, note = "Gemini Nano, ${outcome.millis} ms")
        }
        // Only cache real model answers; a failure (e.g. model still downloading) should be retried next time.
        if (nanoRoute != null) cacheLock.withLock { cache[key] = chosen }
        return chosen
    }

    companion object {
        const val CACHE_SIZE = 32
    }
}
