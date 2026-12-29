/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTest {
    private fun row(uid: Long, subject: String, from: String, to: String) =
        MessageRow(uid, "", 0, 0, false, 0, Address.parseList(from).first(), to, subject, MessageRow.Crypto.NONE)

    @Test
    fun `filtra sin mirar mayusculas ni acentos`() {
        val m = row(7, "Reunión de MAÑANA", "José Pérez <jp@example.org>", "ana@example.com")
        fun f(t: String, fields: Set<MessageFilter.Field> = MessageFilter.DEFAULT, uids: Set<Long> = emptySet()) =
            MessageFilter(t, fields, uids).matches(m)
        assertTrue(f("reunion"))
        assertTrue(f(" manana "))
        assertTrue(f("JOSE"))
        assertTrue(f("jp@"))
        assertTrue(f("ana@"))
        assertTrue(f(""))
        assertFalse(f("factura"))
        assertFalse(f("jose", setOf(MessageFilter.Field.SUBJECT)))
        assertFalse(f("factura", uids = setOf(7)))
        assertTrue(f("factura", setOf(MessageFilter.Field.CONTENT), setOf(7)))
    }

    @Test
    fun `pasa HTML a texto`() {
        val html = """<html><head><title>No</title><style>p{color:red}</style></head><body><!-- no -->
            <h1>Hola,   Ana&nbsp;&amp; Bruno</h1><p>Primera<br>segunda l&iacute;nea &#x1F4F7; &euro;5</p>
            <ul><li>uno</li><li>dos</li></ul><a href="https://example.org/a?b=1&amp;c=2">Mirá</a>
            <a href="https://example.org/">example.org</a><script>alert(1)</script><pre>  a
  b</pre>1 &lt; 2 &noexiste; fin</body></html>"""
        assertEquals(
            "Hola, Ana & Bruno\n\nPrimera\nsegunda línea 📷 €5\n\n• uno\n• dos\n\nMirá <https://example.org/a?b=1&c=2> example.org\n\n  a\n  b\n\n1 < 2 &noexiste; fin",
            Html.toText(html),
        )
        assertEquals("3 < 4 y 5 > 2", Html.toText("3 < 4 y 5 > 2"))
        assertEquals("", Html.toText("<style>sin cerrar"))
    }

    @Test
    fun `un HTML enorme o roto no traba`() {
        val t = System.nanoTime()
        Html.toText("<a href=\"x\">".repeat(20_000))
        Html.toText("<div><table>".repeat(50_000) + "x")
        Html.toText("<".repeat(200_000))
        Html.toText("<a ".repeat(100_000))
        Html.toText("<a href=\"".repeat(50_000) + ">")
        Html.toText("<img src=\"data:" + "A".repeat(3_000_000) + "\">")
        Html.remoteContent("<!--".repeat(50_000))
        Html.remoteContent("src=" + " ".repeat(300_000))
        assertTrue("Tardó demasiado", System.nanoTime() - t < 10_000_000_000)
    }

    @Test
    fun `detecta lo remoto y encierra el resto`() {
        assertEquals(1, Html.remoteContent("""<img alt=x src="https://example.org/pixel.gif">"""))
        assertEquals(1, Html.remoteContent("""<td background='//example.org/a.png'>"""))
        assertEquals(1, Html.remoteContent("""<p style="background:url(http://example.org/a.png)">"""))
        assertEquals(0, Html.remoteContent("""<a href="https://example.org">x</a><img src="cid:a@b">"""))
        val doc = Html.forView("<html><body>hola</body></html>")
        assertTrue(doc.indexOf("default-src 'none'") in 0 until doc.indexOf("hola"))
    }

    @Test
    fun `las imagenes incrustadas van adentro, y las sueltas son adjuntos`() {
        fun message(html: String) = MimePart.parse(
            ("Content-Type: multipart/related; boundary=x\r\n\r\n--x\r\nContent-Type: text/html\r\n\r\n$html\r\n" +
                "--x\r\nContent-Type: image/png\r\nContent-ID: <a@b>\r\nContent-Transfer-Encoding: base64\r\n\r\nAAEC\r\n--x--\r\n").toByteArray(),
        )
        val used = message("<img src=\"cid:a@b\"><img src='cid:otra'>")
        assertEquals("<img src=\"data:image/png;base64,AAEC\"><img src='cid:otra'>", Html.standalone(used))
        assertEquals(0, used.attachments().size)
        assertEquals("image/png", message("hola").attachments().single().type)
    }
}
