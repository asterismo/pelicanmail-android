/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.BuildConfig
import io.github.asterismo.pelicanmail.R

private const val SOURCE_URL = "https://github.com/asterismo/pelicanmail-android"

@Composable
fun HomeScreen(vm: MainViewModel) {
    Column(Modifier.fillMaxSize()) {
        AppBar(title = stringResource(R.string.app_name)) {
            IconButton(onClick = { vm.push(Screen.About) }) {
                Icon(Icons.Filled.Info, contentDescription = stringResource(R.string.about))
            }
        }
        EmptyState(stringResource(R.string.home_empty))
    }
}

@Composable
fun AboutScreen(vm: MainViewModel) {
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxSize()) {
        AppBar(
            title = stringResource(R.string.about),
            subtitle = stringResource(R.string.version, BuildConfig.VERSION_NAME),
            onBack = { vm.pop() },
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.about_text), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.about_license), style = MaterialTheme.typography.bodyMedium)
            ClickCard(onClick = { uri.openUri(SOURCE_URL) }) {
                Column(Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.source_code), style = MaterialTheme.typography.titleSmall)
                    Text(SOURCE_URL.removePrefix("https://"), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
