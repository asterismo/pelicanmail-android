/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.asterismo.pelicanmail.mail.Address
import io.github.asterismo.pelicanmail.mail.ImapFolder
import io.github.asterismo.pelicanmail.mail.MessageIndex
import io.github.asterismo.pelicanmail.mail.MessageRow

/** Un mensaje de la lista, con la cuenta y la carpeta donde está. */
data class MailItem(val account: String, val raw: String, val row: MessageRow)

data class FolderRow(val account: String, val folder: ImapFolder, val unread: Int)

/**
 * El índice: carpetas y la fila de cada mensaje. Los mensajes en sí están en archivos (MailCache)
 * y las cuentas en accounts.conf, así que esto siempre se puede volver a armar.
 */
class Store(context: Context, name: String? = "pelicanmail.db") :
    SQLiteOpenHelper(context, name, null, 1), MessageIndex {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE folder (
                account TEXT NOT NULL, raw TEXT NOT NULL, delimiter TEXT NOT NULL DEFAULT '',
                attributes TEXT NOT NULL DEFAULT '', unread INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (account, raw))""",
        )
        db.execSQL(
            """CREATE TABLE sync (
                account TEXT NOT NULL, raw TEXT NOT NULL, uidvalidity INTEGER NOT NULL,
                PRIMARY KEY (account, raw))""",
        )
        db.execSQL(
            """CREATE TABLE message (
                account TEXT NOT NULL, raw TEXT NOT NULL, uid INTEGER NOT NULL, flags TEXT NOT NULL,
                size INTEGER NOT NULL, attachments INTEGER NOT NULL, full INTEGER NOT NULL, date INTEGER NOT NULL,
                from_name TEXT NOT NULL, from_email TEXT NOT NULL, recipients TEXT NOT NULL,
                subject TEXT NOT NULL, crypto TEXT NOT NULL,
                PRIMARY KEY (account, raw, uid))""",
        )
        db.execSQL("CREATE INDEX message_date ON message (account, raw, date)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Primera versión del esquema: todavía no hay nada que migrar.
    }

    // ---------------------------------------------------------------- carpetas

    fun folders(): List<FolderRow> =
        readableDatabase.rawQuery("SELECT * FROM folder", null).use { c ->
            c.map {
                FolderRow(
                    c.str("account"),
                    ImapFolder(c.str("raw"), c.str("delimiter").firstOrNull(), c.str("attributes").split(' ').filter { it.isNotEmpty() }.toSet()),
                    c.int("unread"),
                )
            }
        }

    /** Reemplaza la lista; lo guardado de las carpetas que ya no existen se va. Devuelve cuáles eran. */
    fun replaceFolders(account: String, folders: List<Pair<ImapFolder, Int>>): List<String> {
        val before = folders().filter { it.account == account }.map { it.folder.raw }
        val gone = before - folders.map { it.first.raw }.toSet()
        writableDatabase.transaction {
            delete("folder", "account = ?", arrayOf(account))
            for ((f, unread) in folders) {
                insertWithOnConflict("folder", null, ContentValues().apply {
                    put("account", account); put("raw", f.raw); put("delimiter", f.delimiter?.toString().orEmpty())
                    put("attributes", f.attributes.joinToString(" ")); put("unread", unread)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            for (raw in gone) dropFolder(account, raw)
        }
        return gone
    }

    /** Cuenta los no leídos con lo que hay en el índice. */
    fun recount(account: String, raw: String) {
        writableDatabase.execSQL(
            """UPDATE folder SET unread = (SELECT COUNT(*) FROM message m WHERE m.account = folder.account
                 AND m.raw = folder.raw AND m.flags NOT LIKE '%S%') WHERE account = ? AND raw = ?""",
            arrayOf(account, raw),
        )
    }

    fun clear() {
        writableDatabase.transaction {
            for (t in listOf("folder", "sync", "message")) delete(t, null, null)
        }
    }

    fun removeAccount(account: String) {
        writableDatabase.transaction {
            for (t in listOf("folder", "sync", "message")) delete(t, "account = ?", arrayOf(account))
        }
    }

    // ---------------------------------------------------------------- mensajes

    /** Los más nuevos primero, hasta [limit] que cumplan. El filtro va acá porque SQLite no sabe de acentos. */
    fun messages(accounts: List<String>, raw: String, limit: Int, match: (MailItem) -> Boolean = { true }): List<MailItem> {
        if (accounts.isEmpty()) return emptyList()
        val marks = accounts.joinToString(",") { "?" }
        return readableDatabase.rawQuery(
            "SELECT * FROM message WHERE account IN ($marks) AND raw = ? ORDER BY date DESC, uid DESC",
            (accounts + raw).toTypedArray(),
        ).use { c ->
            val out = ArrayList<MailItem>()
            while (out.size < limit && c.moveToNext()) {
                val item = MailItem(c.str("account"), raw, c.message())
                if (match(item)) out += item
            }
            out
        }
    }

    fun message(account: String, raw: String, uid: Long): MessageRow? =
        readableDatabase.rawQuery(
            "SELECT * FROM message WHERE account = ? AND raw = ? AND uid = ?", arrayOf(account, raw, uid.toString()),
        ).use { c -> if (c.moveToFirst()) c.message() else null }

    private fun Cursor.message() = MessageRow(
        uid = long("uid"), flags = str("flags"), size = long("size"), attachments = int("attachments"),
        full = int("full") == 1, date = long("date"), from = Address(str("from_name"), str("from_email")),
        recipients = str("recipients"), subject = str("subject"),
        crypto = runCatching { MessageRow.Crypto.valueOf(str("crypto")) }.getOrDefault(MessageRow.Crypto.NONE),
    )

    override fun uidValidity(account: String, raw: String): Long =
        readableDatabase.rawQuery("SELECT uidvalidity FROM sync WHERE account = ? AND raw = ?", arrayOf(account, raw))
            .use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

    override fun known(account: String, raw: String): Map<Long, MessageIndex.Known> =
        readableDatabase.rawQuery("SELECT uid, flags, full FROM message WHERE account = ? AND raw = ?", arrayOf(account, raw))
            .use { c -> c.map { c.getLong(0) to MessageIndex.Known(c.getString(1), c.getInt(2) == 1) }.toMap() }

    override fun put(account: String, raw: String, rows: List<MessageRow>) {
        if (rows.isEmpty()) return
        writableDatabase.transaction {
            for (r in rows) {
                insertWithOnConflict("message", null, ContentValues().apply {
                    put("account", account); put("raw", raw); put("uid", r.uid); put("flags", r.flags)
                    put("size", r.size); put("attachments", r.attachments); put("full", if (r.full) 1 else 0)
                    put("date", r.date); put("from_name", r.from.name); put("from_email", r.from.email)
                    put("recipients", r.recipients); put("subject", r.subject); put("crypto", r.crypto.name)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    override fun setFlags(account: String, raw: String, flags: Map<Long, String>) {
        if (flags.isEmpty()) return
        writableDatabase.transaction {
            for ((uid, f) in flags) {
                update("message", ContentValues().apply { put("flags", f) }, "account = ? AND raw = ? AND uid = ?", arrayOf(account, raw, uid.toString()))
            }
        }
    }

    override fun remove(account: String, raw: String, uids: Collection<Long>) {
        if (uids.isEmpty()) return
        writableDatabase.transaction {
            for (uid in uids) delete("message", "account = ? AND raw = ? AND uid = ?", arrayOf(account, raw, uid.toString()))
        }
    }

    override fun reset(account: String, raw: String, uidValidity: Long) {
        writableDatabase.transaction {
            dropFolder(account, raw)
            insertOrThrow("sync", null, ContentValues().apply {
                put("account", account); put("raw", raw); put("uidvalidity", uidValidity)
            })
        }
    }

    override fun rename(account: String, from: String, to: String) {
        writableDatabase.transaction {
            dropFolder(account, to)
            delete("folder", "account = ? AND raw = ?", arrayOf(account, to))
            for (t in listOf("folder", "sync", "message")) {
                update(t, ContentValues().apply { put("raw", to) }, "account = ? AND raw = ?", arrayOf(account, from))
            }
        }
    }

    private fun SQLiteDatabase.dropFolder(account: String, raw: String) {
        for (t in listOf("sync", "message")) delete(t, "account = ? AND raw = ?", arrayOf(account, raw))
    }
}

private inline fun <T> Cursor.map(f: () -> T): List<T> {
    val out = ArrayList<T>(count.coerceAtLeast(0))
    while (moveToNext()) out += f()
    return out
}

private fun Cursor.str(col: String): String = getString(getColumnIndexOrThrow(col)) ?: ""
private fun Cursor.long(col: String): Long = getLong(getColumnIndexOrThrow(col))
private fun Cursor.int(col: String): Int = getInt(getColumnIndexOrThrow(col))

private inline fun SQLiteDatabase.transaction(block: SQLiteDatabase.() -> Unit) {
    beginTransaction()
    try {
        block()
        setTransactionSuccessful()
    } finally {
        endTransaction()
    }
}
