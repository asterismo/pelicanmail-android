/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccountsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `lee y escribe el formato de GLib`() {
        val kf = KeyFile.parse("# nota\n\n[a b]\nx = 1\ny=\\sdos\\nlíneas \\\\ fin\nl=uno;d\\;os;\n[vacio]\n")
        assertEquals(1, kf.int("a b", "x"))
        assertEquals(" dos\nlíneas \\ fin", kf.string("a b", "y"))
        assertEquals(listOf("uno", "d;os"), kf.list("a b", "l"))
        kf.set("a b", "z", "\t  hola\\ \r")
        kf.set("a b", "l2", listOf("a;b", " c"))
        val back = KeyFile.parse(kf.toString())
        assertEquals("\t  hola\\ \r", back.string("a b", "z"))
        assertEquals(listOf("a;b", " c"), back.list("a b", "l2"))
        assertNull(back.string("a b", "nada"))
    }

    // Lo que escribe accounts_save() del escritorio 0.3.0.
    private val desktop = """
        # PelicanMail accounts.

        [general]
        predeterminada=cuenta-2

        [cuenta-1]
        nombre=Vieja
        remitente=Ana
        correo=ana@viejo.example
        protocolo=imap
        entrada_servidor=mail.viejo.example
        entrada_puerto=143
        entrada_seguridad=ninguna
        entrada_usuario=ana
        smtp_servidor=mail.viejo.example
        smtp_puerto=25
        smtp_seguridad=ninguna
        habilitada=true

        [cuenta-2]
        nombre=Casa
        remitente=Ana Ñúñez
        correo=ana@example.org
        protocolo=imap
        entrada_servidor=imap.example.org
        entrada_puerto=993
        entrada_seguridad=ssl
        entrada_usuario=ana@example.org
        smtp_servidor=smtp.example.org
        smtp_puerto=587
        smtp_seguridad=starttls
        smtp_autenticacion=true
        habilitada=true
        smtp_mismo_usuario=false
        smtp_usuario=envio
        recordar_contrasena=true
        firma=Ana\nMontevideo
        certificado_aceptado=ab12
        clave_futura=algo
    """.trimIndent()

    @Test
    fun `lee las cuentas del escritorio y nunca habilita una sin cifrar`() {
        val f = File(tmp.root, "accounts.conf").apply { writeText(desktop) }
        val (old, home) = AccountsFile(f).load()
        assertFalse(old.enabled)
        assertEquals(Endpoint("mail.viejo.example", 993, Security.TLS), old.imap)
        assertTrue(home.enabled && home.isDefault)
        assertEquals(Endpoint("imap.example.org", 993, Security.TLS, "ab12"), home.imap)
        assertEquals(Endpoint("smtp.example.org", 587, Security.STARTTLS), home.smtp)
        assertEquals("Ana\nMontevideo", home.signature)
        assertEquals("envio", home.smtpUser)
    }

    @Test
    fun `guardar no pierde nada, y respeta el orden`() {
        val f = File(tmp.root, "accounts.conf").apply { writeText(desktop) }
        val store = AccountsFile(f)
        val before = store.load()
        store.save(before.reversed())
        assertEquals(before.reversed(), store.load())
        val kf = KeyFile.load(f)
        assertEquals("algo", kf.string("cuenta-2", "clave_futura"))
        // La cuenta sin cifrar vuelve igual al escritorio mientras no se la arregle acá.
        assertEquals("ninguna", kf.string("cuenta-1", "entrada_seguridad"))
        assertEquals(143, kf.int("cuenta-1", "entrada_puerto"))
        store.save(before.map { it.copy(enabled = true) })
        assertEquals("ssl", KeyFile.load(f).string("cuenta-1", "entrada_seguridad"))
        assertTrue(store.load().all { it.enabled })
        assertEquals("cuenta-3", AccountsFile.newId(before))
    }

    @Test
    fun `reconoce proveedores`() {
        val g = Servers.known("ana@Gmail.com")!!
        assertEquals("imap.gmail.com", g.imap.host)
        assertEquals(ProviderNote.GMAIL_APP_PASSWORD, g.note)
        assertEquals("ana", Servers.known("ana@riseup.net")!!.user)
        assertNull(Servers.known("ana@example.org"))
        assertEquals("imap.example.org", Servers.usual("ana@example.org").imap.host)
    }

    @Test
    fun `detecta el primer servidor que contesta`() {
        Dovecot.require()
        FakeSmtpServer(Security.STARTTLS).use { s ->
            val dead = Endpoint("127.0.0.1", 1, Security.TLS)
            val imap = Endpoint(Dovecot.HOST, Dovecot.IMAPS, Security.TLS)
            val smtp = Endpoint("localhost", s.port, Security.STARTTLS)
            assertEquals(imap to smtp, Servers.probe("a@example.org", NetLog(), candidates = listOf(dead, imap) to listOf(dead, smtp)))
            assertEquals(null to null, Servers.probe("a@example.org", NetLog(), candidates = listOf(dead) to listOf(dead)))
        }
    }

    @Test
    fun `encuentra las carpetas especiales`() {
        fun f(raw: String, vararg a: String) = ImapFolder(raw, '/', a.toSet())
        val l = listOf(f("INBOX"), f("INBOX/Sent"), f("Sent"), f("Basura", "\\trash"), f("Trash"), f("Borradores"))
        assertEquals("Sent", Special.SENT.find(l)?.raw)
        assertEquals("Basura", Special.TRASH.find(l)?.raw)
        assertEquals("Borradores", Special.DRAFTS.find(l)?.raw)
        assertNull(Special.JUNK.find(l))
    }
}
