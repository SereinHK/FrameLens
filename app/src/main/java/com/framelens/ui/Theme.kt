package com.framelens.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * The app's Miuix theme.
 *
 * Kept in one place because every screen and the floating overlay must resolve to
 * the same colours - the overlay is a separate window and would otherwise be the
 * one surface that looks different.
 *
 * The mode is fixed to Light rather than following the system. The product is a
 * measurement readout: the same numbers need to be comparable between sessions,
 * and a colour scheme that changes with the time of day makes two screenshots of
 * the same run look like different tools. Two independent controllers (services
 * cannot share a composition) both resolve to the same palette this way.
 */
@Composable
fun FrameLensTheme(
    mode: ColorSchemeMode = ColorSchemeMode.Light,
    content: @Composable () -> Unit
) {
    val controller = remember { ThemeController(mode) }
    MiuixTheme(controller = controller, content = content)
}
