package com.app.aisheildme.namtran.tier3_negotiator.di

import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import com.app.aisheildme.namtran.tier3_negotiator.NegotiatorFacade
import com.app.aisheildme.namtran.tier3_negotiator.llm.LlmRuntime
import com.app.aisheildme.namtran.tier3_negotiator.llm.NanoRuntime
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CurrentUser
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.DefaultHandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.HandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.Orchestrator
import com.app.aisheildme.namtran.tier3_negotiator.router.HybridRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class NegotiatorModule {

    @Binds
    abstract fun bindNegotiatorFacade(impl: Orchestrator): NegotiatorFacade

    /** Week 3: rules first, Gemini Nano when the rules are unsure, rules again if Nano can't help. */
    @Binds
    abstract fun bindIntentRouter(impl: HybridRouter): IntentRouter

    @Binds
    abstract fun bindLlmRuntime(impl: NanoRuntime): LlmRuntime

    @Binds
    abstract fun bindHandlerRegistry(impl: DefaultHandlerRegistry): HandlerRegistry

    companion object {
        @Provides
        fun provideCurrentUser(users: VaultUserRepository): CurrentUser = CurrentUser { users.currentUserId() }
    }
}
