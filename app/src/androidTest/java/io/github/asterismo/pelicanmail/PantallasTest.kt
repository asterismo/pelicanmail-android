/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.asterismo.pelicanmail.ui.SUPPORT_URL
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Abre todas las pantallas de verdad, con una cuenta y mensajes reales. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PantallasTest {
    /** Si no, el pedido de permiso tapa la app. */
    @get:Rule(order = 0)
    val permission: GrantPermissionRule =
        if (android.os.Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS) else GrantPermissionRule.grant()

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    private fun s(id: Int, vararg args: Any) = rule.activity.getString(id, *args)

    private fun wait(text: String) = rule.waitUntilAtLeastOneExists(hasText(text, substring = true), 40_000)

    private fun tap(text: String) {
        wait(text)
        rule.onAllNodesWithText(text, substring = true).onFirst().performClick()
    }

    private fun icon(id: Int, last: Boolean = false) {
        rule.waitUntilAtLeastOneExists(hasContentDescription(s(id)), 10_000)
        rule.onAllNodesWithContentDescription(s(id)).let { if (last) it.onLast() else it.onFirst() }.performClick()
    }

    private fun menu(entry: Int) {
        icon(R.string.more_options)
        tap(s(entry))
    }

    private fun back() = icon(R.string.back)

    @Test
    fun pantallas() {
        val server = Servidor()
        val repo = server.repo
        val a = server.account()
        val key = runBlocking {
            repo.save(a, Servidor.PASSWORD, "")
            val k = repo.withKeys { it.generate("Ana", a.email, "") }
            server.until("las carpetas") { repo.folders().filter { it.account == a.id }.takeIf { it.isNotEmpty() } }
            repo.send(a, server.message(a, "Primer asunto", "un texto cualquiera https://example.org/x"), null, null, sign = true, encrypt = true)
            server.find(a, "INBOX", "Primer asunto")
            k
        }

        // Cada pantalla del menú de inicio.
        for ((entry, shows) in listOf(
            R.string.address_book to R.string.contact_search, R.string.preferences to R.string.pref_mono,
            R.string.backup to R.string.backup_import_text, R.string.about to R.string.source_code, R.string.log to R.string.log,
        )) {
            menu(entry)
            wait(s(shows))
            back()
            wait(a.name)
        }
        if (SUPPORT_URL.isNotEmpty()) {
            val today = java.time.LocalDate.now().toEpochDay()
            for (day in 1L..15L) repo.usage.opened(today + day)
            wait(s(R.string.support_invite))
            tap(s(R.string.support_not_now))
            rule.waitUntilDoesNotExist(hasText(s(R.string.support_invite)), 10_000)
            menu(R.string.support)
            wait(s(R.string.support_paypal))
            back()
            wait(a.name)
        }
        menu(R.string.keys)
        tap("Ana <${a.email}>")
        wait(s(R.string.key_fingerprint))
        back()
        wait(a.name)
        menu(R.string.account_add)
        wait(s(R.string.email))
        back()
        wait(a.name)

        // De la carpeta al mensaje, y del mensaje a la respuesta.
        tap(s(R.string.inbox))
        icon(R.string.filter)
        rule.onNode(hasSetTextAction()).performTextInput("primer")
        tap("Primer asunto")
        wait("un texto cualquiera")
        wait(s(R.string.pgp_good, "Ana <${a.email}>"))
        wait(s(R.string.pgp_encrypted))
        icon(R.string.reply)
        wait("Re: Primer asunto")
        wait("> un texto cualquiera")
        icon(R.string.send)
        rule.waitUntilDoesNotExist(hasText("Re: Primer asunto"), 40_000)
        runBlocking { server.find(a, "INBOX", "Re: Primer asunto") }

        // Una redacción a medias pregunta antes de salir.
        icon(R.string.reply)
        wait("Re: Primer asunto")
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextInput("x")
        back()
        wait(s(R.string.save_draft_title))
        tap(s(R.string.discard))
        wait("un texto cualquiera")

        // Al girar, sigue en el mismo lugar.
        rule.activityRule.scenario.recreate()
        wait("un texto cualquiera")

        runBlocking {
            repo.removeKey(key.fingerprint)
            repo.delete(a.id)
        }
    }
}
