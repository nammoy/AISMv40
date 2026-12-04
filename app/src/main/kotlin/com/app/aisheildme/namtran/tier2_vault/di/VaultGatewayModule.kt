package com.app.aisheildme.namtran.tier2_vault.di

import com.app.aisheildme.namtran.tier2_vault.gateway.BankingVault
import com.app.aisheildme.namtran.tier2_vault.gateway.ConversationVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomBankingVault
import com.app.aisheildme.namtran.tier2_vault.gateway.HealthVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomConversationVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomHealthVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomTaskVault
import com.app.aisheildme.namtran.tier2_vault.gateway.RoomVaultGateway
import com.app.aisheildme.namtran.tier2_vault.gateway.TaskVault
import com.app.aisheildme.namtran.tier2_vault.gateway.VaultGateway
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class VaultGatewayModule {
    @Binds
    abstract fun bindVaultGateway(impl: RoomVaultGateway): VaultGateway

    @Binds
    abstract fun bindTaskVault(impl: RoomTaskVault): TaskVault

    @Binds
    abstract fun bindHealthVault(impl: RoomHealthVault): HealthVault

    @Binds
    abstract fun bindBankingVault(impl: RoomBankingVault): BankingVault

    @Binds
    abstract fun bindConversationVault(impl: RoomConversationVault): ConversationVault
}
