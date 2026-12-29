/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail

import android.app.Application
import io.github.asterismo.pelicanmail.data.MailRepository
import io.github.asterismo.pelicanmail.ui.Outside
import kotlin.concurrent.thread

class PelicanApp : Application() {
    /** Uno solo para toda la app: las pantallas y la revisión de fondo comparten conexiones. */
    val repo: MailRepository by lazy { MailRepository(this) }

    override fun onCreate() {
        super.onCreate()
        thread {
            Outside.clean(this)
            CheckWorker.schedule(this, repo.prefs.reading.value.check)
        }
    }
}
