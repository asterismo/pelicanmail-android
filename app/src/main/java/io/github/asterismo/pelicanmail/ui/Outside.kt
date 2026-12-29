/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.data.MailMessage
import io.github.asterismo.pelicanmail.mail.Html
import io.github.asterismo.pelicanmail.mail.MimePart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Lo que sale de la app: adjuntos que se abren o guardan, y enlaces. */
object Outside {
    private fun toast(context: Context, text: Int) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    fun link(context: Context, url: String) {
        val uri = Uri.parse(url).normalizeScheme()
        if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto", "news", "nntp", "nntps")) return
        start(context, Intent(Intent.ACTION_VIEW, uri))
    }

    private fun start(context: Context, intent: Intent) = try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        toast(context, R.string.no_app)
    }

    fun name(part: MimePart): String = part.fileName ?: run {
        val ext = if (part.type == "message/rfc822") "eml" else MimeTypeMap.getSingleton().getExtensionFromMimeType(part.type)
        "adjunto" + if (ext != null) ".$ext" else ""
    }

    private fun type(part: MimePart): String =
        if (part.type != "application/octet-stream") part.type
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name(part).substringAfterLast('.', "").lowercase()) ?: part.type

    suspend fun open(context: Context, a: MailMessage.Attachment) = lend(context, name(a.part), type(a.part)) { a.part.bytes() }

    fun isMessage(part: MimePart): Boolean = part.type == "message/rfc822" || name(part).endsWith(".eml", ignoreCase = true)

    suspend fun share(context: Context, a: MailMessage.Attachment) {
        val uri = copy(context, name(a.part)) { a.part.bytes() } ?: return
        val send = Intent(Intent.ACTION_SEND).setType(type(a.part)).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // El permiso de lectura viaja con el recorte.
        send.clipData = ClipData.newRawUri(null, uri)
        start(context, Intent.createChooser(send, null))
    }

    /** El diseño completo. El navegador sí puede traer las imágenes de afuera. */
    suspend fun openInBrowser(context: Context, m: MailMessage) = lend(context, "mensaje.html", "text/html") {
        ("<!DOCTYPE html><meta charset=\"utf-8\">" + Html.standalone(m.part)).toByteArray()
    }

    private suspend fun copy(context: Context, name: String, data: () -> ByteArray): Uri? = try {
        withContext(Dispatchers.IO) {
            val dir = File(folder(context), System.nanoTime().toString()).apply { mkdirs() }
            val file = File(dir, name)
            file.writeBytes(data())
            FileProvider.getUriForFile(context, context.packageName + ".archivos", file)
        }
    } catch (_: IOException) {
        toast(context, R.string.save_failed)
        null
    }

    private suspend fun lend(context: Context, name: String, type: String, data: () -> ByteArray) {
        val uri = copy(context, name, data) ?: return
        start(context, Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun folder(context: Context) = File(context.cacheDir, "abrir")

    /** Las copias prestadas de la vez anterior ya no hacen falta. */
    fun clean(context: Context) {
        folder(context).deleteRecursively()
    }

    suspend fun save(context: Context, a: MailMessage.Attachment, to: Uri) = report(context) { write(context, a, to) }

    suspend fun saveAll(context: Context, all: List<MailMessage.Attachment>, tree: Uri) = report(context) {
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        for (a in all) {
            // Si ya hay uno con ese nombre, el sistema le agrega un número.
            val doc = DocumentsContract.createDocument(context.contentResolver, dir, type(a.part), name(a.part))
            write(context, a, doc ?: throw IOException("No document"))
        }
    }

    private fun write(context: Context, a: MailMessage.Attachment, to: Uri) {
        val out = context.contentResolver.openOutputStream(to, "wt") ?: throw IOException("No stream")
        out.use { it.write(a.part.bytes()) }
    }

    private suspend fun report(context: Context, block: () -> Unit) {
        val ok = withContext(Dispatchers.IO) {
            try {
                block()
                true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        toast(context, if (ok) R.string.saved else R.string.save_failed)
    }
}
