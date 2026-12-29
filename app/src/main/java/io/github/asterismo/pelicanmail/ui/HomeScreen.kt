/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import io.github.asterismo.pelicanmail.CheckWorker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.BuildConfig
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.data.AccountState
import io.github.asterismo.pelicanmail.data.FolderRow
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.FolderTree

private const val SOURCE_URL = "https://github.com/asterismo/pelicanmail-android"

/** Una entrada de menú: texto y qué hace. */
typealias MenuEntry = Pair<Int, () -> Unit>

@Composable
fun OverflowMenu(entries: List<MenuEntry>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.more_options))
        }
        MenuItems(open, { open = false }, entries)
    }
}

@Composable
fun MenuItems(open: Boolean, onClose: () -> Unit, entries: List<MenuEntry>) {
    DropdownMenu(expanded = open, onDismissRequest = onClose) {
        for ((label, action) in entries) {
            DropdownMenuItem(
                text = { Text(stringResource(label)) },
                onClick = {
                    onClose()
                    action()
                },
            )
        }
    }
}

@Composable
fun HomeScreen(vm: MainViewModel) {
    val accounts by vm.repo.accounts.collectAsState()
    val states by vm.repo.states.collectAsState()
    val folders by vm.folders.collectAsState()
    val context = LocalContext.current
    val request = rememberNotificationRequest()
    val prefs by vm.repo.prefs.reading.collectAsState()
    val invite by vm.repo.usage.invite.collectAsState()
    LaunchedEffect(accounts.isNotEmpty()) {
        if (accounts.isNotEmpty() && !CheckWorker.allowed(context) && vm.repo.prefs.askNotificationsOnce()) request()
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            AppBar(title = stringResource(R.string.app_name), subtitle = if (prefs.offline) stringResource(R.string.offline) else null) {
                if (accounts.isNotEmpty()) {
                    IconButton(onClick = { vm.refreshAll() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                }
                OverflowMenu(
                    listOfNotNull<MenuEntry>(
                        R.string.account_add to { vm.addAccount() },
                        R.string.address_book to { vm.push(Screen.Contacts(null)) },
                        R.string.keys to { vm.push(Screen.Keys) },
                        R.string.preferences to { vm.push(Screen.Preferences) },
                        (if (prefs.offline) R.string.go_online else R.string.go_offline) to { vm.repo.setOffline(!prefs.offline) },
                        R.string.backup to { vm.backup() },
                        R.string.log to { vm.push(Screen.Log) },
                        (R.string.support to { vm.push(Screen.Support) }).takeIf { SUPPORT_URL.isNotEmpty() },
                        R.string.about to { vm.push(Screen.About) },
                    ),
                )
            }
            if (accounts.isEmpty()) {
                EmptyState(stringResource(R.string.home_empty))
            } else {
                // Lugar abajo para que el botón no tape la última cuenta.
                val list = rememberLazyListState()
                // Lo que se agrega arriba de lo que ya se ve queda fuera de la pantalla.
                LaunchedEffect(invite) { if (invite && list.firstVisibleItemIndex <= 1) list.scrollToItem(0) }
                LazyColumn(state = list, contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 88.dp), verticalArrangement = ListSpacing) {
                    if (invite && SUPPORT_URL.isNotEmpty()) item(key = "colaborar") { SupportInvite(vm) }
                    if (accounts.count { it.enabled } > 1) {
                        item(key = "todas") {
                            ClickCard(onClick = { vm.openFolder(null, "INBOX") }) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.all_inboxes), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                    CountBadge(folders.orEmpty().filter { it.folder.raw == "INBOX" }.sumOf { it.unread })
                                }
                            }
                        }
                    }
                    items(accounts, key = { it.id }) { a ->
                        AccountCard(vm, a, accounts, states[a.id], folders.orEmpty().filter { it.account == a.id })
                    }
                }
            }
        }
        if (accounts.any { it.enabled }) {
            WriteButton(Modifier.align(Alignment.BottomEnd)) { vm.write() }
        } else {
            AddButton(Modifier.align(Alignment.BottomEnd), stringResource(R.string.account_add)) { vm.addAccount() }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AccountCard(vm: MainViewModel, a: Account, all: List<Account>, state: AccountState?, folders: List<FolderRow>) {
    val tree = remember(folders) { FolderTree.of(folders.map { it.folder }) }
    val unread = remember(folders) { folders.associate { it.folder.raw to it.unread } }
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (a.enabled) a.email else stringResource(R.string.account_disabled, a.email),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            OverflowMenu(
                buildList<MenuEntry> {
                    if (a.enabled) add(R.string.folder_new to { vm.askNewFolder(a.id, null) })
                    add(R.string.account_edit to { vm.editAccount(a) })
                    if (a != all.first()) add(R.string.move_up to { vm.moveAccount(a.id, -1) })
                    if (a != all.last()) add(R.string.move_down to { vm.moveAccount(a.id, 1) })
                    add(R.string.account_delete to { vm.ask = Ask.DeleteAccount(a.name) { vm.deleteAccount(a) } })
                },
            )
        }
        StateLine(state, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        for ((folder, depth) in tree) {
            val count = unread[folder.raw] ?: 0
            var menu by remember { mutableStateOf(false) }
            Row(
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onLongClickLabel = stringResource(R.string.more_options),
                        onLongClick = { menu = true },
                        onClick = { if (folder.selectable) vm.openFolder(a.id, folder.raw) else menu = true },
                    )
                    .heightIn(min = 44.dp)
                    .padding(start = (12 + 16 * depth.coerceAtMost(6)).dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    folderName(folder),
                    Modifier.weight(1f),
                    fontWeight = if (count > 0) FontWeight.SemiBold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                CountBadge(count)
                MenuItems(menu, { menu = false }, vm.folderMenu(a.id, folder, folders.map { it.folder }) {})
            }
        }
    }
}

/** En qué anda la cuenta, con la barra de avance cuando se sabe cuánto falta. */
@Composable
fun StateLine(state: AccountState?, modifier: Modifier = Modifier) {
    val text = stateText(state) ?: return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (state is AccountState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state is AccountState.Syncing && state.total > 0) {
            LinearProgressIndicator(
                progress = { state.done.toFloat() / state.total },
                modifier = Modifier.fillMaxWidth().height(4.dp),
            )
        } else if (state !is AccountState.Failed) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp))
        }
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
