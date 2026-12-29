/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import io.github.asterismo.pelicanmail.mail.Html
import io.github.asterismo.pelicanmail.mail.MimePart

/** Un mensaje listo para mostrar. Se arma fuera del hilo de la pantalla, porque decodifica todo. */
class MailMessage(val part: MimePart) {
    val headers = part.headers
    val html: String? = part.html()?.takeIf { it.isNotBlank() }
    val text: String = part.plainText()?.takeIf { it.isNotBlank() || html == null } ?: html?.let { Html.toText(it) }.orEmpty()
    val remoteContent: Boolean = html != null && Html.hasRemoteContent(html)
    val attachments: List<Attachment> = part.attachments().map { Attachment(it, it.bytes().size.toLong()) }

    /** El texto en trozos, para no medir de una sola vez un mensaje larguísimo. */
    val chunks: List<String> = text.trimEnd().split('\n').chunked(CHUNK_LINES).map { it.joinToString("\n") }

    class Attachment(val part: MimePart, val size: Long)

    private companion object {
        const val CHUNK_LINES = 40
    }
}
