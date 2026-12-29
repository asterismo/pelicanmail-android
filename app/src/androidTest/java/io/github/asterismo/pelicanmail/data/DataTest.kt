/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.asterismo.pelicanmail.mail.Address
import io.github.asterismo.pelicanmail.mail.ImapFolder
import io.github.asterismo.pelicanmail.mail.MessageRow
import io.github.asterismo.pelicanmail.mail.Keyring
import io.github.asterismo.pelicanmail.mail.MimePart
import io.github.asterismo.pelicanmail.mail.OutgoingMessage
import io.github.asterismo.pelicanmail.mail.Pgp
import io.github.asterismo.pelicanmail.mail.PgpSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Lo que solo se puede probar en un Android de verdad: SQLite y el Keystore. */
@RunWith(AndroidJUnit4::class)
class DataTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun row(uid: Long, flags: String = "", date: Long = uid) = MessageRow(
        uid, flags, 10, 1, false, date, Address("Ñandú", "n@example.org"), "b@example.org", "Asunto 📷", MessageRow.Crypto.SIGNED,
    )

    @Test
    fun indice() {
        Store(context, null).use { s ->
            val inbox = ImapFolder("INBOX", '/', setOf("\\haschildren", "\\x"))
            val other = ImapFolder("Otra", null, emptySet())
            s.replaceFolders("a", listOf(inbox to 3, other to 0))
            s.reset("a", "INBOX", 7)
            s.put("a", "INBOX", listOf(row(1), row(2, "S"), row(3)))
            s.put("b", "INBOX", listOf(row(1)))
            assertEquals(7, s.uidValidity("a", "INBOX"))
            assertEquals(listOf(row(3), row(2, "S")), s.messages(listOf("a"), "INBOX", 2).map { it.row })
            assertEquals(4, s.messages(listOf("a", "b"), "INBOX", 9).size)
            assertEquals(listOf(2L), s.messages(listOf("a", "b"), "INBOX", 9) { it.row.seen }.map { it.row.uid })
            assertEquals(row(3), s.message("a", "INBOX", 3))
            s.setFlags("a", "INBOX", mapOf(1L to "FS"))
            s.remove("a", "INBOX", listOf(2L))
            assertEquals(mapOf(1L to "FS", 3L to ""), s.known("a", "INBOX").mapValues { it.value.flags })
            s.recount("a", "INBOX")
            assertEquals(FolderRow("a", inbox, 1), s.folders().first { it.folder.raw == "INBOX" })
            s.rename("a", "INBOX", "Otro nombre")
            assertEquals(0, s.known("a", "INBOX").size)
            assertEquals(2, s.known("a", "Otro nombre").size)
            assertEquals(7, s.uidValidity("a", "Otro nombre"))
            s.rename("a", "Otro nombre", "INBOX")
            assertEquals(listOf("INBOX"), s.replaceFolders("a", listOf(other to 0)))
            assertEquals(0, s.known("a", "INBOX").size)
            assertEquals(0, s.uidValidity("a", "INBOX"))
            assertEquals(1, s.known("b", "INBOX").size)
        }
    }

    @Test
    fun invitacion() {
        val f = File(context.cacheDir, "uso-prueba").apply { delete() }
        val u = Usage(f)
        // Diez días seguidos de uso, pero todavía no pasaron dos semanas.
        for (day in 100L..109L) repeat(3) { u.opened(day) }
        assertFalse(u.invite.value)
        Usage(f).let { it.opened(114); assertTrue(it.invite.value) }
        u.invited()
        Usage(f).let { it.opened(200); assertFalse(it.invite.value) }

        // Dos semanas con pocos días de uso tampoco alcanzan.
        f.delete()
        u.opened(100)
        u.opened(150)
        assertFalse(u.invite.value)
        f.delete()
    }

    @Test
    fun contrasenas() {
        val f = File(context.cacheDir, "claves-prueba").apply { delete() }
        val s = Secrets(f, "prueba")
        s.put("cuenta-1", Secrets.INCOMING, "sécreta 📷")
        assertEquals("sécreta 📷", Secrets(f, "prueba").get("cuenta-1", Secrets.INCOMING))
        assertFalse("creta" in f.readText())
        // Un valor movido a otra cuenta no se puede leer.
        f.writeText(f.readText().replace("cuenta-1", "cuenta-2"))
        assertNull(s.get("cuenta-2", Secrets.INCOMING))
        s.remove("cuenta-2")
        assertNull(s.get("cuenta-2", Secrets.INCOMING))
        f.delete()
    }

    /** La biblioteca de OpenPGP trae su propia criptografía: que no choque con la de Android. */
    @Test
    fun openpgp() {
        val dir = File(context.cacheDir, "openpgp-prueba").apply { deleteRecursively() }
        val secrets = Secrets(File(context.cacheDir, "claves-prueba"), "prueba")
        fun ring() = Keyring(dir, { secrets.seal(it, "prueba") }, { secrets.unseal(it, "prueba") })
        val key = ring().generate("Ana", "ana@example.org", "secreta")
        val pgp = Pgp(ring()) { "secreta" }
        val ana = Address("", "ana@example.org")
        val m = OutgoingMessage(ana, listOf(ana), text = "hola ñandú")
        val got = pgp.open(MimePart.parse(m.build(entity = pgp.protect(m, sign = true, encrypt = true))))!!
        assertEquals("hola ñandú\n", got.content!!.plainText())
        assertEquals(PgpSignature.Status.GOOD, got.signature!!.status)
        assertEquals(key.fingerprint, got.signature!!.fingerprint)
        dir.deleteRecursively()
    }
}
