/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.ui

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.asterismo.pelicanmail.R
import io.github.asterismo.pelicanmail.data.AccountState
import io.github.asterismo.pelicanmail.data.CopyException
import io.github.asterismo.pelicanmail.data.NoPasswordException
import io.github.asterismo.pelicanmail.data.NoSpaceException
import io.github.asterismo.pelicanmail.data.OfflineException
import io.github.asterismo.pelicanmail.mail.ImapAuthException
import io.github.asterismo.pelicanmail.mail.ImapFolder
import io.github.asterismo.pelicanmail.mail.BackupPassphraseException
import io.github.asterismo.pelicanmail.mail.MissingKeysException
import io.github.asterismo.pelicanmail.mail.NotBackupException
import io.github.asterismo.pelicanmail.mail.NoSigningKeyException
import io.github.asterismo.pelicanmail.mail.SmtpAuthException
import io.github.asterismo.pelicanmail.mail.SmtpRecipientException
import io.github.asterismo.pelicanmail.mail.SyncPhase
import io.github.asterismo.pelicanmail.mail.UntrustedCertificateException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@Composable
fun folderName(f: ImapFolder): String =
    if (f.raw.equals("INBOX", ignoreCase = true)) stringResource(R.string.inbox) else f.name

@Composable
fun errorText(e: Throwable): String {
    LocalConfiguration.current
    return errorText(LocalContext.current, e)
}

fun errorText(c: Context, e: Throwable): String = when (e) {
    is CopyException -> c.getString(R.string.error_copy, errorText(c, e.cause))
    is MissingKeysException -> c.getString(R.string.error_missing_keys, e.emails.joinToString(", "))
    is NoSigningKeyException -> c.getString(R.string.error_no_signing_key, e.email)
    is OfflineException -> c.getString(R.string.error_offline)
    is NoSpaceException -> c.getString(R.string.error_no_space)
    is NotBackupException -> c.getString(R.string.error_not_backup)
    is BackupPassphraseException -> c.getString(R.string.error_backup_passphrase)
    is NoPasswordException -> c.getString(R.string.error_no_password)
    is ImapAuthException, is SmtpAuthException -> c.getString(R.string.error_auth, e.message.orEmpty())
    is UntrustedCertificateException -> c.getString(R.string.error_certificate, e.host)
    is SmtpRecipientException -> c.getString(R.string.error_recipient, e.address, e.message.orEmpty())
    is UnknownHostException -> c.getString(R.string.error_unknown_host)
    is SocketTimeoutException -> c.getString(R.string.error_timeout)
    is ConnectException, is NoRouteToHostException -> c.getString(R.string.error_connect)
    else -> c.getString(R.string.error_other, e.message ?: e.javaClass.simpleName)
}

/** Null cuando no hay nada para contar. */
@Composable
fun stateText(s: AccountState?): String? = when (s) {
    null, AccountState.Idle, AccountState.UpToDate -> null
    AccountState.Connecting -> stringResource(R.string.connecting)
    is AccountState.Failed -> errorText(s.error)
    is AccountState.Syncing -> when (s.phase) {
        SyncPhase.LIST -> stringResource(R.string.sync_list)
        SyncPhase.HEADERS -> stringResource(R.string.sync_headers, s.done, s.total)
        SyncPhase.MESSAGES -> stringResource(R.string.sync_messages, s.done, s.total)
    }
}

/** La hora si es de hoy, y si no la fecha. */
@Composable
fun shortDate(time: Long): String {
    val context = LocalContext.current
    val flags = if (DateUtils.isToday(time)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    return DateUtils.formatDateTime(context, time, flags)
}

@Composable
fun sizeText(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)
