package com.app.aisheildme.namtran.tier3_negotiator.config

import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchema
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchemaSource

/**
 * The app's [IntentSchemaSource]: the schema of whatever catalog [AgentCatalogProvider] currently
 * holds. It is rebuilt only when the catalog changes (first load, or a reload from Agent Lab), so
 * routing a message costs no disk I/O and no rebuilding.
 */
class CatalogIntentSchemas(private val catalogs: AgentCatalogProvider) : IntentSchemaSource {

    @Volatile
    private var cached: IntentSchema? = null

    override suspend fun current(): IntentSchema {
        val catalog = catalogs.get().catalog
        cached?.let { if (it.catalog === catalog) return it }
        return IntentSchema(catalog).also { cached = it }
    }
}
