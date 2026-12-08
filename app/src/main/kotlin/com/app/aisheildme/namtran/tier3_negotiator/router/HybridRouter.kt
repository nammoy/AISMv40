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
 * Both stages use the same [IntentSchema] snapshot for one message, taken from the agent catalog.
 * Nano's answers are cached for the last [CACHE_SIZE] messages, so routing the same text twice
 * (for example a screen previewing a route, then submitting it) costs one model call; the cache is
 * dropped when the catalog changes.
 */
@Singleton
class HybridRouter @Inject constructor(
    private val rules: RuleRouter,
    private val nano: NanoRouter,
    private val schemas: IntentSchemaSource,
) : IntentRouter {

    private val cache = object : LinkedHashMap<String, Route>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Route>?) = size > CACHE_SIZE
    }
    private var cacheSchema: IntentSchema? = null
    private val cacheLock = Mutex()

    override suspend fun route(text: String): Route {
        val schema = schemas.current()
        val ruled = rules.classify(text, schema)
        if (ruled.confidence >= RuleRouter.CONFIDENT) return ruled.copy(source = RouteSource.RULES)

        val key = text.trim().lowercase()
        cacheLock.withLock {
            if (cacheSchema !== schema) {
                cache.clear()
                cacheSchema = schema
            }
            cache[key]
        }?.let { return it }

        val outcome = nano.route(text, schema)
        val nanoRoute = outcome.route
        val chosen = when {
            nanoRoute == null ->
                ruled.copy(source = RouteSource.RULES_FALLBACK, note = outcome.note)
            nanoRoute.isUnknown && !ruled.isUnknown ->
                // Nano found nothing but the rules had a (tied) guess: keep the guess, flagged as unsure.
                ruled.copy(source = RouteSource.RULES_FALLBACK, note = "Gemini Nano found no intent; kept the rules' guess")
            else ->
                nanoRoute.withDatesFrom(text, schema).withPurposeFrom(text, schema).copy(source = RouteSource.NANO, note = "Gemini Nano, ${outcome.millis} ms")
        }
        // Only cache real model answers; a failure (e.g. model still downloading) should be retried next time.
        if (nanoRoute != null) cacheLock.withLock { if (cacheSchema === schema) cache[key] = chosen }
        return chosen
    }

    /**
     * The model only knows the relative periods (today, last_month, ...): a specific date or month
     * in the text, read by the rules' extractor, fills or replaces its time_range.
     */
    private fun Route.withDatesFrom(text: String, schema: IntentSchema): Route {
        val spec = schema.find(industry, intent) ?: return this
        if (Slot.TIME_RANGE !in spec.slots) return this
        val found = SlotExtractor.extract(text, Normalized.of(text), setOf(Slot.TIME_RANGE))[Slot.TIME_RANGE.key] ?: return this
        val specific = found.startsWith("date:") || found.startsWith("month:")
        return if (specific || Slot.TIME_RANGE.key !in slots) copy(slots = slots + (Slot.TIME_RANGE.key to found)) else this
    }

    /** Whose money (business / personal / all) is read by the rules from the user's words, not left to the model. */
    private fun Route.withPurposeFrom(text: String, schema: IntentSchema): Route {
        val spec = schema.find(industry, intent) ?: return this
        if (Slot.PURPOSE !in spec.slots) return this
        val found = SlotExtractor.purpose(Normalized.of(text))
        return if (found != null) copy(slots = slots + (Slot.PURPOSE.key to found)) else copy(slots = slots - Slot.PURPOSE.key)
    }

    companion object {
        const val CACHE_SIZE = 32
    }
}
