/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.pgpainless.PGPainless
import org.pgpainless.algorithm.CompressionAlgorithm
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.util.Passphrase
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Está cifrado y no se dio la frase. */
class BackupLockedException : IOException("Encrypted backup")

/** La frase no es esa, o el archivo está dañado: no hay forma de distinguirlo. */
class BackupPassphraseException(cause: Throwable? = null) : IOException("Wrong passphrase or damaged file", cause)

class NotBackupException(cause: Throwable? = null) : IOException("Not a PelicanMail backup", cause)

/**
 * El respaldo del escritorio (ver backup.c): un .tar.gz con LEEME.txt, config/ y datos/, cifrado
 * si se quiere con una frase, como «gpg --symmetric». Los dos programas abren los del otro.
 */
class Backup(private val data: File) {
    private val cache = MailCache(data)

    /**
     * Escribe el respaldo en [out], que queda abierto. [config] son los archivos de config/ ya
     * armados; de los mensajes van los de [accounts], con su lista de carpetas.
     */
    fun export(
        out: OutputStream, config: Map<String, ByteArray>, accounts: Map<String, List<Pair<ImapFolder, Int>>>, index: MessageIndex?,
        readme: String, passphrase: String?, progress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val messages = if (index == null) emptyList() else accounts.keys.flatMap { files(it) }
        val shield = NoClose(out)
        val outer: OutputStream = if (passphrase == null) shield else encrypt(shield, passphrase)
        outer.use { cipher ->
            GZIPOutputStream(BufferedOutputStream(cipher, 64 * 1024), 64 * 1024).use { gz ->
                val tar = TarWriter(gz)
                tar.file("LEEME.txt", readme.toByteArray())
                tar.directory("config")
                for ((name, content) in config) tar.file("config/$name", content)
                tar.directory("datos")
                for (name in LOOSE) File(data, name).takeIf { it.isFile }?.let { tar.file("datos/$name", it.readBytes(), it.lastModified()) }
                if (index != null) {
                    for ((id, folders) in accounts) tar.file("datos/$id/$FOLDERS", folderList(folders).toString().toByteArray())
                }
                messages.forEachIndexed { i, (path, f) ->
                    // La sincronización sigue andando: lo que se borró o cambió de nombre mientras tanto no va.
                    val bytes = try {
                        if (f.name == STATE && index != null) freshState(f, path, index) else f.readBytes()
                    } catch (_: IOException) {
                        null
                    }
                    if (bytes != null) tar.file("datos/$path", bytes, f.lastModified())
                    progress(i + 1, messages.size)
                }
                tar.finish()
            }
        }
    }

    /** Los archivos de la copia local de una cuenta, con su lugar en el respaldo. */
    private fun files(account: String): List<Pair<String, File>> =
        cache.accountDir(account).listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.flatMap { dir ->
            val base = "$account/${dir.name}"
            listOf(".encabezados", "cur").flatMap { sub -> File(dir, sub).listFiles().orEmpty().sortedBy { it.name }.map { "$base/$sub/${it.name}" to it } } +
                listOf(File(dir, STATE)).filter { it.isFile }.map { "$base/$STATE" to it }
        }

    /** El estado guardado, con las marcas de ahora. */
    private fun freshState(f: File, path: String, index: MessageIndex): ByteArray {
        val kf = KeyFile.load(f)
        val (account, folder) = path.split('/')
        index.known(account, Html.percent(folder)).forEach { (uid, k) -> kf.set("marcas", uid.toString(), k.flags) }
        return kf.toString().toByteArray()
    }

    private fun encrypt(out: OutputStream, passphrase: String): OutputStream {
        val api = PGPainless.getInstance()
        val e = EncryptionOptions.encryptDataAtRest(api).addMessagePassphrase(Passphrase.fromPassword(passphrase))
            .overrideEncryptionAlgorithm(SymmetricKeyAlgorithm.AES_256)
        val o = ProducerOptions.encrypt(e).setAsciiArmor(false).overrideCompressionAlgorithm(CompressionAlgorithm.UNCOMPRESSED)
        return api.generateMessage().onOutputStream(out).withOptions(o)
    }

    companion object {
        const val PASSWORDS = "passwords"
        const val KEYS = "openpgp"
        private const val FOLDERS = "carpetas"
        private const val STATE = ".estado"
        private val LOOSE = listOf("libreta", "direcciones")

        /** Lo que se usa de un respaldo. Lo demás, como las carpetas locales del escritorio, se saltea. */
        private val WANTED = listOf(
            Regex("config/(accounts\\.conf|pelicanmail\\.conf|passwords)"),
            Regex("config/openpgp/[A-Za-z0-9.-]+"),
            Regex("datos/(libreta|direcciones)"),
            Regex("datos/cuenta-\\d+/(carpetas|[^/]+/(\\.estado|(cur|\\.encabezados)/[^/]+))"),
        )

        fun readme(date: String, passwords: Boolean, messages: Boolean, encrypted: Boolean) =
            "Respaldo de PelicanMail ($date)\n\n" +
                "config/  va en ~/.config/pelicanmail\n" +
                "datos/   va en ~/.local/share/pelicanmail\n\n" +
                "Contraseñas: ${if (passwords) "sí" else "no"}. Copia de los mensajes: ${if (messages) "sí" else "no"}.\n\n" +
                "Se restaura con PelicanMail: Archivo → Importar…\n" +
                "A mano: ${if (encrypted) "gpg -d ARCHIVO | tar xz" else "tar xzf ARCHIVO"}\n"

        /**
         * Abre un respaldo en [staging], una carpeta vacía. Si algo falla, lo que haya ahí no vale:
         * recién al llegar al final se sabe que lo cifrado está sano.
         */
        fun open(input: InputStream, staging: File, passphrase: String?, progress: (files: Int) -> Unit = {}) {
            val file = BufferedInputStream(input, 64 * 1024)
            file.mark(2)
            val first = file.read()
            val second = file.read()
            file.reset()
            val plain = first == 0x1f && second == 0x8b
            // Un paquete OpenPGP empieza con el bit alto; en texto, con un guion.
            if (!plain && (first < 0 || (first and 0x80 == 0 && first != '-'.code))) throw NotBackupException()
            if (!plain && passphrase == null) throw BackupLockedException()
            try {
                if (plain) extract(file, staging, progress) else decrypt(file, passphrase!!).use { extract(it, staging, progress) }
            } catch (e: DiskException) {
                throw e.cause
            } catch (e: NotBackupException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw if (plain) NotBackupException(e) else BackupPassphraseException(e)
            }
            if (!File(staging, "config/accounts.conf").isFile) throw NotBackupException()
        }

        private fun decrypt(input: InputStream, passphrase: String): InputStream = PGPainless.getInstance().processMessage().onInputStream(input)
            .withOptions(ConsumerOptions.get().addMessagePassphrase(Passphrase.fromPassword(passphrase)))

        private class DiskException(override val cause: IOException) : IOException(cause)

        private fun extract(input: InputStream, staging: File, progress: (Int) -> Unit) {
            val gz = GZIPInputStream(input, 64 * 1024)
            val tar = TarReader(gz)
            var count = 0
            while (true) {
                val e = tar.next() ?: break
                val path = e.path.removePrefix("./")
                if (path.startsWith("/") || path.split('/').any { it == ".." } || '\u0000' in path) throw NotBackupException()
                if (e.directory || WANTED.none { it.matches(path) }) continue
                val target = File(staging, path)
                val out = try {
                    target.parentFile?.mkdirs()
                    target.outputStream()
                } catch (x: IOException) {
                    throw DiskException(x)
                }
                out.use { o ->
                    tar.copyTo(object : OutputStream() {
                        override fun write(b: Int) = o.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) = try {
                            o.write(b, off, len)
                        } catch (x: IOException) {
                            throw DiskException(x)
                        }
                    })
                }
                target.setLastModified(e.modified)
                progress(++count)
            }
            // Hasta el final de verdad: ahí se comprueba que nada cambió.
            val rest = ByteArray(8192)
            while (gz.read(rest) >= 0) Unit
            while (input.read(rest) >= 0) Unit
        }

        fun folderList(folders: List<Pair<ImapFolder, Int>>): KeyFile {
            val kf = KeyFile()
            for ((f, unread) in folders) {
                val g = MailCache.escape(f.raw)
                kf.set(g, "nombre", f.name)
                kf.set(g, "separador", f.delimiter?.toString().orEmpty())
                kf.set(g, "noselect", !f.selectable)
                SPECIAL.entries.firstOrNull { it.key in f.attributes }?.let { kf.set(g, "especial", it.value) }
                kf.set(g, "no_leidos", unread)
            }
            return kf
        }

        private val SPECIAL = listOf("\\Sent", "\\Drafts", "\\Trash", "\\Junk", "\\Archive", "\\All", "\\Flagged").associateBy { it.lowercase() }

        fun readFolders(kf: KeyFile): List<Pair<ImapFolder, Int>> = kf.groupNames.map { g ->
            val attributes = setOfNotNull(
                "\\noselect".takeIf { kf.boolean(g, "noselect") == true }, kf.string(g, "especial")?.lowercase()?.takeIf { it.isNotEmpty() },
            )
            ImapFolder(Html.percent(g), kf.string(g, "separador")?.firstOrNull(), attributes) to (kf.int(g, "no_leidos") ?: 0)
        }
    }

    /** Las carpetas que tenía esa cuenta cuando se hizo el respaldo. */
    fun folders(account: String): List<Pair<ImapFolder, Int>> = readFolders(KeyFile.load(File(cache.accountDir(account), FOLDERS)))

    /** Vuelve a armar el índice de una cuenta con lo que hay en su copia local. */
    fun rebuild(account: String, index: MessageIndex) {
        for (dir in cache.accountDir(account).listFiles().orEmpty().filter { it.isDirectory }) {
            val raw = Html.percent(dir.name)
            val state = KeyFile.load(File(dir, STATE))
            val validity = state.long("estado", "uidvalidity") ?: 0
            if (validity == 0L) {
                // Sin eso no se sabe de qué mensajes son: se vuelven a bajar.
                dir.deleteRecursively()
                continue
            }
            index.reset(account, raw, validity)
            val full = File(dir, "cur").listFiles().orEmpty().associateBy { it.name.substringBefore(':').toLongOrNull() }
            val headers = File(dir, ".encabezados").listFiles().orEmpty().associateBy { it.name.toLongOrNull() }
            for (batch in (full.keys + headers.keys).filterNotNull().chunked(100)) {
                index.put(account, raw, batch.map { uid ->
                    val whole = full[uid]
                    val f = whole ?: headers.getValue(uid)
                    val data = f.readBytes()
                    val letters = state.string("marcas", uid.toString()) ?: whole?.name?.substringAfter(":2,", "").orEmpty()
                    val flags = letters.filter { it in "DFRST" }.map { Flags.imap(it) }.toSet()
                    if (whole != null) {
                        val row = MessageRow.of(ImapMessage(uid, flags, f.length(), 0, null, data), f.lastModified(), full = true)
                        // El nombre lleva las marcas: tienen que ser las mismas.
                        cache.setFlags(account, raw, uid, whole.name.substringAfter(":2,", ""), row.flags)
                        row
                    } else {
                        val h = MimePart.parseHeaders(data).first
                        val size = h["X-PelicanMail-Size"]?.trim()?.toLongOrNull() ?: 0
                        MessageRow.of(
                            ImapMessage(uid, flags, size, 0, h["X-PelicanMail-Adjuntos"]?.trim()?.toIntOrNull(), data), f.lastModified(), full = false,
                        )
                    }
                })
            }
        }
    }

    private class NoClose(private val out: OutputStream) : OutputStream() {
        override fun write(b: Int) = out.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun flush() = out.flush()
        override fun close() = out.flush()
    }
}
