package com.azaad.app.security

/**
 * Strips query parameters, credentials, and tokens so sensitive payloads never reach logs or Supabase.
 */
object SensitiveDataFilter {
    private val tokenPattern = Regex("""(Bearer\s+)[A-Za-z0-9\-._~+/]+=*""", RegexOption.IGNORE_CASE)
    private val keyPattern = Regex("""(apikey|access_token|refresh_token|password|openai_api_key)\s*[:=]\s*\S+""", RegexOption.IGNORE_CASE)

    fun redactMessage(input: String): String {
        var result = tokenPattern.replace(input, "$1[REDACTED]")
        result = keyPattern.replace(result, "$1=[REDACTED]")
        return result
    }

    fun stripUrlQueryAndFragment(url: String): String {
        val queryIdx = url.indexOf('?')
        val fragIdx = url.indexOf('#')
        val cutIdx = listOf(queryIdx, fragIdx).filter { it >= 0 }.minOrNull() ?: return url
        return url.substring(0, cutIdx)
    }
}
