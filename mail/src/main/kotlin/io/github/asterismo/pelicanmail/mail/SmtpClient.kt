/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** El servidor de envío contestó con un error. */
open class SmtpException(val code: Int, message: String) : IOException(message) {
    /** 4xx: se puede reintentar más tarde. */
    val temporary: Boolean get() = code in 400..499
}

class SmtpAuthException(code: Int, message: String) : SmtpException(code, message)

/** Algún destinatario fue rechazado. No se mandó a nadie. */
class SmtpRecipientException(val address: String, code: Int, message: String) : SmtpException(code, message)

/** Cliente SMTP para entregar un mensaje al servidor de la cuenta (RFC 5321, 4954 y 3207). */
class SmtpClient(
    private val endpoint: Endpoint,
    private val who: String,
    private val log: NetLog,
    private val trust: X509TrustManager = Tls.systemTrust(),
    private val timeoutMs: Int = 60_000,
) : Closeable {
    private class Reply(val code: Int, val lines: List<String>) {
        val text: String get() = lines.joinToString(" ").trim()
    }

    private var socket: Socket? = null
    private lateinit var input: InputStream
    private lateinit var output: OutputStream

    /** Extensiones que anunció el servidor, con sus parámetros. */
    var extensions: Map<String, String> = emptyMap()
        private set

    fun connect() {
        log.info(who, PROTO, "${endpoint.host}:${endpoint.port} (${endpoint.security})")
        try {
            val raw = Tls.open(endpoint.host, endpoint.port, timeoutMs)
            socket = raw
            attach(if (endpoint.security == Security.TLS) secure(raw) else raw)
            expect(read(), 220)
            hello()
            if (endpoint.security == Security.STARTTLS) {
                if ("STARTTLS" !in extensions) throw SmtpException(0, "The server does not offer STARTTLS")
                expect(send("STARTTLS"), 220)
                // Nadie pudo haber mandado nada todavía: si hay algo, lo metieron en el medio.
                if (input.available() > 0) throw SmtpException(0, "Unexpected data after STARTTLS")
                attach(secure(raw))
                hello()
            }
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
        input = BufferedInputStream(s.getInputStream())
        output = BufferedOutputStream(s.getOutputStream(), 32 * 1024)
    }

    /** El nombre no dice nada del teléfono ni de su red. */
    private fun hello() {
        val r = send("EHLO [127.0.0.1]")
        expect(r, 250)
        extensions = r.lines.drop(1).associate { l ->
            l.substringBefore(' ').uppercase() to l.substringAfter(' ', "").trim()
        }
    }

    fun login(user: String, password: String) {
        check(socket is SSLSocket) { "Not encrypted" }
        val methods = extensions["AUTH"].orEmpty().uppercase().split(' ')
        val r = when {
            "PLAIN" in methods -> send("AUTH PLAIN " + b64("\u0000$user\u0000$password"))
            "LOGIN" in methods -> {
                expect(send("AUTH LOGIN"), 334)
                expect(sendSecret(b64(user)), 334)
                sendSecret(b64(password))
            }
            else -> throw SmtpException(0, "The server offers no supported login method")
        }
        if (r.code != 235) {
            throw if (r.code in 400..499) SmtpException(r.code, r.text) else SmtpAuthException(r.code, r.text)
        }
    }

    /** Entrega el mensaje a todos los destinatarios o a ninguno. */
    fun send(from: String, recipients: Collection<String>, message: ByteArray) {
        require(recipients.isNotEmpty()) { "No recipients" }
        val all = recipients + from
        require(all.none { a -> a.any { it <= ' ' || it == '<' || it == '>' || it == '\u007f' } }) { "Bad address" }
        val limit = extensions["SIZE"]?.toLongOrNull() ?: 0
        if (limit > 0 && message.size > limit) throw SmtpException(552, "The message is larger than the server allows ($limit bytes)")

        var options = if ("SIZE" in extensions) " SIZE=${message.size}" else ""
        if (all.any { a -> a.any { it > '~' } }) {
            if ("SMTPUTF8" !in extensions) throw SmtpException(553, "The server does not accept addresses with accents")
            options += " SMTPUTF8"
        }
        if ("8BITMIME" in extensions && message.any { it < 0 }) options += " BODY=8BITMIME"
        expect(send("MAIL FROM:<$from>$options"), 250)
        for (to in recipients.distinct()) {
            val r = send("RCPT TO:<$to>")
            if (r.code != 250 && r.code != 251) {
                send("RSET")
                throw SmtpRecipientException(to, r.code, r.text)
            }
        }
        expect(send("DATA"), 354)
        log.content(LogKind.SEND, who, PROTO, message.size.toLong())
        output.write(stuffed(message))
        output.write(".\r\n".toByteArray())
        output.flush()
        expect(read(), 250)
    }

    private fun send(line: String): Reply {
        require('\r' !in line && '\n' !in line) { "Line break in an SMTP command" }
        log.sent(who, PROTO, line)
        return exchange(line)
    }

    private fun sendSecret(line: String): Reply {
        log.sentSecret(who, PROTO)
        return exchange(line)
    }

    private fun exchange(line: String): Reply {
        output.write((line + "\r\n").toByteArray())
        output.flush()
        return read()
    }

    private fun expect(r: Reply, code: Int) {
        if (r.code != code) throw SmtpException(r.code, r.text)
    }

    private fun read(): Reply {
        val lines = ArrayList<String>()
        while (true) {
            val l = readLine()
            val code = l.take(3).toIntOrNull()?.takeIf { it in 200..599 } ?: throw IOException("Bad SMTP reply")
            if (code >= 400) log.error(who, PROTO, l) else log.received(who, PROTO, l)
            lines += l.drop(4)
            if (l.getOrNull(3) != '-') return Reply(code, lines)
            if (lines.size > 200) throw IOException("SMTP reply too long")
        }
    }

    private fun readLine(): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) throw EOFException("Connection closed by the server")
            if (c == '\n'.code) return String(out.toByteArray(), Charsets.UTF_8).trimEnd('\r')
            if (out.size() > 8192) throw IOException("SMTP line too long")
            out.write(c)
        }
    }

    override fun close() {
        val s = socket ?: return
        socket = null
        runCatching { s.close() }
    }

    fun quit() {
        if (socket != null) runCatching { send("QUIT") }
        close()
    }

    companion object {
        private const val PROTO = "SMTP"

        private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())

        /** Fines de línea CRLF, punto duplicado al principio de cada línea y CRLF al final. */
        fun stuffed(message: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(message.size + message.size / 50 + 16)
            var start = true
            var i = 0
            while (i < message.size) {
                val b = message[i++].toInt()
                if (b == '\r'.code || b == '\n'.code) {
                    if (b == '\r'.code && i < message.size && message[i].toInt() == '\n'.code) i++
                    out.write('\r'.code)
                    out.write('\n'.code)
                    start = true
                    continue
                }
                if (start && b == '.'.code) out.write('.'.code)
                out.write(b)
                start = false
            }
            if (!start) {
                out.write('\r'.code)
                out.write('\n'.code)
            }
            return out.toByteArray()
        }
    }
}
