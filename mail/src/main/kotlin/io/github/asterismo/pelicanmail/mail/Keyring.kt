/*
 * PelicanMail para Android
 * Copyright (C) 2026 Santiago Roland Alvarez (@asterismo)
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.asterismo.pelicanmail.mail

import org.bouncycastle.bcpg.KeyIdentifier
import org.bouncycastle.openpgp.api.OpenPGPCertificate
import org.bouncycastle.openpgp.api.OpenPGPKey
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.EncryptionPurpose
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.algorithm.OpenPGPKeyVersion
import org.pgpainless.key.generation.KeySpec
import org.pgpainless.key.generation.type.KeyType
import org.pgpainless.key.generation.type.eddsa_legacy.EdDSALegacyCurve
import org.pgpainless.key.generation.type.xdh_legacy.XDHLegacySpec
import org.pgpainless.util.Passphrase
import java.io.File
import java.io.IOException
import java.util.Date

/** Lo que se muestra de una clave. */
data class PgpKey(
    val fingerprint: String,
    val userIds: List<String>,
    val created: Long,
    /** 0 si no vence. */
    val expires: Long,
    val revoked: Boolean,
    /** Está también la parte privada. */
    val secret: Boolean,
    /** La persona comprobó la huella con su dueño, o es propia. */
    val verified: Boolean,
    val canEncrypt: Boolean,
    val canSign: Boolean,
) {
    val name: String get() = userIds.firstOrNull() ?: "0x$shortId"
    val shortId: String get() = fingerprint.takeLast(16)
    val emails: List<String> get() = userIds.mapNotNull { id -> (Address.parse(id)?.email ?: id.trim()).lowercase().takeIf { '@' in it } }
    fun expired(now: Long = System.currentTimeMillis()) = expires in 1 until now
}

/**
 * Las claves OpenPGP, cada una en un archivo. Las privadas conservan su frase de contraseña y
 * además pasan por [seal], que en el teléfono las cifra con el Keystore.
 */
class Keyring(
    private val dir: File,
    private val seal: (ByteArray) -> ByteArray = { it },
    private val unseal: (ByteArray) -> ByteArray = { it },
) {
    private val api = PGPainless.getInstance()
    private val stateFile = File(dir, VERIFIED)
    private var certs: MutableMap<String, OpenPGPCertificate> = LinkedHashMap()

    init {
        reload()
    }

    @Synchronized
    fun reload() {
        certs = LinkedHashMap()
        for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
            // Una clave que no se puede leer (por ejemplo, se perdió el Keystore) no tapa a las demás.
            try {
                when {
                    f.name.endsWith(PUBLIC) -> add(api.readKey().parseCertificate(f.readBytes()))
                    f.name.endsWith(SECRET) -> add(api.readKey().parseKey(unseal(f.readBytes())))
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun add(c: OpenPGPCertificate) {
        val old = certs[fingerprint(c)]
        if (old == null || c.isSecretKey || !old.isSecretKey) certs[fingerprint(c)] = c
    }

    @Synchronized
    fun all(): List<PgpKey> = certs.values.map { describe(it) }
        .sortedWith(compareByDescending<PgpKey> { it.secret }.thenBy { MessageFilter.fold(it.name) })

    @Synchronized
    fun get(fingerprint: String): PgpKey? = certs[fingerprint]?.let { describe(it) }

    /** Agrega las claves de un archivo, en texto o binario. Devuelve las que trajo. */
    @Synchronized
    fun import(data: ByteArray): List<PgpKey> {
        val found = try {
            blocks(data).flatMap { api.readKey().parseKeysOrCertificates(it) }
        } catch (e: RuntimeException) {
            throw IOException("Not an OpenPGP key", e)
        }
        if (found.isEmpty()) throw IOException("Not an OpenPGP key")
        for (new in found) {
            val fpr = fingerprint(new)
            val old = certs[fpr]
            val merged = when {
                new.isSecretKey || old == null -> new
                // De una propia no hace falta actualizar nada, y se perdería la parte privada.
                old.isSecretKey -> old
                else -> runCatching { api.mergeCertificate(old, new) }.getOrDefault(new)
            }
            certs[fpr] = merged
            save(fpr, merged)
        }
        return found.map { fingerprint(it) }.distinct().map { describe(certs.getValue(it)) }
    }

    /** Un archivo puede traer varios bloques en texto, uno detrás de otro. */
    private fun blocks(data: ByteArray): List<ByteArray> {
        val text = String(data, Charsets.ISO_8859_1)
        val found = Regex("-----BEGIN PGP (PUBLIC|PRIVATE) KEY BLOCK-----.*?-----END PGP \\1 KEY BLOCK-----", RegexOption.DOT_MATCHES_ALL)
            .findAll(text).map { (it.value + "\n").toByteArray(Charsets.ISO_8859_1) }.toList()
        return found.ifEmpty { listOf(data) }
    }

    @Synchronized
    fun generate(name: String, email: String, passphrase: String): PgpKey {
        // Sin vencimiento, como las que hace GnuPG a pedido: la app no tiene cómo renovarlas.
        val key = api.buildKey(OpenPGPKeyVersion.v4)
            .setPrimaryKey(KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.CERTIFY_OTHER))
            .addSubkey(KeySpec.getBuilder(KeyType.XDH_LEGACY(XDHLegacySpec._X25519), KeyFlag.ENCRYPT_COMMS, KeyFlag.ENCRYPT_STORAGE))
            .addSubkey(KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.SIGN_DATA))
            .addUserId(if (name.isBlank()) email else "$name <$email>")
            .setExpirationDate(null)
            .setPassphrase(passphrase(passphrase))
            .build()
        val fpr = fingerprint(key)
        certs[fpr] = key
        save(fpr, key)
        return describe(key)
    }

    private fun save(fpr: String, c: OpenPGPCertificate) {
        dir.mkdirs()
        if (c.isSecretKey) {
            KeyFile.writeAtomic(File(dir, fpr + SECRET), seal(c.encoded))
            File(dir, fpr + PUBLIC).delete()
        } else {
            KeyFile.writeAtomic(File(dir, fpr + PUBLIC), c.encoded)
        }
    }

    @Synchronized
    fun remove(fingerprint: String) {
        certs.remove(fingerprint)
        File(dir, fingerprint + PUBLIC).delete()
        File(dir, fingerprint + SECRET).delete()
        setVerified(fingerprint, false)
    }

    /** La clave pública en texto, para darla. */
    @Synchronized
    fun export(fingerprint: String): String? = certs[fingerprint]?.let { c ->
        api.toAsciiArmor(if (c is OpenPGPKey) c.toCertificate() else c)
    }

    /**
     * Los archivos para el respaldo: las públicas, cuáles están verificadas y, con [withSecrets],
     * las privadas, que siguen protegidas por su frase si tienen.
     */
    @Synchronized
    fun backup(withSecrets: Boolean): Map<String, ByteArray> = buildMap {
        for ((fpr, c) in certs) {
            val text = if (withSecrets && c.isSecretKey) exportSecret(fpr) else export(fpr)
            put("$fpr.asc", text.orEmpty().toByteArray())
        }
        if (certs.isNotEmpty()) put(VERIFIED, verified().sorted().joinToString("") { "$it\n" }.toByteArray())
    }

    /** Suma lo de un respaldo a lo que hay: una clave privada nunca se pierde por importar. */
    @Synchronized
    fun restore(from: File) {
        for (f in from.listFiles().orEmpty().filter { it.name.endsWith(".asc") }) {
            try {
                import(f.readBytes())
            } catch (_: IOException) {
                // Una clave rota no impide restaurar lo demás.
            }
        }
        File(from, VERIFIED).takeIf { it.isFile }?.readLines()?.filter { it in certs }?.forEach { setVerified(it, true) }
    }

    /** La clave entera, con la parte privada como está guardada: protegida por su frase, si tiene. */
    @Synchronized
    fun exportSecret(fingerprint: String): String? = secret(fingerprint)?.let { api.toAsciiArmor(it) }

    @Synchronized
    fun setVerified(fingerprint: String, on: Boolean) {
        val all = verified()
        val next = if (on) all + fingerprint else all - fingerprint
        if (next != all) KeyFile.writeAtomic(stateFile, next.sorted().joinToString("") { "$it\n" }.toByteArray())
    }

    private fun verified(): Set<String> = if (stateFile.isFile) stateFile.readLines().filter { it.isNotBlank() }.toSet() else emptySet()

    /** Necesita una frase para usar su parte privada. */
    @Synchronized
    fun isLocked(fingerprint: String): Boolean = secret(fingerprint)?.secretKeys?.values?.any { it.isLocked } == true

    @Synchronized
    fun checkPassphrase(fingerprint: String, passphrase: String): Boolean {
        // Una clave exportada sin la primaria tiene una parte vacía: basta con que alguna abra.
        val locked = secret(fingerprint)?.secretKeys?.values?.filter { it.isLocked }.orEmpty()
        return locked.any { k -> runCatching { k.isPassphraseCorrect(passphrase.toCharArray()) }.getOrDefault(false) }
    }

    @Synchronized
    internal fun certificates(): List<OpenPGPCertificate> = certs.values.map { if (it is OpenPGPKey) it.toCertificate() else it }

    @Synchronized
    internal fun certificate(fingerprint: String): OpenPGPCertificate? = certs[fingerprint]?.let { if (it is OpenPGPKey) it.toCertificate() else it }

    @Synchronized
    internal fun secrets(): List<OpenPGPKey> = certs.values.filterIsInstance<OpenPGPKey>()

    internal fun secret(fingerprint: String): OpenPGPKey? = certs[fingerprint] as? OpenPGPKey

    internal fun owner(id: KeyIdentifier): OpenPGPCertificate? = certificates().firstOrNull { it.getKey(id) != null }

    /** La clave para firmar con esa dirección. */
    fun forSigning(email: String): PgpKey? = all().filter { it.secret && it.canSign && !it.revoked && !it.expired() }
        .let { own -> own.firstOrNull { email.lowercase() in it.emails } }

    /** La clave para cifrarle a esa dirección: antes una verificada, y entre iguales la más nueva. */
    fun forEncryption(email: String): PgpKey? = all()
        .filter { email.lowercase() in it.emails && it.canEncrypt && !it.revoked && !it.expired() }
        .maxWithOrNull(compareBy<PgpKey> { it.verified }.thenBy { it.created })

    internal fun describe(c: OpenPGPCertificate): PgpKey {
        val info = api.inspect(c)
        val fpr = fingerprint(c)
        val revoked = !info.revocationState.isNotRevoked()
        return PgpKey(
            fingerprint = fpr,
            userIds = runCatching { info.validAndExpiredUserIds }.getOrDefault(info.userIds),
            created = info.creationDate.time,
            expires = runCatching { info.primaryKeyExpirationDate }.getOrNull()?.takeIf { it.time < FOREVER }?.time ?: 0,
            revoked = revoked,
            secret = c.isSecretKey,
            verified = c.isSecretKey || fpr in verified(),
            canEncrypt = runCatching { info.isUsableForEncryption(EncryptionPurpose.COMMUNICATIONS) }.getOrDefault(false),
            canSign = c.isSecretKey && runCatching { info.isUsableForSigning }.getOrDefault(false),
        )
    }

    companion object {
        private const val VERIFIED = "verificadas"
        private const val PUBLIC = ".pub"
        private const val SECRET = ".priv"
        private val FOREVER = Date(253_402_300_000_000).time

        internal fun fingerprint(c: OpenPGPCertificate): String = c.fingerprint.joinToString("") { "%02X".format(it) }

        internal fun passphrase(p: String?): Passphrase = if (p.isNullOrEmpty()) Passphrase.emptyPassphrase() else Passphrase.fromPassword(p)
    }
}
