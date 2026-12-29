/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R

/** Adónde se colabora. Vacía, no aparecen ni la pantalla ni la invitación. */
const val SUPPORT_URL = ""

@Composable
fun SupportScreen(vm: MainViewModel) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.repo.usage.invited() }
    Column(Modifier.fillMaxSize()) {
        AppBar(title = stringResource(R.string.support), onBack = { vm.pop() })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.support_text), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.support_optional), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { Outside.link(context, SUPPORT_URL) }) { Text(stringResource(R.string.support_paypal)) }
        }
    }
}

/** La invitación de la pantalla de inicio: sale una vez, y los dos botones la sacan. */
@Composable
fun SupportInvite(vm: MainViewModel) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 12.dp, top = 12.dp, end = 12.dp)) {
            Text(stringResource(R.string.support_invite))
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = { vm.repo.usage.invited() }) { Text(stringResource(R.string.support_not_now)) }
                TextButton(onClick = { vm.push(Screen.Support) }) { Text(stringResource(R.string.support)) }
            }
        }
    }
}
