/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import io.github.asterismo.pelicanmail.mail.Html
import io.github.asterismo.pelicanmail.mail.MimePart
import io.github.asterismo.pelicanmail.mail.PgpResult

/** Un mensaje listo para mostrar. Se arma fuera del hilo de la pantalla, porque decodifica todo. */
class MailMessage(message: MimePart, val pgp: PgpResult? = null) {
    /** Lo de adentro, si venía firmado o cifrado, con los encabezados de afuera. */
    val part: MimePart = pgp?.content?.within(message) ?: message
    val headers = part.headers
    val html: String? = part.html()?.takeIf { it.isNotBlank() && pgp?.inlineText == null }
    val text: String = pgp?.inlineText ?: part.plainText()?.takeIf { it.isNotBlank() || html == null } ?: html?.let { Html.toText(it) }.orEmpty()
    val remoteContent: Boolean = html != null && Html.hasRemoteContent(html)
    val attachments: List<Attachment> = part.attachments().map { Attachment(it, it.bytes().size.toLong()) }

    val encrypted: Boolean get() = pgp?.encrypted == true

    /** La firma es de otra dirección que la que figura como remitente. */
    val otherSigner: Boolean = pgp?.signature?.let { s ->
        s.emails.isNotEmpty() && headers.addresses("From").none { it.email.lowercase() in s.emails }
    } ?: false

    /** El texto en trozos, para no medir de una sola vez un mensaje larguísimo. */
    val chunks: List<String> = text.trimEnd().split('\n').chunked(CHUNK_LINES).map { it.joinToString("\n") }

    class Attachment(val part: MimePart, val size: Long)

    private companion object {
        const val CHUNK_LINES = 40
    }
}
