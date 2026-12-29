/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.ByteArrayOutputStream

/** Nombres de carpetas en IMAP: UTF-7 modificado (RFC 3501, 5.1.3). */
object ImapUtf7 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+,"

    fun encode(name: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < name.length) {
            val c = name[i]
            if (c in ' '..'~') {
                out.append(if (c == '&') "&-" else c)
                i++
                continue
            }
            val start = i
            while (i < name.length && name[i] !in ' '..'~') i++
            out.append('&')
            var bits = 0
            var n = 0
            for (b in name.substring(start, i).toByteArray(Charsets.UTF_16BE)) {
                bits = (bits shl 8) or (b.toInt() and 0xff)
                n += 8
                while (n >= 6) {
                    n -= 6
                    out.append(ALPHABET[(bits shr n) and 0x3f])
                }
                bits = bits and ((1 shl n) - 1)
            }
            if (n > 0) out.append(ALPHABET[(bits shl (6 - n)) and 0x3f])
            out.append('-')
        }
        return out.toString()
    }

    /** Si el servidor mandó algo mal codificado, ese tramo se muestra tal cual. */
    fun decode(raw: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val end = if (raw[i] == '&') raw.indexOf('-', i) else -1
            if (end < 0) {
                out.append(raw[i++])
                continue
            }
            val code = raw.substring(i + 1, end)
            out.append(if (code.isEmpty()) "&" else decodeRun(code) ?: raw.substring(i, end + 1))
            i = end + 1
        }
        return out.toString()
    }

    private fun decodeRun(code: String): String? {
        val bytes = ByteArrayOutputStream()
        var bits = 0
        var n = 0
        for (c in code) {
            val v = ALPHABET.indexOf(c)
            if (v < 0) return null
            bits = (bits shl 6) or v
            n += 6
            if (n >= 8) {
                n -= 8
                bytes.write((bits shr n) and 0xff)
                bits = bits and ((1 shl n) - 1)
            }
        }
        return if (bytes.size() == 0 || bytes.size() % 2 != 0) null else String(bytes.toByteArray(), Charsets.UTF_16BE)
    }
}
