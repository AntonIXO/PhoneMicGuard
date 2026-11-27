package io.github.dopoil.phonemicguard.ui

import android.app.Activity
import android.content.res.Configuration
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Applies clean edge-to-edge system bars across Android 10–16 with automatic light/dark
 * status bar icon contrast and gesture navigation bottom padding.
 */
object UiEdgeToEdge {
    fun apply(activity: Activity, scrollableContent: View) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val isDark = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark

        val baseBottom = scrollableContent.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(scrollableContent) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(bottom = baseBottom + sysBars.bottom)
            insets
        }
    }
}
