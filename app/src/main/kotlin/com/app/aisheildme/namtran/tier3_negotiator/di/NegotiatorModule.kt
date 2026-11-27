package com.app.aisheildme.namtran.tier3_negotiator.di

import com.app.aisheildme.namtran.tier2_vault.data.repository.VaultUserRepository
import com.app.aisheildme.namtran.tier3_negotiator.NegotiatorFacade
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.CurrentUser
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.DefaultHandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.HandlerRegistry
import com.app.aisheildme.namtran.tier3_negotiator.orchestrator.Orchestrator
import com.app.aisheildme.namtran.tier3_negotiator.router.IntentRouter
import com.app.aisheildme.namtran.tier3_negotiator.router.StubRouter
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

    /** Week 1 stub; week 2 replaces it with the rule router. */
    @Binds
    abstract fun bindIntentRouter(impl: StubRouter): IntentRouter

    @Binds
    abstract fun bindHandlerRegistry(impl: DefaultHandlerRegistry): HandlerRegistry

    companion object {
        @Provides
        fun provideCurrentUser(users: VaultUserRepository): CurrentUser = CurrentUser { users.currentUserId() }
    }
}
