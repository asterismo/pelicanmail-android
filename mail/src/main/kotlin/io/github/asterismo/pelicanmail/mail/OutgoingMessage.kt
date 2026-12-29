/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.time.OffsetDateTime

class OutgoingFile(val name: String, val type: String, val data: ByteArray)

/** Un mensaje por mandar o por guardar como borrador. */
class OutgoingMessage(
    val from: Address,
    val to: List<Address>,
    val cc: List<Address> = emptyList(),
    val bcc: List<Address> = emptyList(),
    val subject: String = "",
    val text: String = "",
    val files: List<OutgoingFile> = emptyList(),
    /** Los «<…>» del mensaje que se responde. */
    val inReplyTo: String? = null,
    val references: List<String> = emptyList(),
    /** Identifica las versiones del mismo borrador; solo va en la copia de Borradores. */
    val draftId: String? = null,
    /** El borrador se va a firmar o cifrar al enviarlo. */
    val draftSign: Boolean = false,
    val draftEncrypt: Boolean = false,
    val date: OffsetDateTime = OffsetDateTime.now(),
    val messageId: String = newId(from.email),
) {
    val recipients: List<String> get() = (to + cc + bcc).map { it.email }.distinctBy { it.lowercase() }

    /**
     * Los bytes del mensaje, todo en 7 bits para que ningún servidor lo altere.
     *
     * [withBcc] va solo en la copia propia (Enviados, Borradores), nunca en lo que se manda.
     * [entity] reemplaza el contenido: lo usan la firma y el cifrado.
     */
    fun build(withBcc: Boolean = false, entity: ByteArray = content()): ByteArray {
        val h = StringBuilder()
        h.header("Date", MimeDate.format(date))
        h.header("From", from.encoded())
        if (to.isNotEmpty()) h.header("To", to.joinToString(", ") { it.encoded() })
        if (cc.isNotEmpty()) h.header("Cc", cc.joinToString(", ") { it.encoded() })
        if (withBcc && bcc.isNotEmpty()) h.header("Bcc", bcc.joinToString(", ") { it.encoded() })
        h.header("Subject", MimeCodec.encodeHeader(subject))
        h.header("Message-ID", messageId)
        inReplyTo?.let { h.header("In-Reply-To", it) }
        // Los hilos muy largos se recortan: el primero y los últimos alcanzan para armarlos.
        val refs = if (references.size > 20) references.take(1) + references.takeLast(19) else references
        if (refs.isNotEmpty()) h.header("References", refs.joinToString(" "))
        draftId?.let {
            h.header(DRAFT_HEADER, it)
            val crypto = listOfNotNull("sign".takeIf { draftSign }, "encrypt".takeIf { draftEncrypt })
            if (crypto.isNotEmpty()) h.header(CRYPTO_HEADER, crypto.joinToString(" "))
        }
        h.header("User-Agent", "PelicanMail (Android)")
        h.header("MIME-Version", "1.0")
        return h.toString().toByteArray() + entity
    }

    /** El contenido con sus encabezados: el texto solo, o el texto y los adjuntos. */
    fun content(): ByteArray {
        val body = StringBuilder()
        body.append("Content-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n")
        body.append(MimeCodec.encodeQuotedPrintable(text.trimEnd('\n', '\r') + "\n"))
        if (files.isEmpty()) return body.toString().toByteArray()

        val mark = newBoundary()
        val out = ByteArrayOutputStream()
        fun write(s: String) = out.write(s.toByteArray())
        write("Content-Type: multipart/mixed; boundary=\"$mark\"\r\n\r\n--$mark\r\n")
        write(body.toString())
        for (f in files) {
            write("\r\n--$mark\r\n")
            // Un mensaje adjunto no puede ir en base64 como message/rfc822: va como archivo.
            val type = f.type.lowercase().takeIf { TYPE.matches(it) && !it.startsWith("message/") && !it.startsWith("multipart/") }
                ?: "application/octet-stream"
            write("Content-Type: $type\r\n")
            write("Content-Disposition: attachment;\r\n ${fileParam(f.name)}\r\n")
            write("Content-Transfer-Encoding: base64\r\n\r\n")
            write(MimeCodec.encodeBase64(f.data))
        }
        write("\r\n--$mark--\r\n")
        return out.toByteArray()
    }

    companion object {
        const val DRAFT_HEADER = "X-PelicanMail-Draft"
        const val CRYPTO_HEADER = "X-PelicanMail-Crypto"
        private val TYPE = Regex("""[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+""")
        private val random = SecureRandom()

        private fun token() = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

        fun newBoundary() = "=_" + token()

        /** Con el dominio de la cuenta: no dice nada del teléfono. */
        fun newId(email: String): String =
            "<${token()}@${email.substringAfterLast('@').filter { it.isLetterOrDigit() || it == '.' || it == '-' }.ifEmpty { "localhost" }}>"

        private fun fileParam(name: String): String {
            val clean = name.filterNot { it.isISOControl() }.ifEmpty { "adjunto" }
            if (clean.all { it in ' '..'~' && it != '"' && it != '\\' } && clean.length < 60) return "filename=\"$clean\""
            // RFC 2231, partido en tramos para no pasar el largo de línea.
            val encoded = clean.toByteArray().map { b ->
                val c = b.toInt().toChar()
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._") c.toString() else "%%%02X".format(b)
            }
            return encoded.chunked(18).mapIndexed { i, p ->
                "filename*$i*=" + (if (i == 0) "UTF-8''" else "") + p.joinToString("")
            }.joinToString(";\r\n ")
        }

        /** Un encabezado, partido en los espacios para no pasar de 76 columnas. */
        private fun StringBuilder.header(name: String, value: String) {
            require(value.none { it == '\r' || it == '\n' }) { "Line break in a header" }
            append(name).append(':')
            var width = name.length + 1
            for (w in value.split(' ')) {
                if (width + 1 + w.length > 76 && width > name.length + 1 && w.isNotEmpty()) {
                    append("\r\n")
                    width = 0
                }
                append(' ').append(w)
                width += 1 + w.length
            }
            append("\r\n")
        }
    }
}
