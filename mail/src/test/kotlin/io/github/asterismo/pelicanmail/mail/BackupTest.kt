/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/** El respaldo tiene que ser el mismo que el del escritorio: se prueba con el tar y el gpg de verdad. */
class BackupTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class Index : MessageIndex {
        val rows = HashMap<String, MutableMap<Long, MessageRow>>()
        val validity = HashMap<String, Long>()
        override fun uidValidity(account: String, raw: String) = validity["$account/$raw"] ?: 0
        override fun known(account: String, raw: String) =
            rows["$account/$raw"].orEmpty().mapValues { MessageIndex.Known(it.value.flags, it.value.full) }
        override fun put(account: String, raw: String, rows: List<MessageRow>) =
            rows.forEach { this.rows.getOrPut("$account/$raw") { HashMap() }[it.uid] = it }
        override fun setFlags(account: String, raw: String, flags: Map<Long, String>) = error("no")
        override fun remove(account: String, raw: String, uids: Collection<Long>) = error("no")
        override fun reset(account: String, raw: String, uidValidity: Long) {
            rows.remove("$account/$raw")
            validity["$account/$raw"] = uidValidity
        }
        override fun rename(account: String, from: String, to: String) = error("no")
    }

    private val acc = "cuenta-1"
    private val long = "INBOX/" + "Una carpeta con un nombre bien largo ".repeat(4).trim()
    private val message = "From: Ana <ana@example.org>\r\nTo: b@example.org\r\nSubject: =?utf-8?Q?A=C3=B1o?=\r\nDate: Tue, 29 Dec 2026 10:00:00 +0000\r\n\r\nhola\r\n"
    private val folders = mapOf(
        acc to listOf(ImapFolder("INBOX", '/', emptySet()) to 1, ImapFolder(long, '/', setOf("\\sent")) to 0, ImapFolder("x", '/', setOf("\\noselect")) to 0),
    )
    private val config = mapOf(
        "accounts.conf" to "[cuenta-1]\nnombre=Ñandú\n".toByteArray(), "passwords" to "[cuenta-1]\nentrada=se\\\\creta\n".toByteArray(),
        "openpgp/AB.asc" to "clave".toByteArray(),
    )

    private fun data(): Pair<File, Index> {
        val dir = tmp.newFolder("datos-" + System.nanoTime())
        val c = MailCache(dir)
        val index = Index()
        c.saveFull(acc, "INBOX", 7, "S", message.toByteArray())
        c.saveHeaders(acc, "INBOX", 9, 5000, 2, message.substringBefore("\r\nhola").toByteArray())
        c.saveFull(acc, long, 1, "", message.toByteArray())
        c.saveState(acc, "INBOX", 42, 10, mapOf(7L to "S", 9L to ""))
        c.saveState(acc, long, 43, 2, mapOf(1L to ""))
        File(dir, "libreta").writeText("[contacto1]\ncorreo=a@b.c\n")
        Backup(dir).rebuild(acc, index)
        return dir to index
    }

    private fun export(passphrase: String?, messages: Boolean = true): ByteArray {
        val (dir, index) = data()
        // Marcado después de la última sincronización.
        index.rows.getValue("$acc/INBOX").let { it[9] = it.getValue(9).copy(flags = "F") }
        val out = ByteArrayOutputStream()
        Backup(dir).export(out, config, folders, index.takeIf { messages }, Backup.readme("hoy", true, messages, passphrase != null), passphrase)
        return out.toByteArray()
    }

    private fun run(vararg command: String, input: ByteArray = ByteArray(0)): Pair<Int, ByteArray> {
        val p = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val feeder = Thread { runCatching { p.outputStream.use { it.write(input) } } }.apply { start() }
        val out = p.inputStream.readBytes()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        feeder.join()
        return p.exitValue() to out
    }

    private fun check(staging: File) {
        assertEquals("Ñandú", KeyFile.load(File(staging, "config/accounts.conf")).string(acc, "nombre"))
        assertEquals("se\\creta", KeyFile.load(File(staging, "config/passwords")).string(acc, "entrada"))
        assertEquals("clave", File(staging, "config/openpgp/AB.asc").readText())
        val b = Backup(File(staging, "datos"))
        assertEquals(folders.getValue(acc), b.folders(acc))
        val index = Index()
        b.rebuild(acc, index)
        assertEquals(42, index.uidValidity(acc, "INBOX"))
        assertEquals(43, index.uidValidity(acc, long))
        val rows = index.rows.getValue("$acc/INBOX")
        assertEquals(setOf(7L, 9L), rows.keys)
        assertEquals(listOf("S", true, "Año"), rows.getValue(7).let { listOf(it.flags, it.full, it.subject) })
        assertEquals(listOf("F", false, 5000L, 2), rows.getValue(9).let { listOf(it.flags, it.full, it.size, it.attachments) })
        assertEquals(message, MailCache(File(staging, "datos")).full(acc, long, 1, "")!!.readText())
    }

    @Test
    fun `ida y vuelta, con frase y sin frase`() {
        for (pass in listOf(null, "una frase larga ñ")) {
            val bytes = export(pass)
            val s = tmp.newFolder()
            Backup.open(ByteArrayInputStream(bytes), s, pass)
            check(s)
        }
        val s = tmp.newFolder()
        Backup.open(ByteArrayInputStream(export(null, messages = false)), s, null)
        assertFalse(File(s, "datos/$acc").exists())
        assertTrue(File(s, "datos/libreta").isFile)
    }

    @Test
    fun `el escritorio abre los de Android`() {
        val bytes = export("una frase larga ñ")
        val pass = tmp.newFile().apply { writeText("una frase larga ñ\n") }
        val home = java.nio.file.Files.createTempDirectory("gpg").toFile()
        try {
            val (code, gz) = run(
                "gpg", "--homedir", home.path, "--batch", "--quiet", "--pinentry-mode", "loopback", "--passphrase-file", pass.path, "-d", input = bytes,
            )
            assertEquals(0, code)
            val s = tmp.newFolder()
            assertEquals(0, run("tar", "-C", s.path, "-xzf", "-", "--no-same-owner", input = gz).first)
            check(s)
            assertTrue("gpg -d" in File(s, "LEEME.txt").readText())
        } finally {
            run("gpgconf", "--homedir", home.path, "--kill", "all")
            home.deleteRecursively()
        }
    }

    @Test
    fun `Android abre los del escritorio`() {
        // Como lo arma backup.c: enlaces seguidos con -h y gpg --symmetric.
        val (dir, _) = data()
        KeyFile.writeAtomic(File(dir, "$acc/carpetas"), Backup.folderList(folders.getValue(acc)).toString().toByteArray())
        File(dir, "$acc/INBOX/.estado").let { f -> f.writeText(f.readText().replace("9=", "9=F")) }
        File(dir, "local/Enviados/cur").mkdirs()
        File(dir, "local/Enviados/cur/1").writeText("x")
        val root = tmp.newFolder()
        val conf = tmp.newFolder()
        config.forEach { (n, d) -> File(conf, n).apply { parentFile.mkdirs() }.writeBytes(d) }
        java.nio.file.Files.createSymbolicLink(File(root, "config").toPath(), conf.toPath())
        java.nio.file.Files.createSymbolicLink(File(root, "datos").toPath(), dir.toPath())
        File(root, "LEEME.txt").writeText("x")
        val home = java.nio.file.Files.createTempDirectory("gpg").toFile()
        try {
            for (format in listOf("gnu", "pax")) {
                val (code, gz) = run("tar", "-C", root.path, "--format=$format", "-chzf", "-", "LEEME.txt", "config", "datos")
                assertEquals(0, code)
                val plain = tmp.newFolder()
                Backup.open(ByteArrayInputStream(gz), plain, null)
                check(plain)
                assertFalse(File(plain, "datos/local").exists())
                val pass = tmp.newFile().apply { writeText("una frase larga\n") }
                val (c2, enc) = run(
                    "gpg", "--homedir", home.path, "--batch", "--yes", "--quiet", "--pinentry-mode", "loopback", "--passphrase-file", pass.path,
                    "--symmetric", "--cipher-algo", "AES256", input = gz,
                )
                assertEquals(0, c2)
                val s = tmp.newFolder()
                Backup.open(ByteArrayInputStream(enc), s, "una frase larga")
                check(s)
                assertThrows(BackupLockedException::class.java) { Backup.open(ByteArrayInputStream(enc), tmp.newFolder(), null) }
                assertThrows(BackupPassphraseException::class.java) { Backup.open(ByteArrayInputStream(enc), tmp.newFolder(), "otra") }
                enc[enc.size / 2] = (enc[enc.size / 2].toInt() xor 1).toByte()
                assertThrows(BackupPassphraseException::class.java) { Backup.open(ByteArrayInputStream(enc), tmp.newFolder(), "una frase larga") }
            }
        } finally {
            run("gpgconf", "--homedir", home.path, "--kill", "all")
            home.deleteRecursively()
        }
    }

    @Test
    fun `lo que no es un respaldo se rechaza`() {
        fun gz(block: (TarWriter) -> Unit) = ByteArrayOutputStream().also { o ->
            GZIPOutputStream(o).use { z -> TarWriter(z).apply(block).finish() }
        }.toByteArray()
        fun open(b: ByteArray): File = tmp.newFolder().also { Backup.open(ByteArrayInputStream(b), it, "x") }
        val ok = "config/accounts.conf"
        open(gz { it.file(ok, ByteArray(0)) })
        for (bad in listOf(
            "hola".toByteArray(), ByteArray(0), byteArrayOf(0x1f, 0x8b.toByte(), 1, 2, 3), gz { it.file("otra/cosa", ByteArray(3)) },
            gz { it.file(ok, ByteArray(0)); it.file("datos/cuenta-1/../../../x", ByteArray(1)) }, gz { it.file("/" + ok, ByteArray(0)) },
            gz { it.file(ok, ByteArray(600)) }.let { it.copyOf(it.size - 12) },
        )) assertThrows(NotBackupException::class.java) { open(bad) }
        // Un enlace simbólico podría hacer escribir afuera.
        val root = tmp.newFolder()
        File(root, "config").mkdirs()
        java.nio.file.Files.createSymbolicLink(File(root, "config/accounts.conf").toPath(), File("/etc/passwd").toPath())
        val link = run("tar", "-C", root.path, "-czf", "-", "config").second
        assertThrows(NotBackupException::class.java) { open(link) }
        // Lo desconocido se ignora sin escribirlo.
        val s = open(gz { it.file(ok, ByteArray(2)); it.file("config/claves", ByteArray(2)); it.file("datos/raro", ByteArray(700)) })
        assertArrayEquals(arrayOf("accounts.conf"), File(s, "config").list())
        assertFalse(File(s, "datos").exists())
    }
}
