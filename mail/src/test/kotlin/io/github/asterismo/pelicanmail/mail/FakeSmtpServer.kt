/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.BufferedReader
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** Servidor SMTP de mentira, con TLS de verdad. Usuario «ana», contraseña «prueba». */
class FakeSmtpServer(
    private val security: Security,
    private val auth: String = "PLAIN LOGIN",
    private val offerStartTls: Boolean = true,
    private val inject: String = "",
) : AutoCloseable {
    class Delivery(val from: String, val to: List<String>, val data: String)

    val deliveries = CopyOnWriteArrayList<Delivery>()
    val commands = CopyOnWriteArrayList<String>()
    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { s.use { serve(it) } } }
            }
        }
    }

    private fun tls(s: Socket): SSLSocket = (context.socketFactory.createSocket(s, null, s.port, true) as SSLSocket).apply {
        useClientMode = false
        startHandshake()
    }

    private fun serve(raw: Socket) {
        var s: Socket = if (security == Security.TLS) tls(raw) else raw
        var r: BufferedReader = s.getInputStream().bufferedReader()
        fun say(t: String) = s.getOutputStream().run { write("$t\r\n".toByteArray()); flush() }
        var from = ""
        val to = ArrayList<String>()
        var logged = false
        say("220 prueba")
        while (true) {
            val l = r.readLine() ?: return
            commands += l
            val up = l.uppercase()
            when {
                up.startsWith("EHLO") -> {
                    val secure = s is SSLSocket
                    say("250-prueba")
                    if (!secure && offerStartTls) say("250-STARTTLS")
                    if (secure) say("250-AUTH $auth")
                    say("250-8BITMIME")
                    say("250 SIZE 10000")
                }
                up == "STARTTLS" -> {
                    s.getOutputStream().run { write("220 dale\r\n$inject".toByteArray()); flush() }
                    s = tls(raw)
                    r = s.getInputStream().bufferedReader()
                }
                up.startsWith("AUTH PLAIN ") -> {
                    logged = String(Base64.getDecoder().decode(l.drop(11))) == "\u0000ana\u0000prueba"
                    say(if (logged) "235 ok" else "535 5.7.8 clave incorrecta")
                }
                up == "AUTH LOGIN" -> {
                    say("334 VXNlcm5hbWU6")
                    val u = String(Base64.getDecoder().decode(r.readLine()))
                    say("334 UGFzc3dvcmQ6")
                    val p = String(Base64.getDecoder().decode(r.readLine()))
                    logged = u == "ana" && p == "prueba"
                    say(if (logged) "235 ok" else "535 5.7.8 clave incorrecta")
                }
                up.startsWith("MAIL FROM:") -> {
                    from = l.substringAfter('<').substringBefore('>')
                    to.clear()
                    say(if (logged) "250 ok" else "530 falta entrar")
                }
                up.startsWith("RCPT TO:") -> {
                    val a = l.substringAfter('<').substringBefore('>')
                    if (a.startsWith("nadie")) say("550-5.1.1 no existe\r\n550 5.1.1 ese usuario") else {
                        to += a
                        say("250 ok")
                    }
                }
                up == "DATA" -> {
                    say("354 dale")
                    val data = StringBuilder()
                    while (true) {
                        val d = r.readLine() ?: return
                        if (d == ".") break
                        data.append(d.removePrefix(".")).append("\r\n")
                    }
                    deliveries += Delivery(from, to.toList(), data.toString())
                    say("250 aceptado")
                }
                up == "QUIT" -> return say("221 chau")
                else -> say("250 ok")
            }
        }
    }

    override fun close() = server.close()

    companion object {
        /** Un certificado recién hecho para «localhost», para no guardar una clave privada en el repo. */
        private val store: KeyStore by lazy {
            val dir = Files.createTempDirectory("pelicanmail").toFile()
            val f = File(dir, "smtp.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val p = ProcessBuilder(
                keytool, "-genkeypair", "-keyalg", "EC", "-alias", "smtp", "-dname", "CN=localhost",
                "-ext", "san=dns:localhost", "-storetype", "PKCS12", "-storepass", "prueba", "-keystore", f.path,
            ).redirectErrorStream(true).start()
            val said = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { said }
            KeyStore.getInstance("PKCS12").apply { f.inputStream().use { load(it, "prueba".toCharArray()) } }
                .also { dir.deleteRecursively() }
        }

        private val context: SSLContext by lazy {
            val k = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, "prueba".toCharArray()) }
            SSLContext.getInstance("TLS").apply { init(k.keyManagers, null, null) }
        }

        val trust by lazy {
            Tls.trustOf(KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("smtp", store.getCertificate("smtp"))
            })
        }
    }
}
