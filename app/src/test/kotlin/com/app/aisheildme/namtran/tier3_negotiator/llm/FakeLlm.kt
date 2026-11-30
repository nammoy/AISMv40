package com.app.aisheildme.namtran.tier3_negotiator.llm

import com.app.aisheildme.namtran.tier2_vault.data.ai.OnDeviceAiStatus

/** An [LlmRuntime] that replays canned results in order and records every prompt it was given. */
class FakeLlm(
    vararg results: LlmResult,
    private val status: OnDeviceAiStatus = OnDeviceAiStatus.Ready,
) : LlmRuntime {

    private val queue = ArrayDeque(results.toList())
    val prompts = mutableListOf<String>()
    val temperatures = mutableListOf<Float>()

    fun enqueue(result: LlmResult) = queue.addLast(result)

    override suspend fun status(): OnDeviceAiStatus = status

    override suspend fun complete(prompt: String, temperature: Float, maxOutputTokens: Int, timeoutMs: Long): LlmResult {
        prompts += prompt
        temperatures += temperature
        return queue.removeFirstOrNull() ?: error("FakeLlm has no result left for call ${prompts.size}")
    }

    companion object {
        fun text(json: String) = LlmResult.Text(json, millis = 120)
    }
}
