package com.app.aisheildme.namtran.tier3_negotiator.workflow

/**
 * The small, fixed condition grammar of `workflow_steps.condition` (step 2.0d). No scripting:
 *
 * | Condition | True when |
 * |---|---|
 * | `empty(x)` | output `x` is missing or blank, or its tool found 0 records |
 * | `count(x) > 2` | output `x`'s record count compares true (`>`, `>=`, `<`, `<=`, `==`, `!=`) |
 * | `slot(x) present` / `slot(x) missing` | the route has / lacks slot `x` |
 * | `yes(x)` | the user's reply stored as `x` means yes ("yes", "y", "sure", "ok", …) |
 *
 * On a BRANCH step a true condition jumps to `next_step`; on any other step a false condition
 * skips the step.
 */
sealed interface WorkflowCondition {
    /** Output keys this condition reads. */
    val outputKeys: Set<String> get() = emptySet()

    /** Slot keys this condition reads. */
    val slotKeys: Set<String> get() = emptySet()

    fun holds(slots: Map<String, String>, outputs: Map<String, String>, counts: Map<String, Int>): Boolean

    data class Empty(val key: String) : WorkflowCondition {
        override val outputKeys get() = setOf(key)
        override fun holds(slots: Map<String, String>, outputs: Map<String, String>, counts: Map<String, Int>) =
            outputs[key].isNullOrBlank() || counts[key] == 0
    }

    data class Count(val key: String, val op: String, val value: Int) : WorkflowCondition {
        override val outputKeys get() = setOf(key)
        override fun holds(slots: Map<String, String>, outputs: Map<String, String>, counts: Map<String, Int>): Boolean {
            val n = counts[key] ?: if (outputs[key].isNullOrBlank()) 0 else 1
            return when (op) {
                ">" -> n > value
                ">=" -> n >= value
                "<" -> n < value
                "<=" -> n <= value
                "==" -> n == value
                else -> n != value
            }
        }
    }

    data class SlotPresent(val key: String, val present: Boolean) : WorkflowCondition {
        override val slotKeys get() = setOf(key)
        override fun holds(slots: Map<String, String>, outputs: Map<String, String>, counts: Map<String, Int>) =
            !slots[key].isNullOrBlank() == present
    }

    data class Yes(val key: String) : WorkflowCondition {
        override val outputKeys get() = setOf(key)
        override fun holds(slots: Map<String, String>, outputs: Map<String, String>, counts: Map<String, Int>) =
            isYes(outputs[key])
    }

    companion object {
        private const val KEY = "([a-z][a-z0-9_]*)"
        private val EMPTY = Regex("""empty\($KEY\)""")
        private val COUNT = Regex("""count\($KEY\)\s*(>=|<=|==|!=|>|<)\s*(\d{1,6})""")
        private val SLOT = Regex("""slot\($KEY\)\s+(present|missing)""")
        private val YES = Regex("""yes\($KEY\)""")
        private val YES_WORDS = setOf("yes", "y", "yeah", "yep", "sure", "ok", "okay")

        /** The condition, or null when [text] is not in the grammar. */
        fun parse(text: String): WorkflowCondition? {
            val t = text.trim()
            EMPTY.matchEntire(t)?.let { return Empty(it.groupValues[1]) }
            COUNT.matchEntire(t)?.let { return Count(it.groupValues[1], it.groupValues[2], it.groupValues[3].toInt()) }
            SLOT.matchEntire(t)?.let { return SlotPresent(it.groupValues[1], it.groupValues[2] == "present") }
            YES.matchEntire(t)?.let { return Yes(it.groupValues[1]) }
            return null
        }

        /** True when a reply means yes: its first word is one of a short fixed list. */
        fun isYes(reply: String?): Boolean {
            val first = reply?.trim()?.lowercase()?.split(Regex("""[\s,.!]+"""))?.firstOrNull() ?: return false
            return first in YES_WORDS
        }
    }
}
