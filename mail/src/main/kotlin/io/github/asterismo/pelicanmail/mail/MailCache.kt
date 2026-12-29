/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import java.io.File
import java.io.IOException

/**
 * Los mensajes bajados, en la misma estructura que la copia local del escritorio, así el
 * respaldo los pasa sin convertir:
 *
 *   cuenta-N/CARPETA/cur/UID:2,MARCAS   mensajes completos (Maildir)
 *   cuenta-N/CARPETA/.encabezados/UID   solo encabezados, con el tamaño y los adjuntos al principio
 *   cuenta-N/CARPETA/.estado            validez de los UID y marcas
 */
class MailCache(private val root: File) {

    fun accountDir(account: String) = File(root, account)

    fun folderDir(account: String, raw: String) = File(accountDir(account), escape(raw))

    fun saveFull(account: String, raw: String, uid: Long, flags: String, data: ByteArray) {
        val dir = folderDir(account, raw)
        write(dir, "cur", "$uid:2,$flags", data)
        fullFiles(dir, uid).filter { it.name != "$uid:2,$flags" }.forEach { it.delete() }
        File(dir, ".encabezados/$uid").delete()
    }

    fun saveHeaders(account: String, raw: String, uid: Long, size: Long, attachments: Int, data: ByteArray) {
        val head = "X-PelicanMail-Size: $size\r\nX-PelicanMail-Adjuntos: $attachments\r\n"
        write(folderDir(account, raw), ".encabezados", uid.toString(), head.toByteArray() + data)
    }

    /** El mensaje completo; null si solo están los encabezados o no está. */
    fun full(account: String, raw: String, uid: Long, flags: String): File? {
        val dir = folderDir(account, raw)
        // Lo normal es que el nombre coincida; si no, se busca por el UID.
        return File(dir, "cur/$uid:2,$flags").takeIf { it.isFile } ?: fullFiles(dir, uid).firstOrNull()
    }

    fun setFlags(account: String, raw: String, uid: Long, old: String, new: String) {
        if (old == new) return
        val f = full(account, raw, uid, old) ?: return
        f.renameTo(File(f.parentFile, "$uid:2,$new"))
    }

    fun remove(account: String, raw: String, uid: Long, flags: String) {
        full(account, raw, uid, flags)?.delete()
        File(folderDir(account, raw), ".encabezados/$uid").delete()
    }

    fun saveState(account: String, raw: String, uidValidity: Long, uidNext: Long, flags: Map<Long, String>) {
        val kf = KeyFile()
        flags.toSortedMap().forEach { (uid, f) -> kf.set("marcas", uid.toString(), f) }
        kf.set("estado", "uidvalidity", uidValidity)
        kf.set("estado", "uidnext", uidNext)
        kf.set("estado", "encabezados_v", 2)
        kf.save(File(folderDir(account, raw), ".estado"))
    }

    fun clear(account: String, raw: String) {
        folderDir(account, raw).deleteRecursively()
    }

    fun rename(account: String, from: String, to: String) {
        val target = folderDir(account, to)
        if (!target.exists()) folderDir(account, from).renameTo(target)
    }

    fun removeAccount(account: String) {
        accountDir(account).deleteRecursively()
    }

    private fun fullFiles(dir: File, uid: Long): List<File> =
        File(dir, "cur").listFiles { f -> f.name.substringBefore(':') == uid.toString() }.orEmpty().toList()

    private fun write(dir: File, sub: String, name: String, data: ByteArray) {
        for (d in listOf("cur", "new", "tmp", ".encabezados")) File(dir, d).mkdirs()
        val tmp = File(dir, "tmp/$name")
        tmp.writeBytes(data)
        if (!tmp.renameTo(File(dir, "$sub/$name"))) {
            tmp.delete()
            throw IOException("Could not save the message")
        }
    }

    companion object {
        /** Como g_uri_escape_string: «/» → «%2F». Un nombre de solo puntos no puede salir de la carpeta. */
        fun escape(raw: String): String {
            if (raw.isNotEmpty() && raw.all { it == '.' }) return raw.map { "%2E" }.joinToString("")
            return raw.toByteArray().joinToString("") { b ->
                val c = b.toInt().toChar()
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") c.toString() else "%%%02X".format(b)
            }
        }
    }
}
