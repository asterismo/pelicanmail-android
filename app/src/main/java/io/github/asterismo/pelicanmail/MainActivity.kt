/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.asterismo.pelicanmail.ui.MainViewModel
import io.github.asterismo.pelicanmail.ui.PelicanMailApp
import io.github.asterismo.pelicanmail.ui.PelicanTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            PelicanTheme { PelicanMailApp(vm) }
        }
        // Al recrearse por un giro llega el mismo pedido, que ya se atendió.
        if (savedInstanceState == null) vm.handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        vm.handle(intent)
    }

    override fun onStart() {
        super.onStart()
        vm.repo.visible(true)
        vm.repo.usage.opened()
        CheckWorker.clear(this)
    }

    override fun onStop() {
        super.onStop()
        vm.repo.visible(false)
        vm.saveUnfinished()
    }
}
