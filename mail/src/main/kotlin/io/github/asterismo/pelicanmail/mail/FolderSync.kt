/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

/** Lo que la lista muestra de un mensaje. */
data class MessageRow(
    val uid: Long,
    /** Letras de Maildir en orden: D borrador, F importante, R respondido, S leído, T borrado. */
    val flags: String,
    val size: Long,
    val attachments: Int,
    /** Está bajado entero. */
    val full: Boolean,
    val date: Long,
    val from: Address,
    /** Para y Cc, como texto: se muestran en Enviados y sirven para filtrar. */
    val recipients: String,
    val subject: String,
    val crypto: Crypto,
) {
    enum class Crypto { NONE, SIGNED, ENCRYPTED }

    val seen: Boolean get() = 'S' in flags

    companion object {
        fun of(m: ImapMessage, received: Long, full: Boolean): MessageRow {
            val data = m.data ?: ByteArray(0)
            val part = if (full) MimePart.parse(data) else null
            val h = part?.headers ?: MimePart.parseHeaders(data).first
            val type = h["Content-Type"].orEmpty().lowercase()
            return MessageRow(
                uid = m.uid, flags = Flags.letters(m.flags), size = m.size,
                attachments = part?.attachments()?.size ?: m.attachments ?: 0,
                full = full,
                date = h.date ?: received,
                from = h.addresses("From").firstOrNull() ?: Address("", h.text("From")),
                recipients = (h.addresses("To") + h.addresses("Cc")).joinToString(", "),
                subject = h.text("Subject"),
                crypto = when {
                    type.startsWith("multipart/encrypted") -> Crypto.ENCRYPTED
                    type.startsWith("multipart/signed") && "pgp-signature" in type -> Crypto.SIGNED
                    else -> Crypto.NONE
                },
            )
        }
    }
}

object Flags {
    private val names = linkedMapOf('D' to "\\draft", 'F' to "\\flagged", 'R' to "\\answered", 'S' to "\\seen", 'T' to "\\deleted")

    fun letters(imap: Collection<String>): String {
        val have = imap.map { it.lowercase() }.toSet()
        return names.filterValues { it in have }.keys.joinToString("")
    }

    fun imap(letter: Char): String = "\\" + names.getValue(letter).drop(1).replaceFirstChar { it.uppercase() }

    fun with(flags: String, letter: Char, on: Boolean): String =
        names.keys.filter { if (it == letter) on else it in flags }.joinToString("")
}

/** Dónde se guarda la lista de cada carpeta (en la app, SQLite). */
interface MessageIndex {
    class Known(val flags: String, val full: Boolean)

    fun uidValidity(account: String, raw: String): Long
    fun known(account: String, raw: String): Map<Long, Known>
    fun put(account: String, raw: String, rows: List<MessageRow>)
    fun setFlags(account: String, raw: String, flags: Map<Long, String>)
    fun remove(account: String, raw: String, uids: Collection<Long>)
    /** Olvida lo que haya de la carpeta. */
    fun reset(account: String, raw: String, uidValidity: Long)
    fun rename(account: String, from: String, to: String)
}

enum class SyncPhase { LIST, HEADERS, MESSAGES }

/**
 * Pone al día la copia local de una carpeta: encabezados de todo y mensajes completos de los
 * últimos [recentDays] días. Se puede cortar en cualquier momento: lo ya bajado queda.
 */
class FolderSync(
    private val account: String,
    private val cache: MailCache,
    private val index: MessageIndex,
    private val recentDays: Int = 30,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * [between] se llama entre tanda y tanda: ahí se atiende al mensaje que el usuario acaba de
     * abrir, o se lanza una excepción para cortar.
     */
    fun sync(
        client: ImapClient,
        raw: String,
        progress: (SyncPhase, Int, Int) -> Unit = { _, _, _ -> },
        between: () -> Unit = {},
    ) {
        val sel = client.select(raw)
        if (index.uidValidity(account, raw) != sel.uidValidity) {
            // Los UID dejaron de valer: lo guardado ya no se sabe de qué mensaje es.
            cache.clear(account, raw)
            index.reset(account, raw, sel.uidValidity)
        }
        progress(SyncPhase.LIST, 0, sel.exists)
        val server = if (sel.exists == 0) emptyList() else client.list()
        val known = index.known(account, raw)
        val flags = server.associate { it.uid to Flags.letters(it.flags) }

        val gone = known.keys - flags.keys
        gone.forEach { cache.remove(account, raw, it, known.getValue(it).flags) }
        index.remove(account, raw, gone)

        val changed = flags.filter { (uid, f) -> known[uid]?.let { it.flags != f } == true }
        changed.forEach { (uid, f) -> cache.setFlags(account, raw, uid, known.getValue(uid).flags, f) }
        index.setFlags(account, raw, changed)
        if (sel.exists > 0 || known.isNotEmpty()) cache.saveState(account, raw, sel.uidValidity, sel.uidNext, flags)

        val byDate = server.sortedByDescending { it.uid }
        val received = server.associate { it.uid to it.received }

        // Primero los encabezados, de lo más nuevo a lo más viejo: la lista aparece enseguida.
        val headers = byDate.filter { it.uid !in known }
        var done = 0
        for (batch in headers.chunked(HEADER_BATCH)) {
            resume(client, raw, between)
            val rows = client.headers(batch.map { it.uid }).map { m ->
                val row = MessageRow.of(m, received[m.uid] ?: 0, full = false)
                cache.saveHeaders(account, raw, m.uid, m.size, row.attachments, m.data ?: ByteArray(0))
                row
            }
            index.put(account, raw, rows)
            done += batch.size
            progress(SyncPhase.HEADERS, done, headers.size)
        }

        val since = clock() - recentDays * DAY
        val bodies = byDate.filter { it.received >= since && it.size <= MAX_AUTO && known[it.uid]?.full != true }
        done = 0
        for (batch in batches(bodies)) {
            resume(client, raw, between)
            store(raw, client.messages(batch.map { it.uid }), received)
            done += batch.size
            progress(SyncPhase.MESSAGES, done, bodies.size)
        }
    }

    /** Baja un mensaje entero porque el usuario lo abrió. false si ya no está en el servidor. */
    fun fetch(client: ImapClient, raw: String, uid: Long): Boolean {
        if (client.selected != raw) client.select(raw)
        val m = client.messages(listOf(uid)).filter { it.uid == uid && it.data != null }
        store(raw, m, emptyMap())
        return m.isNotEmpty()
    }

    private fun store(raw: String, messages: List<ImapMessage>, received: Map<Long, Long>) {
        val rows = messages.filter { it.data != null }.map { m ->
            val row = MessageRow.of(m, received[m.uid] ?: m.received, full = true)
            cache.saveFull(account, raw, m.uid, row.flags, m.data!!)
            row
        }
        index.put(account, raw, rows)
    }

    private fun resume(client: ImapClient, raw: String, between: () -> Unit) {
        between()
        if (client.selected != raw) client.select(raw)
    }

    /** Tandas de pocos mensajes y pocos megas, para no llenar la memoria. */
    private fun batches(all: List<ImapMessage>): List<List<ImapMessage>> {
        val out = ArrayList<List<ImapMessage>>()
        var cur = ArrayList<ImapMessage>()
        var size = 0L
        for (m in all) {
            if (cur.isNotEmpty() && (cur.size >= BODY_BATCH || size + m.size > BODY_BYTES)) {
                out += cur
                cur = ArrayList()
                size = 0
            }
            cur += m
            size += m.size
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    private companion object {
        const val DAY = 86_400_000L
        const val HEADER_BATCH = 200
        const val BODY_BATCH = 25
        const val BODY_BYTES = 4L * 1024 * 1024

        /** Los más grandes se bajan recién al abrirlos. */
        const val MAX_AUTO = 20L * 1024 * 1024
    }
}

/** Qué carpeta hace de Enviados, Borradores, etc.: por el atributo del servidor o por el nombre. */
enum class Special(val attribute: String, val defaultName: String, private vararg val names: String) {
    SENT("\\sent", "Sent", "sent", "sent items", "sent messages", "sent mail", "enviados", "elementos enviados", "enviadas", "gesendet", "envoyés", "inviati", "inviata", "itens enviados"),
    DRAFTS("\\drafts", "Drafts", "drafts", "draft", "borradores", "entwürfe", "brouillons", "bozze", "rascunhos"),
    TRASH("\\trash", "Trash", "trash", "papelera", "deleted", "deleted items", "deleted messages", "elementos eliminados", "papierkorb", "corbeille", "cestino", "lixeira", "bin"),
    JUNK("\\junk", "Junk", "junk", "spam", "junk e-mail", "junk mail", "bulk mail", "correo no deseado"),
    QUEUE("\\queue", "Queue", "queue", "outbox", "cola");

    fun find(folders: List<ImapFolder>): ImapFolder? {
        val usable = folders.filter { it.selectable && !it.raw.equals("INBOX", ignoreCase = true) }
        return usable.firstOrNull { attribute in it.attributes }
            // Entre varias con ese nombre, la de más arriba.
            ?: usable.filter { f -> f.name.lowercase() in names && f.attributes.none { a -> entries.any { it.attribute == a } } }
                .minByOrNull { f -> f.delimiter?.let { d -> f.raw.count { it == d } } ?: 0 }
    }
}
