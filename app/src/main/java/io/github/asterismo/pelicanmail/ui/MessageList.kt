/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.asterismo.pelicanmail.data.MailItem
import io.github.asterismo.pelicanmail.data.MailMessage
import io.github.asterismo.pelicanmail.data.MailRepository
import io.github.asterismo.pelicanmail.mail.MessageFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** La lista de una carpeta, con su filtro. Vive mientras la pantalla esté en la pila. */
class MessageList(private val repo: MailRepository, private val scope: CoroutineScope, val account: String?, val raw: String) {
    val scroll = LazyListState()

    var items by mutableStateOf<List<MailItem>?>(null)
        private set

    var filtering by mutableStateOf(false)
        private set
    var text by mutableStateOf("")
        private set
    var fields by mutableStateOf(MessageFilter.DEFAULT)
        private set

    /** Esperando que el servidor busque en el contenido. */
    var searching by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<Throwable?>(null)
        private set

    private var limit by mutableIntStateOf(PAGE)
    private var found: Map<String, Set<Long>> = emptyMap()
    private var job: Job? = null

    private fun accounts() =
        if (account != null) listOf(account) else repo.accounts.value.filter { it.enabled }.map { it.id }

    suspend fun reload() {
        val filters = if (text.isBlank()) emptyMap() else accounts().associateWith { MessageFilter(text, fields, found[it].orEmpty()) }
        items = repo.messages(accounts(), raw, limit) { filters[it.account]?.matches(it.row) ?: true }
    }

    /** Se llegó al final de lo cargado: trae otro tramo. */
    suspend fun more() {
        if ((items?.size ?: 0) < limit) return
        limit += PAGE
        reload()
    }

    fun refresh() = accounts().forEach { repo.refresh(it, raw) }

    fun openFilter() {
        filtering = true
    }

    fun closeFilter() {
        filtering = false
        if (text.isNotEmpty()) type("")
    }

    fun type(value: String) {
        text = value
        apply(wait = TYPING_MS)
    }

    fun toggle(field: MessageFilter.Field) {
        fields = if (field in fields) fields - field else fields + field
        apply(wait = 0)
    }

    private fun apply(wait: Long) {
        job?.cancel()
        job = scope.launch {
            delay(wait)
            found = emptyMap()
            searchError = null
            limit = PAGE
            // Lo de acá aparece ya; lo del servidor se suma cuando contesta.
            reload()
            scroll.scrollToItem(0)
            if (text.isBlank() || MessageFilter.Field.CONTENT !in fields) {
                searching = false
                return@launch
            }
            searching = true
            coroutineScope {
                accounts().map { id ->
                    async {
                        try {
                            found = found + (id to repo.search(id, raw, text.trim()))
                            reload()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            searchError = e
                        }
                    }
                }
            }
            searching = false
        }
    }

    private companion object {
        const val PAGE = 300
        const val TYPING_MS = 400L
    }
}

/** Un mensaje abierto. */
class MessageView(private val repo: MailRepository, private val scope: CoroutineScope, val item: MailItem) {
    sealed interface State {
        data object Loading : State
        data object Gone : State
        class Failed(val error: Throwable) : State
        class Ready(val message: MailMessage) : State
    }

    var state by mutableStateOf<State>(State.Loading)
        private set
    var asHtml by mutableStateOf(repo.prefs.reading.value.html)
    var details by mutableStateOf(false)
    val prefs get() = repo.prefs.reading

    /** El adjunto que espera que se elija dónde guardarlo. */
    var saving: MailMessage.Attachment? = null

    init {
        load()
    }

    fun load() {
        state = State.Loading
        scope.launch {
            state = try {
                val m = repo.open(item)
                if (m != null && !item.row.seen) repo.setFlag(listOf(item), 'S', true)
                if (m == null) State.Gone else State.Ready(m)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State.Failed(e)
            }
        }
    }
}
