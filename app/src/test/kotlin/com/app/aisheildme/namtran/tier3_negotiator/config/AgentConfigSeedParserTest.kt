package com.app.aisheildme.namtran.tier3_negotiator.config

import com.app.aisheildme.namtran.tier3_negotiator.config.db.ExampleKind
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeedException
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeedParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentConfigSeedParserTest {

    private fun source(vararg files: Pair<String, String>): MapSource {
        val manifest = """{"config_version": 3, "files": [${files.joinToString { "\"${it.first}\"" }}]}"""
        return MapSource.of(AgentConfigSeedParser.MANIFEST to manifest, *files)
    }

    private val agent = """"agent": {"code": "TRAVEL", "display_name": "Travel", "description": "Trips", "vault_domains": ["RESERVATION"], "sort_order": 5}"""

    @Test fun vocabularies_expand_across_files_and_repeats_are_dropped() {
        val rows = AgentConfigSeedParser.parse(
            source(
                "vocab.json" to """{"vocabularies": {"TRIP": ["trip*", "flight*"]}}""",
                "travel.json" to """{$agent, "intents": [{"name": "NEXT_TRIP", "description": "next trip",
                    "terms": {"all": [["@TRIP", "flight*", "journey"]], "none": ["cancel*"]}}]}""",
            ),
        )
        assertEquals(3, rows.configVersion)
        val terms = rows.examples.filter { it.kind == ExampleKind.TERM_ALL }.map { it.text }
        assertEquals(listOf("trip*", "flight*", "journey"), terms)
        assertTrue(rows.examples.all { it.intent_code == "TRAVEL.NEXT_TRIP" })
        assertEquals("""["RESERVATION"]""", rows.agents.single().vault_domains)
    }

    @Test fun example_ids_follow_file_order_and_unknown_examples_have_no_intent() {
        val rows = AgentConfigSeedParser.parse(
            source(
                "travel.json" to """{$agent, "intents": [{"name": "NEXT_TRIP", "description": "d", "terms": {"all": [["trip*"]]},
                    "examples": [{"text": "when do I fly", "confidence": 0.8}]}]}""",
                "router.json" to """{"examples": [{"text": "weather?", "confidence": 0}]}""",
            ),
        )
        assertEquals(rows.examples.map { it.example_id }, rows.examples.map { it.example_id }.sorted())
        val fewShot = rows.examples.filter { it.kind == ExampleKind.FEW_SHOT }
        assertEquals(listOf("when do I fly", "weather?"), fewShot.map { it.text })
        assertNull(fewShot.last().intent_code)
        assertEquals("{}", fewShot.first().expected_slots)
    }

    @Test fun prompt_bodies_are_joined_lines_and_belong_to_the_files_agent_unless_shared() {
        val rows = AgentConfigSeedParser.parse(
            source(
                "travel.json" to """{$agent, "prompts": [
                    {"code": "travel.answer", "purpose": "ANSWER", "body": ["a", "", "b"], "temperature": 0.2, "max_output_tokens": 40},
                    {"code": "common", "shared": true, "purpose": "DRAFT", "body": ["c"], "temperature": 0.5, "max_output_tokens": 40}]}""",
            ),
        )
        val answer = rows.prompts.single { it.template_code == "travel.answer" }
        assertEquals("a\n\nb", answer.body)
        assertEquals("TRAVEL", answer.agent_code)
        assertNull(rows.prompts.single { it.template_code == "common" }.agent_code)
    }

    @Test fun unknown_vocabulary_is_rejected_with_the_file_name() {
        val e = assertThrows(AgentConfigSeedException::class.java) {
            AgentConfigSeedParser.parse(source("travel.json" to """{$agent, "intents": [{"name": "X", "description": "d", "terms": {"all": [["@NOPE"]]}}]}"""))
        }
        assertTrue(e.message!!, e.message!!.startsWith("travel.json:") && "@NOPE" in e.message!!)
    }

    @Test fun intents_need_an_agent_in_the_same_file() {
        assertThrows(AgentConfigSeedException::class.java) {
            AgentConfigSeedParser.parse(source("loose.json" to """{"intents": [{"name": "X", "description": "d"}]}"""))
        }
    }

    @Test fun duplicate_intents_are_rejected() {
        val file = """{$agent, "intents": [{"name": "X", "description": "d"}, {"name": "X", "description": "e"}]}"""
        val e = assertThrows(AgentConfigSeedException::class.java) { AgentConfigSeedParser.parse(source("travel.json" to file)) }
        assertTrue(e.message!!, "TRAVEL.X" in e.message!!)
    }

    @Test fun misspelled_keys_are_rejected_rather_than_ignored() {
        val e = assertThrows(AgentConfigSeedException::class.java) {
            AgentConfigSeedParser.parse(source("travel.json" to """{$agent, "intents": [{"name": "X", "descripton": "typo"}]}"""))
        }
        assertTrue(e.message!!, e.message!!.startsWith("travel.json:"))
    }

    @Test fun a_missing_file_is_reported_by_name() {
        val src = MapSource.of(AgentConfigSeedParser.MANIFEST to """{"config_version": 1, "files": ["gone.json"]}""")
        val e = assertThrows(AgentConfigSeedException::class.java) { AgentConfigSeedParser.parse(src) }
        assertTrue(e.message!!, e.message!!.startsWith("gone.json:"))
    }

    @Test fun the_real_seed_has_four_agents_and_nineteen_intents() {
        val rows = RealSeed.rows
        assertEquals(4, rows.agents.size)
        assertEquals(19, rows.intents.size)
        assertEquals(5, rows.examples.count { it.kind == ExampleKind.FEW_SHOT })
    }
}
