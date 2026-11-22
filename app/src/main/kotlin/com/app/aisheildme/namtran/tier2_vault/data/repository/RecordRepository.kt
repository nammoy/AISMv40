package com.app.aisheildme.namtran.tier2_vault.data.repository

import com.app.aisheildme.namtran.tier2_vault.data.remote.api.RecordApi
import com.app.aisheildme.namtran.tier2_vault.data.remote.dto.toDomain
import com.app.aisheildme.namtran.tier2_vault.domain.model.BankStatement
import com.app.aisheildme.namtran.tier2_vault.domain.model.HealthAppointment
import com.app.aisheildme.namtran.tier2_vault.domain.model.RetailOrder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RecordRepository @Inject constructor(
    private val api: RecordApi,
) {
    suspend fun getHealth(page: Int = 1, limit: Int = 20): List<HealthAppointment> =
        api.getHealth(page, limit).data.orEmpty().map { it.toDomain() }

    suspend fun getRetail(page: Int = 1, limit: Int = 20): List<RetailOrder> =
        api.getRetail(page, limit).data.orEmpty().map { it.toDomain() }

    suspend fun getBanking(page: Int = 1, limit: Int = 20): List<BankStatement> =
        api.getBanking(page, limit).data.orEmpty().map { it.toDomain() }
}
