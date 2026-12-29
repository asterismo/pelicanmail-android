/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import io.github.asterismo.pelicanmail.mail.KeyFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.time.LocalDate

/**
 * Cuánto se usó la app, para invitar a colaborar una sola vez y no antes de tiempo.
 * Queda en el teléfono: no va al respaldo ni a ningún servidor.
 */
class Usage(private val file: File) {
    private val _invite = MutableStateFlow(false)

    /** Si corresponde mostrar la invitación. */
    val invite: StateFlow<Boolean> = _invite

    /** La app se abrió hoy. */
    @Synchronized
    fun opened(today: Long = LocalDate.now().toEpochDay()) {
        val kf = KeyFile.load(file)
        if (kf.boolean(GROUP, "visto") == true) return
        val first = kf.long(GROUP, "primer_dia") ?: today
        var days = kf.int(GROUP, "dias") ?: 0
        if (kf.long(GROUP, "ultimo_dia") != today) {
            days++
            kf.set(GROUP, "primer_dia", first)
            kf.set(GROUP, "ultimo_dia", today)
            kf.set(GROUP, "dias", days)
            kf.save(file)
        }
        _invite.value = today - first >= MIN_AGE && days >= MIN_DAYS
    }

    /** Ya la vio, o entró por su cuenta: no se muestra nunca más. */
    @Synchronized
    fun invited() {
        _invite.value = false
        val kf = KeyFile.load(file)
        if (kf.boolean(GROUP, "visto") == true) return
        kf.set(GROUP, "visto", true)
        kf.save(file)
    }

    companion object {
        /** Días desde el primer uso. */
        const val MIN_AGE = 14

        /** Días distintos en que se abrió. */
        const val MIN_DAYS = 10
        private const val GROUP = "uso"
    }
}
