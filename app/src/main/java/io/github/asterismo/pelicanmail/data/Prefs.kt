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

data class ReadingPrefs(
    /** Texto plano en monoespaciada. */
    val mono: Boolean,
    /** Mostrar el HTML de entrada cuando el mensaje lo tiene. */
    val html: Boolean,
    /** Revisar el correo de fondo y avisar. */
    val check: Boolean = true,
    /** No conectarse a ningún servidor hasta nuevo aviso. */
    val offline: Boolean = false,
)

/** Las preferencias, con los nombres del pelicanmail.conf del escritorio. */
class Prefs(private val file: File) {
    private val _reading = MutableStateFlow(load())
    val reading: StateFlow<ReadingPrefs> = _reading

    private fun load(): ReadingPrefs {
        val kf = KeyFile.load(file)
        return ReadingPrefs(kf.boolean(GROUP, "texto_plano") ?: false, kf.boolean(GROUP, "html") ?: false, kf.boolean(PHONE, "revisar") ?: true, kf.boolean(PHONE, "sin_conexion") ?: false)
    }

    @Synchronized
    fun reload() {
        _reading.value = load()
    }

    /** Si ya se pidió el permiso para avisar: se pide solo una vez. */
    @Synchronized
    fun askNotificationsOnce(): Boolean {
        val kf = KeyFile.load(file)
        if (kf.boolean(PHONE, "permiso_pedido") == true) return false
        kf.set(PHONE, "permiso_pedido", true)
        kf.save(file)
        return true
    }

    @Synchronized
    fun set(p: ReadingPrefs) {
        val kf = KeyFile.load(file)
        kf.set(GROUP, "texto_plano", p.mono)
        kf.set(GROUP, "html", p.html)
        kf.set(PHONE, "revisar", p.check)
        kf.set(PHONE, "sin_conexion", p.offline)
        kf.save(file)
        _reading.value = p
    }

    private companion object {
        const val GROUP = "lectura"

        /** Lo que el escritorio no tiene; al pasarle un respaldo lo deja como está. */
        const val PHONE = "android"
    }
}
