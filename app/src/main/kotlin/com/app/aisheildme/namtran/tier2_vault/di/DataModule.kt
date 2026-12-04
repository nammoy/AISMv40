package com.app.aisheildme.namtran.tier2_vault.di

import android.content.Context
import androidx.room.Room
import com.app.aisheildme.namtran.tier2_vault.data.local.db.AppDatabase
import com.app.aisheildme.namtran.tier2_vault.data.local.db.CheckInHistoryDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto.EncryptedVaultOpenHelperFactory
import com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto.KeystoreVaultKeyProvider
import com.app.aisheildme.namtran.tier2_vault.data.local.db.crypto.VaultKeyProvider
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ClinicalDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CommerceDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.CoreDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.InsuranceDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.ConversationDao
import com.app.aisheildme.namtran.tier2_vault.data.local.db.vault.NegotiatorTaskDao
import com.app.aisheildme.namtran.tier2_vault.data.remote.api.DocumentApi
import com.app.aisheildme.namtran.tier2_vault.data.remote.api.MiscApi
import com.app.aisheildme.namtran.tier2_vault.data.remote.api.NotificationApi
import com.app.aisheildme.namtran.tier2_vault.data.remote.api.PagesApi
import com.app.aisheildme.namtran.tier2_vault.data.remote.api.PatientProfileApi
import com.app.aisheildme.namtran.tier2_vault.data.remote.api.RecordApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import retrofit2.Retrofit
import java.time.Clock
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    fun provideDocumentApi(retrofit: Retrofit): DocumentApi =
        retrofit.create(DocumentApi::class.java)

    @Provides
    @Singleton
    fun provideRecordApi(retrofit: Retrofit): RecordApi =
        retrofit.create(RecordApi::class.java)

    @Provides
    @Singleton
    fun provideNotificationApi(retrofit: Retrofit): NotificationApi =
        retrofit.create(NotificationApi::class.java)

    @Provides
    @Singleton
    fun providePagesApi(retrofit: Retrofit): PagesApi =
        retrofit.create(PagesApi::class.java)

    @Provides
    @Singleton
    fun provideMiscApi(retrofit: Retrofit): MiscApi =
        retrofit.create(MiscApi::class.java)

    @Provides
    @Singleton
    fun providePatientProfileApi(retrofit: Retrofit): PatientProfileApi =
        retrofit.create(PatientProfileApi::class.java)

    @Provides
    @Singleton
    fun provideVaultKeyProvider(@ApplicationContext context: Context): VaultKeyProvider =
        KeystoreVaultKeyProvider(context)

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context, keys: VaultKeyProvider): AppDatabase =
        // No fallbackToDestructiveMigration(): a missing migration must fail loudly, never wipe the vault.
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.NAME)
            // SQLCipher; converts an existing plaintext vault in place on first open.
            .openHelperFactory(EncryptedVaultOpenHelperFactory(context, keys))
            .addCallback(AppDatabase.CreateCallback)
            .build()

    @Provides
    @Singleton
    fun provideCheckInHistoryDao(db: AppDatabase): CheckInHistoryDao = db.checkInHistoryDao()

    @Provides
    fun provideCoreDao(db: AppDatabase): CoreDao = db.coreDao()

    @Provides
    fun provideInsuranceDao(db: AppDatabase): InsuranceDao = db.insuranceDao()

    @Provides
    fun provideNegotiatorTaskDao(db: AppDatabase): NegotiatorTaskDao = db.negotiatorTaskDao()

    @Provides
    fun provideConversationDao(db: AppDatabase): ConversationDao = db.conversationDao()

    @Provides
    fun provideClinicalDao(db: AppDatabase): ClinicalDao = db.clinicalDao()

    @Provides
    fun provideCommerceDao(db: AppDatabase): CommerceDao = db.commerceDao()

    /** The device clock in the user's time zone. Tests pass a fixed clock instead. */
    @Provides
    fun provideClock(): Clock = Clock.systemDefaultZone()
}
