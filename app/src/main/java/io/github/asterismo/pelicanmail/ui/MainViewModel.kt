/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.AndroidViewModel

/** Las pantallas de la app; la pila de «atrás» es una lista común. */
sealed interface Screen {
    data object Home : Screen
    data object About : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    val stack = mutableStateListOf<Screen>(Screen.Home)

    fun push(s: Screen) {
        stack.add(s)
    }

    fun pop() {
        if (stack.size > 1) stack.removeAt(stack.size - 1)
    }
}
