/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R

@Composable
fun PreferencesScreen(vm: MainViewModel) {
    val reading by vm.repo.prefs.reading.collectAsState()
    Column(Modifier.fillMaxSize()) {
        AppBar(title = stringResource(R.string.preferences), onBack = { vm.pop() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Toggle(reading.html, { vm.repo.prefs.set(reading.copy(html = it)) }, R.string.pref_html)
            Toggle(reading.mono, { vm.repo.prefs.set(reading.copy(mono = it)) }, R.string.pref_mono)
        }
    }
}
