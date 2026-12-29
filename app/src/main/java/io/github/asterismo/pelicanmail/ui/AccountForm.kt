/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.asterismo.pelicanmail.data.AccountTestException
import io.github.asterismo.pelicanmail.data.MailRepository
import io.github.asterismo.pelicanmail.data.Secrets
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.AccountsFile
import io.github.asterismo.pelicanmail.mail.Endpoint
import io.github.asterismo.pelicanmail.mail.ProviderNote
import io.github.asterismo.pelicanmail.mail.Security
import io.github.asterismo.pelicanmail.mail.UntrustedCertificateException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Un servidor mientras se edita. */
class ServerForm(e: Endpoint?, private val usualPort: (Security) -> Int) {
    var host by mutableStateOf(e?.host.orEmpty())
    var security by mutableStateOf(e?.security ?: Security.TLS)
        private set
    var port by mutableStateOf((e?.port ?: usualPort(Security.TLS)).toString())

    /** La huella aceptada y para qué servidor: si cambia el nombre, no vale más. */
    private var accepted: Pair<String, String>? = e?.acceptedCert?.let { e.host to it }

    val valid: Boolean get() = host.isNotBlank() && port.toIntOrNull() in 1..65535

    fun choose(s: Security) {
        if (port == usualPort(security).toString()) port = usualPort(s).toString()
        security = s
    }

    fun set(e: Endpoint) {
        host = e.host
        security = e.security
        port = e.port.toString()
    }

    fun accept(fingerprint: String) {
        accepted = host.trim() to fingerprint
    }

    fun endpoint() = Endpoint(host.trim(), port.toInt(), security, accepted?.takeIf { it.first == host.trim() }?.second)
}

/** Los datos de una cuenta mientras se completan. Sobrevive a girar el teléfono. */
class AccountForm(private val repo: MailRepository, private val scope: CoroutineScope, private val original: Account?) {
    enum class Step { ADDRESS, SEARCHING, SERVERS, TESTING, DONE }

    class Certificate(val outgoing: Boolean, val error: UntrustedCertificateException)

    val isNew = original == null

    var step by mutableStateOf(if (isNew) Step.ADDRESS else Step.SERVERS)
        private set
    var name by mutableStateOf(original?.name.orEmpty())
    var fullName by mutableStateOf(original?.fullName.orEmpty())
    var email by mutableStateOf(original?.email.orEmpty())
    var password by mutableStateOf(original?.let { repo.password(it.id, Secrets.INCOMING) }.orEmpty())
    var remember by mutableStateOf(original?.rememberPassword ?: true)
    var enabled by mutableStateOf(original?.enabled ?: true)
    var isDefault by mutableStateOf(original?.isDefault ?: repo.accounts.value.isEmpty())
    var user by mutableStateOf(original?.user.orEmpty())
    val imap = ServerForm(original?.imap, AccountsFile::imapPort)
    val smtp = ServerForm(original?.smtp, AccountsFile::smtpPort)
    var smtpAuth by mutableStateOf(original?.smtpAuth ?: true)
    var smtpSameLogin by mutableStateOf(original?.smtpSameLogin ?: true)
    var smtpUser by mutableStateOf(original?.smtpUser.orEmpty())
    var smtpPassword by mutableStateOf(original?.let { repo.password(it.id, Secrets.OUTGOING) }.orEmpty())
    var signature by mutableStateOf(original?.signature.orEmpty())

    var note by mutableStateOf<ProviderNote?>(null)
        private set
    var error by mutableStateOf<AccountTestException?>(null)
        private set
    var certificate by mutableStateOf<Certificate?>(null)
        private set

    private var job: Job? = null

    val busy: Boolean get() = step == Step.SEARCHING || step == Step.TESTING

    val emailValid: Boolean get() = email.trim().let { e ->
        e.count { it == '@' } == 1 && e.substringBefore('@').isNotEmpty() && '.' in e.substringAfter('@').trim('.') && e.none { it.isWhitespace() }
    }

    val complete: Boolean get() = emailValid && user.isNotBlank() && password.isNotEmpty() && imap.valid && smtp.valid &&
        (!smtpAuth || smtpSameLogin || (smtpUser.isNotBlank() && smtpPassword.isNotEmpty()))

    fun search() {
        email = email.trim()
        step = Step.SEARCHING
        job = scope.launch {
            val g = repo.detect(email)
            imap.set(g.imap)
            smtp.set(g.smtp)
            user = g.user
            note = g.note
            if (name.isBlank()) name = g.provider ?: email.substringAfter('@')
            step = Step.SERVERS
        }
    }

    fun testAndSave() {
        error = null
        certificate = null
        step = Step.TESTING
        job = scope.launch {
            try {
                if (enabled) repo.test(account(), password, smtpPassword)
                store()
            } catch (e: AccountTestException) {
                val c = e.cause
                if (c is UntrustedCertificateException) certificate = Certificate(e.outgoing, c) else error = e
                step = Step.SERVERS
            }
        }
    }

    /** Aunque la prueba haya fallado; por ejemplo, porque no hay conexión. */
    fun saveAnyway() {
        error = null
        job = scope.launch { store() }
    }

    fun acceptCertificate() {
        val c = certificate ?: return
        (if (c.outgoing) smtp else imap).accept(c.error.fingerprint)
        testAndSave()
    }

    fun rejectCertificate() {
        certificate = null
    }

    fun cancel() {
        job?.cancel()
    }

    private suspend fun store() {
        repo.save(account(), password, if (smtpAuth && !smtpSameLogin) smtpPassword else "")
        step = Step.DONE
    }

    private fun account() = Account(
        id = original?.id ?: repo.newAccountId(),
        name = name.trim().ifEmpty { email.trim() }, fullName = fullName.trim(), email = email.trim(),
        enabled = enabled, isDefault = isDefault, imap = imap.endpoint(), user = user.trim(), smtp = smtp.endpoint(),
        smtpAuth = smtpAuth, smtpSameLogin = smtpSameLogin, smtpUser = smtpUser.trim(),
        rememberPassword = remember, signature = signature,
    )
}
