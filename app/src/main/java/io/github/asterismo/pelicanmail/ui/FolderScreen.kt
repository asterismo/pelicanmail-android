/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.mail.MessageRow
import io.github.asterismo.pelicanmail.mail.Special

private const val MAX_ROWS = 1000

@Composable
fun FolderScreen(vm: MainViewModel, screen: Screen.Folder) {
    val accounts by vm.repo.accounts.collectAsState()
    val states by vm.repo.states.collectAsState()
    val changes by vm.repo.changes.collectAsState()
    val all by vm.folders.collectAsState()
    var rows by remember { mutableStateOf<List<MessageRow>?>(null) }
    LaunchedEffect(changes) { rows = vm.repo.messages(screen.account, screen.raw, MAX_ROWS) }
    val mine = remember(all) { all.orEmpty().filter { it.account == screen.account }.map { it.folder } }
    val folder = mine.firstOrNull { it.raw == screen.raw }
    // En Enviados y Borradores importa a quién, no quién.
    val outgoing = remember(mine) {
        screen.raw in listOfNotNull(Special.SENT.find(mine)?.raw, Special.DRAFTS.find(mine)?.raw)
    }

    Column(Modifier.fillMaxSize()) {
        AppBar(
            title = folder?.let { folderName(it) }.orEmpty(),
            subtitle = accounts.firstOrNull { it.id == screen.account }?.name,
            onBack = { vm.pop() },
        ) {
            IconButton(onClick = { vm.repo.refresh(screen.account, screen.raw) }) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
            }
        }
        StateLine(states[screen.account], Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        val list = rows
        when {
            list == null -> Loading()
            list.isEmpty() -> EmptyState(stringResource(R.string.folder_empty))
            else -> LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = ListSpacing) {
                items(list, key = { it.uid }) { MessageCard(it, outgoing) {} }
            }
        }
    }
}

@Composable
fun MessageCard(m: MessageRow, outgoing: Boolean, onClick: () -> Unit) {
    val weight = if (m.seen) FontWeight.Normal else FontWeight.Bold
    ClickCard(onClick) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (outgoing) stringResource(R.string.to_someone, m.recipients) else m.from.display,
                    Modifier.weight(1f), fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(shortDate(m.date), style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    m.subject.ifBlank { stringResource(R.string.no_subject) },
                    Modifier.weight(1f), fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (m.attachments > 0) {
                    Icon(
                        painterResource(R.drawable.ic_attach), stringResource(R.string.has_attachments),
                        Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(sizeText(m.size), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
