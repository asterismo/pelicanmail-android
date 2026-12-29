/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.File

/** Las marcas cambiadas acá que el servidor todavía no sabe. Sobreviven a cerrar la app. */
class PendingFlags(private val file: File) {
    class Change(val raw: String, val uidValidity: Long, val uids: List<Long>, val letter: Char, val on: Boolean)

    @Synchronized
    fun add(account: String, raw: String, uidValidity: Long, uids: List<Long>, letter: Char, on: Boolean) {
        val kf = KeyFile.load(file)
        for (uid in uids) kf.set(account, key(raw, uidValidity, uid, letter), on)
        kf.save(file)
    }

    @Synchronized
    fun of(account: String): List<Change> {
        val kf = KeyFile.load(file)
        return kf.keys(account).mapNotNull { k ->
            val (validity, raw, uid, letter) = k.split('/').takeIf { it.size == 4 } ?: return@mapNotNull null
            val on = kf.boolean(account, k) ?: return@mapNotNull null
            Change(Html.percent(raw), validity.toLongOrNull() ?: 0, listOf(uid.toLongOrNull() ?: return@mapNotNull null), letter.firstOrNull() ?: return@mapNotNull null, on)
        }.groupBy { listOf(it.raw, it.uidValidity, it.letter, it.on) }.values.map { g ->
            g.first().let { Change(it.raw, it.uidValidity, g.flatMap { c -> c.uids }, it.letter, it.on) }
        }
    }

    /** Ya llegó al servidor. Si mientras tanto se cambió de nuevo, lo nuevo queda. */
    @Synchronized
    fun sent(account: String, c: Change) {
        val kf = KeyFile.load(file)
        for (uid in c.uids) key(c.raw, c.uidValidity, uid, c.letter).let { k -> if (kf.boolean(account, k) == c.on) kf.remove(account, k) }
        kf.save(file)
    }

    @Synchronized
    fun forget(account: String) {
        if (!file.isFile) return
        val kf = KeyFile.load(file)
        kf.remove(account)
        kf.save(file)
    }

    private fun key(raw: String, uidValidity: Long, uid: Long, letter: Char) = "$uidValidity/${MailCache.escape(raw)}/$uid/$letter"
}
