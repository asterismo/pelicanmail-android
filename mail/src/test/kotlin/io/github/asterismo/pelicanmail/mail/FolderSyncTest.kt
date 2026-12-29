/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TreeMap
import java.util.UUID

/** La sincronización contra un Dovecot real, con el índice en memoria. */
class FolderSyncTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class MemoryIndex : MessageIndex {
        val rows = TreeMap<Long, MessageRow>()
        var validity = 0L
        override fun uidValidity(account: String, raw: String) = validity
        override fun known(account: String, raw: String) = rows.mapValues { MessageIndex.Known(it.value.flags, it.value.full) }
        override fun put(account: String, raw: String, rows: List<MessageRow>) = rows.forEach { this.rows[it.uid] = it }
        override fun setFlags(account: String, raw: String, flags: Map<Long, String>) =
            flags.forEach { (u, f) -> rows[u] = rows.getValue(u).copy(flags = f) }
        override fun remove(account: String, raw: String, uids: Collection<Long>) = uids.forEach { rows.remove(it) }
        override fun reset(account: String, raw: String, uidValidity: Long) {
            rows.clear()
            validity = uidValidity
        }
        override fun rename(account: String, from: String, to: String) = Unit
    }

    private val acc = "cuenta-1"
    private val index = MemoryIndex()
    private val cache by lazy { MailCache(tmp.root) }
    private lateinit var client: ImapClient

    @Before
    fun connect() {
        Dovecot.require()
        client = ImapClient(Endpoint(Dovecot.HOST, Dovecot.IMAPS, Security.TLS), "prueba", NetLog(), Dovecot.trust, 10_000)
        client.connect()
        client.login("s" + UUID.randomUUID().toString().take(12), "prueba")
    }

    @After
    fun disconnect() {
        if (::client.isInitialized) client.logout()
    }

    private fun mail(n: Int) = OutgoingMessage(
        Address("Ana $n", "ana@example.org"), listOf(Address("Beto", "b@example.org")), subject = "Mensaje $n",
        text = "texto $n", files = if (n % 2 == 0) listOf(OutgoingFile("a.bin", "application/octet-stream", ByteArray(10))) else emptyList(),
    ).build()

    private fun sync(days: Int = 30, between: () -> Unit = {}): List<Triple<SyncPhase, Int, Int>> {
        val seen = ArrayList<Triple<SyncPhase, Int, Int>>()
        FolderSync(acc, cache, index, days).sync(client, "INBOX", { p, d, t -> seen += Triple(p, d, t) }, between)
        return seen
    }

    @Test
    fun `baja, y despues solo trae lo que cambio`() {
        val mails = (1..3).map { mail(it) }
        mails.forEach { client.append("INBOX", emptyList(), it) }
        val steps = sync()
        assertEquals(Triple(SyncPhase.MESSAGES, 3, 3), steps.last())
        assertEquals(listOf("Mensaje 1", "Mensaje 2", "Mensaje 3"), index.rows.values.map { it.subject })
        assertEquals(listOf(0, 1, 0), index.rows.values.map { it.attachments })
        assertTrue(index.rows.values.all { it.full && !it.seen && it.from.name.startsWith("Ana") })
        val uids = index.rows.keys.toList()
        assertArrayEquals(mails[0], cache.full(acc, "INBOX", uids[0], "")!!.readBytes())

        // Sin cambios no se baja nada.
        assertEquals(listOf(SyncPhase.LIST), sync().map { it.first })

        client.setFlag(listOf(uids[0]), "\\Seen", true)
        client.setFlag(listOf(uids[0]), "\\Flagged", true)
        client.expunge(listOf(uids[1]))
        client.append("INBOX", listOf("\\Answered"), mail(5))
        sync()
        assertEquals(listOf("FS", "", "R"), index.rows.values.map { it.flags })
        assertEquals("${uids[0]}:2,FS", cache.full(acc, "INBOX", uids[0], "FS")!!.name)
        assertNull(cache.full(acc, "INBOX", uids[1], ""))
        val state = KeyFile.load(File(tmp.root, "$acc/INBOX/.estado"))
        assertEquals("FS", state.string("marcas", uids[0].toString()))
        assertEquals(index.validity, state.long("estado", "uidvalidity"))
    }

    @Test
    fun `de los viejos baja solo los encabezados, y el resto al abrirlos`() {
        client.append("INBOX", emptyList(), mail(2))
        sync(days = -1)
        val row = index.rows.values.single()
        assertFalse(row.full)
        assertEquals(1, row.attachments)
        assertTrue(row.size > 500)
        assertNull(cache.full(acc, "INBOX", row.uid, ""))
        val head = File(tmp.root, "$acc/INBOX/.encabezados/${row.uid}").readText()
        assertTrue(head.startsWith("X-PelicanMail-Size: ${row.size}\r\nX-PelicanMail-Adjuntos: 1\r\n"))

        val s = FolderSync(acc, cache, index)
        assertTrue(s.fetch(client, "INBOX", row.uid))
        assertTrue(index.rows.values.single().full)
        assertFalse(File(tmp.root, "$acc/INBOX/.encabezados/${row.uid}").exists())
        assertFalse(s.fetch(client, "INBOX", row.uid + 50))
    }

    @Test
    fun `si cambia la validez de los UID empieza de nuevo`() {
        client.append("INBOX", emptyList(), mail(1))
        sync()
        index.validity = 1
        index.rows[999] = index.rows.values.first().copy(uid = 999)
        sync()
        assertEquals(1, index.rows.size)
        assertTrue(index.rows.values.single().full)
    }

    @Test
    fun `sigue bien si en el medio se abre otra carpeta, o si se corta`() {
        client.create("Otra")
        repeat(30) { client.append("INBOX", emptyList(), mail(it + 1)) }
        class Stop : RuntimeException()
        var calls = 0
        runCatching { sync { if (++calls == 3) throw Stop() } }.onSuccess { error("tenía que cortar") }
        assertEquals(30, index.rows.size)
        assertEquals(25, index.rows.values.count { it.full })
        sync { client.select("Otra") }
        assertTrue(index.rows.values.all { it.full })
    }

    @Test
    fun `los nombres de carpeta no salen de la cuenta`() {
        assertEquals("INBOX%2FFacturaci%26APM-n", MailCache.escape("INBOX/Facturaci&APM-n"))
        assertEquals("%2E%2E", MailCache.escape(".."))
        assertEquals("..%2F..%2Fx", MailCache.escape("../../x"))
    }
}
