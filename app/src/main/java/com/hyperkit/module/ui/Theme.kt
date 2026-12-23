package com.hyperkit.module.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.hyperkit.module.data.AppSettings
import com.hyperkit.module.data.ThemeMode
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

@Composable
fun HyperKitTheme(settings: AppSettings?, content: @Composable () -> Unit) {
    val dark = when (settings?.themeMode ?: ThemeMode.SYSTEM) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val monet = settings?.themeUseDynamicColor ?: true
    val controller = remember(dark, monet, settings?.themeSeedColor) {
        val mode = when {
            monet && Build.VERSION.SDK_INT >= 31 -> if (dark) ColorSchemeMode.MonetDark else ColorSchemeMode.MonetLight
            dark -> ColorSchemeMode.Dark
            else -> ColorSchemeMode.Light
        }
        ThemeController(
            colorSchemeMode = mode,
            keyColor = Color(settings?.themeSeedColor ?: 0xFF3482FF.toInt()),
            isDark = dark,
        )
    }
    MiuixTheme(controller = controller, content = content)
}
