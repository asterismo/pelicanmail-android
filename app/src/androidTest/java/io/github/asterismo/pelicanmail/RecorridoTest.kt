/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail

import android.app.NotificationManager
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.asterismo.pelicanmail.data.AccountTestException
import io.github.asterismo.pelicanmail.mail.OutgoingFile
import io.github.asterismo.pelicanmail.mail.PgpResult
import io.github.asterismo.pelicanmail.mail.PgpSignature
import io.github.asterismo.pelicanmail.mail.UntrustedCertificateException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** El recorrido entero, sin pantallas: de agregar la cuenta a restaurar el respaldo. */
@RunWith(AndroidJUnit4::class)
class RecorridoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun recorrido() = runBlocking {
        val s = Servidor()
        val repo = s.repo
        repo.visible(false)

        // Sin aceptar el certificado no se entra.
        try {
            repo.test(s.account(certificate = null), Servidor.PASSWORD, "")
            fail("Se conectó con un certificado no confiable")
        } catch (e: AccountTestException) {
            assertTrue(e.cause is UntrustedCertificateException)
        }
        val a = s.account()
        repo.test(a, Servidor.PASSWORD, "")
        repo.save(a, Servidor.PASSWORD, "")
        s.until("la lista de carpetas") { repo.folders().filter { it.account == a.id }.takeIf { it.isNotEmpty() } }
        s.until("la primera revisión") { repo.check(a.id) }

        // Mandar, y que llegue a la Entrada y a Enviados.
        val data = ByteArray(5000) { (it * 7).toByte() }
        repo.send(a, s.message(a, "Cáscara", "hola\n.punto\nñandú", OutgoingFile("más.bin", "application/octet-stream", data)), null, null, false, false)
        val new = s.until("el aviso") { repo.check(a.id)?.takeIf { it.uids.isNotEmpty() } }
        assertTrue(new.alert)
        assertFalse(repo.check(a.id)!!.alert)
        val inbox = s.find(a, "INBOX", "Cáscara")
        val m = repo.open(inbox)!!
        assertEquals("hola\n.punto\nñandú\n", m.text)
        assertArrayEquals(data, m.attachments.single().part.bytes())
        s.find(a, "Sent", "Cáscara")

        // El aviso, con el permiso dado.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        CheckWorker.show(context, a, listOf(inbox), 1, true)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        s.until("la notificación") { manager.activeNotifications.firstOrNull { it.tag == a.id } }
        CheckWorker.clear(context)

        // Firmado y cifrado para uno mismo, con frase.
        val key = repo.withKeys { it.generate("Ana", a.email, "una frase") }
        assertFalse(repo.unlock(key.fingerprint, "otra", remember = false))
        assertTrue(repo.unlock(key.fingerprint, "una frase", remember = true))
        repo.send(a, s.message(a, "Secreto", "adentro"), null, null, sign = true, encrypt = true)
        val secret = repo.open(s.find(a, "INBOX", "Secreto"))!!
        assertEquals("adentro\n", secret.text)
        assertTrue(secret.encrypted)
        assertNull(secret.pgp!!.error)
        assertEquals(PgpSignature.Status.GOOD, secret.pgp!!.signature!!.status)

        // Sin conexión se ve lo guardado, y las marcas esperan.
        repo.setOffline(true)
        assertEquals("hola\n.punto\nñandú\n", repo.open(inbox)!!.text)
        assertNull(repo.check(a.id))
        repo.setFlag(listOf(inbox), 'F', true)
        repo.setOffline(false)
        s.until("la sincronización") { repo.check(a.id) }
        assertTrue("F" in repo.item(a.id, inbox.row.uid)!!.row.flags)

        // Carpetas y mudanzas.
        val folder = repo.folders().first { it.account == a.id && it.folder.raw == "INBOX" }.folder
        repo.folderOp(a.id) { it.create("Año", null, folder.delimiter) }
        val made = s.until("la carpeta nueva") { repo.folders().firstOrNull { it.account == a.id && it.folder.name == "Año" } }
        repo.transfer(listOf(inbox), a.id, made.folder.raw, move = true)
        s.find(a, made.folder.raw, "Cáscara")
        assertTrue(repo.messages(listOf(a.id), "INBOX", 50) { it.row.subject == "Cáscara" }.isEmpty())

        // Respaldo con todo, borrar la cuenta y volver.
        val out = ByteArrayOutputStream()
        repo.exportBackup(out, messages = true, withSecrets = true, passphrase = "frase del respaldo") { _, _ -> }
        val before = repo.messages(listOf(a.id), made.folder.raw, 50) { true }
        repo.delete(a.id)
        repo.removeKey(key.fingerprint)
        assertTrue(repo.accounts.value.none { it.id == a.id })
        val found = repo.openBackup(ByteArrayInputStream(out.toByteArray()), "frase del respaldo") {}
        assertTrue(a.email in found.map { it.email })
        repo.applyBackup()
        assertEquals(a.copy(isDefault = true), repo.accounts.value.first { it.id == a.id }.copy(isDefault = true))
        assertEquals(before, repo.messages(listOf(a.id), made.folder.raw, 50) { true })
        assertEquals(Servidor.PASSWORD, repo.password(a.id, "entrada"))
        val again = repo.open(s.find(a, "INBOX", "Secreto"))!!
        assertEquals(PgpResult.Problem.LOCKED, again.pgp!!.error)
        assertTrue(repo.unlock(key.fingerprint, "una frase", remember = false))
        assertEquals("adentro\n", repo.open(s.find(a, "INBOX", "Secreto"))!!.text)
        assertNotNull(repo.check(a.id))

        repo.removeKey(key.fingerprint)
        repo.delete(a.id)
        Unit
    }
}
