/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/**
 * Comprueba que el Dovecot de prueba esté como lo esperan las pruebas de los clientes:
 * TLS con un certificado para «localhost», STARTTLS, y nada de entrar sin cifrar.
 * Se levanta con mail/src/test/dovecot/iniciar.sh.
 */
class DovecotTest {
    private val dir: String? = System.getenv("DOVECOT_DIR")

    @Before
    fun needsServer() {
        // En GitHub Actions no se puede saltear: sin servidor, la prueba tiene que fallar.
        if (System.getenv("CI") == null) assumeTrue("Sin DOVECOT_DIR", dir != null)
    }

    private val context: SSLContext by lazy {
        val ca = File(checkNotNull(dir) { "Falta DOVECOT_DIR" }, "ca.pem").inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("ca", ca)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
    }

    private fun open(port: Int) = Socket().apply {
        connect(InetSocketAddress("127.0.0.2", port), 5000)
        soTimeout = 5000
    }

    private fun tls(raw: Socket, name: String): SSLSocket =
        (context.socketFactory.createSocket(raw, name, raw.port, true) as SSLSocket).apply {
            sslParameters = sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            startHandshake()
        }

    private fun Socket.line(): String {
        val out = StringBuilder()
        while (true) {
            val b = getInputStream().read()
            if (b < 0 || b == '\n'.code) return out.toString().trimEnd('\r')
            out.append(b.toChar())
        }
    }

    /** Manda un comando y devuelve la respuesta final, la que empieza con la etiqueta. */
    private fun Socket.command(text: String): String {
        getOutputStream().write("a1 $text\r\n".toByteArray())
        while (true) {
            val l = line()
            check(l.isNotEmpty()) { "El servidor cortó la conexión" }
            if (l.startsWith("a1 ")) return l
        }
    }

    @Test
    fun `entra por TLS`() {
        tls(open(IMAPS), "localhost").use {
            assertTrue(it.line().startsWith("* OK"))
            assertEquals("a1 OK", it.command("LOGIN ana prueba").take(5))
        }
    }

    @Test
    fun `entra por STARTTLS y rechaza el texto en claro`() {
        open(IMAP).use { raw ->
            assertTrue(raw.line().startsWith("* OK"))
            assertEquals("a1 NO", raw.command("LOGIN ana prueba").take(5))
            assertEquals("a1 OK", raw.command("STARTTLS").take(5))
            assertEquals("a1 OK", tls(raw, "localhost").command("LOGIN ana prueba").take(5))
        }
    }

    @Test
    fun `el certificado no vale para otro nombre`() {
        open(IMAPS).use { raw ->
            assertThrows(SSLException::class.java) { tls(raw, "otro.example") }
        }
    }

    private companion object {
        const val IMAP = 10143
        const val IMAPS = 10993
    }
}
