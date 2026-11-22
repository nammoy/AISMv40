package com.app.aisheildme.namtran.tier2_vault.di

import com.app.aisheildme.namtran.BuildConfig
import com.app.aisheildme.namtran.tier2_vault.data.remote.AuthInterceptor
import com.app.aisheildme.namtran.tier2_vault.data.remote.ErrorMappingInterceptor
import com.app.aisheildme.namtran.tier2_vault.data.remote.SafeConverterFactory
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true

        encodeDefaults = true

        explicitNulls = false
    }

    // ---- Temporary: the features not yet moved into the vault still use the old server. ----

    @Provides
    @Singleton
    fun provideOkHttp(json: Json): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .addInterceptor(AuthInterceptor())
        .addInterceptor(ErrorMappingInterceptor(json))
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(
                    HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BODY
                    },
                )
            }
        }
        .build()

    @Provides
    @Singleton
    fun provideRetrofit(client: OkHttpClient, json: Json): Retrofit = Retrofit.Builder()
        .baseUrl(BuildConfig.BASE_URL)
        .client(client)
        .addConverterFactory(
            SafeConverterFactory(json.asConverterFactory("application/json".toMediaType())),
        )
        .build()
}
