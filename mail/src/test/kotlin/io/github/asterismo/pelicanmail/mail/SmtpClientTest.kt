/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmtpClientTest {
    private val log = NetLog()
    private val message = "Subject: hola\r\n\r\n.punto\r\ntexto-privado\r\n".toByteArray()

    private fun client(s: FakeSmtpServer, security: Security) =
        SmtpClient(Endpoint("localhost", s.port, security), "prueba", log, FakeSmtpServer.trust, 10_000)

    @Test
    fun `envia por TLS y STARTTLS, con AUTH PLAIN y LOGIN`() {
        for (security in Security.entries) for (auth in listOf("PLAIN", "LOGIN")) {
            FakeSmtpServer(security, auth).use { s ->
                val c = client(s, security)
                c.connect()
                c.login("ana", "prueba")
                c.send("ana@example.org", listOf("b@example.org", "c@example.org", "b@example.org"), message)
                c.quit()
                val d = s.deliveries.single()
                assertEquals("ana@example.org", d.from)
                assertEquals(listOf("b@example.org", "c@example.org"), d.to)
                assertEquals(String(message), d.data)
            }
        }
        val all = log.since().joinToString("\n") { it.text }
        val secrets = listOf("\u0000ana\u0000prueba", "prueba").map { java.util.Base64.getEncoder().encodeToString(it.toByteArray()) }
        for (x in secrets + "privado") assertFalse(x, x in all)
    }

    @Test
    fun `sin STARTTLS no sigue ni manda la contrasena`() {
        FakeSmtpServer(Security.STARTTLS, offerStartTls = false).use { s ->
            assertThrows(SmtpException::class.java) { client(s, Security.STARTTLS).connect() }
            assertEquals(1, s.commands.size)
        }
    }

    @Test
    fun `corta si meten datos antes de TLS`() {
        FakeSmtpServer(Security.STARTTLS, inject = "250 falso\r\n").use { s ->
            assertThrows(Exception::class.java) { client(s, Security.STARTTLS).connect() }
            assertFalse(s.commands.any { it.startsWith("AUTH") })
        }
    }

    @Test
    fun `no confia en un certificado desconocido`() {
        FakeSmtpServer(Security.TLS).use { s ->
            val c = SmtpClient(Endpoint("localhost", s.port, Security.TLS), "prueba", log)
            assertThrows(UntrustedCertificateException::class.java) { c.connect() }
        }
    }

    @Test
    fun `avisa contrasena, destinatario y tamano`() {
        FakeSmtpServer(Security.TLS).use { s ->
            val bad = client(s, Security.TLS).apply { connect() }
            assertThrows(SmtpAuthException::class.java) { bad.login("ana", "otra") }
            val c = client(s, Security.TLS).apply { connect(); login("ana", "prueba") }
            val e = assertThrows(SmtpRecipientException::class.java) {
                c.send("ana@example.org", listOf("b@example.org", "nadie@example.org"), message)
            }
            assertEquals("nadie@example.org", e.address)
            assertThrows(SmtpException::class.java) { c.send("a@example.org", listOf("b@example.org"), ByteArray(10_001)) }
            assertThrows(IllegalArgumentException::class.java) {
                c.send("a@example.org", listOf("b@example.org>\r\nDATA"), message)
            }
            assertTrue(s.deliveries.isEmpty())
            c.send("ana@example.org", listOf("b@example.org"), message)
            assertEquals(1, s.deliveries.size)
        }
    }

    @Test
    fun `normaliza los fines de linea y duplica los puntos`() {
        assertEquals("a\r\n..b\r\n\r\n...\r\nc\r\n", String(SmtpClient.stuffed("a\n.b\r\n\r..\nc".toByteArray())))
    }
}
