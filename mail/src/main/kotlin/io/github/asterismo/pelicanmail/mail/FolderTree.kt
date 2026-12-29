/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

/** La lista de carpetas como árbol: la Entrada, las especiales y el resto por orden alfabético. */
object FolderTree {
    data class Node(val folder: ImapFolder, val depth: Int)

    fun of(folders: List<ImapFolder>): List<Node> {
        val byRaw = folders.associateBy { it.raw }
        val special = listOf(Special.DRAFTS, Special.SENT, Special.JUNK, Special.TRASH).map { it.find(folders)?.raw }
        fun rank(f: ImapFolder) = when {
            f.raw.equals("INBOX", ignoreCase = true) -> -1
            f.raw in special -> special.indexOf(f.raw)
            else -> special.size
        }
        // El padre puede no estar en la lista: vale el antepasado más cercano que sí esté.
        fun parent(f: ImapFolder): String? {
            val d = f.delimiter ?: return null
            return generateSequence(f.raw.substringBeforeLast(d, "")) { it.substringBeforeLast(d, "") }
                .takeWhile { it.isNotEmpty() }.firstOrNull { it in byRaw }
        }
        val children = folders.groupBy { parent(it) }
        val out = ArrayList<Node>()
        fun add(under: String?, depth: Int) {
            children[under].orEmpty().sortedWith(compareBy({ rank(it) }, { it.path.lowercase() })).forEach {
                out += Node(it, depth)
                add(it.raw, depth + 1)
            }
        }
        add(null, 0)
        return out
    }
}
