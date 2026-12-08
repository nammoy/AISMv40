package com.app.aisheildme.namtran.tier4_vendor.csv

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.csvLayouts: DataStore<Preferences> by preferencesDataStore(name = "bank_csv_layouts")

/**
 * The CSV layouts the user confirmed, by [CsvBankFile.signature] (a hash of the header names), so the
 * next file from the same bank is read without asking again. A layout is only column numbers, the
 * date order and the sign rule: no bank name, account or transaction, so it can live outside the
 * encrypted vault.
 */
@Singleton
class CsvLayoutStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun find(signature: String): CsvLayout? {
        val prefs = context.csvLayouts.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.first()
        val text = prefs[key(signature)] ?: return null
        return runCatching { json.decodeFromString(CsvLayout.serializer(), text) }.getOrNull()
    }

    suspend fun save(signature: String, layout: CsvLayout) {
        context.csvLayouts.edit { it[key(signature)] = json.encodeToString(CsvLayout.serializer(), layout) }
    }

    /** Versioned: a layout confirmed before a release that reads more columns is guessed afresh once. */
    private fun key(signature: String) = stringPreferencesKey("$VERSION|$signature")

    private companion object {
        /** 2: posted date and category columns. 3: payee and purpose columns (QuickBooks' bank export). */
        const val VERSION = 3
    }
}
