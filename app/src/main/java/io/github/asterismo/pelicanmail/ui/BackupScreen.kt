/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.data.MailRepository
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.BackupLockedException
import io.github.asterismo.pelicanmail.mail.BackupPassphraseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Exportar e importar todo. Sigue mientras la pantalla esté en la pila, aunque se gire el teléfono. */
class BackupForm(private val repo: MailRepository, private val scope: CoroutineScope) {
    sealed interface State {
        data object Idle : State
        class Exporting(val done: Int, val total: Int) : State
        data object Exported : State
        class Opening(val files: Int) : State

        /** Hace falta la frase; [wrong] si ya se probó una. */
        class Locked(val from: Uri, val wrong: Boolean) : State
        class Ready(val accounts: List<Account>) : State
        data object Applying : State
        data object Imported : State
        class Failed(val error: Throwable) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set
    var messages by mutableStateOf(true)
    var secrets by mutableStateOf(false)
        private set
    var encrypt by mutableStateOf(true)
        private set
    var pass by mutableStateOf("")
    var again by mutableStateOf("")
    var importPass by mutableStateOf("")
    private var job: Job? = null

    val busy: Boolean get() = state is State.Exporting || state is State.Opening || state == State.Applying
    val valid: Boolean get() = !encrypt || (pass.length >= MIN_PASSPHRASE && pass == again)

    fun includeSecrets(on: Boolean) {
        secrets = on
        if (on) encrypt = true
    }

    fun encrypted(on: Boolean) {
        encrypt = on || secrets
    }

    fun fileName(): String =
        "pelicanmail-respaldo-" + SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date()) + ".tar.gz" + if (encrypt) ".gpg" else ""

    fun export(context: Context, to: Uri) {
        val resolver = context.applicationContext.contentResolver
        run(State.Exporting(0, 0)) {
            try {
                withContext(Dispatchers.IO) { resolver.openOutputStream(to, "wt") ?: throw IOException("Could not open the file") }.use { out ->
                    var last = 0L
                    repo.exportBackup(out, messages, secrets, pass.takeIf { encrypt }) { done, total ->
                        ensureRunning()
                        val now = System.currentTimeMillis()
                        if (now - last > REFRESH_MS || done == total) {
                            last = now
                            state = State.Exporting(done, total)
                        }
                    }
                }
            } catch (e: Exception) {
                // Un respaldo a medias no sirve y confunde.
                runCatching { DocumentsContract.deleteDocument(resolver, to) }
                throw e
            }
            pass = ""
            again = ""
            State.Exported
        }
    }

    fun open(context: Context, from: Uri, passphrase: String?) {
        val resolver = context.applicationContext.contentResolver
        run(State.Opening(0)) {
            try {
                val accounts = withContext(Dispatchers.IO) { resolver.openInputStream(from) ?: throw IOException("Could not open the file") }.use { input ->
                    var last = 0L
                    val size = runCatching { resolver.openAssetFileDescriptor(from, "r")?.use { it.length } }.getOrNull()?.coerceAtLeast(0) ?: 0
                    repo.openBackup(input, passphrase, size) { files ->
                        ensureRunning()
                        val now = System.currentTimeMillis()
                        if (now - last > REFRESH_MS) {
                            last = now
                            state = State.Opening(files)
                        }
                    }
                }
                importPass = ""
                State.Ready(accounts)
            } catch (_: BackupLockedException) {
                State.Locked(from, wrong = false)
            } catch (e: BackupPassphraseException) {
                State.Locked(from, wrong = true)
            }
        }
    }

    fun apply() = run(State.Applying) {
        repo.applyBackup()
        State.Imported
    }

    fun cancel() {
        job?.cancel()
        repo.forgetBackup()
        importPass = ""
        state = State.Idle
    }

    private fun ensureRunning() {
        if (job?.isActive == false) throw CancellationException()
    }

    private fun run(during: State, block: suspend () -> State) {
        state = during
        job = scope.launch {
            state = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State.Failed(e)
            }
        }
    }

    companion object {
        const val MIN_PASSPHRASE = 8
        private const val REFRESH_MS = 200L
    }
}

@Composable
fun BackupScreen(vm: MainViewModel, form: BackupForm) {
    val context = LocalContext.current
    val current by vm.repo.accounts.collectAsState()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) form.export(context, uri)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) form.open(context, uri, null)
    }
    fun leave() {
        when (form.state) {
            // A mitad de camino no se puede dejar.
            BackupForm.State.Applying -> Unit
            BackupForm.State.Imported -> vm.home()
            BackupForm.State.Idle, BackupForm.State.Exported -> vm.pop()
            else -> form.cancel()
        }
    }
    BackHandler { leave() }
    Column(Modifier.fillMaxSize().imePadding()) {
        AppBar(title = stringResource(R.string.backup), onBack = { leave() }, busy = form.busy)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (val s = form.state) {
                BackupForm.State.Idle -> Start(form, { save.launch(form.fileName()) }, { pick.launch(arrayOf("*/*")) })
                is BackupForm.State.Exporting -> {
                    Text(if (s.total == 0) stringResource(R.string.backup_saving) else stringResource(R.string.backup_saving_count, s.done, s.total))
                    Cancel(form)
                }
                BackupForm.State.Exported -> {
                    Notice(stringResource(if (form.encrypt) R.string.backup_saved_encrypted else R.string.backup_saved_plain))
                    Button(onClick = { vm.pop() }) { Text(stringResource(R.string.close)) }
                }
                is BackupForm.State.Opening -> {
                    Text(stringResource(R.string.backup_opening, s.files))
                    Cancel(form)
                }
                is BackupForm.State.Locked -> {
                    Text(stringResource(R.string.backup_locked))
                    PassphraseField(
                        form.importPass, { form.importPass = it }, R.string.passphrase,
                        if (s.wrong) stringResource(R.string.error_backup_passphrase) else null,
                    )
                    Button(onClick = { form.open(context, s.from, form.importPass) }, enabled = form.importPass.isNotEmpty()) {
                        Text(stringResource(R.string.backup_open))
                    }
                    Cancel(form)
                }
                is BackupForm.State.Ready -> {
                    Text(stringResource(R.string.backup_accounts), style = MaterialTheme.typography.titleMedium)
                    for (a in s.accounts) Text("• ${a.name} <${a.email}>" + if (a.enabled) "" else " (${stringResource(R.string.backup_disabled)})")
                    if (s.accounts.any { !it.enabled }) Text(stringResource(R.string.backup_disabled_text), style = MaterialTheme.typography.bodySmall)
                    if (current.isNotEmpty()) Notice(stringResource(R.string.backup_replace), bad = true)
                    Button(onClick = { form.apply() }) { Text(stringResource(R.string.backup_import)) }
                    Cancel(form)
                }
                BackupForm.State.Applying -> Text(stringResource(R.string.backup_applying))
                BackupForm.State.Imported -> {
                    Notice(stringResource(R.string.backup_imported))
                    Button(onClick = { vm.home() }) { Text(stringResource(R.string.close)) }
                }
                is BackupForm.State.Failed -> {
                    Notice(errorText(s.error), bad = true)
                    Button(onClick = { form.cancel() }) { Text(stringResource(R.string.close)) }
                }
            }
        }
    }
}

@Composable
private fun Cancel(form: BackupForm) = TextButton(onClick = { form.cancel() }) { Text(stringResource(R.string.cancel)) }

@Composable
private fun Start(form: BackupForm, onExport: () -> Unit, onImport: () -> Unit) {
    Text(stringResource(R.string.backup_export), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.backup_text), style = MaterialTheme.typography.bodyMedium)
    Toggle(form.messages, { form.messages = it }, R.string.backup_messages)
    Toggle(form.secrets, { form.includeSecrets(it) }, R.string.backup_secrets)
    Toggle(form.encrypt, { form.encrypted(it) }, R.string.backup_encrypt, enabled = !form.secrets)
    if (form.encrypt) {
        val short = form.pass.isNotEmpty() && form.pass.length < BackupForm.MIN_PASSPHRASE
        PassphraseField(form.pass, { form.pass = it }, R.string.passphrase, if (short) stringResource(R.string.passphrase_short) else null)
        PassphraseField(
            form.again, { form.again = it }, R.string.passphrase_again,
            if (form.again.isNotEmpty() && form.again != form.pass) stringResource(R.string.passphrase_differ) else null,
        )
        Text(stringResource(R.string.backup_encrypt_text), style = MaterialTheme.typography.bodySmall)
    }
    Button(onClick = onExport, enabled = form.valid, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_export)) }
    HorizontalDivider()
    Text(stringResource(R.string.backup_import), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.backup_import_text), style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(onClick = onImport, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_choose)) }
}
