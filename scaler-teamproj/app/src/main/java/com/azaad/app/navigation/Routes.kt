package com.azaad.app.navigation

sealed class Routes(val route: String) {
    data object SignIn : Routes("sign_in")
    data object Setup : Routes("setup")
    data object Home : Routes("home")
    data object ActiveSession : Routes("active_session")
    data object Applications : Routes("applications")
    data object Activity : Routes("activity")
    data object Settings : Routes("settings")
}
