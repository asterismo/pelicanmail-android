/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class PgpTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val ana = "ana@example.org"
    private val beto = "beto@example.org"

    private fun ring(name: String) = Keyring(tmp.newFolder(name))
    private fun mail(from: String, to: String, bcc: List<String> = emptyList()) = OutgoingMessage(
        Address("", from), listOf(Address("", to)), bcc = bcc.map { Address("", it) }, subject = "Prueba",
        text = "Año nuevo \nFrom acá  \n-- \nfirma", files = listOf(OutgoingFile("a.bin", "application/octet-stream", ByteArray(300) { it.toByte() })),
    )

    private fun send(p: Pgp, m: OutgoingMessage, sign: Boolean, encrypt: Boolean) = MimePart.parse(m.build(entity = p.protect(m, sign, encrypt)))

    @Test
    fun `firma y cifra, ida y vuelta`() {
        val ra = ring("a")
        val rb = ring("b")
        val ka = ra.generate("Ana", ana, "secreta")
        val kb = rb.generate("", beto, "")
        assertEquals(listOf("Ana <$ana>"), ka.userIds)
        assertTrue(ka.canSign && ka.canEncrypt && ka.secret && ka.verified && !ka.revoked)
        assertEquals(0, ka.expires)
        val pa = Pgp(ra) { if (it == ka.fingerprint) "secreta" else null }
        val pb = Pgp(rb) { null }

        // Sin la clave de Beto no se cifra; sin la frase no se firma.
        assertEquals(listOf(beto), assertThrows(MissingKeysException::class.java) { pa.protect(mail(ana, beto), true, true) }.emails)
        assertThrows(LockedKeyException::class.java) { Pgp(ra) { null }.protect(mail(ana, beto), true, false) }
        assertThrows(NoSigningKeyException::class.java) { pa.protect(mail(beto, ana), true, false) }
        ra.import(rb.export(kb.fingerprint)!!.toByteArray())
        assertFalse(ra.get(kb.fingerprint)!!.secret)

        val both = send(pa, mail(ana, beto), sign = true, encrypt = true)
        assertEquals("multipart/encrypted", both.type)
        assertFalse("Año" in String(both.raw) || "a.bin" in String(both.raw))
        val r = pb.open(both)!!
        assertTrue(r.encrypted)
        assertEquals("Año nuevo \nFrom acá  \n-- \nfirma\n", r.content!!.plainText())
        assertEquals("a.bin", r.content!!.attachments().single().fileName)
        val shown = r.content!!.within(both)
        assertEquals("Prueba", shown.headers.text("Subject"))
        assertEquals(ana, shown.headers.addresses("From").single().email)
        assertEquals("a.bin", shown.attachments().single().fileName)
        assertEquals(r.content!!.plainText(), shown.plainText())
        val hidden = MimePart.parse("Subject: el de verdad\nContent-Type: text/html\n\nx".toByteArray()).within(both)
        assertEquals(listOf("el de verdad", "text/html"), listOf(hidden.headers.text("Subject"), hidden.type))
        // Beto todavía no tiene la clave de Ana.
        assertEquals(PgpSignature.Status.MISSING_KEY, r.signature!!.status)
        rb.import(ra.export(ka.fingerprint)!!.toByteArray())
        assertEquals(PgpSignature.Status.UNVERIFIED_KEY, pb.open(both)!!.signature!!.status)
        rb.setVerified(ka.fingerprint, true)
        val good = pb.open(both)!!.signature!!
        assertEquals(PgpSignature.Status.GOOD, good.status)
        assertEquals("Ana <$ana>", good.signer)
        // Ana puede leer su copia, si pone la frase.
        assertNotNull(pa.open(both)!!.content)
        val locked = Pgp(ra) { null }.open(both)!!
        assertEquals(PgpResult.Problem.LOCKED, locked.error)
        assertEquals(ka.fingerprint, locked.locked!!.fingerprint)
        assertTrue(ra.checkPassphrase(ka.fingerprint, "secreta"))
        assertFalse(ra.checkPassphrase(ka.fingerprint, "otra"))

        val signed = send(pa, mail(ana, beto), sign = true, encrypt = false)
        assertEquals(PgpSignature.Status.GOOD, pb.open(signed)!!.signature!!.status)
        val touched = MimePart.parse(String(signed.raw, Charsets.ISO_8859_1).replace("firma", "forma").toByteArray(Charsets.ISO_8859_1))
        assertEquals(PgpSignature.Status.INVALID, pb.open(touched)!!.signature!!.status)
        assertNull(pb.open(send(pa, mail(ana, beto), sign = false, encrypt = false)))
    }

    @Test
    fun `una copia oculta no se delata`() {
        val ra = ring("a")
        val rc = ring("c")
        ra.generate("", ana, "")
        val kb = ra.generate("", beto, "")
        val kc = rc.generate("", "caro@example.org", "")
        ra.import(rc.export(kc.fingerprint)!!.toByteArray())
        val m = send(Pgp(ra) { null }, mail(ana, beto, listOf("caro@example.org")), sign = false, encrypt = true)
        assertNotNull(Pgp(rc) { null }.open(m)!!.content)
        val ids = org.pgpainless.decryption_verification.MessageInspector().determineEncryptionInfoForMessage(String(m.parts[1].bytes())).keyIdentifiers
        assertEquals(1, ids.count { it.isWildcard })
        assertTrue(ids.none { id -> rc.secrets().single().getKey(id) != null && !id.isWildcard })
        assertNotNull(kb)
    }

    @Test
    fun `lo roto no se muestra`() {
        val ra = ring("a")
        ra.generate("", ana, "")
        val p = Pgp(ra) { null }
        val m = send(p, mail(ana, ana), sign = false, encrypt = true)
        val text = String(m.raw, Charsets.ISO_8859_1)
        val lines = text.split("\r\n").toMutableList()
        val at = lines.indexOf("-----BEGIN PGP MESSAGE-----") + 5
        lines[at] = lines[at].reversed()
        val r = p.open(MimePart.parse(lines.joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)))!!
        assertNull(r.content)
        assertNotNull(r.error)
        assertEquals(PgpResult.Problem.NO_KEY, Pgp(ring("vacio")) { null }.open(m)!!.error)
        assertThrows(IOException::class.java) { ra.import("no es una clave".toByteArray()) }
    }

    @Test
    fun `las claves se guardan selladas`() {
        val dir = tmp.newFolder("sellado")
        val x: (ByteArray) -> ByteArray = { d -> ByteArray(d.size) { (d[it].toInt() xor 0x5a).toByte() } }
        val r = Keyring(dir, x, x)
        val k = r.generate("Ana", ana, "")
        val other = ring("otro").let { o -> o.export(o.generate("", beto, "").fingerprint)!! }
        r.import(other.toByteArray())
        r.setVerified(r.forEncryption(beto)!!.fingerprint, true)
        assertThrows(IOException::class.java) { ring("z").import(File(dir, k.fingerprint + ".priv").readBytes()) }
        val again = Keyring(dir, x, x)
        assertEquals(r.all(), again.all())
        assertTrue(again.all().all { it.verified })
        // Volver a importar la pública propia no pisa la privada.
        again.import(again.export(k.fingerprint)!!.toByteArray())
        assertTrue(again.get(k.fingerprint)!!.secret)
        assertTrue(ring("copia").import(again.exportSecret(k.fingerprint)!!.toByteArray()).single().secret)
        again.remove(k.fingerprint)
        assertEquals(1, Keyring(dir, x, x).all().size)
    }

    @Test
    fun `un borrador recuerda si iba cifrado`() {
        val m = OutgoingMessage(Address("", ana), emptyList(), text = "x", draftId = "abc", draftEncrypt = true)
        val c = Composition.draft(MimePart.parse(m.build(withBcc = true)), "x")
        assertTrue(c.encrypt && !c.sign)
        assertEquals("abc", c.draftId)
    }

    // ------------------------------------------------- contra GnuPG de verdad

    private lateinit var home: File

    private fun gpg(vararg args: String, input: ByteArray = ByteArray(0)): Pair<Int, ByteArray> {
        val p = ProcessBuilder(listOf("gpg", "--homedir", home.path, "--batch", "--yes", "--pinentry-mode", "loopback", "--trust-model", "always") + args)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        p.outputStream.use { it.write(input) }
        val out = p.inputStream.readBytes()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        return p.exitValue() to out
    }

    @Test
    fun `se entiende con GnuPG`() {
        // Corta: el socket del agente tiene un largo máximo.
        home = java.nio.file.Files.createTempDirectory("gpg").toFile()
        try {
            for ((type, email) in listOf("rsa3072" to "rsa@example.org", "future-default" to "curva@example.org")) {
                assertEquals(0, gpg("--passphrase", "", "--quick-gen-key", "Pía <$email>", type, "default", "0").first)
                if (type.startsWith("rsa")) {
                    val fpr = String(gpg("--with-colons", "--list-keys", email).second).lines().first { it.startsWith("fpr") }.split(":")[9]
                    assertEquals(0, gpg("--passphrase", "", "--quick-add-key", fpr, type, "encr", "0").first)
                }
                val ours = ring("nuestro-$email")
                val me = ours.generate("Ana", ana, "")
                val p = Pgp(ours) { null }
                val theirs = ours.import(gpg("--armor", "--export", email).second).single()
                assertEquals(listOf(email), theirs.emails)
                ours.setVerified(theirs.fingerprint, true)
                gpg("--import", input = ours.export(me.fingerprint)!!.toByteArray())

                // Lo nuestro lo abre y lo da por bueno.
                val enc = send(p, mail(ana, email), sign = true, encrypt = true)
                val (code, plain) = gpg("--decrypt", input = enc.parts[1].bytes())
                assertEquals(0, code)
                assertEquals("a.bin", MimePart.parse(plain).attachments().single().fileName)
                val signed = send(p, mail(ana, email), sign = true, encrypt = false)
                val sig = File(home, "s.asc").apply { writeBytes(signed.parts[1].bytes()) }
                val body = File(home, "s.txt").apply { writeBytes(signed.parts[0].raw) }
                assertEquals(0, gpg("--verify", sig.path, body.path).first)

                // Lo suyo lo abrimos y lo damos por bueno, en PGP/MIME y suelto en el cuerpo.
                val inner = "Content-Type: text/plain; charset=utf-8\r\n\r\nhola, ñandú\r\n"
                val c = gpg("--armor", "--sign", "--encrypt", "-u", email, "-r", me.fingerprint, input = inner.toByteArray()).second
                val mime = MimePart.parse(
                    ("Content-Type: multipart/encrypted; protocol=\"application/pgp-encrypted\"; boundary=x\n\n--x\nContent-Type: application/pgp-encrypted\n\n" +
                        "Version: 1\n\n--x\nContent-Type: application/octet-stream\n\n${String(c)}\n--x--\n").toByteArray(),
                )
                val r = p.open(mime)!!
                assertEquals("hola, ñandú\n", r.content!!.plainText())
                assertEquals(PgpSignature.Status.GOOD, r.signature!!.status)
                val loose = gpg("--armor", "--sign", "--encrypt", "-u", email, "-r", me.fingerprint, input = "suelto ñ".toByteArray()).second
                val i = p.open(MimePart.parse("Content-Type: text/plain\n\nMirá:\n\n${String(loose)}\nChau\n".toByteArray()))!!
                assertEquals("Mirá:\n\nsuelto ñ\nChau\n", i.inlineText)
                assertEquals(PgpSignature.Status.GOOD, i.signature!!.status)
                val clear = gpg("--clear-sign", "-u", email, input = "- lista\nclaro\n".toByteArray()).second
                val cs = p.open(MimePart.parse("Content-Type: text/plain\n\n${String(clear)}".toByteArray()))!!
                assertEquals(PgpSignature.Status.GOOD, cs.signature!!.status)
                assertEquals("- lista\nclaro\n", cs.inlineText)
                assertFalse(cs.encrypted)
            }
            // Una clave privada con frase, traída de GnuPG.
            gpg("--passphrase", "la frase", "--quick-gen-key", "Pía <frase@example.org>", "future-default", "default", "0")
            val own = ring("traida")
            val k = own.import(gpg("--armor", "--passphrase", "la frase", "--export-secret-keys", "frase@example.org").second).single()
            assertTrue(k.secret && own.isLocked(k.fingerprint) && own.checkPassphrase(k.fingerprint, "la frase"))
            val c = gpg("--armor", "--encrypt", "-r", "frase@example.org", input = "x".toByteArray()).second
            val m = MimePart.parse("Content-Type: text/plain\n\n${String(c)}".toByteArray())
            assertEquals(PgpResult.Problem.LOCKED, Pgp(own) { null }.open(m)!!.error)
            assertEquals("x\n", Pgp(own) { "la frase" }.open(m)!!.inlineText)
        } finally {
            ProcessBuilder("gpgconf", "--homedir", home.path, "--kill", "all").start().waitFor()
            home.deleteRecursively()
        }
    }
}
