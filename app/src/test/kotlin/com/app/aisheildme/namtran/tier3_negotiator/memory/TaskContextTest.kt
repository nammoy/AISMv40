package com.app.aisheildme.namtran.tier3_negotiator.memory

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskContextTest {

    @Test fun json_round_trip() {
        val context = TaskContext()
            .withSlots(mapOf("service" to "physical therapy", "date" to "next week"))
            .withResult("policy", "PPO Gold")
            .withTurn(Speaker.USER, "Is it covered?")
            .withTurn(Speaker.ASSISTANT, "Yes")
        assertEquals(context, TaskContext.fromJson(context.toJson()))
    }

    @Test fun bad_or_empty_json_gives_an_empty_context() {
        listOf(null, "", "   ", "{not json", "[]", "{\"turns\": 5}").forEach {
            assertEquals("input: $it", TaskContext(), TaskContext.fromJson(it))
        }
    }

    @Test fun unknown_fields_are_ignored() {
        assertEquals(
            TaskContext(slots = mapOf("a" to "b")),
            TaskContext.fromJson("""{"slots":{"a":"b"},"addedLater":true}"""),
        )
    }

    @Test fun only_the_latest_turns_are_kept() {
        var context = TaskContext()
        repeat(TaskContext.MAX_TURNS + 5) { context = context.withTurn(Speaker.USER, "t$it") }
        assertEquals(TaskContext.MAX_TURNS, context.turns.size)
        assertEquals("t5", context.turns.first().text)
    }
}
