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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.mail.CertProblem
import io.github.asterismo.pelicanmail.mail.ProviderNote
import io.github.asterismo.pelicanmail.mail.Security

@Composable
fun AccountScreen(vm: MainViewModel, form: AccountForm) {
    LaunchedEffect(form.step) {
        if (form.step == AccountForm.Step.DONE) vm.pop()
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        AppBar(
            title = stringResource(if (form.isNew) R.string.account_add else R.string.account_edit),
            subtitle = when (form.step) {
                AccountForm.Step.SEARCHING -> stringResource(R.string.searching_servers)
                AccountForm.Step.TESTING -> stringResource(R.string.testing)
                else -> null
            },
            onBack = { vm.pop() },
            busy = form.busy,
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Field(form.fullName, { form.fullName = it }, R.string.full_name, enabled = !form.busy, words = true)
            Field(form.email, { form.email = it }, R.string.email, enabled = !form.busy, type = KeyboardType.Email)
            PasswordField(form.password, { form.password = it }, enabled = !form.busy)
            if (form.step == AccountForm.Step.ADDRESS || form.step == AccountForm.Step.SEARCHING) {
                Button(
                    onClick = { form.search() },
                    enabled = !form.busy && form.emailValid && form.password.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.next)) }
            } else {
                ServerFields(form)
            }
        }
    }
    form.certificate?.let { CertificateDialog(it, onAccept = { form.acceptCertificate() }, onReject = { form.rejectCertificate() }) }
}

@Composable
private fun ServerFields(form: AccountForm) {
    val on = !form.busy
    form.note?.let { note ->
        Notice(
            stringResource(
                when (note) {
                    ProviderNote.GMAIL_APP_PASSWORD -> R.string.note_gmail
                    ProviderNote.APP_PASSWORD -> R.string.note_app_password
                    ProviderNote.OAUTH_ONLY -> R.string.note_oauth
                },
            ),
        )
    }
    Toggle(form.remember, { form.remember = it }, R.string.remember_password, on)

    Section(R.string.incoming)
    Server(form.imap, on)
    Field(form.user, { form.user = it }, R.string.user, enabled = on, type = KeyboardType.Email)

    Section(R.string.outgoing)
    Server(form.smtp, on)
    Toggle(form.smtpAuth, { form.smtpAuth = it }, R.string.smtp_auth, on)
    if (form.smtpAuth) {
        Toggle(form.smtpSameLogin, { form.smtpSameLogin = it }, R.string.smtp_same_login, on)
        if (!form.smtpSameLogin) {
            Field(form.smtpUser, { form.smtpUser = it }, R.string.user, enabled = on, type = KeyboardType.Email)
            PasswordField(form.smtpPassword, { form.smtpPassword = it }, enabled = on)
        }
    }

    Section(R.string.account)
    Field(form.name, { form.name = it }, R.string.account_name, enabled = on, words = true)
    Field(form.signature, { form.signature = it }, R.string.signature, enabled = on, lines = 4)
    Toggle(form.isDefault, { form.isDefault = it }, R.string.account_default, on)
    if (!form.isNew) Toggle(form.enabled, { form.enabled = it }, R.string.account_enabled, on)

    form.error?.let {
        Notice(
            stringResource(if (it.outgoing) R.string.test_failed_smtp else R.string.test_failed_imap) + "\n" + errorText(it.cause),
            bad = true,
        )
    }
    Button(onClick = { form.testAndSave() }, enabled = on && form.complete, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.test_and_save))
    }
    if (form.error != null) {
        OutlinedButton(onClick = { form.saveAnyway() }, enabled = on && form.complete, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.save_anyway))
        }
    }
}

@Composable
private fun Server(s: ServerForm, enabled: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(s.host, { s.host = it }, R.string.server, Modifier.weight(1f), enabled, KeyboardType.Uri)
        Field(s.port, { v -> s.port = v.filter { it.isDigit() }.take(5) }, R.string.port, Modifier.width(96.dp), enabled, KeyboardType.Number)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((security, label) in listOf(Security.TLS to R.string.security_tls, Security.STARTTLS to R.string.security_starttls)) {
            FilterChip(
                selected = s.security == security, onClick = { s.choose(security) }, enabled = enabled,
                label = { Text(stringResource(label)) },
            )
        }
    }
}

@Composable
private fun CertificateDialog(c: AccountForm.Certificate, onAccept: () -> Unit, onReject: () -> Unit) {
    AlertDialog(
        onDismissRequest = onReject,
        title = { Text(stringResource(R.string.cert_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.cert_text, c.error.host))
                for (p in c.error.problems) {
                    Text(
                        "• " + stringResource(
                            when (p) {
                                CertProblem.UNTRUSTED -> R.string.cert_untrusted
                                CertProblem.WRONG_NAME -> R.string.cert_wrong_name
                                CertProblem.EXPIRED -> R.string.cert_expired
                                CertProblem.NOT_YET_VALID -> R.string.cert_not_yet_valid
                            },
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(stringResource(R.string.cert_subject, c.error.subject), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.cert_issuer, c.error.issuer), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.cert_fingerprint), style = MaterialTheme.typography.labelMedium)
                Text(
                    c.error.fingerprint.uppercase().chunked(2).joinToString(":"),
                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                )
                Text(stringResource(R.string.cert_advice))
            }
        },
        confirmButton = { TextButton(onClick = onAccept) { Text(stringResource(R.string.cert_accept)) } },
        dismissButton = { TextButton(onClick = onReject) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Section(label: Int) = Text(
    stringResource(label), style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp),
)

@Composable
fun Notice(text: String, bad: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(
            containerColor = if (bad) scheme.errorContainer else scheme.secondaryContainer,
            contentColor = if (bad) scheme.onErrorContainer else scheme.onSecondaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun Field(
    value: String, onChange: (String) -> Unit, label: Int, modifier: Modifier = Modifier, enabled: Boolean = true,
    type: KeyboardType = KeyboardType.Text, words: Boolean = false, lines: Int = 1,
) {
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth(), enabled = enabled, label = { Text(stringResource(label)) },
        singleLine = lines == 1, minLines = if (lines == 1) 1 else 2, maxLines = lines,
        keyboardOptions = KeyboardOptions(
            keyboardType = type,
            autoCorrectEnabled = lines > 1,
            capitalization = when {
                words -> KeyboardCapitalization.Words
                lines > 1 -> KeyboardCapitalization.Sentences
                else -> KeyboardCapitalization.None
            },
        ),
    )
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, enabled: Boolean) {
    var visible by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(stringResource(R.string.password)) },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            TextButton(onClick = { visible = !visible }) { Text(stringResource(if (visible) R.string.hide else R.string.show)) }
        },
    )
}

@Composable
private fun Toggle(value: Boolean, onChange: (Boolean) -> Unit, label: Int, enabled: Boolean) {
    Row(
        Modifier.fillMaxWidth().toggleable(value, enabled, Role.Switch, onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = value, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(vertical = 6.dp))
    }
}
