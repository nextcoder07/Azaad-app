package com.azaad.app.adapters

import com.azaad.app.core.ApplicationAvailability
import com.azaad.app.data.preferences.UserPreferences

class AdapterRegistry(
    val chromeAdapter: ChromeAdapter,
    val settingsAdapter: SettingsAdapter,
    val filesAdapter: FilesAdapter,
    val whatsAppAdapter: WhatsAppAdapter,
    val youtubeAdapter: YouTubeAdapter,
) {
    private val allAdapters: List<AppAdapter> = listOf(
        chromeAdapter,
        settingsAdapter,
        filesAdapter,
        whatsAppAdapter,
        youtubeAdapter,
    )

    fun all(): List<AppAdapter> = allAdapters

    fun findById(id: String): AppAdapter? = allAdapters.firstOrNull { it.id == id }

    fun findAdapterByPackage(packageName: String?): AppAdapter? {
        if (packageName.isNullOrBlank()) return null
        return allAdapters.firstOrNull { it.matchesPackage(packageName) }
    }

    fun isSupportedPackage(packageName: String?): Boolean =
        findAdapterByPackage(packageName) != null

    fun isAdapterEnabled(adapterId: String, prefs: UserPreferences): Boolean = when (adapterId) {
        chromeAdapter.id -> prefs.chromeEnabled
        settingsAdapter.id -> prefs.settingsEnabled
        filesAdapter.id -> prefs.filesEnabled
        whatsAppAdapter.id -> prefs.whatsappEnabled
        youtubeAdapter.id -> true
        else -> false
    }

    fun getAvailabilityList(prefs: UserPreferences): List<ApplicationAvailability> =
        allAdapters.map { adapter ->
            val enabled = isAdapterEnabled(adapter.id, prefs)
            ApplicationAvailability(
                adapterId = adapter.id,
                displayName = adapter.displayName,
                packageName = adapter.packageName,
                isPrimary = adapter.isPrimary,
                isEnabled = enabled,
                isInstalled = adapter.isInstalled(),
                status = adapter.evaluateStatus(enabled),
                supportedOperations = adapter.supportedOperations,
                knownLimitations = adapter.knownLimitations,
            )
        }
}
