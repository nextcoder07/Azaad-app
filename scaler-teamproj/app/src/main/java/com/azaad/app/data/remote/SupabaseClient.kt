package com.azaad.app.data.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class SupabaseClient(
    val config: SupabaseConfig,
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .build(),
) {
    fun newRequestBuilder(path: String, accessToken: String? = null): Request.Builder {
        val fullUrl = "${config.url}$path"
        return Request.Builder()
            .url(fullUrl)
            .addHeader("apikey", config.publishableKey)
            .apply {
                if (!accessToken.isNullOrBlank()) {
                    addHeader("Authorization", "Bearer $accessToken")
                }
            }
    }
}
