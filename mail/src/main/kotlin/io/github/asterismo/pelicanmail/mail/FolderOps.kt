/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

/** Lo que se hace con las carpetas del servidor, con la copia local al día. */
class FolderOps(
    private val client: ImapClient,
    private val account: String,
    private val cache: MailCache,
    private val index: MessageIndex,
) {
    fun create(name: String, parent: ImapFolder?, delimiter: Char?): String {
        val raw = childName(name, parent, delimiter)
        client.create(raw)
        return raw
    }

    /** La carpeta y todas las de adentro, primero las más profundas. */
    fun delete(folder: ImapFolder) {
        for (raw in withChildren(folder).sortedByDescending { it.length }) {
            // Una carpeta que solo agrupa puede no existir como tal en el servidor.
            try {
                client.delete(raw)
            } catch (e: ImapException) {
                if (client.folders().any { it.raw == raw && it.selectable }) throw e
            }
            forget(raw)
        }
    }

    /** Le cambia el nombre sin sacarla de donde está. */
    fun rename(folder: ImapFolder, name: String): String {
        val d = folder.delimiter
        val parent = if (d != null && d in folder.raw) folder.raw.substringBeforeLast(d) + d else ""
        return move(folder, parent + ImapUtf7.encode(name))
    }

    /** «INBOX.Sent» → «Sent». */
    fun moveOutOfInbox(folder: ImapFolder): String = move(folder, checkNotNull(outOfInbox(folder)))

    private fun move(folder: ImapFolder, to: String): String {
        val all = withChildren(folder)
        client.rename(folder.raw, to)
        for (raw in all) {
            val target = to + raw.removePrefix(folder.raw)
            cache.clear(account, target)
            cache.rename(account, raw, target)
            index.rename(account, raw, target)
        }
        return to
    }

    /** Pasa todos los mensajes de una a la otra y borra la que quedó vacía. Devuelve cuántos eran. */
    fun merge(from: ImapFolder, to: String): Int {
        client.select(from.raw)
        val uids = client.list().map { it.uid }
        uids.chunked(BATCH).forEach { client.move(it, to) }
        // Si llegó algo mientras tanto, no se borra.
        val left = client.select(from.raw).exists
        if (left > 0) throw ImapException("$left messages are still in ${from.path}")
        client.delete(from.raw)
        forget(from.raw)
        return uids.size
    }

    fun empty(raw: String) {
        client.select(raw)
        client.list().map { it.uid }.chunked(BATCH).forEach { client.expunge(it) }
        index.remove(account, raw, index.known(account, raw).keys)
        cache.clear(account, raw)
    }

    /**
     * La carpeta con ese uso. Si el servidor no tiene, se crea en el primer nivel, o dentro de la
     * Entrada en los servidores donde todo cuelga de ella.
     */
    fun ensure(special: Special): String {
        val folders = client.folders()
        special.find(folders)?.let { return it.raw }
        try {
            client.create(special.defaultName)
            return special.defaultName
        } catch (e: ImapException) {
            val d = folders.firstNotNullOfOrNull { it.delimiter } ?: throw e
            val others = folders.filter { it.raw != "INBOX" }
            if (others.isNotEmpty() && others.any { !it.raw.startsWith("INBOX$d", ignoreCase = true) }) throw e
            return "INBOX$d${special.defaultName}".also { client.create(it) }
        }
    }

    private fun withChildren(folder: ImapFolder): List<String> {
        val prefix = folder.delimiter?.let { folder.raw + it } ?: return listOf(folder.raw)
        return listOf(folder.raw) + client.folders().map { it.raw }.filter { it.startsWith(prefix) }
    }

    private fun forget(raw: String) {
        cache.clear(account, raw)
        index.reset(account, raw, 0)
    }

    companion object {
        private const val BATCH = 1000

        fun childName(name: String, parent: ImapFolder?, delimiter: Char?): String =
            (if (parent == null) "" else parent.raw + (parent.delimiter ?: delimiter ?: '/')) + ImapUtf7.encode(name)

        /** El nombre que tendría en el primer nivel; null si no está directamente en la Entrada. */
        fun outOfInbox(f: ImapFolder): String? {
            val d = f.delimiter ?: return null
            if (!f.raw.startsWith("INBOX$d", ignoreCase = true)) return null
            return f.raw.substring(6).takeIf { it.isNotEmpty() && d !in it }
        }

        /** Las que no se borran ni se renombran: de ellas depende el resto del correo. */
        fun isProtected(f: ImapFolder): Boolean = f.raw == "INBOX" ||
            listOf(Special.SENT, Special.DRAFTS, Special.TRASH).any { it.attribute in f.attributes }

        /** Las que se pueden vaciar. */
        fun canEmpty(f: ImapFolder, all: List<ImapFolder>): Boolean =
            f.raw in listOfNotNull(Special.TRASH.find(all)?.raw, Special.JUNK.find(all)?.raw) ||
                (f.selectable && listOf(Special.TRASH, Special.JUNK).any { it.find(listOf(f)) != null })
    }
}
