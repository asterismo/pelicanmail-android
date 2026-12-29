/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

/** Lo que tiene la pantalla de redacción al abrirse. */
data class Composition(
    val to: String = "",
    val cc: String = "",
    val bcc: String = "",
    val subject: String = "",
    val text: String = "",
    val files: List<OutgoingFile> = emptyList(),
    val inReplyTo: String? = null,
    val references: List<String> = emptyList(),
    val draftId: String? = null,
    val sign: Boolean = false,
    val encrypt: Boolean = false,
) {
    /** Las palabras que van en el texto, en el idioma de quien escribe. */
    class Words(
        /** «El …, … escribió:», ya armado. */
        val wrote: String,
        val forwarded: String,
        /** Los encabezados del reenviado: «De: Ana <…>», etc. */
        val headers: List<String>,
    )

    companion object {
        fun signature(s: String): String = if (s.isBlank()) "" else "\n-- \n$s\n"

        fun blank(to: String, signature: String) = Composition(to = to, text = "\n" + signature(signature))

        fun reply(m: MimePart, body: String, all: Boolean, own: Set<String>, signature: String, words: Words): Composition {
            val h = m.headers
            val seen = own.toMutableSet()
            fun without(list: List<Address>) = list.filter { it.email.isNotEmpty() && seen.add(it.email.lowercase()) }.joinToString(", ")
            // Si el mensaje era propio, se responde a quienes se les escribió.
            val to = without(h.addresses("Reply-To").ifEmpty { h.addresses("From") }).ifEmpty { without(h.addresses("To")) }
                // Un mensaje de uno para uno mismo.
                .ifEmpty { h.addresses("From").joinToString(", ") }
            val id = h.ids("Message-ID").firstOrNull()
            return Composition(
                to = to,
                cc = if (all) without(h.addresses("To") + h.addresses("Cc")) else "",
                subject = prefixed("Re:", h.text("Subject")),
                text = "\n" + signature(signature) + "\n" + words.wrote + "\n" + quote(body),
                inReplyTo = id,
                references = if (id == null) emptyList() else h.ids("References").ifEmpty { h.ids("In-Reply-To") } + id,
            )
        }

        fun forward(m: MimePart, body: String, signature: String, words: Words) = Composition(
            subject = prefixed("Fwd:", m.headers.text("Subject")),
            text = "\n" + signature(signature) + "\n-------- ${words.forwarded} --------\n" + words.headers.joinToString("\n") + "\n\n" + body,
            files = files(m),
        )

        /** Un borrador guardado, para seguirlo. */
        fun draft(m: MimePart, body: String): Composition {
            val h = m.headers
            fun list(name: String) = h.addresses(name).joinToString(", ")
            return Composition(
                to = list("To"), cc = list("Cc"), bcc = list("Bcc"), subject = h.text("Subject"), text = body.trimEnd('\n'), files = files(m),
                inReplyTo = h.ids("In-Reply-To").firstOrNull(), references = h.ids("References"), draftId = h[OutgoingMessage.DRAFT_HEADER]?.trim(),
                sign = "sign" in h[OutgoingMessage.CRYPTO_HEADER].orEmpty(), encrypt = "encrypt" in h[OutgoingMessage.CRYPTO_HEADER].orEmpty(),
            )
        }

        private fun files(m: MimePart) = m.attachments().map { OutgoingFile(it.fileName ?: "adjunto", it.type, it.bytes()) }

        /** La cuenta a la que se le escribió, o la que escribió el borrador. */
        fun account(h: Headers, accounts: List<Account>, draft: Boolean): Account? {
            val names = (if (draft) listOf("From") else emptyList()) + listOf("Delivered-To", "X-Original-To", "Envelope-To", "To", "Cc", "From")
            val enabled = accounts.filter { it.enabled }
            return names.asSequence().flatMap { h.addresses(it) }
                .firstNotNullOfOrNull { a -> enabled.firstOrNull { it.email.equals(a.email, ignoreCase = true) } }
        }

        fun prefixed(prefix: String, subject: String): String =
            if (subject.startsWith(prefix, ignoreCase = true)) subject else "$prefix $subject".trim()

        fun quote(body: String): String =
            body.trimEnd().split('\n').joinToString("") { if (it.startsWith(">")) ">$it\n" else "> $it\n" }

        /** Un enlace «mailto:». Solo se aceptan los campos que no pueden sorprender a nadie. */
        fun mailto(uri: String, signature: String): Composition? {
            if (!uri.startsWith("mailto:", ignoreCase = true)) return null
            val rest = uri.substring(7).substringBefore('#')
            val to = ArrayList<String>().apply { Html.percent(rest.substringBefore('?')).takeIf { it.isNotBlank() }?.let { add(it) } }
            val fields = HashMap<String, String>()
            for (p in rest.substringAfter('?', "").split('&')) {
                val value = Html.percent(p.substringAfter('=', ""))
                when (val k = p.substringBefore('=').lowercase()) {
                    "to" -> to += value
                    "cc", "bcc", "subject", "body" -> fields[k] = value
                }
            }
            fun line(s: String?) = s.orEmpty().replace(Regex("[\\r\\n]+"), " ").trim()
            return Composition(
                to = line(to.joinToString(", ")), cc = line(fields["cc"]), bcc = line(fields["bcc"]), subject = line(fields["subject"]),
                text = fields["body"].orEmpty().replace("\r\n", "\n") + "\n" + signature(signature),
            )
        }
    }
}
