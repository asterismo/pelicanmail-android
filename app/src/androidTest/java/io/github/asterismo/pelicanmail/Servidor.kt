/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail

import androidx.test.platform.app.InstrumentationRegistry
import io.github.asterismo.pelicanmail.data.MailItem
import io.github.asterismo.pelicanmail.data.MailRepository
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.Address
import io.github.asterismo.pelicanmail.mail.Endpoint
import io.github.asterismo.pelicanmail.mail.OutgoingFile
import io.github.asterismo.pelicanmail.mail.OutgoingMessage
import io.github.asterismo.pelicanmail.mail.Security
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import java.util.UUID

/** El servidor de prueba que levanta el flujo de GitHub, visto desde el emulador. */
class Servidor {
    private val print: String? = InstrumentationRegistry.getArguments().getString("huella")
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PelicanApp
    val repo: MailRepository get() = app.repo

    init {
        assumeTrue("Sin servidor de prueba", print != null)
    }

    /** Una casilla nueva y vacía. El certificado no es de esa dirección: vale por su huella. */
    fun account(certificate: String? = print): Account {
        val user = "e" + UUID.randomUUID().toString().take(8)
        return Account(
            id = repo.newAccountId(), name = "Prueba $user", fullName = "Ana Ñandú", email = "$user@example.org",
            isDefault = repo.accounts.value.isEmpty(),
            imap = Endpoint(HOST, 10993, Security.TLS, certificate), user = user,
            smtp = Endpoint(HOST, 10465, Security.TLS, certificate),
        )
    }

    fun message(a: Account, subject: String, text: String, vararg files: OutgoingFile): OutgoingMessage {
        val me = Address(a.fullName, a.email)
        return OutgoingMessage(me, listOf(me), subject = subject, text = text, files = files.toList())
    }

    suspend fun <T : Any> until(what: String, block: suspend () -> T?): T = try {
        withTimeout(TIMEOUT) {
            var got = block()
            while (got == null) {
                delay(300)
                got = block()
            }
            got
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("No llegó: $what. ${repo.states.value} ${repo.log.since().takeLast(12).joinToString("\n") { it.text }}", e)
    }

    /** Sincroniza hasta que aparezca un mensaje con ese asunto. */
    suspend fun find(a: Account, raw: String, subject: String): MailItem = until("$subject en $raw") {
        repo.messages(listOf(a.id), raw, 50) { it.row.subject == subject }.firstOrNull() ?: run {
            repo.syncFolder(a.id, raw)
            delay(700)
            null
        }
    }

    companion object {
        const val HOST = "10.0.2.2"
        const val PASSWORD = "prueba"
        private const val TIMEOUT = 40_000L
    }
}
