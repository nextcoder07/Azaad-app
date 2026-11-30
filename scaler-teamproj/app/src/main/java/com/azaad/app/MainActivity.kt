package com.azaad.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.azaad.app.data.preferences.UserPreferences
import com.azaad.app.navigation.AppNavigation
import com.azaad.app.ui.theme.AzaadTheme

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as AzaadApplication).container

        setContent {
            val prefs by container.preferencesRepository.preferencesFlow.collectAsState(
                initial = UserPreferences(),
            )
            val windowSizeClass = calculateWindowSizeClass(this)

            AzaadTheme(themeMode = prefs.theme) {
                AppNavigation(
                    container = container,
                    widthSizeClass = windowSizeClass.widthSizeClass,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val container = (application as? AzaadApplication)?.container
        container?.refreshSystemReadiness()
        container?.runtime?.interactionCoordinator?.reportActivityLifecycle(true)
    }

    override fun onPause() {
        super.onPause()
        (application as? AzaadApplication)?.container?.runtime?.interactionCoordinator?.reportActivityLifecycle(false)
    }
}
