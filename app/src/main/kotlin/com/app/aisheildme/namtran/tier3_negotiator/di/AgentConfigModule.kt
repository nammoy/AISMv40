package com.app.aisheildme.namtran.tier3_negotiator.di

import android.content.Context
import androidx.room.Room
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogProvider
import com.app.aisheildme.namtran.tier3_negotiator.config.AgentCatalogValidator
import com.app.aisheildme.namtran.tier3_negotiator.config.CatalogIntentSchemas
import com.app.aisheildme.namtran.tier3_negotiator.config.db.AgentConfigDatabase
import com.app.aisheildme.namtran.tier3_negotiator.config.seed.AssetConfigSource
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.TaskHandler
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentSchemaSource
import com.app.aisheildme.namtran.tier3_negotiator.tools.AgentTool
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** The agent framework's configuration database and catalog (Phase 2, step 2.0a). */
@Module
@InstallIn(SingletonComponent::class)
object AgentConfigModule {

    @Provides
    @Singleton
    fun provideAgentConfigDatabase(@ApplicationContext context: Context): AgentConfigDatabase =
        Room.databaseBuilder(context, AgentConfigDatabase::class.java, AgentConfigDatabase.NAME)
            // Safe here, unlike the vault: everything in it is rebuilt from the APK's seed files.
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    @Singleton
    fun provideAgentCatalogProvider(
        @ApplicationContext context: Context,
        db: AgentConfigDatabase,
        tools: Map<String, @JvmSuppressWildcards AgentTool>,
        handlers: Map<String, @JvmSuppressWildcards TaskHandler>,
    ): AgentCatalogProvider =
        AgentCatalogProvider(
            dao = db.dao(),
            source = AssetConfigSource(context),
            // Checks every tool_registry row against the compiled tools (step 2.0c).
            validator = AgentCatalogValidator(toolImplKeys = tools.keys, handlerKeys = handlers.keys),
        )

    /** The intents the router may return, from the catalog (step 2.0b). */
    @Provides
    @Singleton
    fun provideIntentSchemaSource(catalogs: AgentCatalogProvider): IntentSchemaSource = CatalogIntentSchemas(catalogs)
}
