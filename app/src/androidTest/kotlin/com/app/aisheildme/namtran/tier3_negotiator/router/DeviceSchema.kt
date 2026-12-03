package com.app.aisheildme.namtran.tier3_negotiator.router

import androidx.test.platform.app.InstrumentationRegistry
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalog
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AgentConfigSeedParser
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AssetConfigSource

/**
 * The intent schema built from the seed files packaged in the app under test, for device tests.
 * Read straight from the APK's assets, so device tests never touch the app's config database.
 */
object DeviceSchema {
    val catalog: AgentCatalog by lazy {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        AgentCatalog.from(AgentConfigSeedParser.parse(AssetConfigSource(context)))
    }
    val real: IntentSchema by lazy { IntentSchema(catalog) }
    val source = IntentSchemaSource { real }

    /** The app's router (rules, then Gemini Nano when unsure) over the packaged seed files. */
    fun hybridRouter(nano: NanoRouter) = HybridRouter(RuleRouter(source), nano, source)
}
