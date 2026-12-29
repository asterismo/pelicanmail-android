/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** El cliente IMAP contra un Dovecot real. Cada prueba usa un usuario nuevo, con el buzón vacío. */
class ImapClientTest {
    private val log = NetLog()
    private val user = "u" + UUID.randomUUID().toString().take(12)
    private val open = ArrayList<ImapClient>()

    @Before
    fun needsServer() = Dovecot.require()

    @After
    fun closeAll() = open.forEach { it.logout() }

    private fun client(
        security: Security = Security.TLS,
        host: String = Dovecot.HOST,
        accepted: String? = null,
        trust: javax.net.ssl.X509TrustManager = Dovecot.trust,
    ) = ImapClient(
        Endpoint(host, if (security == Security.TLS) Dovecot.IMAPS else Dovecot.IMAP, security, accepted),
        "prueba", log, trust, 10_000,
    ).also { open += it }

    private fun ready(): ImapClient = client().apply {
        connect()
        login(user, "prueba")
    }

    private fun mail(subject: String, body: String = "Hola", extra: String = "") =
        ("From: Ana <ana@example.org>\r\nTo: $user@example.org\r\nSubject: $subject\r\n" +
            "Message-ID: <$subject@example.org>\r\n${extra}Content-Type: text/plain; charset=utf-8\r\n\r\n$body\r\n").toByteArray()

    // ------------------------------------------------------------- conexión

    @Test
    fun `entra por TLS y por STARTTLS`() {
        for (s in Security.entries) {
            val c = client(s, Dovecot.HOST)
            c.connect()
            c.login(user, "prueba")
            assertTrue(c.folders().any { it.raw == "INBOX" })
        }
        assertTrue(log.since().any { it.proto == "TLS" && it.text.startsWith("TLSv1.") })
    }

    @Test
    fun `avisa si la contrasena esta mal y no la registra`() {
        val c = client().apply { connect() }
        assertThrows(ImapAuthException::class.java) { c.login(user, "otra-cosa") }
        val secret = java.util.Base64.getEncoder().encodeToString("\u0000$user\u0000otra-cosa".toByteArray())
        assertFalse(log.since().any { "otra-cosa" in it.text || secret in it.text })
    }

    @Test
    fun `rechaza el certificado de otro nombre`() {
        val e = assertThrows(UntrustedCertificateException::class.java) { client(host = "127.0.0.3").connect() }
        assertEquals(setOf(CertProblem.WRONG_NAME), e.problems)
    }

    @Test
    fun `un certificado desconocido solo entra con su huella exacta`() {
        val system = Tls.systemTrust()
        val print = Tls.fingerprint(Dovecot.certificate("servidor.pem"))
        for (s in Security.entries) {
            val e = assertThrows(UntrustedCertificateException::class.java) { client(s, Dovecot.HOST, trust = system).connect() }
            assertEquals(setOf(CertProblem.UNTRUSTED), e.problems)
            assertEquals(print, e.fingerprint)
            assertThrows(UntrustedCertificateException::class.java) {
                client(s, Dovecot.HOST, accepted = "0".repeat(64), trust = system).connect()
            }
            client(s, Dovecot.HOST, accepted = print, trust = system).apply { connect() }.login(user, "prueba")
        }
    }

    // ------------------------------------------------------------- carpetas

    @Test
    fun `crea, renombra y borra carpetas con tildes`() {
        val c = ready()
        val raw = ImapUtf7.encode("Facturación & más")
        c.create(raw)
        c.create("$raw/2026")
        val made = c.folders().first { it.raw == "$raw/2026" }
        assertEquals("Facturación & más/2026", made.path)
        assertEquals("2026", made.name)
        c.select("$raw/2026")
        c.rename("$raw/2026", "Vieja")
        c.delete("Vieja")
        c.delete(raw)
        assertFalse(c.folders().any { it.raw == raw || it.raw == "Vieja" })
        assertThrows(ImapException::class.java) { c.delete("no-existe") }
    }

    @Test
    fun `reconoce las carpetas especiales`() {
        val c = ready()
        c.create("Sent")
        assertTrue("\\sent" in c.folders().first { it.raw == "Sent" }.attributes)
    }

    // ------------------------------------------------------------- mensajes

    @Test
    fun `sube, lista y baja un mensaje sin marcarlo leido`() {
        val c = ready()
        val m = mail("uno", "ñandú ( { \"")
        c.append("INBOX", emptyList(), m)
        assertEquals(1, c.unseen("INBOX"))
        val s = c.select("INBOX")
        assertEquals(1, s.exists)
        assertTrue(s.uidValidity > 0)
        val info = c.list().single()
        assertEquals(m.size.toLong(), info.size)
        assertArrayEquals(m, c.message(info.uid))
        assertFalse("\\Seen" in c.list().single().flags)
        assertNull(c.message(info.uid + 100))
    }

    @Test
    fun `los encabezados traen los adjuntos`() {
        val c = ready()
        val mixed = "Subject: adjunto\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=x\r\n\r\n" +
            "--x\r\nContent-Type: text/plain\r\n\r\nhola\r\n" +
            "--x\r\nContent-Type: application/pdf; name=\"a.pdf\"\r\nContent-Disposition: attachment; filename=\"a.pdf\"\r\n\r\nx\r\n--x--\r\n"
        c.append("INBOX", listOf("\\Seen"), mixed.toByteArray())
        c.append("INBOX", emptyList(), mail("simple"))
        c.select("INBOX")
        val hs = c.headers(c.list().map { it.uid })
        assertEquals(listOf(1, 0), hs.map { it.attachments })
        assertTrue(String(hs[0].data!!).startsWith("Subject: adjunto"))
        assertFalse("hola" in String(hs[0].data!!))
    }

    @Test
    fun `marca, copia, mueve y borra solo lo pedido`() {
        val c = ready()
        c.create("Otra")
        for (i in 1..4) c.append("INBOX", emptyList(), mail("m$i"))
        c.select("INBOX")
        val (a, b, d, e) = c.list().map { it.uid }
        c.setFlag(listOf(a), "\\Flagged", true)
        assertTrue("\\Flagged" in c.list().first { it.uid == a }.flags)
        c.copy(listOf(a), "Otra")
        c.move(listOf(b), "Otra")
        c.setFlag(listOf(e), "\\Deleted", true)
        c.expunge(listOf(d))
        assertEquals(listOf(a, e), c.list().map { it.uid })
        assertEquals(2, c.select("Otra").exists)
    }

    @Test
    fun `busca en el contenido, con tildes, y encuentra la respuesta`() {
        val c = ready()
        c.append("INBOX", emptyList(), mail("uno", "La reunión es el jueves"))
        c.append("INBOX", emptyList(), mail("dos", "Otra cosa", "In-Reply-To: <uno@example.org>\r\n"))
        c.select("INBOX")
        val (one, two) = c.list().map { it.uid }
        assertEquals(listOf(one), c.searchText("reunión"))
        assertEquals(listOf(two), c.searchText("otra COSA"))
        assertEquals(listOf(two), c.repliesTo("<uno@example.org>"))
        assertEquals(emptyList<Long>(), c.searchText("nada de esto"))
    }

    @Test
    fun `el registro no tiene ni la contrasena ni el contenido`() {
        val c = ready()
        c.append("INBOX", emptyList(), mail("asunto-privado", "texto-privado"))
        c.select("INBOX")
        c.message(c.headers(c.list().map { it.uid }).single().uid)
        c.searchText("busqueda-privada")
        val all = log.since().joinToString("\n") { it.text }
        val token = java.util.Base64.getEncoder().encodeToString("\u0000$user\u0000prueba".toByteArray())
        for (s in listOf("privado", "privada", token)) assertFalse(s, s in all)
        assertTrue("AUTHENTICATE PLAIN ********" in all)
        assertTrue("* 1 FETCH" in all)
    }
}
