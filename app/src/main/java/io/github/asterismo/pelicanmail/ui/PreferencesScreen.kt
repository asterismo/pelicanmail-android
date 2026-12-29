/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.asterismo.pelicanmail.CheckWorker
import io.github.asterismo.pelicanmail.R

/** Pide permiso para avisar; antes de Android 13 no hace falta. */
@Composable
fun rememberNotificationRequest(done: () -> Unit = {}): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { done() }
    return { if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
}

@Composable
fun PreferencesScreen(vm: MainViewModel) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(CheckWorker.allowed(context)) }
    val request = rememberNotificationRequest { allowed = CheckWorker.allowed(context) }
    // Puede volver de los ajustes del sistema.
    LifecycleResumeEffect(Unit) {
        allowed = CheckWorker.allowed(context)
        onPauseOrDispose { }
    }
    val reading by vm.repo.prefs.reading.collectAsState()
    Column(Modifier.fillMaxSize()) {
        AppBar(title = stringResource(R.string.preferences), onBack = { vm.pop() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Toggle(reading.html, { vm.repo.prefs.set(reading.copy(html = it)) }, R.string.pref_html)
            Toggle(reading.mono, { vm.repo.prefs.set(reading.copy(mono = it)) }, R.string.pref_mono)
            Toggle(
                reading.check,
                {
                    vm.repo.prefs.set(reading.copy(check = it))
                    CheckWorker.schedule(context, it)
                    if (it && !CheckWorker.allowed(context)) request()
                },
                R.string.pref_check,
            )
            if (reading.check) {
                Text(stringResource(R.string.pref_check_text), style = MaterialTheme.typography.bodySmall)
                if (!allowed) {
                    Text(stringResource(R.string.notifications_off), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                            )
                        },
                    ) { Text(stringResource(R.string.notifications_settings)) }
                }
            }
        }
    }
}
