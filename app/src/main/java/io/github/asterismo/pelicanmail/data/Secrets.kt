/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.asterismo.pelicanmail.mail.KeyFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Las contraseñas, cifradas con una clave AES-GCM que vive en el Keystore de Android y nunca
 * sale de ahí. Si la clave se pierde (por ejemplo, al restaurar el teléfono), se piden de nuevo.
 */
class Secrets(private val file: File, private val alias: String = "pelicanmail") {

    @Synchronized
    fun put(account: String, kind: String, value: String?) {
        val kf = KeyFile.load(file)
        if (value.isNullOrEmpty()) {
            kf.remove(account, kind)
        } else {
            kf.set(account, kind, Base64.encodeToString(seal(value.toByteArray(), "$account/$kind"), Base64.NO_WRAP))
        }
        kf.save(file)
    }

    @Synchronized
    fun get(account: String, kind: String): String? = try {
        KeyFile.load(file).string(account, kind)?.let { text ->
            String(unseal(Base64.decode(text, Base64.NO_WRAP), "$account/$kind"))
        }
    } catch (_: Exception) {
        // El Keystore falla con excepciones de todo tipo; para quien pregunta, no hay contraseña.
        null
    }

    @Synchronized
    fun remove(account: String) {
        val kf = KeyFile.load(file)
        kf.remove(account)
        kf.save(file)
    }

    /** Cifra [data]; solo se puede abrir diciendo el mismo [use]. */
    @Synchronized
    fun seal(data: ByteArray, use: String): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(use.toByteArray())
        return c.iv + c.doFinal(data)
    }

    @Synchronized
    fun unseal(data: ByteArray, use: String): ByteArray {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, IV_SIZE))
        c.updateAAD(use.toByteArray())
        return c.doFinal(data, IV_SIZE, data.size - IV_SIZE)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    companion object {
        const val INCOMING = "entrada"
        const val OUTGOING = "smtp"
        const val PASSPHRASE = "openpgp"
        private const val PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
    }
}
