/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.File

/**
 * De qué mensajes de la Entrada hay que avisar. Recuerda, por cuenta, hasta qué UID la persona
 * ya vio la lista y hasta cuál se avisó: así no se repite un aviso ni se avisa de lo viejo.
 */
class NewMail(private val file: File) {
    /** [uids], de nuevo a viejo, son los que van en el aviso; [alert] si alguno todavía no sonó. */
    class Result(val uids: List<Long>, val alert: Boolean)

    @Synchronized
    fun check(account: String, uidValidity: Long, known: Map<Long, MessageIndex.Known>): Result {
        val kf = KeyFile.load(file)
        // Primera vez, o los UID cambiaron: no se sabe qué es nuevo, así que se empieza a contar desde acá.
        if (kf.long(account, VALIDITY) != uidValidity) {
            reached(account, uidValidity, known)
            return Result(emptyList(), false)
        }
        val seen = kf.long(account, SEEN) ?: 0
        val told = kf.long(account, TOLD) ?: 0
        val new = known.filter { (uid, k) -> uid > seen && 'S' !in k.flags && 'T' !in k.flags }.keys.sortedDescending()
        val top = known.keys.maxOrNull() ?: 0
        if (top > told) {
            kf.set(account, TOLD, top)
            kf.save(file)
        }
        return Result(new, new.any { it > told })
    }

    /** La persona tuvo la app adelante: lo que hay ya no es nuevo. */
    @Synchronized
    fun reached(account: String, uidValidity: Long, known: Map<Long, MessageIndex.Known>) {
        if (uidValidity == 0L) return
        val kf = KeyFile.load(file)
        val top = known.keys.maxOrNull() ?: 0
        if (kf.long(account, VALIDITY) == uidValidity && (kf.long(account, SEEN) ?: 0) >= top) return
        kf.set(account, VALIDITY, uidValidity)
        kf.set(account, SEEN, top)
        kf.set(account, TOLD, top)
        kf.save(file)
    }

    @Synchronized
    fun clear() {
        file.delete()
    }

    private companion object {
        const val VALIDITY = "uidvalidity"
        const val SEEN = "visto"
        const val TOLD = "avisado"
    }
}
