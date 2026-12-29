/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.X509TrustManager

/** Algo que hay que saber antes de poner la contraseña de ese proveedor. */
enum class ProviderNote { GMAIL_APP_PASSWORD, APP_PASSWORD, OAUTH_ONLY }

data class ServerGuess(
    val provider: String?,
    val imap: Endpoint,
    val smtp: Endpoint,
    val user: String,
    val note: ProviderNote? = null,
)

/** Los servidores de una dirección: por proveedor conocido o probando los nombres de siempre. */
object Servers {
    private class Provider(
        val name: String, val domains: String, val imap: String, val smtp: String, val smtpPort: Int,
        /** El usuario es solo lo que va antes de la arroba. */
        val localUser: Boolean = false, val note: ProviderNote? = null,
    )

    // La lista del escritorio, sin Proton: necesita Bridge en la misma máquina.
    private val providers = listOf(
        Provider("Gmail", "gmail.com googlemail.com", "imap.gmail.com", "smtp.gmail.com", 587, note = ProviderNote.GMAIL_APP_PASSWORD),
        Provider("Outlook.com", "outlook.com hotmail.com live.com msn.com", "outlook.office365.com", "smtp-mail.outlook.com", 587, note = ProviderNote.OAUTH_ONLY),
        Provider("Yahoo", "yahoo.com yahoo.com.ar yahoo.es ymail.com", "imap.mail.yahoo.com", "smtp.mail.yahoo.com", 465, note = ProviderNote.APP_PASSWORD),
        Provider("iCloud", "icloud.com me.com mac.com", "imap.mail.me.com", "smtp.mail.me.com", 587, localUser = true, note = ProviderNote.APP_PASSWORD),
        Provider("GMX", "gmx.com gmx.net gmx.de gmx.es", "imap.gmx.net", "mail.gmx.net", 587),
        Provider("Posteo", "posteo.de posteo.net", "posteo.de", "posteo.de", 587),
        Provider("Riseup", "riseup.net", "mail.riseup.net", "mail.riseup.net", 465, localUser = true),
        Provider("Disroot", "disroot.org", "disroot.org", "disroot.org", 587, localUser = true),
    )

    fun known(email: String): ServerGuess? {
        val domain = email.substringAfterLast('@', "").lowercase()
        val p = providers.firstOrNull { domain in it.domains.split(' ') } ?: return null
        return ServerGuess(
            p.name, Endpoint(p.imap, 993, Security.TLS),
            Endpoint(p.smtp, p.smtpPort, if (p.smtpPort == 465) Security.TLS else Security.STARTTLS),
            if (p.localUser) email.substringBeforeLast('@') else email, p.note,
        )
    }

    /** La convención más común, para cuando no contesta nadie. */
    fun usual(email: String): ServerGuess {
        val d = email.substringAfterLast('@').lowercase()
        return ServerGuess(null, Endpoint("imap.$d", 993, Security.TLS), Endpoint("smtp.$d", 587, Security.STARTTLS), email)
    }

    /**
     * Prueba los nombres y puertos habituales del dominio, todos a la vez, y se queda con el primero
     * de la lista que conteste. No manda usuario ni contraseña. Un servidor con un certificado no
     * confiable también vale: el usuario decide después. Lo que no se encuentra queda en null.
     */
    fun probe(
        email: String, log: NetLog, trust: X509TrustManager = Tls.systemTrust(), timeoutMs: Int = 6000,
        candidates: Pair<List<Endpoint>, List<Endpoint>> = candidates(email),
    ): Pair<Endpoint?, Endpoint?> {
        val (imap, smtp) = candidates
        val pool = Executors.newFixedThreadPool((imap.size + smtp.size).coerceAtLeast(1))
        fun answers(e: Endpoint, connect: (Endpoint) -> Unit) = pool.submit(Callable {
            try {
                connect(e)
                true
            } catch (_: UntrustedCertificateException) {
                true
            } catch (_: Exception) {
                false
            }
        })
        try {
            val i = imap.map { e -> e to answers(e) { ImapClient(it, e.host, log, trust, timeoutMs).run { connect(); logout() } } }
            val s = smtp.map { e -> e to answers(e) { SmtpClient(it, e.host, log, trust, timeoutMs).run { connect(); quit() } } }
            fun first(l: List<Pair<Endpoint, java.util.concurrent.Future<Boolean>>>) = l.firstOrNull { (_, f) ->
                runCatching { f.get(timeoutMs * 3L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            }?.first
            return first(i) to first(s)
        } finally {
            pool.shutdownNow()
        }
    }

    fun candidates(email: String): Pair<List<Endpoint>, List<Endpoint>> {
        val d = email.substringAfterLast('@').lowercase()
        val imap = listOf("imap.$d", "mail.$d", d)
        val smtp = listOf("smtp.$d", "mail.$d", d)
        return (imap.map { Endpoint(it, 993, Security.TLS) } + imap.map { Endpoint(it, 143, Security.STARTTLS) }) to
            (smtp.map { Endpoint(it, 465, Security.TLS) } + smtp.map { Endpoint(it, 587, Security.STARTTLS) })
    }
}
