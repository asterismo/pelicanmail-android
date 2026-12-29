/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

/** Las direcciones que se pueden tocar en un texto: páginas web y noticias de Usenet. */
object Links {
    /** Lo que se ve está en [range]; lo que se abre es [url]. */
    data class Link(val range: IntRange, val url: String)

    /**
     * «news:» también es una palabra en inglés: sin «//» tiene que seguirle un identificador
     * de mensaje (algo@servidor, con o sin ángulos) o un grupo, que lleva al menos un punto.
     */
    private val LINK = Regex(
        """\b(?:(?:https?|nntps?|news)://[^\s<>"]+|news:<[^\s<>"@]+@[^\s<>"@]+>|news:[^\s<>"@/]+@[^\s<>"@]+|news:\w[\w+-]*(?:\.[\w+-]+)+)""",
        RegexOption.IGNORE_CASE,
    )

    fun find(text: String): List<Link> = LINK.findAll(text).map { m ->
        val shown = trim(m.value)
        // En la dirección los ángulos del identificador no van (RFC 5538).
        Link(m.range.first until m.range.first + shown.length, shown.replace("<", "").replace(">", ""))
    }.toList()

    /** El punto final de la oración o el paréntesis que la encierra no son de la dirección. */
    private fun trim(url: String): String {
        var u = url
        while (u.isNotEmpty()) {
            val c = u.last()
            val extra = c in ".,;:!?'*" || (c == ')' && u.count { it == '(' } < u.count { it == ')' }) ||
                (c == ']' && u.count { it == '[' } < u.count { it == ']' })
            if (!extra) break
            u = u.dropLast(1)
        }
        return u
    }
}
