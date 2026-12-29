/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.data.MailItem
import io.github.asterismo.pelicanmail.mail.Address
import io.github.asterismo.pelicanmail.mail.FolderOps
import io.github.asterismo.pelicanmail.mail.FolderTree
import io.github.asterismo.pelicanmail.mail.ImapFolder
import io.github.asterismo.pelicanmail.mail.PgpKey

/** Una pregunta en un diálogo. [action] corre solo si se acepta. */
sealed interface Ask {
    class DeleteAccount(val name: String, val action: () -> Unit) : Ask
    class DeleteForever(val count: Int, val noTrash: Boolean, val action: () -> Unit) : Ask
    class DeleteFolder(val name: String, val children: Boolean, val action: () -> Unit) : Ask
    class EmptyFolder(val name: String, val action: () -> Unit) : Ask
    class MergeFolder(val name: String, val action: () -> Unit) : Ask

    /** Un nombre de carpeta: no puede llevar el separador ni estar en [taken]. */
    class FolderName(val renaming: Boolean, val initial: String, val delimiter: Char?, val taken: Set<String>, val action: (String) -> Unit) : Ask

    class NoSubject(val action: () -> Unit) : Ask
    class LeaveCompose(val encrypt: Boolean, val save: () -> Unit, val discard: () -> Unit) : Ask

    /** La frase de una clave; [action] corre cuando es la correcta. */
    class Passphrase(val key: PgpKey, val action: () -> Unit) : Ask
    class VerifyKey(val key: PgpKey) : Ask
    class DeleteKey(val key: PgpKey) : Ask
    class ExportSecretKey(val key: PgpKey, val action: () -> Unit) : Ask
    data object NewKey : Ask

    /** [old] es null para agregar uno. */
    class EditContact(val old: String?, val address: Address) : Ask
    class EditGroup(val old: String?, val name: String, val members: String) : Ask
    class DeleteContact(val name: String, val action: () -> Unit) : Ask

    class PickFolder(val items: List<MailItem>, val move: Boolean, val done: () -> Unit) : Ask
}

fun MainViewModel.askNewFolder(account: String, parent: ImapFolder?) {
    val all = folders.value.orEmpty().filter { it.account == account }.map { it.folder }
    val delimiter = parent?.delimiter ?: all.firstNotNullOfOrNull { it.delimiter }
    val prefix = if (parent == null) "" else parent.path + (delimiter ?: '/')
    ask = Ask.FolderName(false, "", delimiter, siblings(all, prefix)) { name ->
        repo.folderOp(account) { it.create(name, parent, delimiter) }
    }
}

private fun siblings(all: List<ImapFolder>, prefix: String): Set<String> =
    all.map { it.path }.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()

/** Lo que se puede hacer con una carpeta. [gone] corre si la carpeta deja de estar donde estaba. */
fun MainViewModel.folderMenu(account: String, f: ImapFolder, all: List<ImapFolder>, gone: () -> Unit): List<MenuEntry> = buildList {
    val d = f.delimiter
    val children = d != null && all.any { it.raw.startsWith(f.raw + d) }
    if (d != null) add(R.string.folder_new_inside to { askNewFolder(account, f) })
    if (!FolderOps.isProtected(f)) {
        add(R.string.folder_rename to {
            val prefix = f.path.removeSuffix(f.name)
            ask = Ask.FolderName(true, f.name, d, siblings(all, prefix) - f.name) { name ->
                gone()
                repo.folderOp(account) { it.rename(f, name) }
            }
        })
        add(R.string.folder_delete to {
            ask = Ask.DeleteFolder(f.name, children) {
                gone()
                repo.folderOp(account) { it.delete(f) }
            }
        })
        val top = FolderOps.outOfInbox(f)
        if (top != null && all.none { it.raw == top }) {
            add(R.string.folder_out_of_inbox to {
                gone()
                repo.folderOp(account) { it.moveOutOfInbox(f) }
            })
        } else if (top != null && !children) {
            add(R.string.folder_merge to {
                ask = Ask.MergeFolder(f.name) {
                    gone()
                    repo.folderOp(account, sync = top) { it.merge(f, top) }
                }
            })
        }
    }
    if (FolderOps.canEmpty(f, all)) {
        add(R.string.folder_empty_action to {
            ask = Ask.EmptyFolder(f.name) { repo.folderOp(account, sync = f.raw) { it.empty(f.raw) } }
        })
    }
}

@Composable
fun AskDialog(vm: MainViewModel, ask: Ask) {
    fun close() {
        vm.ask = null
    }
    when (ask) {
        is Ask.DeleteAccount -> Confirm(
            stringResource(R.string.account_delete), stringResource(R.string.account_delete_text, ask.name), R.string.delete, ::close, ask.action,
        )
        is Ask.DeleteForever -> Confirm(
            pluralStringResource(R.plurals.delete_forever, ask.count, ask.count),
            if (ask.noTrash) stringResource(R.string.no_trash) else null, R.string.delete_forever_button, ::close, ask.action,
        )
        is Ask.DeleteFolder -> Confirm(
            stringResource(R.string.folder_delete_title, ask.name),
            stringResource(if (ask.children) R.string.folder_delete_text_children else R.string.folder_delete_text), R.string.delete, ::close, ask.action,
        )
        is Ask.EmptyFolder -> Confirm(
            stringResource(R.string.folder_empty_title, ask.name), stringResource(R.string.folder_empty_text),
            R.string.folder_empty_action, ::close, ask.action,
        )
        is Ask.MergeFolder -> Confirm(
            stringResource(R.string.folder_merge_title, ask.name), stringResource(R.string.folder_merge_text, ask.name),
            R.string.folder_merge_button, ::close, ask.action,
        )
        is Ask.NoSubject -> Confirm(
            stringResource(R.string.no_subject_title), null, R.string.send_anyway, ::close, ask.action,
        )
        is Ask.LeaveCompose -> AlertDialog(
            onDismissRequest = ::close,
            title = { Text(stringResource(R.string.save_draft_title)) },
            text = { Text(stringResource(R.string.save_draft_text) + if (ask.encrypt) "\n\n" + stringResource(R.string.draft_unencrypted) else "") },
            confirmButton = {
                TextButton(
                    onClick = {
                        close()
                        ask.save()
                    },
                ) { Text(stringResource(R.string.save_draft)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        close()
                        ask.discard()
                    },
                ) { Text(stringResource(R.string.discard)) }
            },
        )
        is Ask.Passphrase -> PassphraseDialog(vm, ask, ::close)
        is Ask.VerifyKey -> VerifyKeyDialog(vm, ask.key, ::close)
        is Ask.DeleteKey -> Confirm(
            stringResource(R.string.key_delete_title, ask.key.name),
            if (ask.key.secret) stringResource(R.string.key_delete_secret) else null, R.string.delete, ::close,
        ) { vm.removeKey(ask.key) }
        is Ask.ExportSecretKey -> Confirm(
            stringResource(R.string.key_save_secret), stringResource(R.string.key_save_secret_text), R.string.save, ::close, ask.action,
        )
        Ask.NewKey -> NewKeyDialog(vm, ::close)
        is Ask.DeleteContact -> Confirm(
            stringResource(R.string.contact_delete_title, ask.name), null, R.string.delete, ::close, ask.action,
        )
        is Ask.EditContact -> ContactDialog(vm, ask, ::close)
        is Ask.EditGroup -> GroupDialog(vm, ask, ::close)
        is Ask.FolderName -> NameDialog(ask, ::close)
        is Ask.PickFolder -> PickDialog(vm, ask, ::close)
    }
}

@Composable
private fun Confirm(title: String, text: String?, ok: Int, close: () -> Unit, action: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            TextButton(
                onClick = {
                    close()
                    action()
                },
            ) { Text(stringResource(ok)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun NameDialog(ask: Ask.FolderName, close: () -> Unit) {
    var name by remember { mutableStateOf(ask.initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val trimmed = name.trim()
    val problem = when {
        ask.delimiter != null && ask.delimiter in trimmed -> stringResource(R.string.folder_name_delimiter, ask.delimiter.toString())
        trimmed in ask.taken -> stringResource(R.string.folder_name_taken)
        else -> null
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (ask.renaming) R.string.folder_rename else R.string.folder_new)) },
        text = {
            OutlinedTextField(
                name, { name = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                label = { Text(stringResource(R.string.folder_name)) },
                isError = problem != null, supportingText = problem?.let { { Text(it) } },
            )
        },
        confirmButton = {
            TextButton(
                enabled = trimmed.isNotEmpty() && problem == null && trimmed != ask.initial,
                onClick = {
                    close()
                    ask.action(trimmed)
                },
            ) { Text(stringResource(if (ask.renaming) R.string.folder_rename_button else R.string.folder_create_button)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PickDialog(vm: MainViewModel, ask: Ask.PickFolder, close: () -> Unit) {
    val accounts by vm.repo.accounts.collectAsState()
    val folders by vm.folders.collectAsState()
    val from = remember(ask) { ask.items.map { it.account to it.raw }.distinct().singleOrNull() }
    // Primero la cuenta de los mensajes: es lo más común.
    val order = remember(accounts) { accounts.filter { it.enabled }.sortedBy { it.id != ask.items.firstOrNull()?.account } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (ask.move) R.string.move_to else R.string.copy_to)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                for (a in order) {
                    val tree = FolderTree.of(folders.orEmpty().filter { it.account == a.id }.map { it.folder })
                    if (order.size > 1) {
                        item(key = a.id) {
                            Text(
                                a.name, Modifier.padding(top = 12.dp, bottom = 4.dp),
                                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    items(tree, key = { "${a.id}/${it.folder.raw}" }) { (f, depth) ->
                        val usable = f.selectable && (a.id to f.raw) != from
                        Text(
                            folderName(f),
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = usable) {
                                    close()
                                    vm.repo.transfer(ask.items, a.id, f.raw, ask.move)
                                    ask.done()
                                }
                                .heightIn(min = 44.dp)
                                .wrapContentHeight(Alignment.CenterVertically)
                                .padding(start = (16 * depth.coerceAtMost(6)).dp),
                            color = if (usable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}
