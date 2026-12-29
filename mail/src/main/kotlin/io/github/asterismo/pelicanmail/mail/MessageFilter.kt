/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.text.Normalizer

/** El filtro de la lista. Sin distinguir mayúsculas ni acentos. */
class MessageFilter(text: String, private val fields: Set<Field>, private val inContent: Set<Long> = emptySet()) {
    enum class Field { SUBJECT, FROM, TO, CONTENT }

    private val needle = fold(text.trim())

    fun matches(m: MessageRow): Boolean = needle.isEmpty() ||
        (Field.SUBJECT in fields && needle in fold(m.subject)) ||
        (Field.FROM in fields && (needle in fold(m.from.name) || needle in fold(m.from.email))) ||
        (Field.TO in fields && needle in fold(m.recipients)) ||
        (Field.CONTENT in fields && m.uid in inContent)

    companion object {
        val DEFAULT = setOf(Field.SUBJECT, Field.FROM, Field.TO)
        private val MARKS = Regex("\\p{Mn}+")

        fun fold(s: String): String {
            val low = s.lowercase()
            return if (low.all { it < '\u0080' }) low else MARKS.replace(Normalizer.normalize(low, Normalizer.Form.NFD), "")
        }
    }
}
