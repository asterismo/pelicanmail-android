/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.asterismo.pelicanmail.data.DraftRef
import io.github.asterismo.pelicanmail.data.MailItem
import io.github.asterismo.pelicanmail.data.MailRepository
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.Address
import io.github.asterismo.pelicanmail.mail.Composition
import io.github.asterismo.pelicanmail.mail.KeyFile
import io.github.asterismo.pelicanmail.mail.LockedKeyException
import io.github.asterismo.pelicanmail.mail.MessageRow
import io.github.asterismo.pelicanmail.mail.OutgoingFile
import io.github.asterismo.pelicanmail.mail.OutgoingMessage
import io.github.asterismo.pelicanmail.mail.PgpKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Un mensaje mientras se escribe. */
class ComposeForm(
    private val repo: MailRepository,
    private val scope: CoroutineScope,
    account: String,
    start: Composition,
    /** El mensaje que se responde, para marcarlo como respondido. */
    private val replyTo: MailItem? = null,
    /** El borrador que se está siguiendo. */
    private val draft: MailItem? = null,
    modified: Boolean = false,
) {
    enum class State { EDITING, SENDING, SAVING, DONE }

    /** Lo que hay que corregir antes de enviar. */
    sealed interface Problem {
        class BadAddress(val text: String) : Problem
        data object NoRecipients : Problem
        class Failed(val draft: Boolean, val error: Throwable) : Problem
        data object Attachment : Problem
    }

    var state by mutableStateOf(State.EDITING)
        private set
    var problem by mutableStateOf<Problem?>(null)
        private set
    var account by mutableStateOf(account)
        private set
    var to by mutableStateOf(atEnd(start.to))
    var cc by mutableStateOf(atEnd(start.cc))
    var bcc by mutableStateOf(atEnd(start.bcc))
    var copies by mutableStateOf(start.cc.isNotEmpty() || start.bcc.isNotEmpty())
    var subject by mutableStateOf(start.subject)

    /** Con el cursor arriba, donde va la respuesta. */
    var text by mutableStateOf(TextFieldValue(start.text, TextRange(0)))
    val files = mutableStateListOf<OutgoingFile>().apply { addAll(start.files) }
    val isReply = replyTo != null
    var sign by mutableStateOf(start.sign)
    var encrypt by mutableStateOf(start.encrypt)

    private val inReplyTo = start.inReplyTo
    private val references = start.references
    private val draftId = start.draftId ?: UUID.randomUUID().toString().replace("-", "").take(16)
    private var saved = draft != null || start.draftId != null
    private var initial = if (modified) null else content()

    val busy: Boolean get() = state == State.SENDING || state == State.SAVING
    val modified: Boolean get() = content() != initial

    private fun content() = listOf(to.text, cc.text, bcc.text, subject, text.text, files.size, sign, encrypt)

    private fun sender(): Account? = repo.accounts.value.firstOrNull { it.id == account }

    /** Cambia de remitente, y la firma con él si sigue como estaba. */
    fun from(a: Account) {
        val old = Composition.signature(sender()?.signature.orEmpty())
        val new = Composition.signature(a.signature)
        val t = text.text
        if (old.isNotEmpty() && old in t) {
            val at = t.indexOf(old)
            text = text.copy(text = t.replaceRange(at, at + old.length, new), selection = TextRange(text.selection.start.coerceAtMost(at)))
        } else if (old.isEmpty() && t.isBlank()) {
            text = TextFieldValue("\n" + new, TextRange(0))
        }
        account = a.id
    }

    fun add(insert: String) {
        to = atEnd(Address.complete(to.text.trimEnd().let { if (it.isEmpty() || it.endsWith(",")) it else "$it," }, insert))
    }

    fun attach(context: Context, uris: List<Uri>) {
        scope.launch {
            for (uri in uris) {
                val f = withContext(Dispatchers.IO) { read(context, uri) }
                if (f != null) files += f else problem = Problem.Attachment
            }
        }
    }

    /** Adjunta la clave pública de quien escribe, para que le puedan cifrar y comprobar su firma. */
    fun attachKey(none: () -> Unit) {
        val email = sender()?.email ?: return
        scope.launch {
            val f = repo.withKeys { r ->
                r.forSigning(email)?.let { k ->
                    OutgoingFile("0x${k.shortId}.asc", "application/pgp-keys", r.export(k.fingerprint).orEmpty().toByteArray())
                }
            }
            if (f != null) files += f else none()
        }
    }

    fun send(confirmed: Boolean, ask: (Ask) -> Unit) {
        problem = null
        val bad = listOf(to, cc, bcc).flatMap { Address.invalid(it.text) }.firstOrNull()
        if (bad != null) {
            problem = Problem.BadAddress(bad)
            return
        }
        val a = sender() ?: return
        val m = message(a, asDraft = false)
        if (m.recipients.isEmpty()) {
            problem = Problem.NoRecipients
            return
        }
        if (subject.isBlank() && !confirmed) {
            ask(Ask.NoSubject { send(true, ask) })
            return
        }
        run(State.SENDING, isDraft = false, locked = { key -> ask(Ask.Passphrase(key) { send(true, ask) }) }) {
            repo.send(a, m, replyTo, if (saved) ref() else null, sign, encrypt)
        }
    }

    fun saveDraft(close: Boolean) {
        problem = null
        val a = sender() ?: return
        run(State.SAVING, isDraft = true, after = if (close) State.DONE else State.EDITING) {
            repo.saveDraft(a, message(a, asDraft = true), ref())
            saved = true
            initial = content()
        }
    }

    private fun run(
        during: State, isDraft: Boolean, after: State = State.DONE, locked: (PgpKey) -> Unit = {}, block: suspend () -> Unit,
    ) {
        state = during
        scope.launch {
            state = try {
                block()
                after
            } catch (e: CancellationException) {
                throw e
            } catch (e: LockedKeyException) {
                locked(e.key)
                State.EDITING
            } catch (e: Exception) {
                problem = Problem.Failed(isDraft, e)
                State.EDITING
            }
        }
    }

    private fun ref() = DraftRef(draftId, draft?.takeIf { it.account == account }?.raw, draft?.takeIf { it.account == account }?.row?.uid)

    private fun message(a: Account, asDraft: Boolean) = OutgoingMessage(
        from = Address(a.fullName, a.email),
        to = Address.parseList(to.text), cc = Address.parseList(cc.text), bcc = Address.parseList(bcc.text),
        subject = subject.trim(), text = text.text, files = files.toList(),
        inReplyTo = inReplyTo, references = references,
        draftId = draftId.takeIf { asDraft }, draftSign = sign, draftEncrypt = encrypt,
    )

    // ------------------------------------------------- por si se cierra la app

    class Snapshot(val account: String, val content: Composition, val replyTo: MailItem?, val draft: MailItem?)

    fun snapshot() = Snapshot(
        account,
        Composition(to.text, cc.text, bcc.text, subject, text.text, files.toList(), inReplyTo, references, draftId, sign, encrypt),
        replyTo, draft,
    )

    companion object {
        private const val MAX_FILE = 100L * 1024 * 1024
        private const val G = "mensaje"

        private fun atEnd(s: String) = TextFieldValue(s, TextRange(s.length))

        /** Lee un archivo elegido o compartido. Nunca uno propio: otra app no puede hacernos mandar nuestros datos. */
        private fun read(context: Context, uri: Uri): OutgoingFile? {
            if (uri.scheme != "content" || uri.authority.orEmpty().substringAfterLast('@').startsWith(context.packageName)) return null
            return try {
                val resolver = context.contentResolver
                var name: String? = null
                var size = 0L
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getString(0)
                        size = if (c.isNull(1)) 0 else c.getLong(1)
                    }
                }
                if (size > MAX_FILE) return null
                val data = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
                OutgoingFile(name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "adjunto", resolver.getType(uri) ?: "application/octet-stream", data)
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        @Synchronized
        fun save(dir: File, all: List<Snapshot>) {
            dir.deleteRecursively()
            all.forEachIndexed { i, s ->
                val d = File(dir, i.toString()).apply { mkdirs() }
                val c = s.content
                val kf = KeyFile()
                for ((k, v) in listOf(
                    "cuenta" to s.account, "para" to c.to, "cc" to c.cc, "cco" to c.bcc, "asunto" to c.subject, "texto" to c.text,
                    "responde" to c.inReplyTo.orEmpty(), "referencias" to c.references.joinToString(" "), "borrador" to c.draftId.orEmpty(),
                )) kf.set(G, k, v)
                kf.set(G, "firmar", c.sign)
                kf.set(G, "cifrar", c.encrypt)
                item(kf, "respuesta", s.replyTo)
                item(kf, "original", s.draft)
                c.files.forEachIndexed { n, f ->
                    File(d, "adjunto-$n").writeBytes(f.data)
                    kf.set("adjunto-$n", "nombre", f.name)
                    kf.set("adjunto-$n", "tipo", f.type)
                }
                kf.save(File(d, "datos"))
            }
        }

        private fun item(kf: KeyFile, group: String, i: MailItem?) {
            if (i == null) return
            kf.set(group, "cuenta", i.account)
            kf.set(group, "carpeta", i.raw)
            kf.set(group, "uid", i.row.uid)
            kf.set(group, "marcas", i.row.flags)
        }

        @Synchronized
        fun load(dir: File): List<Snapshot> = dir.listFiles().orEmpty().sortedBy { it.name }.mapNotNull { d ->
            val f = File(d, "datos").takeIf { it.isFile } ?: return@mapNotNull null
            val kf = KeyFile.load(f)
            fun s(k: String) = kf.string(G, k).orEmpty()
            val files = generateSequence(0) { it + 1 }.takeWhile { kf.has("adjunto-$it", "nombre") }.mapNotNull { n ->
                File(d, "adjunto-$n").takeIf { it.isFile }
                    ?.let { OutgoingFile(kf.string("adjunto-$n", "nombre")!!, kf.string("adjunto-$n", "tipo").orEmpty(), it.readBytes()) }
            }.toList()
            Snapshot(
                s("cuenta"),
                Composition(
                    s("para"), s("cc"), s("cco"), s("asunto"), s("texto"), files, s("responde").ifEmpty { null },
                    s("referencias").split(' ').filter { it.isNotEmpty() }, s("borrador").ifEmpty { null },
                    kf.boolean(G, "firmar") ?: false, kf.boolean(G, "cifrar") ?: false,
                ),
                item(kf, "respuesta"), item(kf, "original"),
            )
        }

        /** De la fila solo hacen falta el UID y las marcas. */
        private fun item(kf: KeyFile, group: String): MailItem? {
            val uid = kf.long(group, "uid") ?: return null
            val row = MessageRow(uid, kf.string(group, "marcas").orEmpty(), 0, 0, false, 0, Address("", ""), "", "", MessageRow.Crypto.NONE)
            return MailItem(kf.string(group, "cuenta").orEmpty(), kf.string(group, "carpeta").orEmpty(), row)
        }

        fun restore(repo: MailRepository, scope: CoroutineScope, s: Snapshot) =
            ComposeForm(repo, scope, s.account, s.content, s.replyTo, s.draft, modified = true)
    }
}
