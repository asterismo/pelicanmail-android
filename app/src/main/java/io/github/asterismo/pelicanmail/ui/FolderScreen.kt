/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.mail.MessageFilter
import io.github.asterismo.pelicanmail.mail.MessageRow
import io.github.asterismo.pelicanmail.mail.Special

@Composable
fun FolderScreen(vm: MainViewModel, list: MessageList) {
    val accounts by vm.repo.accounts.collectAsState()
    val states by vm.repo.states.collectAsState()
    val changes by vm.repo.changes.collectAsState()
    val all by vm.folders.collectAsState()
    val mine = remember(all) { all.orEmpty().filter { it.account == list.account }.map { it.folder } }
    val folder = mine.firstOrNull { it.raw == list.raw }
    // En Enviados y Borradores importa a quién, no quién.
    val outgoing = remember(mine) {
        list.raw in listOfNotNull(Special.SENT.find(mine)?.raw, Special.DRAFTS.find(mine)?.raw)
    }
    LaunchedEffect(changes) { list.reload() }
    BackHandler(enabled = list.filtering) { list.closeFilter() }

    Column(Modifier.fillMaxSize().imePadding()) {
        AppBar(
            title = if (list.account == null) stringResource(R.string.all_inboxes) else folder?.let { folderName(it) }.orEmpty(),
            subtitle = accounts.firstOrNull { it.id == list.account }?.name,
            onBack = { vm.pop() },
        ) {
            IconButton(onClick = { if (list.filtering) list.closeFilter() else list.openFilter() }) {
                Icon(
                    if (list.filtering) Icons.Filled.Close else Icons.Filled.Search,
                    contentDescription = stringResource(if (list.filtering) R.string.filter_clear else R.string.filter),
                )
            }
            IconButton(onClick = { list.refresh() }) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
            }
        }
        if (list.filtering) FilterBar(list)
        for (a in accounts) {
            if (a.id == list.account || (list.account == null && a.enabled)) {
                StateLine(states[a.id], Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
        val items = list.items
        when {
            items == null -> Loading()
            items.isEmpty() && list.searching -> Loading()
            items.isEmpty() -> EmptyState(stringResource(if (list.text.isBlank()) R.string.folder_empty else R.string.filter_nothing))
            else -> {
                val nearEnd by remember(items.size) {
                    derivedStateOf { (list.scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > items.size - 30 }
                }
                LaunchedEffect(nearEnd, items.size) { if (nearEnd) list.more() }
                LazyColumn(state = list.scroll, contentPadding = PaddingValues(12.dp), verticalArrangement = ListSpacing) {
                    items(items, key = { "${it.account}/${it.row.uid}" }) { item ->
                        MessageCard(
                            item.row, outgoing,
                            place = if (list.account == null) accounts.firstOrNull { it.id == item.account }?.name else null,
                        ) { vm.openMessage(item) }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterBar(list: MessageList) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (list.text.isEmpty()) focus.requestFocus() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        OutlinedTextField(
            list.text, { list.type(it) }, Modifier.fillMaxWidth().focusRequester(focus),
            placeholder = { Text(stringResource(R.string.filter_hint)) }, singleLine = true,
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (f in MessageFilter.Field.entries) {
                FilterChip(
                    selected = f in list.fields, onClick = { list.toggle(f) },
                    label = {
                        Text(
                            stringResource(
                                when (f) {
                                    MessageFilter.Field.SUBJECT -> R.string.filter_subject
                                    MessageFilter.Field.FROM -> R.string.filter_from
                                    MessageFilter.Field.TO -> R.string.filter_to
                                    MessageFilter.Field.CONTENT -> R.string.filter_content
                                },
                            ),
                        )
                    },
                )
            }
        }
        if (list.searching) {
            Text(stringResource(R.string.searching_content), style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        list.searchError?.let {
            Text(
                stringResource(R.string.search_failed) + " " + errorText(it),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
fun MessageCard(m: MessageRow, outgoing: Boolean, place: String?, onClick: () -> Unit) {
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
            if (place != null) {
                Text(place, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
            }
        }
    }
}
