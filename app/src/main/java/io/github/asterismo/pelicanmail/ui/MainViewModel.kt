/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.asterismo.pelicanmail.PelicanApp
import io.github.asterismo.pelicanmail.data.FolderRow
import io.github.asterismo.pelicanmail.data.MailItem
import io.github.asterismo.pelicanmail.mail.Account
import io.github.asterismo.pelicanmail.mail.Special
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Las pantallas de la app; la pila de «atrás» es una lista común. */
sealed interface Screen {
    data object Home : Screen
    data object About : Screen
    data object Log : Screen
    data class EditAccount(val form: AccountForm) : Screen
    data class Folder(val list: MessageList) : Screen
    data class Message(val view: MessageView) : Screen
    data object Preferences : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val repo = (app as PelicanApp).repo

    val stack = mutableStateListOf<Screen>(Screen.Home)

    /** Las carpetas de cada cuenta; null mientras se leen por primera vez. */
    val folders: StateFlow<List<FolderRow>?> =
        combine(repo.changes, repo.accounts) { _, _ -> repo.folders() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Lo que se le está preguntando a la persona, si hay algo. */
    var ask by mutableStateOf<Ask?>(null)

    init {
        repo.syncAll()
    }

    fun push(s: Screen) {
        stack.add(s)
    }

    fun pop() {
        if (stack.size > 1) {
            (stack.removeAt(stack.size - 1) as? Screen.EditAccount)?.form?.cancel()
        }
    }

    fun addAccount() = push(Screen.EditAccount(AccountForm(repo, viewModelScope, null)))

    fun editAccount(a: Account) = push(Screen.EditAccount(AccountForm(repo, viewModelScope, a)))

    /** Sin cuenta, las Entradas de todas juntas. */
    fun openFolder(account: String?, raw: String) {
        push(Screen.Folder(MessageList(repo, viewModelScope, account, raw)))
        if (account != null) repo.syncFolder(account, raw)
    }

    fun openMessage(item: MailItem) = push(Screen.Message(MessageView(repo, viewModelScope, item)))

    fun refreshAll() = repo.accounts.value.filter { it.enabled }.forEach { repo.refresh(it.id) }

    fun moveAccount(id: String, by: Int) {
        viewModelScope.launch { repo.move(id, by) }
    }

    /** A la Papelera; si ya están ahí o no hay, se pregunta antes de borrar para siempre. */
    fun delete(items: List<MailItem>, done: () -> Unit) {
        if (items.isEmpty()) return
        val all = folders.value.orEmpty()
        val trash = items.map { it.account }.distinct()
            .associateWith { id -> Special.TRASH.find(all.filter { it.account == id }.map { it.folder })?.raw }
        val (forever, movable) = items.partition { trash[it.account].let { t -> t == null || t == it.raw } }
        fun move() = movable.groupBy { it.account }.forEach { (id, group) -> repo.transfer(group, id, trash.getValue(id)!!, move = true) }
        if (forever.isEmpty()) {
            move()
            done()
        } else {
            ask = Ask.DeleteForever(forever.size, forever.any { trash[it.account] == null }) {
                move()
                repo.deleteForever(forever)
                done()
            }
        }
    }

    fun flag(items: List<MailItem>, letter: Char, on: Boolean) {
        viewModelScope.launch { repo.setFlag(items, letter, on) }
    }

    fun deleteAccount(a: Account) {
        viewModelScope.launch { repo.delete(a.id) }
    }
}
