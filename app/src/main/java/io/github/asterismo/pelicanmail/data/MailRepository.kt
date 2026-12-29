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
import io.github.asterismo.pelicanmail.mail.FolderOps
import io.github.asterismo.pelicanmail.mail.FolderSync
import io.github.asterismo.pelicanmail.mail.ImapClient
import io.github.asterismo.pelicanmail.mail.ImapException
import io.github.asterismo.pelicanmail.mail.ImapFolder
import io.github.asterismo.pelicanmail.mail.MailCache
import io.github.asterismo.pelicanmail.mail.MimePart
import io.github.asterismo.pelicanmail.mail.NetLog
import io.github.asterismo.pelicanmail.mail.ServerGuess
import io.github.asterismo.pelicanmail.mail.Servers
import io.github.asterismo.pelicanmail.mail.SmtpClient
import io.github.asterismo.pelicanmail.mail.SyncPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Lo que falló sin que haya una pantalla esperándolo. */
    private val _failures = MutableSharedFlow<Exception>(extraBufferCapacity = 16)
    val failures: SharedFlow<Exception> = _failures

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
            // Primero la lista, que es rápida; contar los no leídos es un pedido por carpeta.
            val folders = listFolders(id, client)
            replaceFolders(id, folders.map { f ->
                w.between()
                f to (if (f.selectable) runCatching { client.unseen(f.raw) }.getOrDefault(0) else 0)
            })
        }
        syncFolder(id, "INBOX")
    }

    private fun listFolders(id: String, client: ImapClient): List<ImapFolder> {
        val folders = client.folders()
        val before = store.folders().filter { it.account == id }.associate { it.folder.raw to it.unread }
        replaceFolders(id, folders.map { it to (before[it.raw] ?: 0) })
        return folders
    }

    private fun replaceFolders(id: String, folders: List<Pair<ImapFolder, Int>>) {
        store.replaceFolders(id, folders).forEach { cache.clear(id, it) }
        changed()
    }

    fun syncFolder(id: String, raw: String) {
        val w = worker(id) ?: return
        w.submit { client ->
            var last = 0L
            // La carpeta pudo borrarse o renombrarse mientras esto esperaba su turno.
            if (raw != "INBOX" && store.folders().none { it.account == id && it.folder.raw == raw }) return@submit
            try {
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
            } catch (e: ImapException) {
                state(id, AccountState.Failed(e))
                throw e
            }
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
        source(item)?.let { MailMessage(MimePart.parse(it)) }
    }

    // ------------------------------------------------------------- organización

    /**
     * Algo con las carpetas. Después vuelve a leer la lista, haya salido bien o no, y actualiza
     * [sync] si hace falta.
     */
    fun folderOp(id: String, sync: String? = null, op: (FolderOps) -> Unit) = background {
        val w = worker(id) ?: return@background
        w.submit(first = true) { client ->
            try {
                op(FolderOps(client, id, cache, store))
            } finally {
                listFolders(id, client)
            }
        }.await()
        sync?.let { syncFolder(id, it) }
    }

    /** Copia o mueve a otra carpeta, de la misma cuenta o de otra. */
    fun transfer(items: List<MailItem>, account: String, raw: String, move: Boolean) = background {
        for ((place, group) in items.groupBy { it.account to it.raw }) {
            val (id, from) = place
            if (id == account && from == raw) continue
            if (id == account) {
                val uids = group.map { it.row.uid }
                val w = worker(id) ?: continue
                if (move) forget(id, from, uids)
                try {
                    w.submit(first = true) { client ->
                        if (client.selected != from) client.select(from)
                        if (move) client.move(uids, raw) else client.copy(uids, raw)
                    }.await()
                } catch (e: Exception) {
                    if (move) syncFolder(id, from)
                    throw e
                }
                // Una sincronización en curso pudo volver a traerlos.
                if (move) forget(id, from, uids)
            } else {
                for (item in group) {
                    val data = source(item) ?: continue
                    val to = worker(account) ?: throw IOException("Account disabled")
                    val flags = item.row.flags.filter { it in "SFR" }.map { Flags.imap(it) }
                    to.submit(first = true) { it.append(raw, flags, data) }.await()
                    // Recién cuando la copia ya está en el otro servidor.
                    if (move) expunge(id, from, listOf(item.row.uid))
                }
            }
        }
        syncFolder(account, raw)
    }

    /** Borrar para siempre: si no, es [transfer] a la Papelera. */
    fun deleteForever(items: List<MailItem>) = background {
        for ((place, group) in items.groupBy { it.account to it.raw }) expunge(place.first, place.second, group.map { it.row.uid })
    }

    private suspend fun expunge(id: String, raw: String, uids: List<Long>) {
        val w = worker(id) ?: return
        w.submit(first = true) { client ->
            if (client.selected != raw) client.select(raw)
            client.expunge(uids)
        }.await()
        forget(id, raw, uids)
    }

    /** Los saca de la copia local. */
    private fun forget(id: String, raw: String, uids: List<Long>) {
        val known = store.known(id, raw)
        for (uid in uids) known[uid]?.let { cache.remove(id, raw, uid, it.flags) }
        store.remove(id, raw, uids)
        store.recount(id, raw)
        changed()
    }

    /** Sigue aunque se cierre la pantalla; si falla, se avisa por [failures]. */
    private fun background(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _failures.emit(e)
            }
        }
    }

    // ----------------------------------------------------------- mensaje entero

    /** El mensaje tal cual es, de la copia local o del servidor. */
    private suspend fun source(item: MailItem): ByteArray? {
        fun local() = cache.full(item.account, item.raw, item.row.uid, item.row.flags)?.readBytes()
        local()?.let { return it }
        val w = worker(item.account) ?: throw IOException("Account disabled")
        val found = w.submit(first = true) { FolderSync(item.account, cache, store).fetch(it, item.raw, item.row.uid) }.await()
        return if (found) local() else null
    }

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
