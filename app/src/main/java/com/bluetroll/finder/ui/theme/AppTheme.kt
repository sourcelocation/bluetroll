package com.bluetroll.finder.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val AppDarkScheme = darkColorScheme(
    primary = Color(0xFF4CE0B3),
    onPrimary = Color(0xFF03261D),
    secondary = Color(0xFF8BCDC1),
    onSecondary = Color(0xFF0F2320),
    tertiary = Color(0xFF9FC9FF),
    background = Color(0xFF0A1218),
    onBackground = Color(0xFFE5EFF4),
    surface = Color(0xFF111C24),
    onSurface = Color(0xFFE5EFF4),
    error = Color(0xFFFF8A95),
    onError = Color(0xFF3B0712)
)

@Composable
fun BluetoothRetrieverTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AppDarkScheme,
        typography = MaterialTheme.typography,
        content = content
    )
}
