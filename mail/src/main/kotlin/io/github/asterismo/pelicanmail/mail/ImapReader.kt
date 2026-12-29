/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** Un valor de una respuesta IMAP. */
sealed interface ImapValue {
    data class Atom(val text: String) : ImapValue
    class Text(val bytes: ByteArray) : ImapValue
    data class Group(val items: List<ImapValue>) : ImapValue

    /** El texto de un átomo o una cadena; null si es NIL o una lista. */
    fun string(): String? = when (this) {
        is Atom -> text.takeUnless { it.equals("NIL", ignoreCase = true) }
        is Text -> String(bytes, Charsets.UTF_8)
        is Group -> null
    }

    fun list(): List<ImapValue> = (this as? Group)?.items.orEmpty()
}

/** Una respuesta: «* 3 EXISTS», «a1 OK [código] texto» o «+ texto». */
class ImapResponse(
    val tag: String,
    val values: List<ImapValue>,
    /** OK, NO, BAD, BYE o PREAUTH; null en las de datos. */
    val status: String? = null,
    /** El código entre corchetes, sin ellos. */
    val code: String? = null,
    val text: String = "",
) {
    fun word(i: Int): String? = (values.getOrNull(i) as? ImapValue.Atom)?.text?.uppercase()
}

/** Lee respuestas IMAP (RFC 3501 y 9051), literales incluidos. */
class ImapReader(private val input: InputStream, private val maxLiteral: Int = 256 * 1024 * 1024) {
    private var peeked = NONE

    /** Hay algo ya leído del servidor que nadie consumió. */
    fun hasPending(): Boolean = peeked != NONE || input.available() > 0

    fun read(): ImapResponse {
        val tag = word()
        if (tag == "+") return ImapResponse(tag, emptyList(), text = line().trim())
        skipSpaces()
        if (peek() != '('.code && peek() != '"'.code) {
            val first = atom()
            val status = first.uppercase()
            if (status in STATUSES) {
                val rest = line().trim()
                val end = if (rest.startsWith("[")) rest.indexOf(']') else -1
                return if (end > 0) {
                    ImapResponse(tag, emptyList(), status, rest.substring(1, end), rest.substring(end + 1).trim())
                } else {
                    ImapResponse(tag, emptyList(), status, null, rest)
                }
            }
            return ImapResponse(tag, listOf(ImapValue.Atom(first)) + values(top = true, depth = 0))
        }
        return ImapResponse(tag, values(top = true, depth = 0))
    }

    private fun values(top: Boolean, depth: Int): List<ImapValue> {
        if (depth > 100) throw IOException("IMAP response nested too deep")
        val out = ArrayList<ImapValue>()
        while (true) {
            when (val c = peek()) {
                ' '.code -> next()
                '\r'.code, '\n'.code -> {
                    if (!top) throw IOException("Unbalanced IMAP list")
                    line()
                    return out
                }
                '('.code -> {
                    next()
                    out += ImapValue.Group(values(top = false, depth = depth + 1))
                }
                ')'.code -> {
                    next()
                    if (top) throw IOException("Unbalanced IMAP list")
                    return out
                }
                '"'.code -> out += ImapValue.Text(quoted())
                '{'.code -> out += ImapValue.Text(literal())
                else -> {
                    if (c < 0) throw EOFException("Connection closed by the server")
                    out += ImapValue.Atom(atom())
                }
            }
        }
    }

    /** Hasta el espacio o el paréntesis; lo que va entre corchetes entra entero («BODY[HEADER.FIELDS (…)]»). */
    private fun atom(): String {
        val out = StringBuilder()
        var brackets = 0
        while (true) {
            val c = peek()
            if (c < 0) throw EOFException("Connection closed by the server")
            if (c == '\r'.code || c == '\n'.code) break
            if (brackets == 0 && (c == ' '.code || c == '('.code || c == ')'.code)) break
            if (c == '['.code) brackets++
            if (c == ']'.code && brackets > 0) brackets--
            append(out, next())
        }
        return out.toString()
    }

    private fun quoted(): ByteArray {
        next()
        val out = ByteArrayOutputStream()
        while (true) {
            var c = next()
            if (c == '"'.code) return out.toByteArray()
            if (c == '\\'.code) c = next()
            if (c == '\n'.code || out.size() > MAX_LINE) throw IOException("Unterminated IMAP string")
            out.write(c)
        }
    }

    private fun literal(): ByteArray {
        next()
        val spec = StringBuilder()
        while (peek() != '}'.code) append(spec, next())
        next()
        line()
        val size = spec.toString().trimEnd('+').toIntOrNull()
        if (size == null || size < 0 || size > maxLiteral) throw IOException("Bad IMAP literal size: $spec")
        // De a tramos: el tamaño lo dice el servidor, así que no se reserva todo de entrada.
        val out = ByteArrayOutputStream(minOf(size, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        while (out.size() < size) {
            val n = input.read(buf, 0, minOf(buf.size, size - out.size()))
            if (n < 0) throw EOFException("Connection closed by the server")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun word(): String {
        val out = StringBuilder()
        while (peek() != ' '.code && peek() != '\r'.code && peek() != '\n'.code) append(out, next())
        return out.toString()
    }

    private fun skipSpaces() {
        while (peek() == ' '.code) next()
    }

    private fun line(): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val c = next()
            if (c == '\n'.code) return String(out.toByteArray(), Charsets.UTF_8).trimEnd('\r')
            if (out.size() > MAX_LINE) throw IOException("IMAP line too long")
            out.write(c)
        }
    }

    private fun append(out: StringBuilder, c: Int) {
        if (out.length > MAX_LINE) throw IOException("IMAP line too long")
        out.append(c.toChar())
    }

    private fun peek(): Int {
        if (peeked == NONE) peeked = input.read()
        return peeked
    }

    private fun next(): Int {
        val c = peek()
        if (c < 0) throw EOFException("Connection closed by the server")
        peeked = NONE
        return c
    }

    private companion object {
        const val NONE = -2
        const val MAX_LINE = 1024 * 1024
        val STATUSES = setOf("OK", "NO", "BAD", "BYE", "PREAUTH")
    }
}
