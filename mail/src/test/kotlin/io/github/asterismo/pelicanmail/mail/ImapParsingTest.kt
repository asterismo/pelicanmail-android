/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class ImapParsingTest {
    private fun read(s: String) = ImapReader(s.toByteArray().inputStream()).read()

    @Test
    fun `lee un estado con codigo`() {
        val r = read("* OK [UIDVALIDITY 42] listo (casi\r\n")
        assertEquals(listOf("OK", "UIDVALIDITY 42", "listo (casi"), listOf(r.status, r.code, r.text))
    }

    @Test
    fun `lee un FETCH con literal, comillas y corchetes`() {
        val r = read("* 7 FETCH (UID 9 X \"a \\\"b\\\" c\" BODY[HEADER.FIELDS (TO CC)] {6}\r\nab)\r\n\" FLAGS (\\Seen))\r\n")
        val items = r.values[2].list()
        assertEquals("a \"b\" c", items[3].string())
        assertEquals("BODY[HEADER.FIELDS (TO CC)]", items[4].string())
        assertEquals("ab)\r\n\"", items[5].string())
        assertEquals("\\Seen", items[7].list()[0].string())
    }

    @Test
    fun `no acepta un literal gigante ni una lista sin cerrar`() {
        assertThrows(java.io.IOException::class.java) { read("* 1 FETCH (BODY[] {99999999999}\r\n") }
        assertThrows(java.io.IOException::class.java) { read("* LIST (\\Seen\r\n") }
    }

    @Test
    fun `nombres de carpetas en UTF-7 modificado`() {
        val pairs = mapOf(
            "Facturación" to "Facturaci&APM-n",
            "Compras & ventas" to "Compras &- ventas",
            "日本語" to "&ZeVnLIqe-",
            "Fotos 📷" to "Fotos &2D3c9w-",
        )
        for ((name, raw) in pairs) {
            assertEquals(raw, ImapUtf7.encode(name))
            assertEquals(name, ImapUtf7.decode(raw))
        }
        assertEquals("mal &#- codificada", ImapUtf7.decode("mal &#- codificada"))
    }

    @Test
    fun `arma conjuntos de UID`() {
        assertEquals("1:3,7,9:10", ImapClient.uidSet(listOf(9, 1, 3, 2, 7, 10)))
    }

    @Test
    fun `un nombre de carpeta no puede meter otro comando`() {
        assertEquals("\"a\\\"b\\\\c\"", ImapClient.quote("a\"b\\c"))
        assertThrows(IllegalArgumentException::class.java) { ImapClient.quote("x\"\r\na9 DELETE INBOX") }
    }

    @Test
    fun `comodines y nombres de certificados`() {
        assertTrue(Tls.nameMatches("*.example.org", "imap.example.org"))
        assertTrue(Tls.nameMatches("IMAP.example.org", "imap.example.org."))
        assertFalse(Tls.nameMatches("*.example.org", "a.b.example.org"))
        assertFalse(Tls.nameMatches("*.example.org", "example.org"))
        assertFalse(Tls.nameMatches("*.org", "example.org"))
        assertFalse(Tls.nameMatches("i*.example.org", "imap.example.org"))
    }

    @Test
    fun arbolDeCarpetas() {
        fun f(raw: String, vararg a: String) = ImapFolder(raw, '/', a.toSet())
        val tree = FolderTree.of(
            listOf(f("Trabajo/2024/Marzo"), f("zeta"), f("Trash", "\\trash"), f("Trabajo"), f("Sent", "\\sent"), f("abeja"), f("INBOX"), f("INBOX/Sub")),
        )
        assertEquals(
            listOf("INBOX" to 0, "INBOX/Sub" to 1, "Sent" to 0, "Trash" to 0, "abeja" to 0, "Trabajo" to 0, "Trabajo/2024/Marzo" to 1, "zeta" to 0),
            tree.map { it.folder.raw to it.depth },
        )
    }
}
