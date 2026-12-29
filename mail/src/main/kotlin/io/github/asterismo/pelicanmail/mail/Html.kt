/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

/** El HTML de los mensajes: pasarlo a texto, o prepararlo para mostrarlo sin que salga a la red. */
object Html {
    private val ENTITY = Regex("""&(#\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,30});?""")
    private val HREF = Regex("""\bhref\s*+=\s*+("[^"]*+"|'[^']*+'|[^\s>]++)""", RegexOption.IGNORE_CASE)
    private val WEB = Regex("^(https?|mailto|news|nntps?):", RegexOption.IGNORE_CASE)

    /** Lo que se saca con su contenido. */
    private val HIDDEN = setOf("script", "style", "title", "template", "noscript")
    private val PARAGRAPH = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "table", "blockquote", "pre")
    private val LINE = setOf("br", "div", "tr", "section", "article", "header", "footer", "dt", "dd")

    private const val MAX_QUOTED = 2000

    /**
     * El texto de un HTML. Va de corrido, sin volver atrás, para que un mensaje hecho a propósito
     * no pueda trabar el teléfono.
     */
    fun toText(html: String): String {
        val out = TextOut()
        var pos = 0
        var pre = 0
        var href: String? = null
        var linkStart = 0
        while (pos < html.length) {
            val lt = html.indexOf('<', pos).let { if (it < 0) html.length else it }
            if (lt > pos) out.text(entities(html.substring(pos, lt)), pre > 0)
            if (lt >= html.length) break
            pos = lt
            if (html.startsWith("<!--", lt)) {
                val end = html.indexOf("-->", lt + 4)
                if (end < 0) break
                pos = end + 3
                continue
            }
            val next = html.getOrElse(lt + 1) { ' ' }
            val end = if (next.isLetter() || next in "/!?") tagEnd(html, lt) else -1
            if (end < 0) {
                // Un «<» suelto. Si no queda ningún «>», tampoco hay más etiquetas.
                val stop = if (next.isLetter() || next in "/!?") html.length else lt + 1
                out.text(entities(html.substring(lt, stop)), pre > 0)
                pos = stop
                continue
            }
            val closing = next == '/'
            val from = lt + if (closing) 2 else 1
            var to = from
            while (to < end && html[to].isLetterOrDigit()) to++
            val name = html.substring(from, to).lowercase()
            pos = end + 1
            when {
                name in HIDDEN && !closing -> {
                    val close = html.indexOf("</$name", pos, ignoreCase = true)
                    pos = if (close < 0) html.length else html.indexOf('>', close).let { if (it < 0) html.length else it + 1 }
                }
                name == "a" -> {
                    href?.let { out.link(it, linkStart) }
                    href = null
                    if (!closing) {
                        href = HREF.find(html.substring(to, end))?.groupValues?.get(1)?.trim('"', '\'')?.let { entities(it).trim() }
                        linkStart = out.length
                    }
                }
                name == "li" -> if (!closing) {
                    out.breakLine(1)
                    out.text("• ", false)
                }
                name == "hr" -> {
                    out.breakLine(1)
                    out.text("————————", false)
                    out.breakLine(1)
                }
                name in PARAGRAPH -> {
                    if (name == "pre") pre = (pre + if (closing) -1 else 1).coerceAtLeast(0)
                    out.breakLine(2)
                }
                name == "br" -> out.newLine()
                name in LINE -> out.breakLine(1)
                name == "td" || name == "th" -> if (closing) out.text(" ", false)
            }
        }
        return out.toString()
    }

    /** El «>» que cierra la etiqueta, sin contar los que están entre comillas; -1 si no hay. */
    private fun tagEnd(s: String, from: Int): Int {
        val first = s.indexOf('>', from)
        if (first < 0) return -1
        var quote = ' '
        var i = from
        while (i < s.length && i < first + MAX_QUOTED) {
            val c = s[i]
            when {
                quote != ' ' -> if (c == quote) quote = ' '
                c == '>' -> return i
                (c == '"' || c == '\'') && s[i - 1] == '=' -> quote = c
            }
            // Lo que hay hasta el primer «>» puede ser largo (una imagen data:), pero se recorre una sola vez.
            i++
        }
        return first
    }

    /** Junta espacios y renglones vacíos a medida que escribe. */
    private class TextOut {
        private val sb = StringBuilder()
        private var space = false
        val length: Int get() = sb.length

        fun text(t: String, pre: Boolean) {
            for (c in t) when {
                pre && c == '\n' -> sb.append('\n')
                pre && c != '\r' -> sb.append(c)
                c.isWhitespace() || c == '\u00a0' -> space = true
                else -> {
                    if (space && sb.isNotEmpty() && sb.last() != '\n') sb.append(' ')
                    space = false
                    sb.append(c)
                }
            }
        }

        fun newLine() {
            space = false
            if (sb.isNotEmpty() && !sb.endsWith("\n\n")) sb.append('\n')
        }

        /** Asegura al menos [n] saltos. */
        fun breakLine(n: Int) {
            space = false
            if (sb.isEmpty()) return
            while (!sb.endsWith("\n".repeat(n))) sb.append('\n')
        }

        /** Agrega la dirección de un enlace, si no es lo mismo que ya dice. */
        fun link(href: String, start: Int) {
            if (!WEB.containsMatchIn(href)) return
            val label = sb.substring(start.coerceAtMost(sb.length)).trim()
            val bare = href.substringAfter("://").removePrefix("mailto:").removePrefix("news:").trimEnd('/')
            if (label.isEmpty() || label.trimEnd('/').endsWith(bare, ignoreCase = true)) return
            sb.append(" <").append(href.replace("<", "%3C").replace(">", "%3E")).append('>')
            space = true
        }

        override fun toString() = sb.toString().trimEnd().trim('\n')
    }

    /**
     * Un documento que no puede pedir nada afuera: la política se aplica aunque el mensaje traiga
     * la suya, porque se cumplen todas. Las imágenes incrustadas (cid:) y data: sí se ven.
     */
    fun forView(html: String): String =
        """<!DOCTYPE html><html><head><meta http-equiv="Content-Security-Policy" content="$POLICY">""" +
            """<meta http-equiv="x-dns-prefetch-control" content="off"><meta name="referrer" content="no-referrer">""" +
            """<meta name="viewport" content="width=device-width, initial-scale=1">""" +
            """<style>body{margin:12px;font-family:sans-serif;overflow-wrap:break-word}img{max-width:100%;height:auto}</style></head>""" +
            html

    const val POLICY = "default-src 'none'; img-src cid: data:; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'"

    private val REMOTE = Regex(
        """(?:\b(?:src|background|poster|srcset)\s*+=\s*+["']?+\s*+|url\(\s*+["']?+\s*+)(?:https?:)?//""", RegexOption.IGNORE_CASE,
    )

    /** Cuántas cosas de afuera pide: imágenes, fondos y demás. */
    fun remoteContent(html: String): Int = REMOTE.findAll(html).count()

    /** Con las imágenes incrustadas adentro, para abrirlo en el navegador. */
    fun standalone(message: MimePart): String =
        Regex("""cid:([^"'\s)>]+)""").replace(message.html().orEmpty()) { m ->
            val part = message.inline(m.groupValues[1]) ?: message.inline(percent(m.groupValues[1]))
            if (part == null || !part.type.startsWith("image/")) m.value
            else "data:${part.type};base64," + java.util.Base64.getEncoder().encodeToString(part.bytes())
        }

    fun percent(s: String): String = runCatching { java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    fun entities(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        val code = when {
            e.startsWith("#x") || e.startsWith("#X") -> e.drop(2).toInt(16)
            e.startsWith("#") -> e.drop(1).toInt()
            else -> NAMED[e] ?: 0
        }
        if (code == 0 || !Character.isValidCodePoint(code) || code in 0xD800..0xDFFF) m.value else String(Character.toChars(code))
    }

    private val NAMED: Map<String, Int> = buildMap {
        (
            "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot " +
                "cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml " +
                "Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig " +
                "agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute " +
                "ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"
            ).split(' ').forEachIndexed { i, n -> put(n, 160 + i) }
        putAll(
            mapOf(
                "amp" to 38, "lt" to 60, "gt" to 62, "quot" to 34, "apos" to 39, "euro" to 0x20AC, "hellip" to 0x2026, "bull" to 0x2022,
                "ndash" to 0x2013, "mdash" to 0x2014, "lsquo" to 0x2018, "rsquo" to 0x2019, "sbquo" to 0x201A, "ldquo" to 0x201C,
                "rdquo" to 0x201D, "bdquo" to 0x201E, "lsaquo" to 0x2039, "rsaquo" to 0x203A, "trade" to 0x2122, "larr" to 0x2190,
                "uarr" to 0x2191, "rarr" to 0x2192, "darr" to 0x2193, "OElig" to 0x152, "oelig" to 0x153, "Scaron" to 0x160,
                "scaron" to 0x161, "Yuml" to 0x178, "minus" to 0x2212, "ne" to 0x2260, "le" to 0x2264, "ge" to 0x2265, "infin" to 0x221E,
                "ensp" to 0x2002, "emsp" to 0x2003, "thinsp" to 0x2009, "zwnj" to 0x200C, "zwj" to 0x200D, "check" to 0x2713,
                "hearts" to 0x2665, "dagger" to 0x2020, "permil" to 0x2030, "circ" to 0x2C6, "tilde" to 0x2DC,
            ),
        )
    }
}
