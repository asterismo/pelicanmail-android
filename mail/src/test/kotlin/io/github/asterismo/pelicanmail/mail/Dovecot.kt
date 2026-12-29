/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assume.assumeTrue
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/** El Dovecot de prueba que levanta mail/src/test/dovecot/iniciar.sh. */
object Dovecot {
    const val IMAP = 10143
    const val IMAPS = 10993

    /** No es «localhost» para que el servidor no trate la conexión como local y acepte claves en claro. */
    const val HOST = "127.0.0.2"

    private val dir: String? = System.getenv("DOVECOT_DIR")

    fun require() {
        // En GitHub Actions no se puede saltear: sin servidor, la prueba tiene que fallar.
        if (System.getenv("CI") == null) assumeTrue("Sin DOVECOT_DIR", dir != null)
    }

    fun certificate(name: String): X509Certificate =
        File(checkNotNull(dir) { "Falta DOVECOT_DIR" }, name).inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }

    val trust: X509TrustManager by lazy {
        Tls.trustOf(KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("ca", certificate("ca.pem"))
        })
    }

}
