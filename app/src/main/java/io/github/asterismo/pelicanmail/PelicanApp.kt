/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail

import android.app.Application
import io.github.asterismo.pelicanmail.data.MailRepository

class PelicanApp : Application() {
    /** Uno solo para toda la app: las pantallas y la revisión de fondo comparten conexiones. */
    val repo: MailRepository by lazy { MailRepository(this) }
}
