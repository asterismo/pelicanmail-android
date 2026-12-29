/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class FolderOpsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val renamed = ArrayList<Pair<String, String>>()
    private val index = object : MessageIndex {
        override fun uidValidity(account: String, raw: String) = 0L
        override fun known(account: String, raw: String) = emptyMap<Long, MessageIndex.Known>()
        override fun put(account: String, raw: String, rows: List<MessageRow>) = Unit
        override fun setFlags(account: String, raw: String, flags: Map<Long, String>) = Unit
        override fun remove(account: String, raw: String, uids: Collection<Long>) = Unit
        override fun reset(account: String, raw: String, uidValidity: Long) = Unit
        override fun rename(account: String, from: String, to: String) {
            renamed += from to to
        }
    }
    private val cache by lazy { MailCache(tmp.root) }
    private lateinit var client: ImapClient
    private lateinit var ops: FolderOps

    @Before
    fun connect() {
        Dovecot.require()
        client = ImapClient(Endpoint(Dovecot.HOST, Dovecot.IMAPS, Security.TLS), "prueba", NetLog(), Dovecot.trust, 10_000)
        client.connect()
        client.login("o" + UUID.randomUUID().toString().take(12), "prueba")
        ops = FolderOps(client, "cuenta-1", cache, index)
    }

    @After
    fun disconnect() {
        if (::client.isInitialized) client.logout()
    }

    private fun folder(path: String) = client.folders().first { it.path == path }
    private fun paths() = client.folders().map { it.path }.toSet()
    private val mail = "Subject: x\r\n\r\nhola\r\n".toByteArray()

    @Test
    fun `crea, renombra y borra con lo de adentro`() {
        ops.create("Año 2026", null, '/')
        ops.create("Marzo", folder("Año 2026"), '/')
        val raw = folder("Año 2026/Marzo").raw
        client.append(raw, emptyList(), mail)
        cache.saveFull("cuenta-1", raw, 1, "", mail)

        ops.rename(folder("Año 2026"), "Archivo & más")
        assertTrue(paths().containsAll(listOf("Archivo & más", "Archivo & más/Marzo")))
        assertFalse("Año 2026" in paths())
        val moved = folder("Archivo & más/Marzo").raw
        assertTrue(raw to moved in renamed)
        assertEquals("hola\r\n", cache.full("cuenta-1", moved, 1, "")!!.readText().substringAfter("\r\n\r\n"))
        assertNull(cache.full("cuenta-1", raw, 1, ""))

        ops.rename(folder("Archivo & más/Marzo"), "Abril")
        assertTrue("Archivo & más/Abril" in paths())

        ops.delete(folder("Archivo & más"))
        assertFalse(paths().any { it.startsWith("Archivo") })
        assertThrows(ImapException::class.java) { ops.create("INBOX", null, '/') }
    }

    @Test
    fun `saca de la Entrada, une y vacia`() {
        val inbox = folder("INBOX")
        ops.create("Viejos", inbox, '/')
        assertEquals("Viejos", FolderOps.outOfInbox(folder("INBOX/Viejos")))
        ops.moveOutOfInbox(folder("INBOX/Viejos"))
        assertTrue("Viejos" in paths())
        assertNull(FolderOps.outOfInbox(folder("Viejos")))

        ops.create("Viejos", inbox, '/')
        repeat(3) { client.append("INBOX/Viejos", emptyList(), mail) }
        client.append("Viejos", emptyList(), mail)
        assertEquals(3, ops.merge(folder("INBOX/Viejos"), "Viejos"))
        assertFalse("INBOX/Viejos" in paths())
        assertEquals(4, client.select("Viejos").exists)

        ops.empty("Viejos")
        assertEquals(0, client.select("Viejos").exists)
    }

    @Test
    fun `encuentra o crea las especiales`() {
        val sent = ops.ensure(Special.SENT)
        assertEquals("\\sent", client.folders().first { it.raw == sent }.attributes.first { it == "\\sent" })
        assertEquals(sent, ops.ensure(Special.SENT))
        assertEquals("Junk", ops.ensure(Special.JUNK))
        assertTrue("Junk" in paths())
        assertEquals("Junk", ops.ensure(Special.JUNK))
    }

    @Test
    fun `sabe cuales no se tocan`() {
        fun f(raw: String, vararg a: String) = ImapFolder(raw, '/', a.toSet())
        val all = listOf(f("INBOX"), f("Papelera"), f("INBOX/Trash", "\\trash"), f("Spam"), f("Trabajo"))
        assertEquals(listOf("INBOX", "INBOX/Trash"), all.filter { FolderOps.isProtected(it) }.map { it.raw })
        assertEquals(listOf("Papelera", "INBOX/Trash", "Spam"), all.filter { FolderOps.canEmpty(it, all) }.map { it.raw })
    }
}
