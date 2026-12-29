/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

/** Una dirección de correo, con el nombre ya decodificado. */
data class Address(val name: String, val email: String) {
    val display: String get() = name.ifEmpty { email }

    /** Para mostrar y editar: «Nombre <dirección>», con comillas si hacen falta. */
    override fun toString(): String = when {
        name.isEmpty() -> email
        name.any { it in "()<>[]:;@\\,.\"" } -> "${quote(name)} <$email>"
        else -> "$name <$email>"
    }

    /** Para un encabezado, en ASCII. */
    fun encoded(): String = when {
        name.isEmpty() -> email
        name.all { it in ' '..'~' } && "=?" !in name ->
            if (name.all { it.isLetterOrDigit() || it == ' ' }) "$name <$email>" else "${quote(name)} <$email>"
        else -> "${MimeCodec.encodeHeader(name)} <$email>"
    }

    companion object {
        private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        /** Una sola arroba, con algo de cada lado, y nada raro para un servidor. */
        fun isValid(email: String): Boolean {
            val domain = email.substringAfter('@', "")
            return email.count { it == '@' } == 1 && !email.startsWith("@") && domain.isNotEmpty() &&
                domain.none { it in "_,;" } && !domain.startsWith(".") && !domain.endsWith(".") && ".." !in domain &&
                email.none { it <= ' ' || it == '\u007f' || it in "<>()[]\\,;:\"" }
        }

        /** Dónde empieza cada dirección de un campo que se está escribiendo. */
        private fun starts(text: String): List<Int> {
            val out = arrayListOf(0)
            var quoted = false
            text.forEachIndexed { i, c ->
                if (c == '"') quoted = !quoted
                if ((c == ',' || c == ';') && !quoted) out += i + 1
            }
            return out
        }

        /** Lo que se está escribiendo después de la última coma. */
        fun lastToken(text: String): String = text.substring(starts(text).last())

        /** El campo con la última dirección completada, listo para agregar otra. */
        fun complete(text: String, insert: String): String {
            val before = text.substring(0, starts(text).last()).trimEnd()
            return (if (before.isEmpty()) "" else "$before ") + insert + ", "
        }

        /** Lo escrito que no es una dirección. */
        fun invalid(text: String): List<String> {
            val s = starts(text)
            return s.mapIndexed { i, from -> text.substring(from, if (i + 1 < s.size) s[i + 1] - 1 else text.length).trim() }
                .filter { it.isNotEmpty() }
                .filter { t -> parseList(t).let { it.size != 1 || !isValid(it[0].email) } }
        }

        fun parse(text: String): Address? = parseList(text).firstOrNull()

        /** Una lista de direcciones: con comillas, comentarios y grupos. Lo que no tiene @ se descarta. */
        fun parseList(text: String): List<Address> {
            val out = ArrayList<Address>()
            val phrase = StringBuilder()
            var comment = ""
            var angle: String? = null
            fun finish() {
                val words = phrase.toString().trim()
                val email = (angle ?: words).filterNot { it.isWhitespace() }
                val name = if (angle != null) words.ifEmpty { comment } else comment
                val at = email.lastIndexOf('@')
                if (at > 0 && at < email.length - 1) {
                    out += Address(MimeCodec.decodeHeader(name).replace(Regex("""\s+"""), " ").trim().takeIf { it != email }.orEmpty(), email)
                }
                phrase.clear()
                comment = ""
                angle = null
            }
            var i = 0
            while (i < text.length) {
                when (val c = text[i]) {
                    '"' -> {
                        i++
                        while (i < text.length && text[i] != '"') {
                            if (text[i] == '\\' && i + 1 < text.length) i++
                            phrase.append(text[i++])
                        }
                    }
                    '(' -> {
                        val start = i + 1
                        var depth = 1
                        while (++i < text.length && depth > 0) {
                            if (text[i] == '\\') i++ else if (text[i] == '(') depth++ else if (text[i] == ')') depth--
                        }
                        comment = text.substring(start, (i - 1).coerceIn(start, text.length))
                        i--
                    }
                    '<' -> {
                        val end = text.indexOf('>', i).let { if (it < 0) text.length else it }
                        // «<@ruta:usuario@dominio>» es una forma vieja: interesa lo último.
                        angle = text.substring(i + 1, end).let { if (it.startsWith("@")) it.substringAfter(':') else it }
                        i = end
                    }
                    ',', ';' -> finish()
                    // Nombre de un grupo: «Equipo: a@x, b@x;».
                    ':' -> phrase.clear()
                    else -> phrase.append(c)
                }
                i++
            }
            finish()
            return out
        }
    }
}
