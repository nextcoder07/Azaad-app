package com.azaad.app.ai.tools

import com.azaad.app.security.SecurityMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class ToolSecurityLevel {
    NORMAL,
    SENSITIVE,
    CONSEQUENTIAL,
    RESTRICTED,
}

@Serializable
enum class ToolExecutionStatus {
    SUCCESS,
    FAILED,
    BLOCKED,
    UNCERTAIN,
    TIMEOUT,
    CANCELLED,
    NEEDS_USER,
}

@Serializable
enum class ToolVerificationStatus {
    VERIFIED,
    UNVERIFIED,
    NOT_APPLICABLE,
}

data class ToolSchema(
    val name: String,
    val description: String,
    val parametersJson: JsonObject,
)

data class ToolResult(
    val toolName: String,
    val executionId: String,
    val status: ToolExecutionStatus,
    val verificationStatus: ToolVerificationStatus,
    val resultJson: JsonObject? = null,
    val errorMessage: String? = null,
    val startedAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long = System.currentTimeMillis(),
    val retrySafe: Boolean = true,
) {
    val durationMs: Long get() = completedAtMs - startedAtMs
}

data class ToolExecutionContext(
    val sessionId: String?,
    val currentGeneration: Long,
    val activePackage: String?,
    val securityMode: SecurityMode = SecurityMode.STANDARD,
)
