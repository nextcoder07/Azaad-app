package com.azaad.app.data.remote

import com.azaad.app.BuildConfig

data class SupabaseConfig(
    val url: String = BuildConfig.SUPABASE_URL.trim().trimEnd('/'),
    val publishableKey: String = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim(),
) {
    val isConfigured: Boolean
        get() = (url.startsWith("https://") ||
            url.startsWith("http://localhost") ||
            url.startsWith("http://127.0.0.1") ||
            url.startsWith("http://10.0.2.2")) &&
            publishableKey.isNotEmpty()
}
