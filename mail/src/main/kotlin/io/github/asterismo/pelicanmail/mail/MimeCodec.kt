/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Base64

/** Codificaciones de MIME: textos de encabezados, base64 y quoted-printable. Leer nunca falla. */
object MimeCodec {
    /** El juego de caracteres pedido, con los nombres mal puestos más comunes; null si no existe. */
    fun charset(name: String?): Charset? {
        val n = name?.trim()?.trim('"', '\'')?.lowercase().orEmpty()
        return when (n) {
            "" -> null
            "us-ascii", "ascii", "iso-8859-1", "latin1", "iso8859-1" -> charset("windows-1252")
            "utf8" -> Charsets.UTF_8
            else -> runCatching { Charset.forName(n) }.getOrNull()
        }
    }

    /** Con el juego declarado; si falta o no existe, UTF-8 cuando es válido y si no Windows-1252. */
    fun text(bytes: ByteArray, declared: String?): String {
        val cs = charset(declared)
        // Muchos programas declaran ASCII o Latin-1 y mandan UTF-8.
        if (cs == null || cs.name().equals("windows-1252", ignoreCase = true)) {
            utf8(bytes)?.let { return it }
        }
        return String(bytes, cs ?: Charset.forName("windows-1252"))
    }

    private fun utf8(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    fun decodeBase64(data: ByteArray): ByteArray {
        val clean = ByteArrayOutputStream(data.size)
        for (b in data) {
            val c = b.toInt().toChar()
            if (c == '=') break
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/') clean.write(b.toInt())
        }
        var bytes = clean.toByteArray()
        if (bytes.size % 4 == 1) bytes = bytes.copyOf(bytes.size - 1)
        return Base64.getDecoder().decode(bytes)
    }

    fun decodeQuotedPrintable(data: ByteArray, header: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        var i = 0
        while (i < data.size) {
            val c = data[i].toInt()
            if (header && c == '_'.code) {
                out.write(' '.code)
                i++
            } else if (c != '='.code) {
                out.write(c)
                i++
            } else {
                val hi = data.getOrNull(i + 1)?.let { Character.digit(it.toInt(), 16) } ?: -1
                val lo = data.getOrNull(i + 2)?.let { Character.digit(it.toInt(), 16) } ?: -1
                if (hi >= 0 && lo >= 0) {
                    out.write(hi * 16 + lo)
                    i += 3
                    continue
                }
                // Corte de línea suave, con espacios de más o sin ellos.
                var j = i + 1
                while (j < data.size && (data[j].toInt() == ' '.code || data[j].toInt() == '\t'.code || data[j].toInt() == '\r'.code)) j++
                if (j >= data.size || data[j].toInt() == '\n'.code) {
                    i = j + 1
                } else {
                    out.write(c)
                    i++
                }
            }
        }
        return out.toByteArray()
    }

    fun encodeBase64(data: ByteArray): String =
        Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(data).let { if (it.isEmpty()) it else it + "\r\n" }

    /** [text] con cualquier fin de línea; sale en ASCII, con CRLF y líneas de 76 como mucho. */
    fun encodeQuotedPrintable(text: String): String {
        val out = StringBuilder()
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        lines.forEachIndexed { n, line ->
            var width = 0
            val bytes = line.toByteArray()
            bytes.forEachIndexed { i, b ->
                val c = b.toInt() and 0xff
                val last = i == bytes.size - 1
                val plain = (c in 33..126 && c != '='.code) || ((c == ' '.code || c == '\t'.code) && !last)
                // «From » y un punto solo al principio de la línea se dañan en el camino.
                val risky = i == 0 && (c == '.'.code || line.startsWith("From "))
                val piece = if (plain && !risky) c.toChar().toString() else "=%02X".format(c)
                if (width + piece.length > 75) {
                    out.append("=\r\n")
                    width = 0
                }
                out.append(piece)
                width += piece.length
            }
            if (n < lines.size - 1) out.append("\r\n")
        }
        return out.toString()
    }

    private val WORD = Regex("""=\?([^?\s]+)\?([bBqQ])\?([^?]*)\?=""")

    /** RFC 2047. Junta los bytes de palabras seguidas: hay quien parte una letra entre dos. */
    fun decodeHeader(value: String): String {
        val out = StringBuilder()
        val pending = ByteArrayOutputStream()
        var charset: String? = null
        var end = 0
        fun flush() {
            if (pending.size() > 0) out.append(text(pending.toByteArray(), charset))
            pending.reset()
        }
        for (m in WORD.findAll(value)) {
            val between = value.substring(end, m.range.first)
            val name = m.groupValues[1].substringBefore('*').lowercase()
            val adjacent = end > 0 && between.isBlank()
            if (!adjacent || name != charset) flush()
            if (!adjacent) out.append(between)
            charset = name
            val raw = m.groupValues[3].toByteArray(Charsets.ISO_8859_1)
            pending.write(if (m.groupValues[2].equals("b", ignoreCase = true)) decodeBase64(raw) else decodeQuotedPrintable(raw, header = true))
            end = m.range.last + 1
        }
        flush()
        return out.append(value, end, value.length).toString()
    }

    /** Texto libre de un encabezado (asunto, nombre): igual si es ASCII, palabras de RFC 2047 si no. */
    fun encodeHeader(value: String): String {
        val clean = value.replace(Regex("""[\r\n\t\u0000]+"""), " ")
        if (clean.all { it in ' '..'~' } && "=?" !in clean) return clean
        val out = ArrayList<String>()
        var chunk = StringBuilder()
        var size = 0
        var i = 0
        while (i < clean.length) {
            val cp = clean.codePointAt(i)
            val s = String(Character.toChars(cp))
            val n = s.toByteArray().size
            if (size + n > 39) {
                out += chunk.toString()
                chunk = StringBuilder()
                size = 0
            }
            chunk.append(s)
            size += n
            i += s.length
        }
        out += chunk.toString()
        return out.joinToString(" ") { "=?UTF-8?B?" + Base64.getEncoder().encodeToString(it.toByteArray()) + "?=" }
    }
}
