package com.app.aisheildme.namtran.tier3_negotiator.router

import com.app.aisheildme.namtran.tier3_negotiator.config.RealSeed

/** The intent schema built from the real seed files, for JVM tests. */
object TestSchema {
    val real: IntentSchema by lazy { IntentSchema(RealSeed.catalog) }
    val source = IntentSchemaSource { real }

    /** A rule router over the real seed files. */
    fun ruleRouter() = RuleRouter(source)
}

/** [RuleRouter.classify] against the real seed files. */
fun RuleRouter.classify(text: String): Route = classify(text, TestSchema.real)
