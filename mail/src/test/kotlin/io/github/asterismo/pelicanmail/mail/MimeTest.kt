/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.OffsetDateTime

class MimeTest {
    private fun bytes(s: String) = s.replace("\n", "\r\n").toByteArray()

    @Test
    fun `decodifica encabezados`() {
        assertEquals("Reunión mañana", MimeCodec.decodeHeader("=?iso-8859-1?Q?Reuni=F3n_ma=F1ana?="))
        assertEquals("Hola 📷 che", MimeCodec.decodeHeader("Hola =?utf-8?B?8J+T?= =?UTF-8?B?tw==?= che"))
        assertEquals("ab", MimeCodec.decodeHeader("=?utf-8?q?a?=\t=?iso-8859-1?q?b?="))
        assertEquals("=?nada?x?raro?=", MimeCodec.decodeHeader("=?nada?x?raro?="))
    }

    @Test
    fun `los encabezados van y vuelven, en lineas cortas`() {
        for (s in listOf("simple", "Ñandú ".repeat(30).trim(), "📷".repeat(40), "=?utf-8?q?trampa?=", "a  b")) {
            val e = MimeCodec.encodeHeader(s)
            assertTrue(e.all { it in ' '..'~' })
            assertEquals(s, MimeCodec.decodeHeader(e))
            assertTrue(s, e.split(' ').all { it.length <= 75 })
        }
        assertFalse('\n' in MimeCodec.encodeHeader("x\r\nBcc: otro@example.org"))
    }

    @Test
    fun `quoted-printable`() {
        val s = "Ñandú = 1 \n.\nFrom aquí\n" + "x".repeat(200) + "\n\tfin\t"
        val e = MimeCodec.encodeQuotedPrintable(s)
        assertTrue(e.split("\r\n").all { it.length <= 76 && !it.endsWith(" ") && it != "." && !it.startsWith("From ") })
        assertEquals(s, String(MimeCodec.decodeQuotedPrintable(e.toByteArray())).replace("\r\n", "\n"))
        assertEquals("ab=ZZ", String(MimeCodec.decodeQuotedPrintable("a=  \r\nb=ZZ".toByteArray())))
    }

    @Test
    fun `direcciones`() {
        val l = Address.parseList(
            "\"Pérez, Ana\" <ana@example.org>, b@example.org (Beto), =?utf-8?q?Jos=C3=A9?= <jose@example.org>," +
                " Equipo: c@example.org, <d@example.org>;, sin arroba, <@ruta:e@example.org>",
        )
        assertEquals(
            listOf(
                Address("Pérez, Ana", "ana@example.org"), Address("Beto", "b@example.org"), Address("José", "jose@example.org"),
                Address("", "c@example.org"), Address("", "d@example.org"), Address("", "e@example.org"),
            ),
            l,
        )
        for (a in l + Address("O\"Hara \\ x", "o@example.org")) {
            assertEquals(a, Address.parse(a.toString()))
            assertEquals(a, Address.parse(a.encoded()))
        }
    }

    @Test
    fun `fechas`() {
        val t = OffsetDateTime.parse("2026-12-29T10:18:58-03:00")
        assertEquals("Tue, 29 Dec 2026 10:18:58 -0300", MimeDate.format(t))
        val ms = t.toInstant().toEpochMilli()
        assertEquals(ms, MimeDate.parse("Tue, 29 Dec 2026 10:18:58 -0300 (UYT)"))
        assertEquals(ms, MimeDate.parse("29 Dec 26 13:18:58 GMT"))
        assertEquals(ms, MimeDate.parse("Tue, 29 Dec 2026 08:18:58 EST"))
        assertNull(MimeDate.parse("ayer"))
        assertNull(MimeDate.parse("31 Feb 2026 10:00:00 +0000"))
    }

    @Test
    fun `lee texto, HTML, imagen incrustada y adjunto`() {
        val m = MimePart.parse(
            bytes(
                """
                Subject: =?utf-8?q?Factura_n=C2=BA_3?=
                Content-Type: multipart/mixed;
                 boundary="a b"

                esto no se ve
                --a b
                Content-Type: multipart/related; boundary=r

                --r
                Content-Type: multipart/alternative; boundary=alt

                --alt
                Content-Type: text/plain; charset=iso-8859-1
                Content-Transfer-Encoding: quoted-printable

                Ma=F1ana
                --alt
                Content-Type: text/html; charset=utf-8

                <p>Mañana<img src="cid:foto@x"></p>
                --alt--
                --r
                Content-Type: image/png
                Content-ID: <foto@x>
                Content-Transfer-Encoding: base64

                iVBO
                --r--
                --a b
                Content-Type: application/pdf
                Content-Disposition: attachment; filename*0*=utf-8''a%C3%B1o%20; filename*1=2026.pdf

                PDF
                --a b--
                """.trimIndent(),
            ),
        )
        assertEquals("Factura nº 3", m.headers.text("Subject"))
        assertEquals("Mañana", m.plainText())
        assertEquals("<p>Mañana<img src=\"cid:foto@x\"></p>", m.html())
        assertEquals("año 2026.pdf", m.attachments().single().fileName)
        assertEquals("PDF", String(m.attachments().single().bytes()))
        assertEquals("image/png", m.inline("foto@x")?.type)
    }

    @Test
    fun `aguanta mensajes rotos`() {
        assertEquals("", MimePart.parse(ByteArray(0)).text())
        assertEquals("hola", MimePart.parse(bytes("Content-Type: cualquiera\n\nhola")).plainText())
        val open = MimePart.parse(bytes("Content-Type: multipart/mixed; boundary=x\n\n--x\n\nsin cerrar"))
        assertEquals("sin cerrar", open.plainText())
        assertEquals("ñ", MimePart.parse("Content-Type: text/plain; charset=us-ascii\r\n\r\nñ".toByteArray()).plainText())
        val nested = "Content-Type: multipart/mixed; boundary=x\n\n--x\n".repeat(500)
        MimePart.parse(bytes(nested))
    }

    @Test
    fun `el nombre de un adjunto no puede salir de la carpeta`() {
        fun name(n: String) = MimePart.parse(bytes("Content-Disposition: attachment; filename=\"$n\"\n\nx")).fileName
        assertEquals("passwd", name("../../etc/passwd"))
        assertEquals("a.exe", name("C:\\\\x\\\\a.exe"))
        assertEquals("fotogpj.exe", name("foto\u202egpj.exe"))
        assertNull(name(".."))
    }

    private val sample = OutgoingMessage(
        from = Address("Ana Ñúñez", "ana@example.org"),
        to = listOf(Address("Pérez, José", "jose@example.org"), Address("", "b@example.org")),
        cc = (1..12).map { Address("Persona $it", "persona$it@example.org") },
        bcc = listOf(Address("Oculta", "oculta@example.org")),
        subject = "Reunión del jueves: temario, horario y lugar, con todos los detalles que faltaban 📷",
        text = "Hola:\n\n.\nFrom acá\nnos vemos ñ\n-- \nAna",
        files = listOf(
            OutgoingFile("año nuevo – fotos de la familia en la playa.zip", "application/zip", ByteArray(5000) { it.toByte() }),
            OutgoingFile("nota.eml", "message/rfc822", "hola".toByteArray()),
            OutgoingFile("vacio.txt", "text/plain", ByteArray(0)),
        ),
        inReplyTo = "<uno@example.org>",
        references = listOf("<cero@example.org>", "<uno@example.org>"),
    )

    @Test
    fun `lo que arma se lee igual`() {
        val raw = sample.build()
        val lines = String(raw, Charsets.ISO_8859_1).split("\r\n")
        assertTrue(raw.all { it >= 0 } && lines.all { it.length <= 78 && '\n' !in it && '\r' !in it })
        val m = MimePart.parse(raw)
        assertEquals(sample.subject, m.headers.text("Subject"))
        assertEquals(listOf(sample.from), m.headers.addresses("From"))
        assertEquals(sample.to, m.headers.addresses("To"))
        assertEquals(sample.cc, m.headers.addresses("Cc"))
        assertEquals(sample.references, m.headers.ids("References"))
        assertEquals(sample.text + "\n", m.plainText())
        assertEquals(sample.files.map { it.name }, m.attachments().map { it.fileName })
        sample.files.zip(m.attachments()).forEach { (a, b) -> assertArrayEquals(a.data, b.bytes()) }
        assertEquals(sample.date.toInstant().epochSecond * 1000, m.headers.date)
        // Para comparar a mano con otro lector de correo.
        System.getenv("MUESTRA_EML")?.let { File(it).writeBytes(raw) }
    }

    @Test
    fun `la copia oculta no se manda`() {
        assertFalse("oculta" in String(sample.build()))
        assertEquals(sample.bcc, MimePart.parse(sample.build(withBcc = true)).headers.addresses("Bcc"))
        assertTrue("oculta@example.org" in sample.recipients)
    }

    @Test
    fun `un salto de linea no puede agregar encabezados`() {
        val m = OutgoingMessage(Address("A", "a@example.org"), listOf(Address("x\r\nBcc: z@example.org", "b@example.org")), subject = "s\r\nX: 1")
        assertThrows(IllegalArgumentException::class.java) {
            OutgoingMessage(Address("A", "a@example.org"), listOf(Address("", "b@example.org\r\nX: 1"))).build()
        }
        val h = MimePart.parse(m.build()).headers
        assertNull(h["X"])
        assertNull(h["Bcc"])
    }
}
