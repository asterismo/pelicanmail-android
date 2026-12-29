/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import android.content.Context
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.AccountsFile
import io.github.asterismo.pelicanmail.mail.Flags
import io.github.asterismo.pelicanmail.mail.FolderSync
import io.github.asterismo.pelicanmail.mail.ImapClient
import io.github.asterismo.pelicanmail.mail.ImapFolder
import io.github.asterismo.pelicanmail.mail.MailCache
import io.github.asterismo.pelicanmail.mail.MimePart
import io.github.asterismo.pelicanmail.mail.NetLog
import io.github.asterismo.pelicanmail.mail.ServerGuess
import io.github.asterismo.pelicanmail.mail.Servers
import io.github.asterismo.pelicanmail.mail.SmtpClient
import io.github.asterismo.pelicanmail.mail.SyncPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** En qué anda una cuenta, para la línea de abajo de su nombre. */
sealed interface AccountState {
    data object Idle : AccountState
    data object Connecting : AccountState
    data class Syncing(val raw: String, val phase: SyncPhase, val done: Int, val total: Int) : AccountState
    data object UpToDate : AccountState
    data class Failed(val error: Throwable) : AccountState
}

/** Falló la prueba de una cuenta: [outgoing] dice si fue el servidor de envío. */
class AccountTestException(val outgoing: Boolean, override val cause: Exception) : Exception(cause.message, cause)

class MailRepository(context: Context) {
    val log = NetLog()

    private val config = File(context.filesDir, "config")
    private val store = Store(context)
    private val cache = MailCache(File(context.filesDir, "datos"))
    private val accountsFile = AccountsFile(File(config, "accounts.conf"))
    val prefs = Prefs(File(config, "pelicanmail.conf"))
    private val secrets = Secrets(File(config, "claves"))

    /** Contraseñas que el usuario pidió no recordar: duran lo que dure la app abierta. */
    private val session = HashMap<String, String>()
    private val workers = HashMap<String, AccountWorker>()

    private val _accounts = MutableStateFlow(accountsFile.load())
    val accounts: StateFlow<List<Account>> = _accounts

    private val _states = MutableStateFlow<Map<String, AccountState>>(emptyMap())
    val states: StateFlow<Map<String, AccountState>> = _states

    /** Sube cada vez que cambia algo del índice, para que las pantallas vuelvan a leer. */
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes

    // ----------------------------------------------------------------- cuentas

    suspend fun detect(email: String): ServerGuess = withContext(Dispatchers.IO) {
        Servers.known(email) ?: run {
            val usual = Servers.usual(email)
            val (imap, smtp) = Servers.probe(email, log)
            usual.copy(imap = imap ?: usual.imap, smtp = smtp ?: usual.smtp)
        }
    }

    /** Entra a los dos servidores de verdad. Si algo falla, lanza AccountTestException. */
    suspend fun test(a: Account, password: String, smtpPassword: String) = withContext(Dispatchers.IO) {
        val imap = ImapClient(a.imap, a.name, log, timeoutMs = TEST_TIMEOUT)
        try {
            imap.connect()
            imap.login(a.user, password)
        } catch (e: Exception) {
            throw AccountTestException(false, e)
        } finally {
            imap.logout()
        }
        val smtp = SmtpClient(a.smtp, a.name, log, timeoutMs = TEST_TIMEOUT)
        try {
            smtp.connect()
            if (a.smtpAuth) {
                if (a.smtpSameLogin) smtp.login(a.user, password) else smtp.login(a.smtpUser, smtpPassword)
            }
        } catch (e: Exception) {
            throw AccountTestException(true, e)
        } finally {
            smtp.quit()
        }
    }

    fun newAccountId(): String = AccountsFile.newId(accounts.value)

    fun password(id: String, kind: String): String? =
        synchronized(session) { session["$id/$kind"] } ?: secrets.get(id, kind)

    suspend fun save(a: Account, password: String, smtpPassword: String) = withContext(Dispatchers.IO) {
        for ((kind, value) in listOf(Secrets.INCOMING to password, Secrets.OUTGOING to smtpPassword)) {
            secrets.put(a.id, kind, value.takeIf { a.rememberPassword })
            synchronized(session) {
                if (a.rememberPassword || value.isEmpty()) session.remove("${a.id}/$kind") else session["${a.id}/$kind"] = value
            }
        }
        val list = accounts.value
        write(if (list.any { it.id == a.id }) list.map { if (it.id == a.id) a else it } else list + a)
        restart(a.id)
        if (a.enabled) sync(a.id)
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        synchronized(workers) { workers.remove(id) }?.run {
            stop()
            join()
        }
        write(accounts.value.filter { it.id != id })
        secrets.remove(id)
        synchronized(session) { session.keys.removeAll { it.startsWith("$id/") } }
        store.removeAccount(id)
        cache.removeAccount(id)
        _states.update { it - id }
        changed()
    }

    /** Sube (-1) o baja (+1) una cuenta en la lista. */
    suspend fun move(id: String, by: Int) = withContext(Dispatchers.IO) {
        val list = accounts.value.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0 && i + by in list.indices) {
            list.add(i + by, list.removeAt(i))
            write(list)
        }
    }

    private fun write(list: List<Account>) {
        val fixed = if (list.any { it.isDefault }) list else list.mapIndexed { i, a -> a.copy(isDefault = i == 0) }
        accountsFile.save(fixed)
        _accounts.value = fixed
    }

    // ----------------------------------------------------------- sincronización

    fun syncAll() = accounts.value.filter { it.enabled }.forEach { sync(it.id) }

    /** El botón de actualizar. */
    fun refresh(id: String, raw: String? = null) {
        worker(id)?.retry()
        if (raw == null) sync(id) else syncFolder(id, raw)
    }

    /** La lista de carpetas y la Entrada. */
    fun sync(id: String) {
        val w = worker(id) ?: return
        w.submit { client ->
            val folders = client.folders()
            val before = store.folders().filter { it.account == id }.associate { it.folder.raw to it.unread }
            // Primero la lista, que es rápida; contar los no leídos es un pedido por carpeta.
            replaceFolders(id, folders.map { it to (before[it.raw] ?: 0) })
            replaceFolders(id, folders.map { f ->
                w.between()
                f to (if (f.selectable) runCatching { client.unseen(f.raw) }.getOrDefault(0) else 0)
            })
        }
        syncFolder(id, "INBOX")
    }

    private fun replaceFolders(id: String, folders: List<Pair<ImapFolder, Int>>) {
        store.replaceFolders(id, folders).forEach { cache.clear(id, it) }
        changed()
    }

    fun syncFolder(id: String, raw: String) {
        val w = worker(id) ?: return
        w.submit { client ->
            var last = 0L
            FolderSync(id, cache, store).sync(
                client, raw,
                progress = { phase, done, total ->
                    state(id, AccountState.Syncing(raw, phase, done, total))
                    val now = System.currentTimeMillis()
                    if (phase != SyncPhase.LIST && (now - last > REFRESH_MS || done == total)) {
                        last = now
                        changed()
                    }
                },
                between = w::between,
            )
            store.recount(id, raw)
            state(id, AccountState.UpToDate)
            changed()
        }
    }

    private fun worker(id: String): AccountWorker? {
        val a = accounts.value.firstOrNull { it.id == id && it.enabled } ?: return null
        return synchronized(workers) {
            workers.getOrPut(id) {
                AccountWorker(a, { password(id, Secrets.INCOMING) }, log) { state(id, it) }
            }
        }
    }

    /** Con los datos nuevos de la cuenta; también sirve para volver a intentar después de un rechazo. */
    private fun restart(id: String) {
        synchronized(workers) { workers.remove(id) }?.stop()
        state(id, AccountState.Idle)
    }

    private fun state(id: String, s: AccountState) = _states.update { it + (id to s) }

    private fun changed() = _changes.update { it + 1 }

    // ----------------------------------------------------------------- lectura

    suspend fun folders(): List<FolderRow> = withContext(Dispatchers.IO) { store.folders() }

    suspend fun messages(accounts: List<String>, raw: String, limit: Int, match: (MailItem) -> Boolean): List<MailItem> =
        withContext(Dispatchers.IO) { store.messages(accounts, raw, limit, match) }

    /** Los mensajes de la carpeta que contienen ese texto, según el servidor. */
    suspend fun search(id: String, raw: String, text: String): Set<Long> {
        val w = worker(id) ?: return emptySet()
        return w.submit(first = true) { client ->
            if (client.selected != raw) client.select(raw)
            client.searchText(text).toSet()
        }.await()
    }

    /** El mensaje entero, de la copia local o del servidor; null si ya no existe. */
    suspend fun open(item: MailItem): MailMessage? = withContext(Dispatchers.IO) {
        read(item) ?: run {
            val w = worker(item.account) ?: throw IOException("Account disabled")
            val found = w.submit(first = true) { FolderSync(item.account, cache, store).fetch(it, item.raw, item.row.uid) }.await()
            if (found) read(item) else null
        }
    }

    private fun read(item: MailItem): MailMessage? =
        cache.full(item.account, item.raw, item.row.uid, item.row.flags)?.let { MailMessage(MimePart.parse(it.readBytes())) }

    /** Cambia una marca acá enseguida, y en el servidor apenas se pueda. */
    suspend fun setFlag(items: List<MailItem>, letter: Char, on: Boolean) = withContext(Dispatchers.IO) {
        for ((place, group) in items.groupBy { it.account to it.raw }) {
            val (id, raw) = place
            val uids = group.map { it.row.uid }
            flagLocally(id, raw, uids, letter, on)
            worker(id)?.submit(first = true) { client ->
                if (client.selected != raw) client.select(raw)
                client.setFlag(uids, Flags.imap(letter), on)
                // Una sincronización en curso pudo traer la marca vieja.
                flagLocally(id, raw, uids, letter, on)
            }
        }
    }

    private fun flagLocally(id: String, raw: String, uids: List<Long>, letter: Char, on: Boolean) {
        val known = store.known(id, raw)
        val new = uids.mapNotNull { uid -> known[uid]?.let { uid to Flags.with(it.flags, letter, on) } }
            .filter { (uid, f) -> f != known.getValue(uid).flags }.toMap()
        if (new.isEmpty()) return
        new.forEach { (uid, f) -> cache.setFlags(id, raw, uid, known.getValue(uid).flags, f) }
        store.setFlags(id, raw, new)
        store.recount(id, raw)
        changed()
    }

    private companion object {
        const val TEST_TIMEOUT = 20_000
        const val REFRESH_MS = 700L
    }
}
