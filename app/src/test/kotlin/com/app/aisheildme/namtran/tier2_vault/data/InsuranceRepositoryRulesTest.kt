package com.app.aisheildme.namtran.tier2_vault.data

import com.app.aisheildme.namtran.core.common.AppException
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.PolicyStatus
import com.app.aisheildme.namtran.tier2_vault.data.repository.InsuranceRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class InsuranceRepositoryRulesTest {

    private val today = LocalDate.of(2026, 6, 15)

    @Test
    fun statusFromCoverageDates() {
        assertEquals(PolicyStatus.ACTIVE, InsuranceRepository.statusFor("2026-01-01", null, today))
        assertEquals(PolicyStatus.ACTIVE, InsuranceRepository.statusFor("2026-01-01", "2026-06-15", today))
        assertEquals(PolicyStatus.EXPIRED, InsuranceRepository.statusFor("2025-01-01", "2025-12-31", today))
        assertEquals(PolicyStatus.PENDING, InsuranceRepository.statusFor("2026-07-01", null, today))
    }

    @Test
    fun dateValidation() {
        InsuranceRepository.requireDate("2026-02-28", "Start")
        InsuranceRepository.requireDate("", "End", optional = true)
        val missing = assertThrows(AppException::class.java) { InsuranceRepository.requireDate(" ", "Start") }
        assertEquals("Start is required.", missing.message)
        val bad = assertThrows(AppException::class.java) { InsuranceRepository.requireDate("02/28/2026", "Start") }
        assertEquals("Start must be in YYYY-MM-DD format.", bad.message)
        assertThrows(AppException::class.java) { InsuranceRepository.requireDate("2026-02-30", "Start") }
    }
}
