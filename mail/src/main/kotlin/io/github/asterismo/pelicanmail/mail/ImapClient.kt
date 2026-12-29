/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Dónde y cómo conectarse. */
data class Endpoint(
    val host: String,
    val port: Int,
    val security: Security,
    /** Huella SHA-256 del certificado que el usuario aceptó a mano, si hay. */
    val acceptedCert: String? = null,
)

/** El servidor contestó que no (NO o BAD). */
open class ImapException(message: String, val code: String? = null) : IOException(message)

/** Usuario o contraseña rechazados. */
class ImapAuthException(message: String) : ImapException(message)

data class ImapFolder(
    /** El nombre como lo guarda el servidor. Es el que se usa en los comandos. */
    val raw: String,
    val delimiter: Char?,
    /** \Noselect, \Sent, \Drafts, \Trash, \Junk… en minúsculas. */
    val attributes: Set<String>,
) {
    val path: String get() = ImapUtf7.decode(raw)
    val name: String get() = if (delimiter == null) path else path.substringAfterLast(delimiter)
    val selectable: Boolean get() = "\\noselect" !in attributes && "\\nonexistent" !in attributes
}

data class ImapSelected(val exists: Int, val uidValidity: Long, val uidNext: Long)

data class ImapMessage(
    val uid: Long,
    val flags: Set<String>,
    val size: Long,
    /** Cuándo llegó al servidor, en milisegundos; 0 si no se pidió. */
    val received: Long,
    /** Cuántos adjuntos tiene; null si no se pidió la estructura. */
    val attachments: Int?,
    /** Los encabezados, o el mensaje entero, según lo que se pidió. */
    val data: ByteArray?,
)

/**
 * Cliente IMAP4rev1, bloqueante y chico.
 *
 * No se puede usar desde dos hilos a la vez: el repositorio tiene uno por cuenta.
 * Ninguna contraseña sale antes de que TLS esté negociado y el certificado verificado.
 */
class ImapClient(
    private val endpoint: Endpoint,
    private val who: String,
    private val log: NetLog,
    private val trust: X509TrustManager = Tls.systemTrust(),
    private val timeoutMs: Int = 60_000,
) : Closeable {
    private var socket: Socket? = null
    private lateinit var reader: ImapReader
    private lateinit var output: OutputStream
    private var tagCount = 0

    var capabilities: Set<String> = emptySet()
        private set

    /** La carpeta abierta, si hay. */
    var selected: String? = null
        private set

    fun connect() {
        log.info(who, PROTO, "${endpoint.host}:${endpoint.port} (${endpoint.security})")
        try {
            val raw = Tls.open(endpoint.host, endpoint.port, timeoutMs)
            socket = raw
            attach(if (endpoint.security == Security.TLS) secure(raw) else raw)
            greeting()
            if (endpoint.security == Security.STARTTLS) {
                refreshCapabilities()
                if ("STARTTLS" !in capabilities) throw ImapException("The server does not offer STARTTLS")
                command("STARTTLS")
                // Nadie pudo haber mandado nada todavía: si hay algo, lo metieron en el medio.
                if (reader.hasPending()) throw ImapException("Unexpected data after STARTTLS")
                attach(secure(raw))
            }
            refreshCapabilities()
        } catch (e: Exception) {
            log.error(who, PROTO, e.message ?: e.javaClass.simpleName)
            close()
            throw e
        }
    }

    private fun secure(raw: Socket): SSLSocket =
        Tls.wrap(raw, endpoint.host, endpoint.acceptedCert, trust).also {
            log.info(who, "TLS", "${it.session.protocol}, ${it.session.cipherSuite}")
        }

    private fun attach(s: Socket) {
        socket = s
        reader = ImapReader(BufferedInputStream(s.getInputStream(), 32 * 1024))
        output = BufferedOutputStream(s.getOutputStream(), 32 * 1024)
    }

    private fun greeting() {
        val r = read()
        if (r.status != "OK") throw ImapException(r.text.ifEmpty { "Unexpected greeting" }, r.code)
    }

    private fun refreshCapabilities() {
        capabilities = command("CAPABILITY").filter { it.word(0) == "CAPABILITY" }
            .flatMap { it.values.drop(1) }.mapNotNull { it.string()?.uppercase() }.toSet()
    }

    fun login(user: String, password: String) {
        check(socket is SSLSocket) { "Not encrypted" }
        try {
            if ("AUTH=PLAIN" in capabilities) {
                val token = Base64.getEncoder().encodeToString("\u0000$user\u0000$password".toByteArray())
                if ("SASL-IR" in capabilities) command("AUTHENTICATE PLAIN $token")
                else command("AUTHENTICATE PLAIN", answer = token)
            } else {
                if ("LOGINDISABLED" in capabilities) throw ImapException("The server offers no supported login method")
                command("LOGIN ", user.toByteArray(), " ", password.toByteArray(), secret = true)
            }
        } catch (e: ImapException) {
            // UNAVAILABLE y LIMIT son problemas del servidor, no de la contraseña.
            if (e.code?.uppercase() in setOf("UNAVAILABLE", "LIMIT", "INUSE", "SERVERBUG")) throw e
            throw ImapAuthException(e.message.orEmpty())
        }
        refreshCapabilities()
    }

    // ---------------------------------------------------------------- carpetas

    fun folders(): List<ImapFolder> {
        val special = if ("SPECIAL-USE" in capabilities && "LIST-EXTENDED" in capabilities) " RETURN (SPECIAL-USE)" else ""
        return command("LIST \"\" \"*\"$special").filter { it.word(0) == "LIST" }.mapNotNull { r ->
            val raw = r.values.getOrNull(3)?.let { if (it is ImapValue.Atom) it.text else it.string() } ?: return@mapNotNull null
            ImapFolder(
                // El protocolo permite escribirla de cualquier forma; acá siempre es la misma.
                raw = if (raw.equals("INBOX", ignoreCase = true)) "INBOX" else raw,
                delimiter = r.values[2].string()?.firstOrNull(),
                attributes = r.values[1].list().mapNotNull { it.string()?.lowercase() }.toSet(),
            )
        }.distinctBy { it.raw }
    }

    fun create(raw: String) {
        command("CREATE ${quote(raw)}")
        // Algunos servidores y webmails solo muestran las suscriptas; si no se puede, no importa.
        ignoringRefusal { command("SUBSCRIBE ${quote(raw)}") }
    }

    fun delete(raw: String) {
        if (selected == raw) unselect()
        command("DELETE ${quote(raw)}")
        ignoringRefusal { command("UNSUBSCRIBE ${quote(raw)}") }
    }

    fun rename(from: String, to: String) {
        if (selected == from) unselect()
        command("RENAME ${quote(from)} ${quote(to)}")
        ignoringRefusal { command("UNSUBSCRIBE ${quote(from)}") }
        ignoringRefusal { command("SUBSCRIBE ${quote(to)}") }
    }

    fun unseen(raw: String): Int {
        val r = command("STATUS ${quote(raw)} (UNSEEN)").firstOrNull { it.word(0) == "STATUS" }
        return r?.values?.lastOrNull()?.list()?.getOrNull(1)?.string()?.toIntOrNull() ?: 0
    }

    fun select(raw: String): ImapSelected {
        selected = null
        var exists = 0
        var validity = 0L
        var next = 0L
        for (r in command("SELECT ${quote(raw)}")) {
            if (r.word(1) == "EXISTS") exists = r.word(0)?.toIntOrNull() ?: 0
            val code = r.code?.split(' ') ?: continue
            when (code[0].uppercase()) {
                "UIDVALIDITY" -> validity = code.getOrNull(1)?.toLongOrNull() ?: 0
                "UIDNEXT" -> next = code.getOrNull(1)?.toLongOrNull() ?: 0
            }
        }
        selected = raw
        return ImapSelected(exists, validity, next)
    }

    /** Deja de tener una carpeta abierta, sin borrar lo que esté marcado para eso. */
    private fun unselect() {
        if ("UNSELECT" in capabilities) command("UNSELECT")
        else ignoringRefusal { command("EXAMINE \"INBOX\"") }
        selected = null
    }

    // ---------------------------------------------------------------- mensajes

    /** Marcas y tamaño de todos los mensajes de la carpeta abierta. */
    fun list(): List<ImapMessage> = fetch("1:*", "FLAGS RFC822.SIZE INTERNALDATE")

    /** Encabezados, tamaño y cantidad de adjuntos, sin marcar nada como leído. */
    fun headers(uids: Collection<Long>): List<ImapMessage> =
        if (uids.isEmpty()) emptyList()
        else fetch(uidSet(uids), "FLAGS RFC822.SIZE BODYSTRUCTURE BODY.PEEK[HEADER]")

    /** Mensajes enteros, sin marcarlos como leídos. Todos juntos en memoria: conviene pedir de a pocos. */
    fun messages(uids: Collection<Long>): List<ImapMessage> =
        if (uids.isEmpty()) emptyList() else fetch(uidSet(uids), "FLAGS RFC822.SIZE INTERNALDATE BODY.PEEK[]")

    /** Un mensaje entero, sin marcarlo como leído; null si ya no está. */
    fun message(uid: Long): ByteArray? =
        fetch(uid.toString(), "FLAGS BODY.PEEK[]").firstOrNull { it.uid == uid }?.data

    private fun fetch(set: String, items: String): List<ImapMessage> =
        command("UID FETCH $set (UID $items)").filter { it.word(1) == "FETCH" }.mapNotNull { r ->
            var uid = 0L
            var flags = emptySet<String>()
            var size = 0L
            var received = 0L
            var attachments: Int? = null
            var data: ByteArray? = null
            r.values.getOrNull(2)?.list().orEmpty().chunked(2).forEach { pair ->
                val v = pair.getOrNull(1) ?: return@forEach
                val key = pair[0].string()?.uppercase().orEmpty()
                when {
                    key == "UID" -> uid = v.string()?.toLongOrNull() ?: 0
                    key == "FLAGS" -> flags = v.list().mapNotNull { it.string() }.toSet()
                    key == "RFC822.SIZE" -> size = v.string()?.toLongOrNull() ?: 0
                    key == "INTERNALDATE" -> received = v.string()?.let { MimeDate.parse(it) } ?: 0
                    key == "BODYSTRUCTURE" -> attachments = countAttachments(v)
                    key.startsWith("BODY[") -> data = (v as? ImapValue.Text)?.bytes
                }
            }
            if (uid == 0L) null else ImapMessage(uid, flags, size, received, attachments, data)
        }

    fun setFlag(uids: Collection<Long>, flag: String, on: Boolean) {
        if (uids.isNotEmpty()) command("UID STORE ${uidSet(uids)} ${if (on) "+" else "-"}FLAGS.SILENT ($flag)")
    }

    fun copy(uids: Collection<Long>, to: String) {
        if (uids.isNotEmpty()) command("UID COPY ${uidSet(uids)} ${quote(to)}")
    }

    /** Si el servidor no tiene MOVE, copia y borra el original recién cuando la copia salió bien. */
    fun move(uids: Collection<Long>, to: String) {
        if (uids.isEmpty()) return
        if ("MOVE" in capabilities) {
            command("UID MOVE ${uidSet(uids)} ${quote(to)}")
        } else {
            copy(uids, to)
            expunge(uids)
        }
    }

    /** Borra para siempre esos mensajes, y ningún otro. */
    fun expunge(uids: Collection<Long>) {
        if (uids.isEmpty()) return
        if ("UIDPLUS" in capabilities) {
            setFlag(uids, "\\Deleted", true)
            command("UID EXPUNGE ${uidSet(uids)}")
            return
        }
        // EXPUNGE a secas borra todo lo marcado: a lo que marcó otro programa se le saca la marca un momento.
        val others = search("DELETED") - uids.toSet()
        setFlag(others, "\\Deleted", false)
        try {
            setFlag(uids, "\\Deleted", true)
            command("EXPUNGE")
        } finally {
            setFlag(others, "\\Deleted", true)
        }
    }

    fun append(raw: String, flags: Collection<String>, message: ByteArray) {
        command("APPEND ${quote(raw)} (${flags.joinToString(" ")}) ", message)
    }

    /** Busca un texto en el contenido de los mensajes de la carpeta abierta. */
    fun searchText(text: String): List<Long> = uidsOf(
        if (text.all { it in ' '..'~' }) command("UID SEARCH BODY ", text.toByteArray())
        else command("UID SEARCH CHARSET UTF-8 BODY ", text.toByteArray()),
    )

    fun searchHeader(name: String, value: String): List<Long> =
        uidsOf(command("UID SEARCH HEADER $name ", value.toByteArray()))

    /** Los mensajes que responden a ese Message-ID. */
    fun repliesTo(messageId: String): List<Long> {
        val id = messageId.toByteArray()
        return uidsOf(command("UID SEARCH OR HEADER In-Reply-To ", id, " HEADER References ", id))
    }

    private fun search(criteria: String) = uidsOf(command("UID SEARCH $criteria"))

    private fun uidsOf(rs: List<ImapResponse>): List<Long> =
        rs.filter { it.word(0) == "SEARCH" }.flatMap { it.values.drop(1) }.mapNotNull { it.string()?.toLongOrNull() }

    fun noop() {
        command("NOOP")
    }

    // --------------------------------------------------------------- protocolo

    /** Manda un comando: los String van tal cual y los ByteArray como literales. Devuelve las respuestas de datos. */
    private fun command(vararg parts: Any, answer: String? = null, secret: Boolean = false): List<ImapResponse> {
        val tag = "a${++tagCount}"
        val shown = parts.joinToString("") { if (it is ByteArray) "{${it.size}}" else it as String }
        if (secret) log.sent(who, PROTO, "$tag LOGIN ${NetLog.MASK}") else log.sent(who, PROTO, "$tag $shown")
        val data = ArrayList<ImapResponse>()
        output.write("$tag ".toByteArray())
        for (p in parts) {
            if (p is ByteArray) {
                output.write("{${p.size}}\r\n".toByteArray())
                output.flush()
                // Si dice que no antes de recibir el literal, el comando ya terminó.
                waitFor(tag, data, continuation = true)?.let { return finish(it, data) }
                output.write(p)
            } else {
                val s = p as String
                require('\r' !in s && '\n' !in s) { "Line break in an IMAP command" }
                output.write(s.toByteArray())
            }
        }
        output.write(CRLF)
        output.flush()
        if (answer != null) {
            waitFor(tag, data, continuation = true)?.let { return finish(it, data) }
            log.sentSecret(who, PROTO)
            output.write(answer.toByteArray() + CRLF)
            output.flush()
        }
        return finish(checkNotNull(waitFor(tag, data, continuation = false)), data)
    }

    /** La respuesta final del comando, o null si llegó el «+» que se esperaba. */
    private fun waitFor(tag: String, data: MutableList<ImapResponse>, continuation: Boolean): ImapResponse? {
        while (true) {
            val r = read()
            when {
                r.tag == tag -> return r
                r.tag == "+" -> if (continuation) return null else {
                    // Un «+» de más (un error de autenticación con detalles): se contesta vacío.
                    output.write(CRLF)
                    output.flush()
                }
                else -> data += r
            }
        }
    }

    private fun finish(r: ImapResponse, data: List<ImapResponse>): List<ImapResponse> {
        if (r.status != "OK") throw ImapException(r.text, r.code)
        return data
    }

    private fun read(): ImapResponse {
        val r = reader.read()
        when {
            r.tag == "+" -> log.received(who, PROTO, "+")
            r.status != null -> {
                val code = r.code?.let { "[$it] " }.orEmpty()
                if (r.status == "NO" || r.status == "BAD") log.error(who, PROTO, "${r.tag} ${r.status} $code${r.text}")
                else log.received(who, PROTO, "${r.tag} ${r.status} $code${r.text}")
            }
            // Un FETCH trae asuntos y direcciones: queda solo qué mensaje era.
            else -> log.received(who, PROTO, "* " + r.values.take(if (r.word(1) == "FETCH") 2 else 20).joinToString(" ") { show(it) })
        }
        return r
    }

    private fun show(v: ImapValue): String = when (v) {
        is ImapValue.Atom -> v.text
        is ImapValue.Text -> "\"${v.string()}\""
        is ImapValue.Group -> v.items.joinToString(" ", "(", ")") { show(it) }
    }

    private inline fun ignoringRefusal(block: () -> Unit) {
        try {
            block()
        } catch (_: ImapException) {
        }
    }

    override fun close() {
        val s = socket ?: return
        socket = null
        selected = null
        runCatching { s.close() }
    }

    fun logout() {
        if (socket != null) runCatching { command("LOGOUT") }
        close()
    }

    companion object {
        private const val PROTO = "IMAP"
        private val CRLF = "\r\n".toByteArray()

        fun quote(raw: String): String {
            require(raw.none { it == '\r' || it == '\n' || it == '\u0000' }) { "Bad folder name" }
            return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }

        /** 1,2,3,7 → «1:3,7». */
        fun uidSet(uids: Collection<Long>): String {
            val out = ArrayList<String>()
            val sorted = uids.toSortedSet().toList()
            var i = 0
            while (i < sorted.size) {
                var j = i
                while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
                out += if (i == j) "${sorted[i]}" else "${sorted[i]}:${sorted[j]}"
                i = j + 1
            }
            return out.joinToString(",")
        }

        /** Cuenta las partes con nombre de archivo o marcadas como adjunto en un BODYSTRUCTURE. */
        fun countAttachments(v: ImapValue): Int {
            val items = v.list()
            if (items.firstOrNull() is ImapValue.Group) {
                return items.takeWhile { it is ImapValue.Group }.sumOf { countAttachments(it) }
            }
            val type = items.getOrNull(0)?.string()?.lowercase()
            // Las firmas y el sobre de PGP/MIME no son adjuntos para quien lee.
            if (type == "application" && items.getOrNull(1)?.string()?.lowercase() in setOf("pgp-signature", "pgp-encrypted")) return 0
            val named = items.getOrNull(2)?.list().orEmpty().chunked(2)
                .any { it[0].string()?.lowercase()?.startsWith("name") == true }
            // La disposición es la única lista posterior con forma ("attachment" (…)).
            val disposition = items.drop(7).firstNotNullOfOrNull { d ->
                d.list().firstOrNull()?.string()?.lowercase()?.takeIf { it == "attachment" || it == "inline" }
            }
            return if (disposition == "attachment" || (named && disposition != "inline")) 1 else 0
        }
    }
}
