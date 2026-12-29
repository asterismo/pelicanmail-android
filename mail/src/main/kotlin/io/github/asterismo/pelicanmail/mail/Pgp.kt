/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.bouncycastle.openpgp.api.OpenPGPKey
import org.bouncycastle.util.io.Streams
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.DocumentSignatureType
import org.pgpainless.algorithm.HashAlgorithm
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.decryption_verification.MessageInspector
import org.pgpainless.decryption_verification.MessageMetadata
import org.pgpainless.decryption_verification.SignatureVerification
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.encryption_signing.SigningOptions
import org.pgpainless.exception.MissingDecryptionMethodException
import org.pgpainless.exception.MissingPassphraseException
import org.pgpainless.key.protection.SecretKeyRingProtector
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Una firma, ya evaluada. */
data class PgpSignature(
    val status: Status,
    /** De quién es, o el identificador de la clave que falta. */
    val signer: String,
    val fingerprint: String?,
    val created: Long,
    /** Las direcciones de esa clave. */
    val emails: List<String> = emptyList(),
) {
    /** De la mejor a la peor: si hay varias, manda la peor. */
    enum class Status {
        /** Verde: correcta y de una clave verificada. */
        GOOD,

        /** Amarillo: correcta, pero no se sabe si la clave es de quien dice. */
        UNVERIFIED_KEY, EXPIRED_KEY, MISSING_KEY,

        /** Correcta pero hecha con un método que ya no es seguro, o no se pudo comprobar. */
        UNTRUSTED,

        /** Rojo. */
        REVOKED_KEY, INVALID,
    }
}

/** Lo que dio abrir un mensaje firmado o cifrado. */
class PgpResult(
    val encrypted: Boolean,
    val signature: PgpSignature?,
    /** El contenido ya descifrado; null si no se pudo o si no hacía falta. */
    val content: MimePart?,
    /** El texto de un bloque PGP suelto en el cuerpo. */
    val inlineText: String?,
    val error: Problem?,
    /** La clave cuya frase hace falta. */
    val locked: PgpKey? = null,
) {
    enum class Problem { NO_KEY, LOCKED, DAMAGED }
}

/** Faltan claves para cifrarles a esas direcciones. */
class MissingKeysException(val emails: List<String>) : IOException("No key for ${emails.joinToString()}")

/** No hay una clave propia para firmar con esa dirección. */
class NoSigningKeyException(val email: String) : IOException("No signing key for $email")

/** Hace falta la frase de esa clave. */
class LockedKeyException(val key: PgpKey) : IOException("Locked key ${key.shortId}")

/**
 * OpenPGP sobre mensajes: PGP/MIME en los dos sentidos y, para leer, también los bloques sueltos.
 * [passphrase] devuelve la frase de una clave, o null si todavía no se sabe.
 */
class Pgp(private val keys: Keyring, private val passphrase: (fingerprint: String) -> String?) {
    private val api = PGPainless.getInstance()

    // ------------------------------------------------------------------ leer

    /** null si el mensaje no tiene nada de OpenPGP. */
    fun open(message: MimePart): PgpResult? {
        var part = message
        var encrypted = false
        var content: MimePart? = null
        val signatures = ArrayList<PgpSignature>()
        // Puede venir firmado dentro de cifrado: se desarma por capas.
        for (depth in 0 until 4) {
            if (part.type == "multipart/encrypted" && part.parts.size >= 2) {
                encrypted = true
                val r = decrypt(part.parts[1].bytes())
                signatures += r.signatures
                if (r.data == null) return PgpResult(true, worst(signatures), null, null, r.problem, r.locked)
                part = MimePart.parse(r.data)
                content = part
            } else if (part.type == "multipart/signed" && part.parts.size >= 2 && part.parts[1].type == "application/pgp-signature") {
                signatures += verify(crlf(part.parts[0].raw), part.parts[1].bytes())
                part = part.parts[0]
                content = part
                break
            } else {
                break
            }
        }
        val text = part.plainText().orEmpty()
        val inline = when {
            BEGIN_MESSAGE in text -> {
                encrypted = true
                val r = decrypt(block(text, BEGIN_MESSAGE, "-----END PGP MESSAGE-----"))
                signatures += r.signatures
                if (r.data == null) return PgpResult(true, worst(signatures), content, null, r.problem, r.locked)
                around(text, BEGIN_MESSAGE, "-----END PGP MESSAGE-----", MimeCodec.text(r.data, "utf-8"))
            }
            BEGIN_SIGNED in text -> {
                val r = process(block(text, BEGIN_SIGNED, "-----END PGP SIGNATURE-----"), options())
                signatures += r.signatures
                r.data?.let { around(text, BEGIN_SIGNED, "-----END PGP SIGNATURE-----", MimeCodec.text(it, "utf-8")) }
            }
            else -> null
        }
        if (content == null && inline == null && signatures.isEmpty()) return null
        return PgpResult(encrypted, worst(signatures), content, inline, null)
    }

    private class Opened(
        val data: ByteArray?, val signatures: List<PgpSignature>, val problem: PgpResult.Problem? = null, val locked: PgpKey? = null,
    )

    private fun options() = ConsumerOptions.get(api).addVerificationCerts(keys.certificates())

    private fun decrypt(data: ByteArray): Opened {
        val secrets = keys.secrets()
        val ids = try {
            MessageInspector(api).determineEncryptionInfoForMessage(ByteArrayInputStream(data)).keyIdentifiers
        } catch (_: Exception) {
            return Opened(null, emptyList(), PgpResult.Problem.DAMAGED)
        }
        // Un destinatario oculto no dice qué clave es: hay que probar con todas.
        val candidates = secrets.filter { k -> ids.any { it.isWildcard || k.getKey(it) != null } }
        if (candidates.isEmpty()) return Opened(null, emptyList(), PgpResult.Problem.NO_KEY)
        val o = options()
        var locked: PgpKey? = null
        for (k in candidates) {
            val fpr = Keyring.fingerprint(k)
            val pass = passphrase(fpr)
            if (pass == null && keys.isLocked(fpr)) {
                if (locked == null) locked = keys.describe(k)
            } else {
                o.addDecryptionKey(k, protector(k, pass))
            }
        }
        if (o.getDecryptionKeys().isEmpty()) return Opened(null, emptyList(), PgpResult.Problem.LOCKED, locked)
        val r = process(data, o)
        return if (r.data == null && r.problem == PgpResult.Problem.NO_KEY && locked != null) {
            Opened(null, r.signatures, PgpResult.Problem.LOCKED, locked)
        } else {
            r
        }
    }

    private fun process(data: ByteArray, o: ConsumerOptions): Opened = try {
        val stream = api.processMessage().onInputStream(ByteArrayInputStream(data)).withOptions(o)
        val out = ByteArrayOutputStream()
        stream.use { Streams.pipeAll(it, out) }
        // Recién al llegar al final se sabe si nadie tocó lo cifrado: antes de eso no se devuelve nada.
        Opened(out.toByteArray(), signatures(stream.metadata))
    } catch (_: MissingDecryptionMethodException) {
        Opened(null, emptyList(), PgpResult.Problem.NO_KEY)
    } catch (_: MissingPassphraseException) {
        Opened(null, emptyList(), PgpResult.Problem.LOCKED)
    } catch (_: Exception) {
        // Un bloque roto puede fallar de cualquier forma dentro de la biblioteca.
        Opened(null, emptyList(), PgpResult.Problem.DAMAGED)
    }

    private fun verify(signed: ByteArray, signature: ByteArray): List<PgpSignature> {
        val broken = listOf(PgpSignature(PgpSignature.Status.UNTRUSTED, "", null, 0))
        return try {
            val o = options().addVerificationOfDetachedSignatures(ByteArrayInputStream(signature)).forceNonOpenPgpData()
            process(signed, o).signatures.ifEmpty { broken }
        } catch (_: Exception) {
            broken
        }
    }

    private fun signatures(m: MessageMetadata): List<PgpSignature> =
        m.verifiedSignatures.map { evaluate(it.documentSignature, null) } +
            m.rejectedSignatures.map { evaluate(it.documentSignature, it) }

    private fun evaluate(
        s: org.bouncycastle.openpgp.api.OpenPGPSignature.OpenPGPDocumentSignature, failure: SignatureVerification.Failure?,
    ): PgpSignature {
        val id = s.keyIdentifiers.firstOrNull()
        val cert = s.issuer?.certificate ?: id?.let { keys.owner(it) }
        val created = s.creationTime?.time ?: 0
        if (cert == null) {
            val hex = id?.keyId?.let { "%016X".format(it) } ?: "?"
            return PgpSignature(PgpSignature.Status.MISSING_KEY, "0x$hex", null, created)
        }
        val key = keys.get(Keyring.fingerprint(cert)) ?: keys.describe(cert)
        val status = when {
            failure != null && failure.validationException.message.orEmpty().startsWith("Incorrect") -> PgpSignature.Status.INVALID
            key.revoked -> PgpSignature.Status.REVOKED_KEY
            key.expired() -> PgpSignature.Status.EXPIRED_KEY
            failure != null -> PgpSignature.Status.UNTRUSTED
            key.verified -> PgpSignature.Status.GOOD
            else -> PgpSignature.Status.UNVERIFIED_KEY
        }
        return PgpSignature(status, key.name, key.fingerprint, created, key.emails)
    }

    private fun worst(all: List<PgpSignature>) = all.maxByOrNull { it.status }

    // -------------------------------------------------------------- escribir

    /** El contenido firmado, cifrado o las dos cosas, listo para ponerle los encabezados del mensaje. */
    fun protect(m: OutgoingMessage, sign: Boolean, encrypt: Boolean): ByteArray {
        val content = m.content()
        val key = if (sign) signingKey(m.from.email) else null
        return if (encrypt) encrypted(m, content, key) else if (key != null) signed(content, key) else content
    }

    private fun signingKey(email: String): OpenPGPKey {
        val key = keys.forSigning(email) ?: throw NoSigningKeyException(email)
        if (keys.isLocked(key.fingerprint) && passphrase(key.fingerprint) == null) throw LockedKeyException(key)
        return checkNotNull(keys.secret(key.fingerprint))
    }

    private fun protector(k: OpenPGPKey, pass: String?): SecretKeyRingProtector =
        if (pass == null) SecretKeyRingProtector.unprotectedKeys()
        else SecretKeyRingProtector.unlockEachKeyWith(Keyring.passphrase(pass), k)

    private fun signed(content: ByteArray, key: OpenPGPKey): ByteArray {
        val o = SigningOptions.get(api)
            .addDetachedSignature(protector(key, passphrase(Keyring.fingerprint(key))), key, DocumentSignatureType.BINARY_DOCUMENT)
        val stream = api.generateMessage().discardOutput().withOptions(ProducerOptions.sign(o))
        stream.use { it.write(content) }
        val signature = stream.result.detachedDocumentSignatures.signatures.single()
        val hash = HashAlgorithm.requireFromId(signature.signature.hashAlgorithm).algorithmName.lowercase().replace("-", "")
        val mark = OutgoingMessage.newBoundary()
        val out = ByteArrayOutputStream()
        fun write(s: String) = out.write(s.toByteArray())
        write("Content-Type: multipart/signed; micalg=\"pgp-$hash\";\r\n protocol=\"application/pgp-signature\"; boundary=\"$mark\"\r\n\r\n--$mark\r\n")
        out.write(content)
        write("\r\n--$mark\r\nContent-Type: application/pgp-signature; name=\"signature.asc\"\r\n")
        write("Content-Description: OpenPGP digital signature\r\nContent-Disposition: attachment; filename=\"signature.asc\"\r\n\r\n")
        write(armor(api.toAsciiArmor(signature)))
        write("\r\n--$mark--\r\n")
        return out.toByteArray()
    }

    private fun encrypted(m: OutgoingMessage, content: ByteArray, key: OpenPGPKey?): ByteArray {
        val open = (m.to + m.cc).map { it.email }.distinctBy { it.lowercase() }
        val hidden = m.bcc.map { it.email }.distinctBy { it.lowercase() }.filter { h -> open.none { it.equals(h, ignoreCase = true) } }
        // También para uno mismo: si no, la copia de Enviados no se podría leer.
        val all = open + hidden + m.from.email
        val missing = all.distinctBy { it.lowercase() }.filter { keys.forEncryption(it) == null }
        if (missing.isNotEmpty()) throw MissingKeysException(missing)
        fun cert(email: String) = checkNotNull(keys.certificate(keys.forEncryption(email)!!.fingerprint))
        val e = EncryptionOptions.encryptCommunications(api)
        (open + m.from.email).map { cert(it) }.distinctBy { Keyring.fingerprint(it) }.forEach { e.addRecipient(it) }
        // Los de copia oculta no se nombran ni siquiera en el bloque cifrado.
        hidden.map { cert(it) }.forEach { e.addHiddenRecipient(it, EncryptionOptions.encryptToAllCapableSubkeys()) }
        val p = if (key == null) {
            ProducerOptions.encrypt(e)
        } else {
            ProducerOptions.signAndEncrypt(e, SigningOptions.get(api).addInlineSignature(protector(key, passphrase(Keyring.fingerprint(key))), key))
        }
        val cipher = ByteArrayOutputStream()
        api.generateMessage().onOutputStream(cipher).withOptions(p.setAsciiArmor(true).setHideArmorHeaders(true)).use { it.write(content) }

        val mark = OutgoingMessage.newBoundary()
        val out = ByteArrayOutputStream()
        fun write(s: String) = out.write(s.toByteArray())
        write("Content-Type: multipart/encrypted; protocol=\"application/pgp-encrypted\";\r\n boundary=\"$mark\"\r\n\r\n--$mark\r\n")
        write("Content-Type: application/pgp-encrypted\r\nContent-Description: PGP/MIME version identification\r\n\r\nVersion: 1\r\n")
        write("\r\n--$mark\r\nContent-Type: application/octet-stream; name=\"encrypted.asc\"\r\n")
        write("Content-Description: OpenPGP encrypted message\r\nContent-Disposition: inline; filename=\"encrypted.asc\"\r\n\r\n")
        write(armor(cipher.toString("US-ASCII")))
        write("\r\n--$mark--\r\n")
        return out.toByteArray()
    }

    companion object {
        private const val BEGIN_MESSAGE = "-----BEGIN PGP MESSAGE-----"
        private const val BEGIN_SIGNED = "-----BEGIN PGP SIGNED MESSAGE-----"

        private fun armor(s: String) = s.replace("\r\n", "\n").trimEnd().replace("\n", "\r\n") + "\r\n"

        private fun block(text: String, begin: String, end: String): ByteArray {
            val from = text.indexOf(begin)
            val to = text.indexOf(end, from).let { if (it < 0) text.length else it + end.length }
            return (text.substring(from, to) + "\n").toByteArray()
        }

        /** El texto con el bloque reemplazado por lo que tenía adentro. */
        private fun around(text: String, begin: String, end: String, inside: String): String {
            val from = text.indexOf(begin)
            val to = text.indexOf(end, from).let { if (it < 0) text.length else it + end.length }
            return text.substring(0, from) + inside.replace("\r\n", "\n").trimEnd('\n') + "\n" + text.substring(to).trimStart('\n')
        }

        /** Lo firmado se comprueba con finales de línea CRLF, como manda RFC 3156. */
        private fun crlf(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(data.size + 64)
            var last = 0
            for (b in data) {
                if (b.toInt() == '\n'.code && last != '\r'.code) out.write('\r'.code)
                out.write(b.toInt())
                last = b.toInt()
            }
            return out.toByteArray()
        }
    }
}
