/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.asterismo.pelicanmail.CheckWorker
import io.github.asterismo.pelicanmail.PelicanApp
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.data.FolderRow
import io.github.asterismo.pelicanmail.data.MailItem
import io.github.asterismo.pelicanmail.data.MailMessage
import io.github.asterismo.pelicanmail.data.OfflineException
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.Composition
import io.github.asterismo.pelicanmail.mail.ImapMessage
import io.github.asterismo.pelicanmail.mail.MessageRow
import io.github.asterismo.pelicanmail.mail.PgpKey
import io.github.asterismo.pelicanmail.mail.Special
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/** Las pantallas de la app; la pila de «atrás» es una lista común. */
sealed interface Screen {
    data object Home : Screen
    data object About : Screen
    data object Support : Screen
    data object Log : Screen
    data class EditAccount(val form: AccountForm) : Screen
    data class Folder(val list: MessageList) : Screen
    data class Message(val view: MessageView) : Screen
    data class Compose(val form: ComposeForm) : Screen
    data class Contacts(val pick: ComposeForm?) : Screen
    data object Preferences : Screen
    data object Keys : Screen
    data class BackupAll(val form: BackupForm) : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val repo = (app as PelicanApp).repo

    private val unfinishedDir = File(app.filesDir, "redaccion")

    val stack = mutableStateListOf<Screen>(Screen.Home)

    /** Las carpetas de cada cuenta; null mientras se leen por primera vez. */
    val folders: StateFlow<List<FolderRow>?> =
        combine(repo.changes, repo.accounts) { _, _ -> repo.folders() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Lo que se le está preguntando a la persona, si hay algo. */
    var ask by mutableStateOf<Ask?>(null)

    /** Cambios en la libreta que no pasan por un diálogo. */
    var bookChanges by mutableIntStateOf(0)

    init {
        repo.syncAll()
        unfinished()
    }

    fun push(s: Screen) {
        stack.add(s)
    }

    fun pop() {
        if (stack.size > 1) {
            val gone = stack.removeAt(stack.size - 1)
            if (gone is Screen.EditAccount) gone.form.cancel()
            if (gone is Screen.Compose) saveUnfinished()
        }
    }

    fun addAccount() = push(Screen.EditAccount(AccountForm(repo, viewModelScope, null)))

    fun editAccount(a: Account) = push(Screen.EditAccount(AccountForm(repo, viewModelScope, a)))

    /** Sin cuenta, las Entradas de todas juntas. */
    fun openFolder(account: String?, raw: String) {
        push(Screen.Folder(MessageList(repo, viewModelScope, account, raw)))
        if (account != null) repo.syncFolder(account, raw)
    }

    // --------------------------------------------------------------- redacción

    /** Lo que se estaba escribiendo cuando el sistema cerró la app. */
    private fun unfinished() {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { ComposeForm.load(unfinishedDir) }
            for (s in saved) push(Screen.Compose(ComposeForm.restore(repo, viewModelScope, s)))
        }
    }

    /** Guarda lo que se está escribiendo por si el sistema cierra la app. */
    fun saveUnfinished() {
        val open = stack.filterIsInstance<Screen.Compose>().map { it.form.snapshot() }
        thread { ComposeForm.save(unfinishedDir, open) }
    }

    fun backup() = push(Screen.BackupAll(BackupForm(repo, viewModelScope)))

    /** Después de importar, lo que había abierto ya no existe. */
    fun home() {
        while (stack.size > 1) stack.removeAt(stack.size - 1)
        saveUnfinished()
    }

    private fun defaultAccount(preferred: String? = null): Account? {
        val all = repo.accounts.value.filter { it.enabled }
        return all.firstOrNull { it.id == preferred } ?: all.firstOrNull { it.isDefault } ?: all.firstOrNull()
    }

    fun write(to: String = "", account: String? = null) {
        val a = defaultAccount(account) ?: return
        push(Screen.Compose(ComposeForm(repo, viewModelScope, a.id, Composition.blank(to, a.signature))))
    }

    enum class Answer { REPLY, REPLY_ALL, FORWARD }

    fun answer(view: MessageView, m: MailMessage, how: Answer) {
        val a = Composition.account(m.headers, repo.accounts.value, draft = false) ?: defaultAccount(view.item.account) ?: return
        val words = words(m)
        viewModelScope.launch {
            val c = withContext(Dispatchers.Default) {
                if (how == Answer.FORWARD) Composition.forward(m.part, m.text, a.signature, words)
                else Composition.reply(m.part, m.text, how == Answer.REPLY_ALL, repo.ownAddresses, a.signature, words)
            }.copy(encrypt = m.encrypted) // Lo que vino cifrado no sale en claro sin querer.
            push(Screen.Compose(ComposeForm(repo, viewModelScope, a.id, c, replyTo = view.item.takeIf { how != Answer.FORWARD && !view.loose })))
        }
    }

    private fun words(m: MailMessage): Composition.Words {
        val c = getApplication<Application>()
        val h = m.headers
        val who = h.addresses("From").firstOrNull()?.toString() ?: h.text("From")
        val date = h.date?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) } ?: h.text("Date")
        return Composition.Words(
            wrote = c.getString(R.string.wrote, date, who),
            forwarded = c.getString(R.string.forwarded_message),
            headers = listOf(
                R.string.from to who, R.string.date to date, R.string.subject to h.text("Subject"),
                R.string.to to h.addresses("To").joinToString(", "), R.string.cc to h.addresses("Cc").joinToString(", "),
            ).filter { it.second.isNotBlank() }.map { (label, value) -> c.getString(label) + " " + value },
        )
    }

    fun openDraft(item: MailItem) {
        viewModelScope.launch {
            try {
                val m = repo.open(item) ?: return@launch
                val a = Composition.account(m.headers, repo.accounts.value, draft = true)
                val c = withContext(Dispatchers.Default) { Composition.draft(m.part, m.text) }
                push(Screen.Compose(ComposeForm(repo, viewModelScope, a?.id ?: item.account, c, draft = item)))
            } catch (e: IOException) {
                notice(errorText(getApplication(), e))
            }
        }
    }

    fun openReply(item: MailItem, messageId: String) {
        viewModelScope.launch {
            try {
                val reply = repo.findReply(item, messageId)
                if (reply != null) openMessage(reply) else notice(getApplication<Application>().getString(R.string.reply_not_found))
            } catch (e: IOException) {
                notice(errorText(getApplication(), e))
            }
        }
    }

    fun notice(text: String) = Toast.makeText(getApplication(), text, Toast.LENGTH_LONG).show()

    /** Un enlace mailto o algo compartido desde otra app. Solo se abre la redacción: enviar es de la persona. */
    fun handle(intent: Intent) {
        val a = defaultAccount()
        when (intent.action) {
            CheckWorker.OPEN -> {
                val id = intent.getStringExtra(CheckWorker.ACCOUNT) ?: return
                val uid = intent.getLongExtra(CheckWorker.UID, 0)
                if (repo.accounts.value.none { it.id == id && it.enabled }) return
                openFolder(id, "INBOX")
                if (uid > 0) viewModelScope.launch { repo.item(id, uid)?.let { openMessage(it) } }
            }
            Intent.ACTION_SENDTO, Intent.ACTION_VIEW -> {
                val uri = intent.dataString ?: return
                if (intent.data?.scheme == "content") return openFile(intent.data!!)
                if (a == null) return notice(getApplication<Application>().getString(R.string.no_account))
                Composition.mailto(uri, a.signature)?.let { push(Screen.Compose(ComposeForm(repo, viewModelScope, a.id, it))) }
            }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                if (a == null) return notice(getApplication<Application>().getString(R.string.no_account))
                val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                val c = Composition(
                    subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().replace(Regex("[\\r\\n]+"), " "),
                    text = text + "\n" + Composition.signature(a.signature),
                )
                val form = ComposeForm(repo, viewModelScope, a.id, c)
                push(Screen.Compose(form))
                val uris = if (intent.action == Intent.ACTION_SEND) {
                    listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                } else {
                    IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                }
                form.attach(getApplication(), uris)
            }
        }
    }

    /** Agrega las claves de un archivo o un texto y cuenta cuántas eran. */
    fun importKeys(read: () -> ByteArray?) {
        val c = getApplication<Application>()
        viewModelScope.launch {
            val found = try {
                repo.withKeys { r -> read()?.let { r.import(it) } }.orEmpty()
            } catch (_: IOException) {
                emptyList()
            } catch (_: SecurityException) {
                emptyList()
            }
            notice(if (found.isEmpty()) c.getString(R.string.key_import_none) else c.getString(R.string.key_imported, found.joinToString { it.name }))
        }
    }

    /** Un mensaje que no está en ninguna carpeta: un adjunto, o un archivo .eml. */
    fun openLoose(data: ByteArray) {
        val m = ImapMessage(0, setOf("\\seen"), data.size.toLong(), System.currentTimeMillis(), null, data)
        push(Screen.Message(MessageView(repo, viewModelScope, MailItem("", "", MessageRow.of(m, m.received, full = true)), data)))
    }

    private fun openFile(uri: Uri) {
        val c = getApplication<Application>()
        viewModelScope.launch {
            val f = withContext(Dispatchers.IO) { ComposeForm.read(c, uri) }
            if (f != null) openLoose(f.data) else notice(c.getString(R.string.open_failed))
        }
    }

    fun openMessage(item: MailItem) = push(Screen.Message(MessageView(repo, viewModelScope, item)))

    fun refreshAll() =
        if (repo.prefs.reading.value.offline) notice(errorText(getApplication(), OfflineException())) else repo.accounts.value.filter { it.enabled }.forEach { repo.refresh(it.id) }

    fun moveAccount(id: String, by: Int) {
        viewModelScope.launch { repo.move(id, by) }
    }

    /** A la Papelera; si ya están ahí o no hay, se pregunta antes de borrar para siempre. */
    fun delete(items: List<MailItem>, done: () -> Unit) {
        if (items.isEmpty()) return
        val all = folders.value.orEmpty()
        val trash = items.map { it.account }.distinct()
            .associateWith { id -> Special.TRASH.find(all.filter { it.account == id }.map { it.folder })?.raw }
        val (forever, movable) = items.partition { trash[it.account].let { t -> t == null || t == it.raw } }
        fun move() = movable.groupBy { it.account }.forEach { (id, group) -> repo.transfer(group, id, trash.getValue(id)!!, move = true) }
        if (forever.isEmpty()) {
            move()
            done()
        } else {
            ask = Ask.DeleteForever(forever.size, forever.any { trash[it.account] == null }) {
                move()
                repo.deleteForever(forever)
                done()
            }
        }
    }

    fun flag(items: List<MailItem>, letter: Char, on: Boolean) {
        viewModelScope.launch { repo.setFlag(items, letter, on) }
    }

    fun removeKey(k: PgpKey) {
        viewModelScope.launch { repo.removeKey(k.fingerprint) }
    }

    fun verifyKey(k: PgpKey, on: Boolean) {
        viewModelScope.launch { repo.withKeys { it.setVerified(k.fingerprint, on) } }
    }

    fun deleteAccount(a: Account) {
        viewModelScope.launch { repo.delete(a.id) }
    }
}
