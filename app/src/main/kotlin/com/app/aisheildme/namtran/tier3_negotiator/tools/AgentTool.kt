package com.app.aisheildme.namtran.tier3_negotiator.tools

import com.app.aisheildme.namtran.tier3_negotiator.policy.PolicyDecision

/**
 * One compiled capability a workflow step can call (Phase 2, step 2.0c). What a tool may touch
 * (vault domain, data categories, side effect, approval) is declared in its `tool_registry` row;
 * the code that does the work is bound in Hilt under that row's `impl_key`.
 *
 * Tools never decide consent: they read only through a consent-checked reader built from
 * [ToolCall.consent], which the caller has already narrowed to the tool's declared categories.
 */
interface AgentTool {
    suspend fun invoke(call: ToolCall): ToolResult
}

/**
 * One call of a tool. [consent] is the orchestrator's policy decision for the step, narrowed to
 * the categories the tool declares (null when nothing was allowed). [args] are the step's inputs
 * after slot values were filled in; inputs with no value are left out.
 */
data class ToolCall(
    val taskId: String,
    val userId: Long,
    val consent: PolicyDecision?,
    val args: Map<String, String>,
)

/**
 * What a tool produced: the text for the user, and how many vault records it is based on
 * ([records] of kind [recordNoun], e.g. "appointment"), for the answer's provenance line.
 */
data class ToolResult(val text: String, val records: Int, val recordNoun: String)
