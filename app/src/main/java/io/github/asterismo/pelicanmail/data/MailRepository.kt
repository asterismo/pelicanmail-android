/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import android.content.Context
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.AccountsFile
import io.github.asterismo.pelicanmail.mail.AddressBook
import io.github.asterismo.pelicanmail.mail.Backup
import io.github.asterismo.pelicanmail.mail.Flags
import io.github.asterismo.pelicanmail.mail.FolderOps
import io.github.asterismo.pelicanmail.mail.FolderSync
import io.github.asterismo.pelicanmail.mail.ImapClient
import io.github.asterismo.pelicanmail.mail.ImapException
import io.github.asterismo.pelicanmail.mail.ImapFolder
import io.github.asterismo.pelicanmail.mail.KeyFile
import io.github.asterismo.pelicanmail.mail.Keyring
import io.github.asterismo.pelicanmail.mail.MailCache
import io.github.asterismo.pelicanmail.mail.MimePart
import io.github.asterismo.pelicanmail.mail.NetLog
import io.github.asterismo.pelicanmail.mail.NewMail
import io.github.asterismo.pelicanmail.mail.OutgoingMessage
import io.github.asterismo.pelicanmail.mail.PendingFlags
import io.github.asterismo.pelicanmail.mail.Pgp
import io.github.asterismo.pelicanmail.mail.PgpKey
import io.github.asterismo.pelicanmail.mail.ServerGuess
import io.github.asterismo.pelicanmail.mail.Servers
import io.github.asterismo.pelicanmail.mail.SmtpClient
import io.github.asterismo.pelicanmail.mail.Special
import io.github.asterismo.pelicanmail.mail.SyncPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

/** El mensaje salió, pero no se pudo guardar la copia; se reintenta en la próxima sincronización. */
class CopyException(override val cause: IOException) : IOException(cause.message, cause)

class NoSpaceException : IOException("Not enough free space")

/** Un borrador en el servidor: el identificador que comparten sus versiones y, si se abrió uno, cuál. */
class DraftRef(val id: String, val raw: String? = null, val uid: Long? = null)

class MailRepository(context: Context) {
    val log = NetLog()

    private val config = File(context.filesDir, "config")
    private val store = Store(context)

    /** Si importar un respaldo quedó cortado justo al cambiar de carpeta, vuelve la de antes. */
    private val dataDir = File(context.filesDir, "datos").also { d ->
        File(d.path + ".antes").let { if (it.isDirectory && !d.exists()) it.renameTo(d) }
    }
    private val cache = MailCache(dataDir)
    val addressBook = AddressBook(dataDir)

    /** Copias de mensajes ya enviados que todavía no llegaron a la carpeta Enviados. */
    private val pending = File(context.filesDir, "pendientes")
    private val pendingFlags = PendingFlags(File(pending, "marcas"))
    private val accountsFile = AccountsFile(File(config, "accounts.conf"))
    val prefs = Prefs(File(config, "pelicanmail.conf"))
    val usage = Usage(File(config, "uso.conf"))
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

    // ----------------------------------------------------------------- OpenPGP

    private val keyring by lazy { Keyring(File(config, "openpgp"), { secrets.seal(it, KEYS) }, { secrets.unseal(it, KEYS) }) }
    private val pgp by lazy { Pgp(keyring) { password(it, Secrets.PASSPHRASE) } }

    private val _keys = MutableStateFlow<List<PgpKey>>(emptyList())
    val keys: StateFlow<List<PgpKey>> = _keys

    init {
        scope.launch { _keys.value = keyring.all() }
    }

    /** Algo con las claves, fuera del hilo de la pantalla. */
    suspend fun <T> withKeys(block: (Keyring) -> T): T = withContext(Dispatchers.IO) {
        try {
            block(keyring)
        } finally {
            _keys.value = keyring.all()
        }
    }

    suspend fun removeKey(fingerprint: String) = withKeys {
        it.remove(fingerprint)
        secrets.remove(fingerprint)
        synchronized(session) { session.remove("$fingerprint/${Secrets.PASSPHRASE}") }
    }

    /** Guarda la frase si es la correcta; sin [remember], hasta que se cierre la app. */
    suspend fun unlock(fingerprint: String, passphrase: String, remember: Boolean): Boolean = withContext(Dispatchers.IO) {
        val ok = keyring.checkPassphrase(fingerprint, passphrase)
        if (ok) {
            synchronized(session) { session["$fingerprint/${Secrets.PASSPHRASE}"] = passphrase }
            if (remember) secrets.put(fingerprint, Secrets.PASSPHRASE, passphrase)
        }
        ok
    }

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

    val ownAddresses: Set<String> get() = accounts.value.map { it.email.lowercase() }.toSet()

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
        File(pending, id).deleteRecursively()
        pendingFlags.forget(id)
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

    private val offline: Boolean get() = prefs.reading.value.offline

    fun setOffline(on: Boolean) {
        prefs.set(prefs.reading.value.copy(offline = on))
        if (on) {
            // Corta también lo que esté en curso.
            for (a in accounts.value) restart(a.id)
        } else {
            syncAll()
        }
    }

    /** El botón de actualizar. */
    fun refresh(id: String, raw: String? = null) {
        worker(id)?.retry()
        if (raw == null) sync(id) else syncFolder(id, raw)
    }

    /** La lista de carpetas y la Entrada. */
    fun sync(id: String) {
        if (offline) return
        val w = worker(id) ?: return
        w.submit { client ->
            sendFlags(id, client)
            // Primero la lista, que es rápida; contar los no leídos es un pedido por carpeta.
            val folders = listFolders(id, client)
            try {
                storeCopies(id, client)
            } catch (e: ImapException) {
                // Queda para la próxima vez.
                log.error(id, "IMAP", e.message.orEmpty())
            }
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
        startSync(id, raw)
    }

    private fun startSync(id: String, raw: String): Deferred<Unit>? {
        if (offline) return null
        val w = worker(id) ?: return null
        return w.submit { client ->
            // Si no, las marcas viejas del servidor pisarían las de acá.
            sendFlags(id, client)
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

    /** Hasta dónde ya se vio o se avisó en la Entrada de cada cuenta. */
    private val seen = NewMail(File(context.filesDir, "avisos"))

    /** Con la app a la vista no se avisa: ya se está mirando. */
    @Volatile
    var visible = false
        private set

    fun visible(on: Boolean) {
        visible = on
        scope.launch { for (a in accounts.value) seen.reached(a.id, store.uidValidity(a.id, "INBOX"), store.known(a.id, "INBOX")) }
    }

    /** La revisión de fondo de una cuenta. Devuelve de qué hay que avisar; null si no se pudo revisar. */
    suspend fun check(id: String): NewMail.Result? = withContext(Dispatchers.IO) {
        try {
            worker(id)?.submit { storeCopies(id, it) }
            startSync(id, "INBOX")?.await() ?: return@withContext null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Sin conexión o rechazado: queda en el registro y en la pantalla de inicio.
            return@withContext null
        }
        val known = store.known(id, "INBOX")
        val validity = store.uidValidity(id, "INBOX")
        if (visible) {
            seen.reached(id, validity, known)
            NewMail.Result(emptyList(), false)
        } else {
            seen.check(id, validity, known)
        }
    }

    suspend fun item(id: String, uid: Long): MailItem? =
        withContext(Dispatchers.IO) { store.message(id, "INBOX", uid)?.let { MailItem(id, "INBOX", it) } }

    private fun worker(id: String): AccountWorker? {
        val a = accounts.value.firstOrNull { it.id == id && it.enabled } ?: return null
        return synchronized(workers) {
            workers.getOrPut(id) {
                AccountWorker(a, { password(id, Secrets.INCOMING) }, { offline }, log) { state(id, it) }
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

    // --------------------------------------------------------------- respaldo

    private val staging = File(context.filesDir, "importar")

    /** Escribe todo en [out]. Con [withSecrets] van las contraseñas y las claves privadas: ahí la frase es obligatoria. */
    suspend fun exportBackup(
        out: OutputStream, messages: Boolean, withSecrets: Boolean, passphrase: String?, progress: (Int, Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        require(!withSecrets || !passphrase.isNullOrEmpty())
        val list = accounts.value
        val files = LinkedHashMap<String, ByteArray>()
        for (name in listOf("accounts.conf", "pelicanmail.conf")) File(config, name).takeIf { it.isFile }?.let { files[name] = it.readBytes() }
        if (withSecrets) {
            val kf = KeyFile()
            for (a in list) for (kind in listOf(Secrets.INCOMING, Secrets.OUTGOING)) secrets.get(a.id, kind)?.let { kf.set(a.id, kind, it) }
            files[Backup.PASSWORDS] = kf.toString().toByteArray()
        }
        keyring.backup(withSecrets).forEach { (name, data) -> files["${Backup.KEYS}/$name"] = data }
        val folders = store.folders().groupBy { it.account }.mapValues { (_, f) -> f.map { it.folder to it.unread } }
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date())
        Backup(dataDir).export(
            out, files, list.associate { it.id to folders[it.id].orEmpty() }, store.takeIf { messages },
            Backup.readme(date, withSecrets, messages, passphrase != null), passphrase, progress,
        )
    }

    /** Abre un respaldo aparte, sin tocar nada todavía. Devuelve sus cuentas. */
    suspend fun openBackup(
        input: InputStream, passphrase: String?, size: Long = 0, progress: (Int) -> Unit,
    ): List<Account> = withContext(Dispatchers.IO) {
        staging.deleteRecursively()
        // Descomprimido, el correo ocupa alrededor del doble.
        if (config.absoluteFile.parentFile!!.usableSpace < size * 2) throw NoSpaceException()
        try {
            Backup.open(input, staging, passphrase, progress)
            AccountsFile(File(staging, "config/accounts.conf")).load()
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    fun forgetBackup() {
        scope.launch { staging.deleteRecursively() }
    }

    /** Pone lo que abrió [openBackup] en lugar de lo que hay. Las claves OpenPGP se suman. */
    suspend fun applyBackup() = withContext(Dispatchers.IO + NonCancellable) {
        val old = accounts.value
        _accounts.value = emptyList()
        synchronized(workers) { workers.values.toList().also { workers.clear() } }.onEach { it.stop() }.forEach { it.join() }
        for (a in old) secrets.remove(a.id)
        synchronized(session) { session.keys.removeAll { k -> old.any { k.startsWith("${it.id}/") } } }
        store.clear()
        pending.deleteRecursively()
        seen.clear()
        val aside = File(dataDir.path + ".antes").apply { deleteRecursively() }
        dataDir.renameTo(aside)
        val from = File(staging, "config")
        if (!File(staging, "datos").renameTo(dataDir)) dataDir.mkdirs()
        aside.deleteRecursively()
        config.mkdirs()
        for (name in listOf("accounts.conf", "pelicanmail.conf")) {
            val f = File(from, name)
            if (f.isFile) KeyFile.writeAtomic(File(config, name), f.readBytes()) else File(config, name).delete()
        }
        val new = accountsFile.load()
        val passwords = KeyFile.load(File(from, Backup.PASSWORDS))
        val backup = Backup(dataDir)
        for (a in new) {
            for (kind in listOf(Secrets.INCOMING, Secrets.OUTGOING)) secrets.put(a.id, kind, passwords.string(a.id, kind))
            store.replaceFolders(a.id, backup.folders(a.id))
            backup.rebuild(a.id, store)
        }
        withKeys { it.restore(File(from, Backup.KEYS)) }
        staging.deleteRecursively()
        prefs.reload()
        addressBook.reload()
        _states.value = emptyMap()
        _accounts.value = new
        changed()
        syncAll()
    }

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
        source(item)?.let { data -> MimePart.parse(data).let { MailMessage(it, pgp.open(it)) } }
    }

    /** Un mensaje suelto: un archivo .eml, o uno que venía adjunto. */
    suspend fun open(data: ByteArray): MailMessage = withContext(Dispatchers.IO) { MimePart.parse(data).let { MailMessage(it, pgp.open(it)) } }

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

    // --------------------------------------------------------------- redacción

    /**
     * Manda el mensaje. Si termina sin excepción, ya salió: la copia en Enviados y lo demás se
     * hace después, y si falla se avisa aparte para que nadie lo mande dos veces.
     */
    suspend fun send(
        a: Account, m: OutgoingMessage, replyTo: MailItem?, draft: DraftRef?, sign: Boolean, encrypt: Boolean,
    ) = withContext(Dispatchers.IO) {
        if (offline) throw OfflineException()
        // Si falta una clave o una frase, se sabe acá, antes de conectarse.
        val entity = pgp.protect(m, sign, encrypt)
        val bytes = m.build(entity = entity)
        val smtp = SmtpClient(a.smtp, a.name, log)
        try {
            smtp.connect()
            if (a.smtpAuth) {
                val kind = if (a.smtpSameLogin) Secrets.INCOMING else Secrets.OUTGOING
                val pass = password(a.id, kind) ?: throw NoPasswordException()
                smtp.login(if (a.smtpSameLogin) a.user else a.smtpUser, pass)
            }
            smtp.send(a.email, m.recipients, bytes)
        } finally {
            smtp.quit()
        }
        withContext(NonCancellable) {
            val copy = File(pending, "${a.id}/${System.currentTimeMillis()}.eml")
            runCatching {
                copy.parentFile?.mkdirs()
                KeyFile.writeAtomic(copy, m.build(withBcc = true, entity = entity))
            }
            addressBook.learn(m.to + m.cc + m.bcc, ownAddresses)
            replyTo?.let { setFlag(listOf(it), 'R', true) }
        }
        background {
            val w = worker(a.id) ?: return@background
            val sent = try {
                w.submit(first = true) { storeCopies(a.id, it) }.await()
            } catch (e: IOException) {
                throw CopyException(e)
            }
            if (draft != null) dropDrafts(a.id, draft)
            sent?.let { syncFolder(a.id, it) }
        }
    }

    /** La carpeta de ese uso. Si hubo que crearla, aparece en la lista enseguida. */
    private fun ensure(id: String, client: ImapClient, use: Special): String {
        val raw = FolderOps(client, id, cache, store).ensure(use)
        if (store.folders().none { it.account == id && it.folder.raw == raw }) listFolders(id, client)
        return raw
    }

    /** Sube a Enviados lo pendiente; devuelve en qué carpeta quedó. */
    private fun storeCopies(id: String, client: ImapClient): String? {
        val files = File(pending, id).listFiles { f -> f.name.endsWith(".eml") }.orEmpty().sortedBy { it.name }
        if (files.isEmpty()) return null
        val raw = ensure(id, client, Special.SENT)
        for (f in files) {
            client.append(raw, listOf("\\Seen"), f.readBytes())
            f.delete()
        }
        return raw
    }

    /** Guarda en Borradores, y recién después saca la versión anterior. */
    suspend fun saveDraft(a: Account, m: OutgoingMessage, old: DraftRef) = withContext(Dispatchers.IO) {
        val w = worker(a.id) ?: throw IOException("Account disabled")
        val raw = w.submit(first = true) { client ->
            val raw = ensure(a.id, client, Special.DRAFTS)
            client.select(raw)
            val before = oldDrafts(client, old, raw)
            client.append(raw, listOf("\\Draft", "\\Seen"), m.build(withBcc = true))
            client.expunge(before)
            raw
        }.await()
        syncFolder(a.id, raw)
    }

    private suspend fun dropDrafts(id: String, draft: DraftRef) {
        val w = worker(id) ?: return
        val raw = Special.DRAFTS.find(store.folders().filter { it.account == id }.map { it.folder })?.raw ?: return
        w.submit(first = true) { client ->
            client.select(raw)
            client.expunge(oldDrafts(client, draft, raw))
        }.await()
        syncFolder(id, raw)
    }

    private fun oldDrafts(client: ImapClient, d: DraftRef, raw: String): Set<Long> =
        client.searchHeader(OutgoingMessage.DRAFT_HEADER, d.id).toSet() + listOfNotNull(d.uid.takeIf { d.raw == raw })

    /** Mi respuesta a ese mensaje, buscada en Enviados; null si no está. */
    suspend fun findReply(item: MailItem, messageId: String): MailItem? = withContext(Dispatchers.IO) {
        val raw = Special.SENT.find(store.folders().filter { it.account == item.account }.map { it.folder })?.raw ?: return@withContext null
        val w = worker(item.account) ?: throw IOException("Account disabled")
        val uid = w.submit(first = true) { client ->
            client.select(raw)
            client.repliesTo(messageId).maxOrNull()?.also { uid ->
                if (store.message(item.account, raw, uid) == null) FolderSync(item.account, cache, store).fetch(client, raw, uid)
            }
        }.await()
        uid?.let { store.message(item.account, raw, it) }?.let { MailItem(item.account, raw, it) }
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
            pendingFlags.add(id, raw, store.uidValidity(id, raw), uids, letter, on)
            worker(id)?.submit(first = true) { client ->
                sendFlags(id, client)
                // Una sincronización en curso pudo traer la marca vieja.
                flagLocally(id, raw, uids, letter, on)
            }
        }
    }

    /** Las marcas que todavía no se mandaron, también las que se pusieron sin conexión. */
    private fun sendFlags(id: String, client: ImapClient) {
        for (c in pendingFlags.of(id)) {
            // Si los UID cambiaron, ya no se sabe de qué mensajes eran.
            if (c.uidValidity == store.uidValidity(id, c.raw)) {
                try {
                    if (client.selected != c.raw) client.select(c.raw)
                    client.setFlag(c.uids, Flags.imap(c.letter), c.on)
                } catch (e: ImapException) {
                    // La carpeta o los mensajes ya no están.
                    log.error(id, "IMAP", e.message.orEmpty())
                }
            }
            pendingFlags.sent(id, c)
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
        const val KEYS = "claves-openpgp"
        const val TEST_TIMEOUT = 20_000
        const val REFRESH_MS = 700L
    }
}
