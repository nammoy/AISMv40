package com.app.aisheildme.namtran.tier3_negotiator.workflow

import com.app.aisheildme.namtran.tier3_negotiator.workflow.WorkflowCondition.Count
import com.app.aisheildme.namtran.tier3_negotiator.workflow.WorkflowCondition.Empty
import com.app.aisheildme.namtran.tier3_negotiator.workflow.WorkflowCondition.SlotPresent
import com.app.aisheildme.namtran.tier3_negotiator.workflow.WorkflowCondition.Yes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowConditionTest {

    @Test fun the_grammar_parses() {
        assertEquals(Empty("doctors"), WorkflowCondition.parse("empty(doctors)"))
        assertEquals(Count("doctors", ">=", 2), WorkflowCondition.parse(" count(doctors) >= 2 "))
        assertEquals(Count("doctors", "!=", 0), WorkflowCondition.parse("count(doctors)!=0"))
        assertEquals(SlotPresent("doctor_name", true), WorkflowCondition.parse("slot(doctor_name) present"))
        assertEquals(SlotPresent("doctor_name", false), WorkflowCondition.parse("slot(doctor_name) missing"))
        assertEquals(Yes("ok_to_share"), WorkflowCondition.parse("yes(ok_to_share)"))
    }

    @Test fun anything_else_is_refused() {
        listOf(
            "", "empty()", "empty(Doctors)", "count(x) > -1", "count(x) => 2", "slot(x)", "yes(x) or yes(y)",
            "empty(x); drop table", "eval(x)", "count(x) > 1234567",
        ).forEach { assertNull(it, WorkflowCondition.parse(it)) }
    }

    @Test fun conditions_read_outputs_counts_and_slots() {
        val outputs = mapOf("doctors" to "3 doctors", "none" to "nothing", "blank" to " ", "reply" to "Yes, please")
        val counts = mapOf("doctors" to 3, "none" to 0)
        val slots = mapOf("doctor_name" to "Okafor")
        fun holds(text: String) = WorkflowCondition.parse(text)!!.holds(slots, outputs, counts)

        assertTrue(holds("empty(none)"))
        assertTrue(holds("empty(blank)"))
        assertTrue(holds("empty(missing)"))
        assertFalse(holds("empty(doctors)"))
        assertTrue(holds("count(doctors) > 2"))
        assertFalse(holds("count(doctors) < 3"))
        assertTrue(holds("count(reply) == 1"))
        assertTrue(holds("count(missing) == 0"))
        assertTrue(holds("slot(doctor_name) present"))
        assertTrue(holds("slot(time_range) missing"))
        assertTrue(holds("yes(reply)"))
        assertFalse(holds("yes(doctors)"))
    }

    @Test fun yes_means_the_first_word_is_a_yes() {
        listOf("yes", "Y", "Sure!", "ok, go ahead", "  okay ", "yep.").forEach { assertTrue(it, WorkflowCondition.isYes(it)) }
        listOf(null, "", "no", "not yes", "yesterday", "maybe ok").forEach { assertFalse("$it", WorkflowCondition.isYes(it)) }
    }

    @Test fun keys_are_reported_for_the_validator() {
        assertEquals(setOf("doctors"), WorkflowCondition.parse("count(doctors) > 1")!!.outputKeys)
        assertEquals(setOf("doctor_name"), WorkflowCondition.parse("slot(doctor_name) missing")!!.slotKeys)
        assertTrue(WorkflowCondition.parse("slot(doctor_name) missing")!!.outputKeys.isEmpty())
    }
}
