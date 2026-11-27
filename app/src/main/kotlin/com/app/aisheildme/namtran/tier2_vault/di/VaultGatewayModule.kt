package com.app.aisheildme.namtran.tier2_vault.di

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
}
