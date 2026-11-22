package com.app.aisheildme.namtran.tier2_vault.data.remote

import com.app.aisheildme.namtran.BuildConfig
import com.app.aisheildme.namtran.core.common.AppException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Adds the app token for the old server. There is no user session token any more. */
class AuthInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()

        if (!original.url.host.equals(API_HOST, ignoreCase = true)) {
            return chain.proceed(original)
        }

        val request = original.newBuilder()
            .header("token", BuildConfig.APP_TOKEN)
            .header("Accept", "application/json")
            .build()

        return chain.proceed(request)
    }

    private companion object {
        val API_HOST: String = BuildConfig.BASE_URL.toHttpUrlOrNull()?.host ?: ""
    }
}

class ErrorMappingInterceptor(
    private val json: Json,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = try {
            chain.proceed(chain.request())
        } catch (e: java.net.SocketTimeoutException) {
            throw AppException(AppException.TIMEOUT)
        } catch (e: java.net.UnknownHostException) {
            throw AppException(AppException.NO_INTERNET)
        } catch (e: AppException) {
            throw e
        } catch (e: IOException) {
            throw AppException(e.message ?: AppException.GENERIC)
        }

        if (response.isSuccessful) return response

        val raw = runCatching { response.peekBody(Long.MAX_VALUE).string() }.getOrNull()
        val parsed = raw?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }

        val message = parsed?.get("message")?.jsonPrimitive?.content
            ?: AppException.GENERIC
        val data = parsed?.get("data")

        response.close()
        throw AppException(message = message, code = response.code, data = data)
    }
}
