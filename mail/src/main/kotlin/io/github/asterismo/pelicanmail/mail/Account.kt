/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.File

data class Account(
    /** «cuenta-1»: la clave interna, estable, igual que en el escritorio. */
    val id: String,
    val name: String,
    /** El nombre que ven los que reciben los mensajes. */
    val fullName: String = "",
    val email: String,
    val enabled: Boolean = true,
    val isDefault: Boolean = false,
    val imap: Endpoint,
    val user: String,
    val smtp: Endpoint,
    val smtpAuth: Boolean = true,
    /** El envío usa el usuario y la contraseña de recepción. */
    val smtpSameLogin: Boolean = true,
    val smtpUser: String = "",
    val rememberPassword: Boolean = true,
    val signature: String = "",
)

/**
 * Las cuentas, en el accounts.conf del escritorio. Las contraseñas no están acá.
 *
 * Lo que Android no maneja (POP3, conexiones sin cifrar) no se pierde: la cuenta se lee
 * deshabilitada y con una conexión segura propuesta, y lo que falte se conserva.
 */
class AccountsFile(private val file: File) {

    fun load(): List<Account> = read(KeyFile.load(file))

    fun save(accounts: List<Account>) {
        val kf = KeyFile.load(file)
        // Se rehace en el orden de la lista, que es el que se ve.
        val old = accounts.associate { a -> a.id to kf.keys(a.id).associateWith { kf.string(a.id, it).orEmpty() } }
        kf.groupNames.filter { it.startsWith(PREFIX) }.forEach { kf.remove(it) }
        accounts.firstOrNull { it.isDefault }?.let { kf.set("general", "predeterminada", it.id) }
        for (a in accounts) {
            old[a.id]?.forEach { (k, v) -> kf.set(a.id, k, v) }
            write(kf, a)
        }
        kf.save(file, "Cuentas de PelicanMail. Las contraseñas no están acá.")
    }

    companion object {
        private const val PREFIX = "cuenta-"

        fun newId(accounts: List<Account>): String =
            generateSequence(1) { it + 1 }.map { PREFIX + it }.first { id -> accounts.none { it.id == id } }

        fun read(kf: KeyFile): List<Account> {
            val ids = kf.groupNames.filter { it.startsWith(PREFIX) && it.drop(PREFIX.length).toIntOrNull() != null }
            val default = kf.string("general", "predeterminada").takeIf { it in ids } ?: ids.firstOrNull()
            return ids.map { g ->
                fun s(k: String) = kf.string(g, k).orEmpty()
                val imap = s("protocolo").lowercase() != "pop3"
                val inSecure = s("entrada_seguridad") != "ninguna"
                val outSecure = s("smtp_seguridad") != "ninguna"
                val inSec = if (s("entrada_seguridad") == "starttls") Security.STARTTLS else Security.TLS
                val outSec = if (s("smtp_seguridad") == "starttls") Security.STARTTLS else Security.TLS
                Account(
                    id = g, name = s("nombre"), fullName = s("remitente"), email = s("correo"),
                    enabled = (kf.boolean(g, "habilitada") ?: true) && imap && inSecure && outSecure,
                    isDefault = g == default,
                    imap = Endpoint(
                        s("entrada_servidor"),
                        kf.int(g, "entrada_puerto")?.takeIf { imap && inSecure } ?: imapPort(inSec),
                        inSec, s("certificado_aceptado").ifEmpty { null },
                    ),
                    user = s("entrada_usuario"),
                    smtp = Endpoint(
                        s("smtp_servidor"), kf.int(g, "smtp_puerto")?.takeIf { outSecure } ?: smtpPort(outSec),
                        outSec, s("certificado_smtp_aceptado").ifEmpty { null },
                    ),
                    smtpAuth = kf.boolean(g, "smtp_autenticacion") ?: true,
                    smtpSameLogin = kf.boolean(g, "smtp_mismo_usuario") ?: true,
                    smtpUser = s("smtp_usuario"),
                    rememberPassword = kf.boolean(g, "recordar_contrasena") ?: true,
                    signature = s("firma"),
                )
            }
        }

        fun write(kf: KeyFile, a: Account) {
            val g = a.id
            kf.set(g, "nombre", a.name)
            kf.set(g, "remitente", a.fullName)
            kf.set(g, "correo", a.email)
            // Una cuenta que se deshabilitó por ser POP3 o sin cifrar sigue así hasta que se la habilite.
            if (a.enabled || !kf.has(g, "protocolo")) kf.set(g, "protocolo", "imap")
            kf.set(g, "entrada_servidor", a.imap.host)
            kf.set(g, "entrada_usuario", a.user)
            kf.set(g, "smtp_servidor", a.smtp.host)
            val keepIn = !a.enabled && kf.string(g, "entrada_seguridad") == "ninguna"
            if (!keepIn && kf.string(g, "protocolo") == "imap") {
                kf.set(g, "entrada_puerto", a.imap.port)
                kf.set(g, "entrada_seguridad", security(a.imap.security))
            }
            if (a.enabled || kf.string(g, "smtp_seguridad") != "ninguna") {
                kf.set(g, "smtp_puerto", a.smtp.port)
                kf.set(g, "smtp_seguridad", security(a.smtp.security))
            }
            kf.set(g, "smtp_autenticacion", a.smtpAuth)
            kf.set(g, "habilitada", a.enabled)
            kf.set(g, "smtp_mismo_usuario", a.smtpSameLogin)
            kf.set(g, "smtp_usuario", a.smtpUser)
            kf.set(g, "recordar_contrasena", a.rememberPassword)
            kf.set(g, "firma", a.signature)
            optional(kf, g, "certificado_aceptado", a.imap.acceptedCert)
            optional(kf, g, "certificado_smtp_aceptado", a.smtp.acceptedCert)
        }

        private fun optional(kf: KeyFile, g: String, k: String, v: String?) =
            if (v.isNullOrEmpty()) kf.remove(g, k) else kf.set(g, k, v)

        private fun security(s: Security) = if (s == Security.STARTTLS) "starttls" else "ssl"

        fun imapPort(s: Security) = if (s == Security.TLS) 993 else 143
        fun smtpPort(s: Security) = if (s == Security.TLS) 465 else 587
    }
}
