/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NetLogTest {
    private val log = NetLog(maxLines = 3, clock = { 0L })

    private fun texts() = log.since().map { it.text }

    @Test
    fun `tapa las credenciales de IMAP y SMTP`() {
        log.sent("casa", "IMAP", "a1 LOGIN \"ana\" \"secreta\"")
        log.sent("casa", "IMAP", "a2 authenticate PLAIN c2VjcmV0YQ==")
        log.sent("casa", "SMTP", "AUTH PLAIN c2VjcmV0YQ==")
        assertEquals(
            listOf("a1 LOGIN ********", "a2 authenticate PLAIN ********", "AUTH PLAIN ********"),
            texts(),
        )
    }

    @Test
    fun `tapa una credencial partida en varias lineas`() {
        log.sent("casa", "IMAP", "a1 LOGIN ana\r\nsecreta")
        assertEquals(listOf("a1 LOGIN ********"), texts())
    }

    @Test
    fun `no toca los comandos comunes`() {
        log.sent("casa", "IMAP", "a3 SELECT \"INBOX\"")
        log.sent("casa", "IMAP", "a4 AUTHENTICATE PLAIN")
        assertEquals(listOf("a3 SELECT \"INBOX\"", "a4 AUTHENTICATE PLAIN"), texts())
    }

    @Test
    fun `del contenido queda solo el tamano`() {
        log.content(LogKind.RECV, "casa", "IMAP", 1234)
        log.received("casa", "IMAP", "* 1 FETCH (BODY[] {20}\r\nHola, texto privado")
        assertEquals(listOf("[1234 bytes]", "* 1 FETCH (BODY[] {20}"), texts())
        assertFalse(texts().any { "privado" in it })
    }

    @Test
    fun `guarda solo las ultimas lineas`() {
        for (i in 1..5) log.info("casa", "IMAP", "linea $i")
        assertEquals(listOf("linea 3", "linea 4", "linea 5"), texts())
        assertEquals(listOf("linea 5"), log.since(4).map { it.text })
    }
}
