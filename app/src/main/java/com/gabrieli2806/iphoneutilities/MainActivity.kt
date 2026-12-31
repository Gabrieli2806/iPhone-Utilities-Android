package com.gabrieli2806.iphoneutilities

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gabrieli2806.iphoneutilities.data.ThemeMode
import com.gabrieli2806.iphoneutilities.ui.AppRoot
import com.gabrieli2806.iphoneutilities.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    private val model: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // Nothing is drawn until the theme is known, so a chosen theme never flashes the other one.
            val settings = model.settings.collectAsStateWithLifecycle().value ?: return@setContent
            val dark = when (settings.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            LaunchedEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            AppTheme(dark, settings.dynamicColor) { AppRoot(model, settings) }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.background()
    }
}
