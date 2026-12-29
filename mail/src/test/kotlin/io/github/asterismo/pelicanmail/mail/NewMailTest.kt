/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NewMailTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `se avisa una sola vez y nunca de lo viejo`() {
        val file = File(tmp.root, "avisos")
        fun box(vararg m: Pair<Int, String>) = m.associate { (u, f) -> u.toLong() to MessageIndex.Known(f, false) }
        fun check(validity: Long, known: Map<Long, MessageIndex.Known>) =
            NewMail(file).check("cuenta-1", validity, known).let { it.uids.map { u -> u.toInt() } to it.alert }
        val none = emptyList<Int>() to false
        assertEquals(none, check(5, box(1 to "", 2 to "S")))
        assertEquals(listOf(3) to true, check(5, box(1 to "", 2 to "S", 3 to "")))
        assertEquals(listOf(3) to false, check(5, box(1 to "", 2 to "S", 3 to "")))
        assertEquals(listOf(4, 3) to true, check(5, box(1 to "", 3 to "", 4 to "", 5 to "S")))
        // Se leyó en otro lado.
        assertEquals(listOf(4) to false, check(5, box(3 to "S", 4 to "")))
        NewMail(file).reached("cuenta-1", 5, box(4 to ""))
        assertEquals(none, check(5, box(4 to "")))
        assertEquals(listOf(6) to true, check(5, box(4 to "", 6 to "F")))
        assertEquals(none, check(9, box(1 to "")))
        assertEquals(listOf(2) to true, check(9, box(1 to "", 2 to "")))
        // Otra cuenta no tiene nada que ver.
        assertEquals(0, NewMail(file).check("cuenta-2", 9, box(7 to "")).uids.size)
    }

    @Test
    fun `las marcas pendientes esperan al servidor`() {
        val file = File(tmp.root, "pendientes/marcas")
        val p = PendingFlags(file)
        p.add("cuenta-1", "INBOX/A=b", 7, listOf(1, 2), 'S', true)
        p.add("cuenta-1", "INBOX/A=b", 7, listOf(3), 'S', false)
        p.add("cuenta-2", "INBOX", 7, listOf(3), 'F', true)
        val all = PendingFlags(file).of("cuenta-1")
        assertEquals(2, all.size)
        val on = all.first { it.on }
        assertEquals(listOf("INBOX/A=b", 7L, listOf(1L, 2L), 'S'), listOf(on.raw, on.uidValidity, on.uids, on.letter))
        // Se desmarcó uno mientras se mandaba.
        p.add("cuenta-1", "INBOX/A=b", 7, listOf(2), 'S', false)
        p.sent("cuenta-1", on)
        assertEquals(listOf(2L, 3L), p.of("cuenta-1").single().uids.sorted())
        p.forget("cuenta-1")
        assertEquals(0, p.of("cuenta-1").size)
        assertEquals(1, p.of("cuenta-2").size)
    }
}
