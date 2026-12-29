/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.mail.Address
import io.github.asterismo.pelicanmail.mail.AddressBook

@Composable
fun ComposeScreen(vm: MainViewModel, form: ComposeForm) {
    val context = LocalContext.current
    val accounts by vm.repo.accounts.collectAsState()
    val prefs by vm.repo.prefs.reading.collectAsState()
    val keys by vm.repo.keys.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { form.attach(context, it) }
    val focus = remember { FocusRequester() }
    fun leave() {
        when {
            form.busy -> Unit
            form.modified -> vm.ask = Ask.LeaveCompose(form.encrypt, save = { form.saveDraft(close = true) }, discard = { vm.pop() })
            else -> vm.pop()
        }
    }
    BackHandler { leave() }
    LaunchedEffect(form.state) { if (form.state == ComposeForm.State.DONE) vm.pop() }
    LaunchedEffect(Unit) { if (form.isReply) focus.requestFocus() }

    Column(Modifier.fillMaxSize().imePadding()) {
        AppBar(
            title = stringResource(R.string.write),
            subtitle = when (form.state) {
                ComposeForm.State.SENDING -> stringResource(R.string.sending)
                ComposeForm.State.SAVING -> stringResource(R.string.saving_draft)
                else -> null
            },
            onBack = { leave() },
            busy = form.busy,
        ) {
            IconButton(onClick = { pick.launch(arrayOf("*/*")) }, enabled = !form.busy) {
                Icon(painterResource(R.drawable.ic_attach), contentDescription = stringResource(R.string.attach))
            }
            IconButton(onClick = { form.send(false) { vm.ask = it } }, enabled = !form.busy) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send))
            }
            if (!form.busy) {
                OverflowMenu(
                    listOf(
                        R.string.save_draft to { form.saveDraft(close = false) },
                        R.string.address_book to { vm.push(Screen.Contacts(form)) },
                        R.string.key_attach to { form.attachKey { vm.notice(context.getString(R.string.key_attach_none)) } },
                    ),
                )
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            form.problem?.let { Notice(problemText(it), bad = true) }
            val enabled = accounts.filter { it.enabled }
            if (enabled.size > 1) {
                var open by remember { mutableStateOf(false) }
                val a = enabled.firstOrNull { it.id == form.account }
                Box {
                    TextButton(onClick = { open = true }, enabled = !form.busy) {
                        Text(stringResource(R.string.from) + " " + a?.email.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    AccountMenu(open, { open = false }, enabled.map { it.email }) { form.from(enabled[it]) }
                }
            }
            val book = vm.repo.addressBook
            AddressField(form.to, { form.to = it }, R.string.to, book, !form.busy)
            if (form.copies) {
                AddressField(form.cc, { form.cc = it }, R.string.cc, book, !form.busy)
                AddressField(form.bcc, { form.bcc = it }, R.string.bcc, book, !form.busy)
            } else {
                TextButton(onClick = { form.copies = true }) { Text(stringResource(R.string.add_copies)) }
            }
            OutlinedTextField(
                form.subject, { form.subject = it.replace('\n', ' ') }, Modifier.fillMaxWidth(), enabled = !form.busy, singleLine = true,
                label = { Text(stringResource(R.string.filter_subject)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            // Sin claves no molestan, salvo que se responda algo cifrado.
            if (keys.isNotEmpty() || form.sign || form.encrypt) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(form.sign, { form.sign = !form.sign }, { Text(stringResource(R.string.pgp_sign)) }, enabled = !form.busy)
                    FilterChip(form.encrypt, { form.encrypt = !form.encrypt }, { Text(stringResource(R.string.pgp_encrypt)) }, enabled = !form.busy)
                }
            }
            for (f in form.files) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(painterResource(R.drawable.ic_attach), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(f.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(sizeText(f.data.size.toLong()), style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { form.files.remove(f) }, enabled = !form.busy) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.attachment_remove))
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            BasicTextField(
                form.text, { form.text = it }, Modifier.fillMaxWidth().heightIn(min = 240.dp).focusRequester(focus), enabled = !form.busy,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = LocalContentColor.current, fontFamily = if (prefs.mono) FontFamily.Monospace else null,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        }
    }
}

@Composable
private fun problemText(p: ComposeForm.Problem): String = when (p) {
    is ComposeForm.Problem.BadAddress -> stringResource(R.string.bad_address, p.text)
    ComposeForm.Problem.NoRecipients -> stringResource(R.string.no_recipients)
    ComposeForm.Problem.Attachment -> stringResource(R.string.attach_failed)
    is ComposeForm.Problem.Failed ->
        stringResource(if (p.draft) R.string.draft_failed else R.string.send_failed) + "\n" + errorText(p.error)
}

@Composable
private fun AccountMenu(open: Boolean, onClose: () -> Unit, names: List<String>, onPick: (Int) -> Unit) {
    DropdownMenu(expanded = open, onDismissRequest = onClose) {
        names.forEachIndexed { i, n ->
            DropdownMenuItem(
                text = { Text(n) },
                onClick = {
                    onClose()
                    onPick(i)
                },
            )
        }
    }
}

/** Un campo de direcciones que completa con la libreta. */
@Composable
fun AddressField(value: TextFieldValue, onChange: (TextFieldValue) -> Unit, label: Int, book: AddressBook, enabled: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    val token = Address.lastToken(value.text)
    val options = if (focused && value.selection.end == value.text.length) book.content.complete(token) else emptyList()
    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value, onChange, Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }, enabled = enabled,
            label = { Text(stringResource(label).trimEnd(':', ' ')) }, maxLines = 4,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
        )
        for (o in options) {
            Text(
                o.label,
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        val t = Address.complete(value.text, o.insert)
                        onChange(TextFieldValue(t, TextRange(t.length)))
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
