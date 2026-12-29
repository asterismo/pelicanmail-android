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

class ComposeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val words = Composition.Words("El lunes, Ana escribió:", "Mensaje reenviado", listOf("De: Ana", "Asunto: x"))

    private fun message(headers: String) = MimePart.parse((headers.trimIndent() + "\n\nhola\n").replace("\n", "\r\n").toByteArray())

    @Test
    fun `responde a quien corresponde`() {
        val m = message(
            """
            From: Ana <ana@example.org>
            To: Yo <yo@example.com>, Beto <beto@example.org>
            Cc: ANA@example.org, "Caro, la jefa" <caro@example.org>, otro@mio.example
            Subject: Reunión
            Message-ID: <3@x>
            References: <1@x>
             <2@x>
            """,
        )
        val own = setOf("yo@example.com", "otro@mio.example")
        val r = Composition.reply(m, "uno\n> dos\n\n", true, own, "Yo", words)
        assertEquals("Ana <ana@example.org>", r.to)
        assertEquals("Beto <beto@example.org>, \"Caro, la jefa\" <caro@example.org>", r.cc)
        assertEquals("Re: Reunión", r.subject)
        assertEquals("\n\n-- \nYo\n\nEl lunes, Ana escribió:\n> uno\n>> dos\n", r.text)
        assertEquals("<3@x>", r.inReplyTo)
        assertEquals(listOf("<1@x>", "<2@x>", "<3@x>"), r.references)
        assertEquals("", Composition.reply(m, "", false, own, "", words).cc)

        // Un mensaje propio: se sigue la charla con el destinatario.
        val mine = message("From: yo@example.com\nTo: Beto <beto@example.org>\nSubject: RE: a")
        assertEquals("Beto <beto@example.org>", Composition.reply(mine, "", false, own, "", words).to)
        assertEquals("RE: a", Composition.reply(mine, "", false, own, "", words).subject)
        val self = message("From: Yo <yo@example.com>\nTo: yo@example.com\nSubject: a")
        assertEquals("Yo <yo@example.com>", Composition.reply(self, "", false, own, "", words).to)
        val list = message("From: ana@example.org\nReply-To: lista@example.org\nSubject: a")
        assertEquals("lista@example.org", Composition.reply(list, "", false, own, "", words).to)
    }

    @Test
    fun `un borrador se guarda y se sigue igual`() {
        val out = OutgoingMessage(
            Address("Yo", "yo@example.com"), listOf(Address("Ana", "ana@example.org")), bcc = listOf(Address("", "oculto@example.org")),
            subject = "Año", text = "\nhola\n\n-- \nYo", files = listOf(OutgoingFile("a.txt", "text/plain", "x".toByteArray())),
            inReplyTo = "<1@x>", references = listOf("<0@x>", "<1@x>"), draftId = "abc",
        )
        val m = MimePart.parse(out.build(withBcc = true))
        val d = Composition.draft(m, m.plainText()!!)
        assertEquals("Ana <ana@example.org>", d.to)
        assertEquals("oculto@example.org", d.bcc)
        assertEquals("Año", d.subject)
        assertEquals("\nhola\n\n-- \nYo", d.text)
        assertEquals("a.txt", d.files.single().name)
        assertEquals("<1@x>", d.inReplyTo)
        assertEquals(listOf("<0@x>", "<1@x>"), d.references)
        assertEquals("abc", d.draftId)
        val f = Composition.forward(m, "hola", "", words)
        assertEquals("Fwd: Año", f.subject)
        assertEquals("\n\n-------- Mensaje reenviado --------\nDe: Ana\nAsunto: x\n\nhola", f.text)
        assertEquals("a.txt", f.files.single().name)
    }

    @Test
    fun `elige la cuenta a la que llego`() {
        fun acc(id: String, email: String, on: Boolean = true) =
            Account(id, id, email = email, enabled = on, imap = Endpoint("h", 1, Security.TLS), user = "u", smtp = Endpoint("h", 1, Security.TLS))
        val all = listOf(acc("cuenta-1", "uno@example.org"), acc("cuenta-2", "Dos@example.org"), acc("cuenta-3", "tres@example.org", false))
        assertEquals("cuenta-2", Composition.account(message("Delivered-To: dos@example.org\nTo: lista@example.org, uno@example.org").headers, all, false)?.id)
        assertEquals("cuenta-1", Composition.account(message("From: uno@example.org\nTo: dos@example.org").headers, all, true)?.id)
        assertNull(Composition.account(message("To: tres@example.org").headers, all, false))
    }

    @Test
    fun `entiende mailto sin dejar colar encabezados`() {
        val c = Composition.mailto("mailto:ana%40example.org,beto@example.org?subject=Hola%20a%20todos%0D%0ABcc:%20x@y&body=uno%0D%0Ados+tres&cc=c@example.org&attach=/etc/passwd", "")!!
        assertEquals("ana@example.org,beto@example.org", c.to)
        assertEquals("Hola a todos Bcc: x@y", c.subject)
        assertEquals("uno\ndos+tres\n", c.text)
        assertEquals("c@example.org", c.cc)
        assertEquals(0, c.files.size)
        assertNull(Composition.mailto("https://example.org", ""))
    }

    @Test
    fun `campos de direcciones`() {
        assertEquals(listOf("beto", "x@", "a@b..c"), Address.invalid("Ana <ana@example.org>, beto; x@, a@b..c, \"P, Q\" <pq@example.org>,"))
        assertEquals(" be", Address.lastToken("\"P, Q\" <pq@example.org>, be"))
        assertEquals("a@b.c, Beto <b@b.c>, ", Address.complete("a@b.c, be", "Beto <b@b.c>"))
        assertEquals("Beto <b@b.c>, ", Address.complete("be", "Beto <b@b.c>"))
    }

    @Test
    fun `la libreta es la del escritorio`() {
        val dir = tmp.newFolder()
        File(dir, "libreta").writeText("[contacto 1]\nnombre=Zoé Pérez\ncorreo=zoe@example.org\n\n[grupo 1]\nnombre=Equipo\nmiembros=zoe@example.org;suelto@example.org;\n")
        File(dir, "direcciones").writeText("\"López, Ana\" <ana@example.org>\nzoe@example.org\nroto\n")
        val b = AddressBook(dir)
        assertEquals(listOf("Zoé Pérez"), b.content.contacts.map { it.name })
        assertEquals(listOf("ana@example.org"), b.content.known.map { it.email })
        assertEquals("Zoé Pérez <zoe@example.org>, suelto@example.org", b.content.complete("equi").single().insert)
        assertEquals("Zoé Pérez <zoe@example.org>", b.content.complete("perez").single().insert)
        assertEquals("\"López, Ana\" <ana@example.org>", b.content.complete("ana").single().insert)
        assertTrue(b.content.complete("a").isEmpty())

        b.learn(listOf(Address("Yo", "yo@example.com"), Address("Beto", "beto@example.org"), Address("Zoe", "ZOE@example.org"), Address("", "ana@example.org")), setOf("yo@example.com"))
        b.setContact("zoe@example.org", Address("Zoé", "zoe@nuevo.example"))
        b.removeContact("no@existe")
        b.setGroup(null, AddressBook.Group("Otro", listOf("a@example.org")))
        b.removeGroup("Otro")
        val again = AddressBook(dir).content
        assertEquals(b.content, again)
        assertEquals(listOf("zoe@nuevo.example", "suelto@example.org"), again.groups.single().members)
        assertEquals(setOf("ana@example.org", "beto@example.org"), again.known.map { it.email }.toSet())
        assertEquals("López, Ana", again.known.first { it.email.startsWith("ana") }.name)
        b.removeContact("zoe@nuevo.example")
        assertFalse(b.content.contacts.isNotEmpty())
        assertTrue(b.content.known.any { it.email == "zoe@nuevo.example" })
    }
}
