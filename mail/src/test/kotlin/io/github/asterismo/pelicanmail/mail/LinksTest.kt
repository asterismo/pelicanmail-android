/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Test

class LinksTest {
    private fun shown(text: String) = Links.find(text).map { text.substring(it.range) }
    private fun urls(text: String) = Links.find(text).map { it.url }

    @Test
    fun `paginas web`() {
        assertEquals(listOf("https://example.org/a_(b)", "HTTP://x.org"), shown("Ver (https://example.org/a_(b)). Y HTTP://x.org!"))
    }

    @Test
    fun `noticias de Usenet`() {
        val text = "Está en news:<abc\$1@example.org>, en news:comp.lang.c++.moderated. y en nntp://news.example.org/uy.test."
        assertEquals(listOf("news:<abc\$1@example.org>", "news:comp.lang.c++.moderated", "nntp://news.example.org/uy.test"), shown(text))
        assertEquals(listOf("news:abc\$1@example.org", "news:comp.lang.c++.moderated", "nntp://news.example.org/uy.test"), urls(text))
        assertEquals(listOf("news:abc@example.org"), urls("<news:abc@example.org>"))
        assertEquals(listOf("news://news.example.org/uy.test"), urls("news://news.example.org/uy.test"))
    }

    @Test
    fun `la palabra news no es un enlace`() {
        assertEquals(emptyList<String>(), urls("Good news: it works. news:hoy goodnews:a.b"))
    }
}
