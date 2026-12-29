/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.ImapAuthException
import io.github.asterismo.pelicanmail.mail.ImapClient
import io.github.asterismo.pelicanmail.mail.ImapException
import io.github.asterismo.pelicanmail.mail.NetLog
import io.github.asterismo.pelicanmail.mail.UntrustedCertificateException
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/** Falta la contraseña: no se recordó, o el Keystore la perdió. */
class NoPasswordException : IOException("No password")

/** La persona eligió trabajar sin conexión. */
class OfflineException : IOException("Working offline")

/**
 * El hilo de una cuenta, con su única conexión IMAP. Los trabajos van en orden, salvo los
 * urgentes (abrir un mensaje), que entran entre tanda y tanda de la sincronización.
 */
class AccountWorker(
    private val account: Account,
    private val password: () -> String?,
    private val offline: () -> Boolean,
    private val log: NetLog,
    private val onState: (AccountState) -> Unit,
) {
    private class Job(val run: (ImapClient) -> Unit, val fail: (Throwable) -> Unit)

    private val queue = LinkedBlockingDeque<Job>()
    private val urgent = ConcurrentLinkedQueue<Job>()
    @Volatile
    private var client: ImapClient? = null

    @Volatile
    private var stopped = false

    /** Contraseña o certificado rechazados: no se insiste hasta que cambie la cuenta. */
    @Volatile
    private var refused: IOException? = null

    private val thread = Thread({ loop() }, "correo-${account.id}").apply {
        isDaemon = true
        start()
    }

    fun <T> submit(first: Boolean = false, block: (ImapClient) -> T): CompletableDeferred<T> {
        val out = CompletableDeferred<T>()
        val job = Job({ out.complete(block(it)) }, { out.completeExceptionally(it) })
        if (stopped) {
            job.fail(IOException("Stopped"))
        } else if (first) {
            urgent += job
            // Despierta al hilo si está esperando.
            queue.addFirst(Job({}, {}))
        } else {
            queue += job
        }
        return out
    }

    /** Entre tanda y tanda: atiende lo urgente, o corta si la cuenta se detuvo. */
    fun between() {
        if (stopped) throw IOException("Stopped")
        val c = client ?: return
        while (true) {
            val job = urgent.poll() ?: return
            try {
                job.run(c)
            } catch (e: ImapException) {
                job.fail(e)
            } catch (e: Exception) {
                job.fail(e)
                throw e
            }
        }
    }

    /** El usuario pidió probar de nuevo aunque antes hayan rechazado la contraseña. */
    fun retry() {
        refused = null
    }

    /** Espera a que el hilo termine, para borrar sus datos sin que los vuelva a escribir. */
    fun join() = thread.join(STOP_MS)

    fun stop() {
        stopped = true
        thread.interrupt()
        // Cerrar el socket es lo que corta una lectura en curso.
        Thread { client?.close() }.start()
    }

    private fun loop() {
        while (!stopped) {
            val job = try {
                queue.poll(IDLE_MINUTES, TimeUnit.MINUTES)
            } catch (_: InterruptedException) {
                null
            }
            if (stopped) {
                job?.fail?.invoke(IOException("Stopped"))
                break
            }
            if (job == null) {
                disconnect()
                continue
            }
            execute(job)
        }
        disconnect()
        val end = IOException("Stopped")
        generateSequence { urgent.poll() }.forEach { it.fail(end) }
        generateSequence { queue.poll() }.forEach { it.fail(end) }
    }

    private fun execute(job: Job) {
        val reused = client != null
        try {
            attempt(job)
        } catch (e: ImapAuthException) {
            failed(job, e)
        } catch (e: ImapException) {
            // El servidor dijo que no a ese pedido; la conexión sigue bien.
            job.fail(e)
        } catch (e: IOException) {
            disconnect()
            // Una conexión que estaba abierta se pudo haber caído sola: se prueba una vez con otra.
            if (!reused || stopped || refused != null) return failed(job, e)
            try {
                attempt(job)
            } catch (again: Exception) {
                if (again !is ImapException) disconnect()
                failed(job, again)
            }
        } catch (e: Exception) {
            disconnect()
            failed(job, e)
        }
    }

    private fun attempt(job: Job) {
        connected()
        between()
        job.run(checkNotNull(client))
    }

    private fun failed(job: Job, e: Exception) {
        if (!stopped) onState(AccountState.Failed(e))
        job.fail(e)
        // Lo urgente que quedó esperando esta conexión tampoco se puede hacer.
        generateSequence { urgent.poll() }.forEach { it.fail(e) }
    }

    private fun connected() {
        if (offline()) throw OfflineException()
        refused?.let { throw it }
        if (client != null) return
        onState(AccountState.Connecting)
        val c = ImapClient(account.imap, account.name, log)
        try {
            val pass = password() ?: throw NoPasswordException()
            c.connect()
            c.login(account.user, pass)
        } catch (e: IOException) {
            c.close()
            if (e is ImapAuthException || e is UntrustedCertificateException || e is NoPasswordException) refused = e
            // Para execute(), no poder entrar no es lo mismo que un comando rechazado.
            throw if (e is ImapException && e !is ImapAuthException) IOException(e.message, e) else e
        }
        client = c
        onState(AccountState.Idle)
    }

    private fun disconnect() {
        client?.logout()
        client = null
    }

    private companion object {
        const val IDLE_MINUTES = 5L
        const val STOP_MS = 5000L
    }
}
