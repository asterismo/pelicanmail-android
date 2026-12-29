/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier

@Composable
fun PelicanMailApp(vm: MainViewModel) {
    BackHandler(enabled = vm.stack.size > 1) { vm.pop() }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding(),
    ) {
        // Estado nuevo para cada pantalla de la pila.
        key(vm.stack.size) {
            when (val screen = vm.stack.last()) {
                Screen.Home -> HomeScreen(vm)
                Screen.About -> AboutScreen(vm)
                Screen.Log -> LogScreen(vm)
                is Screen.EditAccount -> AccountScreen(vm, screen.form)
                is Screen.Folder -> FolderScreen(vm, screen.list)
                is Screen.Message -> MessageScreen(vm, screen.view)
                Screen.Preferences -> PreferencesScreen(vm)
            }
        }
    }
}
