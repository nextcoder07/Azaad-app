package com.azaad.app.adapters

import com.azaad.app.accessibility.ActionableElement
import com.azaad.app.accessibility.ActionableSnapshot
import com.azaad.app.core.ApplicationStatus

interface AppAdapter {
    val id: String
    val displayName: String
    val packageName: String
    val isPrimary: Boolean
    val supportedOperations: List<String>
    val knownLimitations: List<String>

    fun isInstalled(): Boolean
    fun launch(): Boolean
    fun matchesPackage(pkg: String?): Boolean = pkg == packageName
    fun evaluateStatus(isEnabledInPreferences: Boolean): ApplicationStatus
    fun findBestScrollContainers(snapshot: ActionableSnapshot, forward: Boolean): List<ActionableElement>
}
