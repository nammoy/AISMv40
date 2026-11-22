package com.app.aisheildme.namtran.tier2_vault.data.local.db.vault

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Timestamps are stored as TEXT in the same format SQLite's CURRENT_TIMESTAMP produces
 * ("YYYY-MM-DD HH:MM:SS", UTC) so app-written and default-written values sort together.
 * Plain dates (date_of_birth, coverage_start_date, ...) use ISO "YYYY-MM-DD".
 */
object VaultTime {
    private val TIMESTAMP: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC)

    fun now(): String = TIMESTAMP.format(Instant.now())

    fun fromEpochMs(epochMs: Long): String = TIMESTAMP.format(Instant.ofEpochMilli(epochMs))
}
