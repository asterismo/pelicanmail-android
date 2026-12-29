/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

/** Los encabezados de una parte, en orden, sin decodificar. */
class Headers(val list: List<Pair<String, String>>) {
    operator fun get(name: String): String? = list.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    fun text(name: String): String = get(name)?.let { MimeCodec.decodeHeader(it) }?.trim().orEmpty()

    fun addresses(name: String): List<Address> =
        list.filter { it.first.equals(name, ignoreCase = true) }.flatMap { Address.parseList(it.second) }

    /** Los identificadores «<…>» de Message-ID, In-Reply-To o References. */
    fun ids(name: String): List<String> = Regex("""<[^<>\s]+>""").findAll(get(name).orEmpty()).map { it.value }.toList()

    /** En milisegundos; null si falta o no se entiende. */
    val date: Long? get() = get("Date")?.let { MimeDate.parse(it) }
}

/** Un valor con parámetros: «text/plain; charset=utf-8». Entiende RFC 2231. */
class Parametrized(val value: String, val params: Map<String, String>) {
    companion object {
        fun parse(text: String): Parametrized {
            val pieces = split(text)
            val raw = LinkedHashMap<String, String>()
            for (p in pieces.drop(1)) {
                val eq = p.indexOf('=')
                if (eq > 0) raw.putIfAbsent(p.substring(0, eq).trim().lowercase(), p.substring(eq + 1).trim())
            }
            val out = LinkedHashMap<String, String>()
            for (base in raw.keys.map { it.substringBefore('*') }.distinct()) {
                val parts = if ("$base*" in raw) listOf("$base*") else
                    generateSequence(0) { it + 1 }
                        .map { n -> listOf("$base*$n*", "$base*$n").firstOrNull { it in raw } }
                        .takeWhile { it != null }.map { it!! }.toList()
                out[base] = if (parts.isEmpty()) MimeCodec.decodeHeader(raw[base] ?: continue) else extended(parts, raw)
            }
            return Parametrized(pieces.firstOrNull()?.trim()?.lowercase().orEmpty(), out)
        }

        private fun extended(keys: List<String>, raw: Map<String, String>): String {
            var charset: String? = null
            val bytes = java.io.ByteArrayOutputStream()
            keys.forEachIndexed { i, k ->
                var v = raw.getValue(k)
                if (!k.endsWith("*")) {
                    bytes.write(v.toByteArray())
                    return@forEachIndexed
                }
                if (i == 0 && v.count { it == '\'' } >= 2) {
                    charset = v.substringBefore('\'')
                    v = v.substringAfter('\'').substringAfter('\'')
                }
                bytes.write(MimeCodec.decodeQuotedPrintable(v.replace("=", "=3D").replace('%', '=').toByteArray()))
            }
            return MimeCodec.text(bytes.toByteArray(), charset)
        }

        /** Corta en los «;» que no estén entre comillas, y saca las comillas. */
        private fun split(text: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var quoted = false
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '\\' && quoted && i + 1 < text.length -> cur.append(text[++i])
                    c == '"' -> quoted = !quoted
                    c == ';' && !quoted -> {
                        out += cur.toString()
                        cur.clear()
                    }
                    else -> cur.append(c)
                }
                i++
            }
            out += cur.toString()
            return out
        }
    }
}

/** Una parte de un mensaje. El contenido se decodifica recién cuando se pide. */
class MimePart(
    val headers: Headers,
    /** La parte entera, con encabezados: es lo que cubre una firma PGP/MIME. */
    val raw: ByteArray,
    private val bodyStart: Int,
    val parts: List<MimePart>,
) {
    private val contentType = Parametrized.parse(headers["Content-Type"] ?: "text/plain")
    private val disposition = Parametrized.parse(headers["Content-Disposition"].orEmpty())

    val type: String = contentType.value.takeIf { it.count { c -> c == '/' } == 1 } ?: "text/plain"
    val params: Map<String, String> get() = contentType.params
    val isMultipart: Boolean get() = type.startsWith("multipart/")

    /** Sin carpetas ni caracteres de control: sirve como nombre de archivo. */
    val fileName: String? = (disposition.params["filename"] ?: contentType.params["name"])
        ?.substringAfterLast('/')?.substringAfterLast('\\')
        ?.filterNot { it.isISOControl() || it in "\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069" }
        ?.trim()?.trimStart('.')?.take(200)?.takeIf { it.isNotEmpty() }

    val contentId: String? = headers["Content-ID"]?.trim()?.trim('<', '>')

    val isAttachment: Boolean
        get() = !isMultipart && (disposition.value == "attachment" ||
            (fileName != null && disposition.value != "inline") ||
            (!type.startsWith("text/") && contentId == null))

    val rawBody: ByteArray get() = raw.copyOfRange(bodyStart, raw.size)

    fun bytes(): ByteArray = when (headers["Content-Transfer-Encoding"]?.trim()?.lowercase()) {
        "base64" -> MimeCodec.decodeBase64(rawBody)
        "quoted-printable" -> MimeCodec.decodeQuotedPrintable(rawBody)
        else -> rawBody
    }

    fun text(): String = MimeCodec.text(bytes(), params["charset"]).replace("\r\n", "\n").replace('\r', '\n')

    fun walk(): Sequence<MimePart> = sequence {
        yield(this@MimePart)
        for (p in parts) yieldAll(p.walk())
    }

    /** El cuerpo en texto plano, si trae. */
    fun plainText(): String? = bodies("text/plain")

    /** El cuerpo en HTML, si trae. */
    fun html(): String? = bodies("text/html")

    private fun bodies(wanted: String): String? =
        walk().filter { it.type == wanted && !it.isAttachment }.map { it.text() }.toList()
            .takeIf { it.isNotEmpty() }?.joinToString("\n")

    /** Lo que se muestra como adjunto; las firmas PGP no. */
    fun attachments(): List<MimePart> {
        val loose = walk().filter { !it.isAttachment && !it.isMultipart && !it.type.startsWith("text/") }.toList()
        val html = if (loose.isEmpty()) "" else html().orEmpty()
        // Una imagen incrustada que el HTML no usa no se vería en ningún lado: va como adjunto.
        val unseen = loose.filter { "cid:${it.contentId}" !in html }.toSet()
        return walk().filter {
            (it.isAttachment || it in unseen) && it.type != "application/pgp-signature" && it.type != "application/pgp-encrypted"
        }.toList()
    }

    /** Este contenido, sacado de adentro de [outer], con los encabezados de aquel. */
    fun within(outer: MimePart): MimePart {
        fun content(h: Pair<String, String>) = h.first.startsWith("Content-", ignoreCase = true)
        // Algunos programas cifran el asunto verdadero y afuera ponen uno cualquiera.
        val subject = headers.list.filter { it.first.equals("Subject", ignoreCase = true) }.take(1)
        val kept = outer.headers.list.filterNot { content(it) || (subject.isNotEmpty() && it.first.equals("Subject", ignoreCase = true)) }
        return MimePart(Headers(kept + subject + headers.list.filter { content(it) }), raw, bodyStart, parts)
    }

    /** La imagen que el HTML pide como «cid:…». */
    fun inline(cid: String): MimePart? = walk().firstOrNull { it.contentId == cid }

    companion object {
        private const val MAX_DEPTH = 30
        private const val MAX_PARTS = 2000

        fun parse(message: ByteArray): MimePart = parse(message, 0, intArrayOf(0))

        private fun parse(data: ByteArray, depth: Int, count: IntArray): MimePart {
            count[0]++
            val (headers, body) = parseHeaders(data)
            val ct = Parametrized.parse(headers["Content-Type"].orEmpty())
            val boundary = ct.params["boundary"]
            val parts = if (ct.value.startsWith("multipart/") && !boundary.isNullOrEmpty() && depth < MAX_DEPTH) {
                split(data, body, boundary).takeWhile { count[0] < MAX_PARTS }.map { parse(it, depth + 1, count) }
            } else {
                emptyList()
            }
            return MimePart(headers, data, body, parts)
        }

        /** Los encabezados y dónde empieza el cuerpo. */
        fun parseHeaders(data: ByteArray): Pair<Headers, Int> {
            val list = ArrayList<Pair<String, String>>()
            var pos = 0
            while (pos < data.size) {
                val end = lineEnd(data, pos)
                val line = MimeCodec.text(data.copyOfRange(pos, trimmed(data, pos, end)), null)
                pos = end
                if (line.isEmpty()) return Headers(list) to pos
                if (line[0] == ' ' || line[0] == '\t') {
                    list.removeLastOrNull()?.let { (k, v) -> list.add(k to (v + " " + line.trim()).trim()) }
                } else {
                    val colon = line.indexOf(':')
                    if (colon > 0) list.add(line.substring(0, colon).trim() to line.substring(colon + 1).trim())
                }
            }
            return Headers(list) to data.size
        }

        private fun lineEnd(data: ByteArray, from: Int): Int {
            var i = from
            while (i < data.size) if (data[i++].toInt() == '\n'.code) return i
            return data.size
        }

        /** El fin de la línea sin el CRLF. */
        private fun trimmed(data: ByteArray, start: Int, end: Int): Int {
            var e = end
            if (e > start && data[e - 1].toInt() == '\n'.code) e--
            if (e > start && data[e - 1].toInt() == '\r'.code) e--
            return e
        }

        private fun split(data: ByteArray, from: Int, boundary: String): List<ByteArray> {
            val mark = "--$boundary".toByteArray()
            val out = ArrayList<ByteArray>()
            var start = -1
            var pos = from
            while (pos < data.size) {
                val end = lineEnd(data, pos)
                if (startsWith(data, pos, mark)) {
                    val rest = String(data, pos + mark.size, trimmed(data, pos, end) - pos - mark.size, Charsets.ISO_8859_1).trimEnd()
                    if (rest.isEmpty() || rest == "--") {
                        // El CRLF anterior a la marca es de la marca, no del contenido.
                        if (start >= 0) out += data.copyOfRange(start, trimmed(data, start, pos).coerceAtLeast(start))
                        if (rest == "--") return out
                        start = end
                    }
                }
                pos = end
            }
            if (start in 0 until data.size) out += data.copyOfRange(start, data.size)
            return out
        }

        private fun startsWith(data: ByteArray, at: Int, what: ByteArray): Boolean {
            if (at + what.size > data.size) return false
            for (i in what.indices) if (data[at + i] != what[i]) return false
            return true
        }
    }
}

/** Fechas de RFC 5322, con las rarezas que aparecen en correos viejos. */
object MimeDate {
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val ZONES = mapOf("EST" to -5, "EDT" to -4, "CST" to -6, "CDT" to -5, "MST" to -7, "MDT" to -6, "PST" to -8, "PDT" to -7)
    private val PATTERN = Regex("""(\d{1,2})[\s-]+([A-Za-z]{3})[a-z]*[\s-]+(\d{2,4})\s+(\d{1,2}):(\d{2})(?::(\d{2}))?\s*([+-]\d{4}|[A-Za-z]+)?""")

    fun parse(text: String): Long? {
        val m = PATTERN.find(text.replace(Regex("""\([^)]*\)"""), " ")) ?: return null
        val g = m.groupValues
        val month = MONTHS.indexOf(g[2].lowercase()) + 1
        val year = g[3].toInt().let { if (it >= 100) it else if (it < 50) it + 2000 else it + 1900 }
        val zone = g[7]
        val minutes = if (zone.startsWith("+") || zone.startsWith("-")) {
            (zone.substring(1, 3).toInt() * 60 + zone.substring(3).toInt()) * if (zone[0] == '-') -1 else 1
        } else {
            (ZONES[zone.uppercase()] ?: 0) * 60
        }
        return runCatching {
            OffsetDateTime.of(
                year, month, g[1].toInt(), g[4].toInt(), g[5].toInt(), (g[6].toIntOrNull() ?: 0).coerceAtMost(59), 0,
                ZoneOffset.ofTotalSeconds(minutes * 60),
            ).toInstant().toEpochMilli()
        }.getOrNull()
    }

    fun format(d: OffsetDateTime): String {
        val offset = d.offset.totalSeconds / 60
        return String.format(
            Locale.ROOT, "%s, %d %s %04d %02d:%02d:%02d %s%02d%02d",
            DAYS[d.dayOfWeek.value - 1], d.dayOfMonth, MONTHS[d.monthValue - 1].replaceFirstChar { it.uppercase() }, d.year,
            d.hour, d.minute, d.second, if (offset < 0) "-" else "+", Math.abs(offset) / 60, Math.abs(offset) % 60,
        )
    }
}
