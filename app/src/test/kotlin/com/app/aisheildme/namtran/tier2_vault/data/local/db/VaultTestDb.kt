package com.app.aisheildme.namtran.tier2_vault.data.local.db

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/** In-memory vault built exactly like production (same CreateCallback => same triggers + seeds). */
fun newVaultDb(): AppDatabase =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
        .addCallback(AppDatabase.CreateCallback)
        .allowMainThreadQueries()
        .build()

val AppDatabase.sql: SupportSQLiteDatabase get() = openHelper.writableDatabase

fun SupportSQLiteDatabase.scalar(sql: String): Long = query(sql).use { it.moveToFirst(); it.getLong(0) }

/** Asserts the block is rejected by SQLite (FK, UNIQUE, NOT NULL or a CHECK trigger). */
inline fun assertConstraintFails(expectedFragment: String? = null, block: () -> Unit) {
    try {
        block()
        fail("Expected a constraint violation")
    } catch (e: SQLiteConstraintException) {
        if (expectedFragment != null) {
            assertTrue("'${e.message}' should contain '$expectedFragment'", e.message.orEmpty().contains(expectedFragment))
        }
    }
}
