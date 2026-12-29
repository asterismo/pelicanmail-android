/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.mail.Address
import io.github.asterismo.pelicanmail.mail.AddressBook
import io.github.asterismo.pelicanmail.mail.MessageFilter

/** La libreta. Con [pick], tocar una dirección la agrega al mensaje que se está escribiendo. */
@Composable
fun ContactsScreen(vm: MainViewModel, pick: ComposeForm?) {
    val book = vm.repo.addressBook
    // La libreta no avisa: se vuelve a leer al cerrarse un diálogo.
    val content = remember(vm.ask, vm.bookChanges) { book.content }
    var search by rememberSaveable { mutableStateOf("") }
    val needle = MessageFilter.fold(search.trim())
    fun hit(vararg s: String) = needle.isEmpty() || s.any { needle in MessageFilter.fold(it) }
    val groups = content.groups.filter { hit(it.name) }
    val contacts = content.contacts.filter { hit(it.name, it.email) }
    val known = content.known.filter { hit(it.name, it.email) }
    fun choose(addresses: String) {
        if (pick != null) {
            pick.add(addresses)
            vm.pop()
        } else {
            vm.write(to = addresses)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            AppBar(title = stringResource(R.string.address_book), onBack = { vm.pop() }) {
                OverflowMenu(
                    listOf(
                        R.string.contact_new to { vm.ask = Ask.EditContact(null, Address("", "")) },
                        R.string.group_new to { vm.ask = Ask.EditGroup(null, "", "") },
                    ),
                )
            }
            OutlinedTextField(
                search, { search = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), singleLine = true,
                placeholder = { Text(stringResource(R.string.contact_search)) },
            )
            if (groups.isEmpty() && contacts.isEmpty() && known.isEmpty()) {
                EmptyState(stringResource(R.string.contacts_empty))
            } else {
                LazyColumn(contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 88.dp)) {
                    if (groups.isNotEmpty()) item { Section(R.string.groups) }
                    items(groups, key = { "g/${it.name}" }) { g ->
                        Entry(
                            g.name, g.members.joinToString(", "), onClick = { choose(content.addresses(g)) },
                            menu = listOf(
                                R.string.edit to { vm.ask = Ask.EditGroup(g.name, g.name, content.addresses(g)) },
                                R.string.delete to { vm.ask = Ask.DeleteContact(g.name) { book.removeGroup(g.name) } },
                            ),
                        )
                    }
                    if (contacts.isNotEmpty()) item { Section(R.string.contacts) }
                    items(contacts, key = { "c/${it.email}" }) { a ->
                        Entry(
                            a.display, a.email, onClick = { choose(a.toString()) },
                            menu = listOf(
                                R.string.edit to { vm.ask = Ask.EditContact(a.email, a) },
                                R.string.delete to { vm.ask = Ask.DeleteContact(a.display) { book.removeContact(a.email) } },
                            ),
                        )
                    }
                    if (known.isNotEmpty()) item { Section(R.string.known_addresses) }
                    items(known, key = { "k/${it.email}" }) { a ->
                        Entry(
                            a.display, a.email, onClick = { choose(a.toString()) },
                            menu = listOf(
                                R.string.contact_add to { vm.ask = Ask.EditContact(null, a) },
                                R.string.delete to {
                                    book.forgetKnown(a.email)
                                    vm.bookChanges++
                                },
                            ),
                        )
                    }
                }
            }
        }
        AddButton(Modifier.align(Alignment.BottomEnd), stringResource(R.string.contact_new)) { vm.ask = Ask.EditContact(null, Address("", "")) }
    }
}

@Composable
private fun Section(label: Int) = Text(
    stringResource(label), Modifier.padding(top = 14.dp, bottom = 4.dp),
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun Entry(title: String, detail: String, onClick: () -> Unit, menu: List<MenuEntry>) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != title) {
                Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        OverflowMenu(menu)
    }
}

@Composable
fun ContactDialog(vm: MainViewModel, ask: Ask.EditContact, close: () -> Unit) {
    var name by remember { mutableStateOf(ask.address.name) }
    var email by remember { mutableStateOf(ask.address.email) }
    val valid = Address.isValid(email.trim())
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (ask.old == null) R.string.contact_new else R.string.contact_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.contact_name)) })
                OutlinedTextField(
                    email, { email = it }, singleLine = true, label = { Text(stringResource(R.string.email)) },
                    isError = email.isNotBlank() && !valid,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    vm.repo.addressBook.setContact(ask.old, Address(name.trim(), email.trim()))
                    close()
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun GroupDialog(vm: MainViewModel, ask: Ask.EditGroup, close: () -> Unit) {
    var name by remember { mutableStateOf(ask.name) }
    var members by remember { mutableStateOf(TextFieldValue(ask.members, TextRange(ask.members.length))) }
    val list = Address.parseList(members.text)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (ask.old == null) R.string.group_new else R.string.group_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.group_name)) })
                AddressField(members, { members = it }, R.string.group_members, vm.repo.addressBook)
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && list.isNotEmpty() && Address.invalid(members.text).isEmpty(),
                onClick = {
                    vm.repo.addressBook.setGroup(ask.old, AddressBook.Group(name.trim(), list.map { it.email }.distinctBy { it.lowercase() }))
                    close()
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}
