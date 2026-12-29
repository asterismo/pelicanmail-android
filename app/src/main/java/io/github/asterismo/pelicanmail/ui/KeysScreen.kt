/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.data.MailMessage
import io.github.asterismo.pelicanmail.mail.Address
import io.github.asterismo.pelicanmail.mail.PgpKey
import io.github.asterismo.pelicanmail.mail.PgpResult
import io.github.asterismo.pelicanmail.mail.PgpSignature
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** La huella de a cuatro, para compararla leyéndola en voz alta. */
private fun grouped(fingerprint: String) = fingerprint.chunked(4).joinToString(" ")

private fun day(time: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(time))

@Composable
fun KeysScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val keys by vm.repo.keys.collectAsState()
    var open by rememberSaveable { mutableStateOf<String?>(null) }

    /** Lo que se va a guardar en el archivo que se elija. */
    var saving by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importKeys { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pgp-keys")) { uri ->
        val what = saving
        saving = null
        if (uri != null && what != null) {
            scope.launch {
                val ok = vm.repo.withKeys { r ->
                    val text = if (what.second) r.exportSecret(what.first) else r.export(what.first)
                    runCatching {
                        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text!!.toByteArray()) }
                    }.isSuccess
                }
                vm.notice(context.getString(if (ok) R.string.saved else R.string.save_failed))
            }
        }
    }
    fun store(k: PgpKey, secret: Boolean) {
        saving = k.fingerprint to secret
        save.launch("0x${k.shortId}${if (secret) "-secret" else ""}.asc")
    }
    fun share(k: PgpKey) {
        scope.launch {
            val text = vm.repo.withKeys { it.export(k.fingerprint) } ?: return@launch
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(send, null))
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            AppBar(title = stringResource(R.string.keys), onBack = { vm.pop() }) {
                OverflowMenu(
                    listOf(
                        R.string.key_import_file to { pick.launch(arrayOf("*/*")) },
                        R.string.key_import_clipboard to { vm.importKeys { clipboard.getText()?.text?.toByteArray() } },
                        R.string.key_new to { vm.ask = Ask.NewKey },
                    ),
                )
            }
            if (keys.isEmpty()) {
                EmptyState(stringResource(R.string.keys_empty))
            } else {
                LazyColumn(contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 88.dp), verticalArrangement = ListSpacing) {
                    items(keys, key = { it.fingerprint }) { k ->
                        ClickCard(onClick = { open = if (open == k.fingerprint) null else k.fingerprint }) {
                            Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(k.name, style = MaterialTheme.typography.titleSmall)
                                    Text(status(k), style = MaterialTheme.typography.bodySmall)
                                    if (open == k.fingerprint) Details(k)
                                }
                                OverflowMenu(
                                    buildList {
                                        if (!k.secret && !k.verified) add(R.string.key_verify to { vm.ask = Ask.VerifyKey(k) })
                                        if (!k.secret && k.verified) add(R.string.key_unverify to { vm.verifyKey(k, false) })
                                        add(R.string.key_share to { share(k) })
                                        add(R.string.key_save to { store(k, false) })
                                        if (k.secret) add(R.string.key_save_secret to { vm.ask = Ask.ExportSecretKey(k) { store(k, true) } })
                                        add(R.string.delete to { vm.ask = Ask.DeleteKey(k) })
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        AddButton(Modifier.align(Alignment.BottomEnd), stringResource(R.string.key_import_file)) { pick.launch(arrayOf("*/*")) }
    }
}

@Composable
private fun status(k: PgpKey): String = listOfNotNull(
    stringResource(if (k.secret) R.string.key_own else if (k.verified) R.string.key_verified else R.string.key_unverified),
    if (k.revoked) stringResource(R.string.key_revoked) else null,
    if (k.expired()) stringResource(R.string.key_expired) else null,
    if (!k.canEncrypt && !k.revoked && !k.expired()) stringResource(R.string.key_no_encrypt) else null,
).joinToString(" · ")

@Composable
private fun Details(k: PgpKey) {
    SelectionContainer {
        Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (id in k.userIds.drop(1)) Text(id, style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.key_fingerprint), style = MaterialTheme.typography.labelMedium)
            Text(grouped(k.fingerprint), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Text(
                stringResource(R.string.key_created, day(k.created)) + " · " +
                    if (k.expires == 0L) stringResource(R.string.key_no_expiry) else stringResource(R.string.key_expires, day(k.expires)),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

// ------------------------------------------------------------ la barra del mensaje

private enum class Tone(val light: Long, val dark: Long) {
    GOOD(0xFFCDEBCB, 0xFF1F4A24), DOUBT(0xFFFFEDB0, 0xFF55430A), BAD(0xFFFFD6D1, 0xFF6B1E18), INFO(0xFFD6E2FA, 0xFF1F3560),
}

/** Qué se sabe de la firma y el cifrado, con los colores del escritorio. */
@Composable
fun PgpBar(vm: MainViewModel, view: MessageView, m: MailMessage, r: PgpResult) {
    val s = r.signature
    val tone = when {
        r.error == PgpResult.Problem.DAMAGED -> Tone.BAD
        s == null -> if (r.error == null) Tone.INFO else Tone.DOUBT
        s.status == PgpSignature.Status.INVALID || s.status == PgpSignature.Status.REVOKED_KEY -> Tone.BAD
        s.status == PgpSignature.Status.GOOD && !m.otherSigner -> Tone.GOOD
        else -> Tone.DOUBT
    }
    val dark = isSystemInDarkTheme()
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(
            containerColor = Color(if (dark) tone.dark else tone.light), contentColor = if (dark) Color.White else Color(0xFF1B1B1B),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            when (r.error) {
                null -> if (r.encrypted) Text(stringResource(R.string.pgp_encrypted), style = MaterialTheme.typography.bodyMedium)
                PgpResult.Problem.NO_KEY -> Text(stringResource(R.string.pgp_no_key), style = MaterialTheme.typography.bodyMedium)
                PgpResult.Problem.DAMAGED -> Text(stringResource(R.string.pgp_damaged), style = MaterialTheme.typography.bodyMedium)
                PgpResult.Problem.LOCKED -> {
                    Text(stringResource(R.string.pgp_locked), style = MaterialTheme.typography.bodyMedium)
                    r.locked?.let { k ->
                        TextButton(onClick = { vm.ask = Ask.Passphrase(k) { view.load() } }) { Text(stringResource(R.string.pgp_unlock)) }
                    }
                }
            }
            if (s != null) {
                Text(signatureText(s), style = MaterialTheme.typography.bodyMedium)
                if (m.otherSigner) Text(stringResource(R.string.pgp_other_signer), style = MaterialTheme.typography.bodyMedium)
                if (view.details) {
                    s.fingerprint?.let { Text(grouped(it), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                    if (s.created > 0) {
                        Text(
                            stringResource(R.string.pgp_signed_on, DateFormat.getDateTimeInstance().format(Date(s.created))),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (s.status == PgpSignature.Status.UNVERIFIED_KEY || s.status == PgpSignature.Status.MISSING_KEY) {
                    TextButton(onClick = { vm.push(Screen.Keys) }) { Text(stringResource(R.string.keys)) }
                }
            }
        }
    }
}

@Composable
private fun signatureText(s: PgpSignature): String = when (s.status) {
    PgpSignature.Status.GOOD -> stringResource(R.string.pgp_good, s.signer)
    PgpSignature.Status.UNVERIFIED_KEY -> stringResource(R.string.pgp_unverified, s.signer)
    PgpSignature.Status.EXPIRED_KEY -> stringResource(R.string.pgp_expired, s.signer)
    PgpSignature.Status.MISSING_KEY -> stringResource(R.string.pgp_missing, s.signer)
    PgpSignature.Status.UNTRUSTED -> stringResource(R.string.pgp_untrusted)
    PgpSignature.Status.REVOKED_KEY -> stringResource(R.string.pgp_revoked, s.signer)
    PgpSignature.Status.INVALID -> stringResource(R.string.pgp_invalid)
}

// ---------------------------------------------------------------------- diálogos

@Composable
fun PassphraseField(value: String, onChange: (String) -> Unit, label: Int, error: String? = null, enabled: Boolean = true) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, label = { Text(stringResource(label)) },
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
    isError = error != null, supportingText = error?.let { { Text(it) } },
)

@Composable
fun PassphraseDialog(vm: MainViewModel, ask: Ask.Passphrase, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var keep by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.passphrase_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ask.key.name)
                PassphraseField(
                    text,
                    {
                        text = it
                        wrong = false
                    },
                    R.string.passphrase, if (wrong) stringResource(R.string.passphrase_wrong) else null,
                )
                Toggle(keep, { keep = it }, R.string.passphrase_remember)
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotEmpty() && !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        val ok = vm.repo.unlock(ask.key.fingerprint, text, keep)
                        busy = false
                        wrong = !ok
                        if (ok) {
                            close()
                            ask.action()
                        }
                    }
                },
            ) { Text(stringResource(R.string.pgp_unlock)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun VerifyKeyDialog(vm: MainViewModel, key: PgpKey, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.key_verify)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.key_verify_text, key.name))
                Text(grouped(key.fingerprint), fontFamily = FontFamily.Monospace)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    vm.verifyKey(key, true)
                    close()
                },
            ) { Text(stringResource(R.string.key_verify_ok)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun NewKeyDialog(vm: MainViewModel, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val account = remember { vm.repo.accounts.value.let { all -> all.firstOrNull { it.isDefault } ?: all.firstOrNull() } }
    var name by remember { mutableStateOf(account?.fullName.orEmpty()) }
    var email by remember { mutableStateOf(account?.email.orEmpty()) }
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val clean = name.trim().filterNot { it in "<>()\"" }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.key_new)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.contact_name)) })
                OutlinedTextField(
                    email, { email = it }, singleLine = true, label = { Text(stringResource(R.string.email)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false),
                )
                PassphraseField(pass, { pass = it }, R.string.passphrase)
                PassphraseField(
                    again, { again = it }, R.string.passphrase_again,
                    if (again.isNotEmpty() && again != pass) stringResource(R.string.passphrase_differ) else null,
                )
                Text(stringResource(R.string.key_new_text), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && Address.isValid(email.trim()) && pass == again,
                onClick = {
                    busy = true
                    scope.launch {
                        val ok = runCatching { vm.repo.withKeys { it.generate(clean, email.trim(), pass) } }.isSuccess
                        if (!ok) vm.notice(context.getString(R.string.key_new_failed))
                        close()
                    }
                },
            ) { Text(stringResource(R.string.folder_create_button)) }
        },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}
