/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.asterismo.pelicanmail.data.MailItem
import io.github.asterismo.pelicanmail.mail.Account
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.TimeUnit

/** Mira la Entrada de cada cuenta cada 15 minutos, el mínimo que permite Android, y avisa de lo nuevo. */
class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val repo = (applicationContext as PelicanApp).repo
        coroutineScope {
            repo.accounts.value.filter { it.enabled }.map { a ->
                async {
                    val r = repo.check(a.id) ?: return@async
                    val items = r.uids.take(LINES).mapNotNull { repo.item(a.id, it) }
                    if (items.isEmpty()) {
                        NotificationManagerCompat.from(applicationContext).cancel(a.id, ID)
                    } else {
                        show(applicationContext, a, items, r.uids.size, r.alert)
                    }
                }
            }.awaitAll()
        }
        // Si algo falló, la próxima revisión vuelve a probar: insistir antes gasta batería.
        return Result.success()
    }

    companion object {
        const val OPEN = "io.github.asterismo.pelicanmail.ABRIR"
        const val ACCOUNT = "cuenta"
        const val UID = "uid"
        private const val WORK = "revisar"
        private const val CHANNEL = "correo"
        private const val ID = 1
        private const val LINES = 6

        fun schedule(context: Context, on: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!on) {
                manager.cancelUniqueWork(WORK)
                return
            }
            val request = PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                // La primera no enseguida: al abrir la app ya se sincroniza.
                .setInitialDelay(15, TimeUnit.MINUTES)
                .build()
            manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun allowed(context: Context): Boolean =
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                (Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

        fun clear(context: Context) = NotificationManagerCompat.from(context).cancelAll()

        // El permiso se mira en allowed().
        @SuppressLint("MissingPermission")
        fun show(context: Context, a: Account, items: List<MailItem>, count: Int, alert: Boolean) {
            if (!allowed(context)) return
            val manager = NotificationManagerCompat.from(context)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.new_mail), NotificationManager.IMPORTANCE_DEFAULT),
            )
            fun subject(i: MailItem) = i.row.subject.ifBlank { context.getString(R.string.no_subject) }
            val total = context.resources.getQuantityString(R.plurals.new_messages, count, count)
            val single = items.first().takeIf { count == 1 }
            val open = Intent(context, MainActivity::class.java).setAction(OPEN).putExtra(ACCOUNT, a.id).putExtra(UID, single?.row?.uid ?: 0L)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // Un pedido por cuenta: si no, el de una pisa al de la otra.
            val tap = PendingIntent.getActivity(context, a.id.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            fun base() = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setColor(0xFF2A58B0.toInt())
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
            val n = base()
                .setContentTitle(single?.row?.from?.display ?: total)
                .setContentText(single?.let { subject(it) } ?: items.map { it.row.from.display }.distinct().joinToString(", "))
                .setSubText(a.name)
                .setNumber(count)
                .setWhen(items.first().row.date).setShowWhen(true)
                .setContentIntent(tap).setAutoCancel(true).setOnlyAlertOnce(!alert).setSilent(!alert)
                // Con la pantalla bloqueada, según cómo esté el teléfono, solo la cantidad.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(base().setContentTitle(total).build())
            if (single == null) {
                n.setStyle(
                    NotificationCompat.InboxStyle().also { s -> items.forEach { s.addLine("${it.row.from.display}: ${subject(it)}") } }.setSummaryText(a.name),
                )
            }
            manager.notify(a.id, ID, n.build())
        }
    }
}
