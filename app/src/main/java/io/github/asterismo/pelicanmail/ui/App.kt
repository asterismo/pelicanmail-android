/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

@Composable
fun PelicanMailApp(vm: MainViewModel) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        vm.repo.failures.collect { Toast.makeText(context, errorText(context, it), Toast.LENGTH_LONG).show() }
    }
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
                Screen.Support -> SupportScreen(vm)
                Screen.Log -> LogScreen(vm)
                is Screen.EditAccount -> AccountScreen(vm, screen.form)
                is Screen.Folder -> FolderScreen(vm, screen.list)
                is Screen.Message -> MessageScreen(vm, screen.view)
                is Screen.Compose -> ComposeScreen(vm, screen.form)
                is Screen.Contacts -> ContactsScreen(vm, screen.pick)
                is Screen.BackupAll -> BackupScreen(vm, screen.form)
                Screen.Keys -> KeysScreen(vm)
                Screen.Preferences -> PreferencesScreen(vm)
            }
        }
        vm.ask?.let { AskDialog(vm, it) }
    }
}
