package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.TermRule

/**
 * A value the router can pull out of the user's text and pass to the agent. Slots stay in code:
 * each needs an extractor ([SlotExtractor]) and a validator ([com.app.aisheildme.namtran.tier3_negotiator.llm.JsonGuard]).
 * [help] is the line the routing prompt shows the model for this slot. A slot not [forModel] is read by the rules only
 */
enum class Slot(val key: String, val help: String, val forModel: Boolean = true) {
    /** A relative time range: today, tomorrow, this_week, next_week, this_month, last_month. */
    TIME_RANGE(
        "time_range",
        "time_range: one of today, tomorrow, yesterday, this_week, next_week, last_week, this_month, next_month, last_month",
    ),

    /** A doctor's surname, from "Dr. Patel" or "doctor Patel". */
    DOCTOR_NAME("doctor_name", "doctor_name: the doctor's surname only, e.g. Patel"),

    /** Whose money: business, personal or all (bank accounts and transactions marked business or personal). */
    PURPOSE("purpose", "purpose: business, personal or all; only when the user says whose money (e.g. business spending)", forModel = false),
    ;

    companion object {
        fun fromKey(key: String): Slot? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Names one intent: what a [Route] carries and what an agent's code refers to. What the intent
 * means (slots, read-only, matching terms, description) comes from the agent catalog.
 */
data class IntentKey(val industry: Industry, val name: String)

/**
 * One thing the user can ask for, as the agent catalog defines it. [readOnly] intents are answered
 * from the vault; the others lead to an outward-facing workflow that needs the user's approval.
 */
data class IntentSpec(
    val industry: Industry,
    val name: String,
    /** In the order the catalog lists them. */
    val slots: Set<Slot>,
    val readOnly: Boolean,
    /** Plain-language meaning, shown to Gemini Nano in the routing prompt. */
    val description: String,
    /** The rule router's matching terms. */
    val terms: TermRule,
) {
    val key: IntentKey get() = IntentKey(industry, name)
}

/**
 * The intents the router may return, built from one [AgentCatalog] snapshot (Phase 2, step 2.0b;
 * before that this was a hard-coded list). Both routers may only return an intent listed here, or
 * [Route.UNKNOWN]; the Nano router's JSON output is checked against it.
 *
 * Only enabled intents of enabled agents are listed, in seed order; since 2.0f that includes agents
 * defined only in configuration. Intent names are unique across agents (the validator reports
 * duplicates; the first one wins).
 */
class IntentSchema(val catalog: AgentCatalog) {

    val all: List<IntentSpec> = run {
        val industries = catalog.agents.filter { it.enabled }.associate { it.code to Industry(it.code) }
        catalog.intents.filter { it.enabled }.mapNotNull { intent ->
            val industry = industries[intent.agentCode] ?: return@mapNotNull null
            IntentSpec(
                industry = industry,
                name = intent.name,
                slots = intent.slots.mapNotNull(Slot::fromKey).toSet(),
                readOnly = intent.readOnly,
                description = intent.description,
                terms = intent.terms,
            )
        }
    }

    private val byKey: Map<IntentKey, IntentSpec> = all.associateBy { it.key }
    private val byName: Map<String, IntentSpec> = all.reversed().associateBy { it.name }

    /** The agents with at least one listed intent. */
    val agents: Set<Industry> = all.map { it.industry }.toSet()

    /** The intent with this industry and name, or null if the schema has none. */
    fun find(industry: Industry?, name: String): IntentSpec? = industry?.let { byKey[IntentKey(it, name)] }

    fun find(key: IntentKey): IntentSpec? = byKey[key]

    /** The intent with this name in any industry, or null. */
    fun named(name: String): IntentSpec? = byName[name]

    /**
     * True when [route] is allowed by the schema: either [Route.UNKNOWN], or a listed intent whose
     * slots are all ones that intent declares.
     */
    fun isValid(route: Route): Boolean {
        if (route.isUnknown) return route.industry == null && route.intent == Route.UNKNOWN_INTENT
        val spec = find(route.industry, route.intent) ?: return false
        val allowed = spec.slots.map { it.key }.toSet()
        return route.confidence in 0f..1f && route.slots.keys.all { it in allowed }
    }

    companion object {
        val EMPTY = IntentSchema(AgentCatalog.EMPTY)
    }
}

/** Hands out the current [IntentSchema]. The app's one follows the agent catalog, including Agent Lab reloads. */
fun interface IntentSchemaSource {
    suspend fun current(): IntentSchema
}
