/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.data.MailMessage
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun MessageScreen(vm: MainViewModel, view: MessageView) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accounts by vm.repo.accounts.collectAsState()
    val keys by vm.repo.keys.collectAsState()
    LaunchedEffect(keys) { view.keysChanged() }
    val ready = (view.state as? MessageView.State.Ready)?.message

    Column(Modifier.fillMaxSize()) {
        AppBar(
            title = view.item.row.subject.ifBlank { stringResource(R.string.no_subject) },
            subtitle = accounts.firstOrNull { it.id == view.item.account }?.name,
            onBack = { vm.pop() },
            busy = view.state == MessageView.State.Loading,
        ) {
            val one = listOf(view.item)
            if (ready != null) {
                IconButton(onClick = { vm.answer(view, ready, MainViewModel.Answer.REPLY) }) {
                    Icon(painterResource(R.drawable.ic_reply), contentDescription = stringResource(R.string.reply))
                }
            }
            if (!view.loose) {
                IconButton(onClick = { vm.delete(one) { vm.pop() } }) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.delete))
                }
            }
            if (ready != null) {
                OverflowMenu(
                    buildList {
                        add(R.string.reply_all to { vm.answer(view, ready, MainViewModel.Answer.REPLY_ALL) })
                        add(R.string.forward to { vm.answer(view, ready, MainViewModel.Answer.FORWARD) })
                        val id = ready.headers.ids("Message-ID").firstOrNull()
                        if ('R' in view.item.row.flags && id != null) add(R.string.see_my_reply to { vm.openReply(view.item, id) })
                        val sender = ready.headers.addresses("From").firstOrNull()
                        if (sender != null && vm.repo.addressBook.content.contact(sender.email) == null) {
                            add(R.string.contact_add_sender to { vm.ask = Ask.EditContact(null, sender) })
                        }
                        if (!view.loose) {
                            add(R.string.mark_unread to {
                                view.flag('S', false)
                                vm.pop()
                            })
                            val important = 'F' in view.item.row.flags
                            add((if (important) R.string.unmark_important else R.string.mark_important) to { view.flag('F', !important) })
                            add(R.string.move_to to { vm.ask = Ask.PickFolder(one, move = true) { vm.pop() } })
                            add(R.string.copy_to to { vm.ask = Ask.PickFolder(one, move = false) {} })
                        }
                        add((if (view.details) R.string.details_hide else R.string.details_show) to { view.details = !view.details })
                        // Un navegador pediría las imágenes remotas, y con eso podría salir algo de lo descifrado.
                        if (ready.html != null && !ready.encrypted) {
                            add(R.string.open_in_browser to { scope.launch { Outside.openInBrowser(context, ready) } })
                        }
                    },
                )
            }
        }
        when (val s = view.state) {
            MessageView.State.Loading -> EmptyState(stringResource(R.string.downloading_message))
            MessageView.State.Gone -> EmptyState(stringResource(R.string.message_gone))
            is MessageView.State.Failed -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Notice(errorText(s.error), bad = true)
                Button(onClick = { view.load() }) { Text(stringResource(R.string.retry)) }
            }
            is MessageView.State.Ready -> Body(vm, view, s.message)
        }
    }
}

@Composable
private fun Body(vm: MainViewModel, view: MessageView, m: MailMessage) {
    val prefs by view.prefs.collectAsState()
    if (view.asHtml && m.html != null) {
        // El visor desplaza solo: el resto queda fijo arriba, sin comerse la pantalla.
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) { Head(vm, view, m) }
            HtmlView(m, Modifier.fillMaxWidth().weight(1f))
        }
    } else {
        SelectionContainer {
            LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
                item { Head(vm, view, m) }
                items(m.chunks) { chunk ->
                    Text(
                        withLinks(chunk),
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = if (prefs.mono) FontFamily.Monospace else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun Head(vm: MainViewModel, view: MessageView, m: MailMessage) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val h = m.headers
        Text(h.text("Subject").ifBlank { stringResource(R.string.no_subject) }, style = MaterialTheme.typography.titleLarge)
        val lines = if (view.details) Int.MAX_VALUE else 1
        Header(R.string.from, h.addresses("From").joinToString(", ").ifEmpty { h.text("From") }, 2)
        Header(R.string.to, h.addresses("To").joinToString(", "), lines)
        Header(R.string.cc, h.addresses("Cc").joinToString(", "), lines)
        Header(
            R.string.date,
            DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.SHORT).format(Date(h.date ?: view.item.row.date)), 2,
        )
        if (view.details) {
            Header(R.string.reply_to, h.addresses("Reply-To").joinToString(", "), lines)
            Header(R.string.size, sizeText(view.item.row.size), 1)
            Header(R.string.mail_program, h.text("User-Agent").ifEmpty { h.text("X-Mailer") }, 2)
            Header(R.string.message_id, h.text("Message-ID"), 3)
        }
        m.pgp?.let { PgpBar(vm, view, m, it) }
        if (m.html != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!view.asHtml, { view.asHtml = false }, { Text(stringResource(R.string.view_text)) })
                FilterChip(view.asHtml, { view.asHtml = true }, { Text(stringResource(R.string.view_html)) })
            }
            if (view.asHtml && m.remoteContent > 0) {
                Text(stringResource(R.string.remote_blocked, m.remoteContent), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (m.attachments.isNotEmpty() && m.pgp?.error == null) Attachments(vm, view, m)
        HorizontalDivider(Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Header(label: Int, value: String, maxLines: Int) {
    if (value.isBlank()) return
    Text(
        buildAnnotatedString {
            pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
            append(stringResource(label))
            pop()
            append(" $value")
        },
        style = MaterialTheme.typography.bodyMedium, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Attachments(vm: MainViewModel, view: MessageView, m: MailMessage) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveOne = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val a = view.saving
        view.saving = null
        if (uri != null && a != null) scope.launch { Outside.save(context, a, uri) }
    }
    val saveAll = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scope.launch { Outside.saveAll(context, m.attachments, tree) }
    }
    for (a in m.attachments) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable { if (Outside.isMessage(a.part)) vm.openLoose(a.part.bytes()) else scope.launch { Outside.open(context, a) } }.heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(painterResource(R.drawable.ic_attach), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(Outside.name(a.part), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sizeText(a.size), style = MaterialTheme.typography.bodySmall)
            }
            OverflowMenu(
                buildList {
                    if (a.part.type == "application/pgp-keys" || Outside.name(a.part).endsWith(".asc", ignoreCase = true)) {
                        add(R.string.key_import_short to { vm.importKeys { a.part.bytes() } })
                    }
                    add(R.string.save to {
                        view.saving = a
                        saveOne.launch(Outside.name(a.part))
                    })
                    add(R.string.share to { scope.launch { Outside.share(context, a) } })
                },
            )
        }
    }
    if (m.attachments.size > 1) {
        TextButton(onClick = { saveAll.launch(null) }) { Text(stringResource(R.string.save_all)) }
    }
}

private val URL = Regex("""\bhttps?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

/** El texto con las direcciones web tocables y las citas en otro color. */
@Composable
private fun withLinks(text: String): AnnotatedString {
    val context = LocalContext.current
    val primary = MaterialTheme.colorScheme.primary
    val quote = MaterialTheme.colorScheme.secondary
    return remember(text, primary, quote) {
        buildAnnotatedString {
            text.split('\n').forEachIndexed { i, line ->
                if (i > 0) append('\n')
                val quoted = line.startsWith(">")
                if (quoted) pushStyle(SpanStyle(color = quote))
                var pos = 0
                for (m in URL.findAll(line)) {
                    val url = trimUrl(m.value)
                    append(line.substring(pos, m.range.first))
                    withLink(
                        LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = primary, textDecoration = TextDecoration.Underline))) {
                            Outside.link(context, url)
                        },
                    ) { append(url) }
                    pos = m.range.first + url.length
                }
                append(line.substring(pos))
                if (quoted) pop()
            }
        }
    }
}

/** El punto final de la oración o el paréntesis que la encierra no son de la dirección. */
private fun trimUrl(url: String): String {
    var u = url
    while (u.isNotEmpty()) {
        val c = u.last()
        val extra = c in ".,;:!?'*" || (c == ')' && u.count { it == '(' } < u.count { it == ')' }) ||
            (c == ']' && u.count { it == '[' } < u.count { it == ']' })
        if (!extra) break
        u = u.dropLast(1)
    }
    return u
}
