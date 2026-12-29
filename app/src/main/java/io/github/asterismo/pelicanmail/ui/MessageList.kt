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
import io.github.asterismo.pelicanmail.mail.Flags
import io.github.asterismo.pelicanmail.mail.MessageFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    /** Los elegidos con un toque largo. */
    var selected by mutableStateOf<Set<Pair<String, Long>>>(emptySet())
        private set

    fun isSelected(i: MailItem) = i.account to i.row.uid in selected

    fun select(i: MailItem) {
        val key = i.account to i.row.uid
        selected = if (key in selected) selected - key else selected + key
    }

    fun selectAll() {
        selected = items.orEmpty().map { it.account to it.row.uid }.toSet()
    }

    fun clearSelection() {
        selected = emptySet()
    }

    /** Solo los que siguen en la lista: lo que no se ve no se toca. */
    fun chosen(): List<MailItem> = items.orEmpty().filter { isSelected(it) }

    private var limit by mutableIntStateOf(PAGE)
    private var found: Map<String, Set<Long>> = emptyMap()
    private var job: Job? = null

    private fun accounts() =
        if (account != null) listOf(account) else repo.accounts.value.filter { it.enabled }.map { it.id }

    suspend fun reload() {
        val filters = if (text.isBlank()) emptyMap() else accounts().associateWith { MessageFilter(text, fields, found[it].orEmpty()) }
        items = repo.messages(accounts(), raw, limit) { filters[it.account]?.matches(it.row) ?: true }
        if (selected.isNotEmpty()) selected = chosen().map { it.account to it.row.uid }.toSet()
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
class MessageView(
    private val repo: MailRepository, private val scope: CoroutineScope, item: MailItem,
    /** Los bytes, si no viene de ninguna carpeta. */
    private val data: ByteArray? = null,
) {
    val loose: Boolean get() = data != null

    var item by mutableStateOf(item)
        private set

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

    /** Las claves con las que se abrió: si cambian, hay que volver a mirar la firma. */
    private var keys = repo.keys.value

    init {
        load()
    }

    fun keysChanged() {
        val m = (state as? State.Ready)?.message ?: return
        if (m.pgp != null && keys !== repo.keys.value) load()
    }

    fun flag(letter: Char, on: Boolean) {
        if (loose) return
        val before = item
        item = item.copy(row = item.row.copy(flags = Flags.with(item.row.flags, letter, on)))
        scope.launch { repo.setFlag(listOf(before), letter, on) }
    }

    fun load() {
        state = State.Loading
        keys = repo.keys.value
        scope.launch {
            state = try {
                val m = if (data != null) repo.open(data) else repo.open(item)
                if (m != null && !item.row.seen) flag('S', true)
                if (m != null && !loose) withContext(Dispatchers.IO) { repo.addressBook.learn(m.headers.addresses("From"), repo.ownAddresses) }
                if (m == null) State.Gone else State.Ready(m)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State.Failed(e)
            }
        }
    }
}
