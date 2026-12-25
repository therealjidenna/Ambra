package com.therealjidenna.ambra

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end encryption. Each account has a private key that never leaves this phone.
 * Every message gets its own AES key, which is locked with the public key of both people.
 */
object Crypto {
    private const val STORE = "AndroidKeyStore"
    private const val RSA = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
    private const val AES = "AES/GCM/NoPadding"

    private val oaep = OAEPParameterSpec(
        "SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT
    )

    private fun store(): KeyStore = KeyStore.getInstance(STORE).apply { load(null) }

    private fun alias(uid: String) = "ambra_$uid"

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    /** Returns this account's public key, creating the key pair the first time. */
    fun publicKey(uid: String): String {
        if (!store().containsAlias(alias(uid))) {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, STORE)
            generator.initialize(
                KeyGenParameterSpec.Builder(alias(uid), KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                    .build()
            )
            generator.generateKeyPair()
        }
        return encode(store().getCertificate(alias(uid)).publicKey.encoded)
    }

    fun deleteKey(uid: String) {
        store().deleteEntry(alias(uid))
        KeyVault.delete(uid)
    }

    private fun parse(key: String): PublicKey =
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(decode(key)))

    class Sealed(val iv: String, val body: ByteArray, val keys: Map<String, String>)

    /** publicKeys maps each person's uid to their public key. */
    fun encrypt(data: ByteArray, publicKeys: Map<String, String>): Sealed {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val aes = Cipher.getInstance(AES)
        aes.init(Cipher.ENCRYPT_MODE, key)
        val body = aes.doFinal(data)
        val keys = publicKeys.mapValues { (_, publicKey) ->
            val rsa = Cipher.getInstance(RSA)
            rsa.init(Cipher.ENCRYPT_MODE, parse(publicKey), oaep)
            encode(rsa.doFinal(key.encoded))
        }
        return Sealed(encode(aes.iv), body, keys)
    }

    /** Returns null if this phone cannot read the message. */
    fun decrypt(uid: String, iv: String, body: ByteArray, wrappedKey: String): ByteArray? = try {
        // The security chip is slow, so each message key is opened there only once.
        val saved = KeyVault.get(uid, wrappedKey)
        val raw = saved ?: unwrap(uid, wrappedKey)
        val aes = Cipher.getInstance(AES)
        aes.init(Cipher.DECRYPT_MODE, SecretKeySpec(raw, "AES"), GCMParameterSpec(128, decode(iv)))
        val plain = aes.doFinal(body)
        if (saved == null) KeyVault.put(uid, wrappedKey, raw)
        plain
    } catch (e: Exception) {
        null
    }

    /** Opens a locked key with this account's private key (the slow step). */
    internal fun unwrap(uid: String, wrappedKey: String): ByteArray {
        val privateKey = store().getKey(alias(uid), null) as PrivateKey
        val rsa = Cipher.getInstance(RSA)
        rsa.init(Cipher.DECRYPT_MODE, privateKey, oaep)
        return rsa.doFinal(decode(wrappedKey))
    }
}

/**
 * Remembers opened message keys on this phone. The saved list is locked with one vault key,
 * and only that vault key needs the security chip, once per app start.
 * Message text is not saved here.
 */
object KeyVault {
    private const val AES = "AES/GCM/NoPadding"
    private var dir: File? = null
    private var openUid = ""
    private var vaultKey: SecretKeySpec? = null
    private val keys = HashMap<String, ByteArray>()

    fun init(context: Context) {
        dir = context.applicationContext.filesDir
    }

    private fun file(uid: String): File? = dir?.let { File(it, "keyvault_$uid") }

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun unb64(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    private fun id(wrappedKey: String): String =
        b64(MessageDigest.getInstance("SHA-256").digest(wrappedKey.toByteArray(Charsets.UTF_8)))

    /** First line is the locked vault key. Each later line is: id, iv, locked message key. */
    private fun open(uid: String): Boolean {
        if (openUid == uid && vaultKey != null) return true
        val file = file(uid) ?: return false
        keys.clear()
        vaultKey = null
        val lines = if (file.exists()) runCatching { file.readLines() }.getOrDefault(emptyList()) else emptyList()
        var key = lines.firstOrNull()?.let { line ->
            runCatching { SecretKeySpec(Crypto.unwrap(uid, line), "AES") }.getOrNull()
        }
        if (key == null) {
            val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val sealed = Crypto.encrypt(raw, mapOf(uid to Crypto.publicKey(uid)))
            file.writeText(sealed.keys.getValue(uid) + "\n")
            key = SecretKeySpec(raw, "AES")
        } else {
            for (line in lines.drop(1)) {
                val part = line.split(' ')
                if (part.size != 3) continue
                runCatching {
                    val cipher = Cipher.getInstance(AES)
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, unb64(part[1])))
                    keys[part[0]] = cipher.doFinal(unb64(part[2]))
                }
            }
        }
        vaultKey = key
        openUid = uid
        return true
    }

    @Synchronized
    fun get(uid: String, wrappedKey: String): ByteArray? =
        runCatching { if (open(uid)) keys[id(wrappedKey)] else null }.getOrNull()

    @Synchronized
    fun put(uid: String, wrappedKey: String, raw: ByteArray) {
        runCatching {
            if (!open(uid)) return
            val name = id(wrappedKey)
            if (keys.containsKey(name)) return
            val cipher = Cipher.getInstance(AES)
            cipher.init(Cipher.ENCRYPT_MODE, vaultKey)
            val locked = cipher.doFinal(raw)
            file(uid)?.appendText("$name ${b64(cipher.iv)} ${b64(locked)}\n")
            keys[name] = raw
        }
    }

    @Synchronized
    fun delete(uid: String) {
        runCatching { file(uid)?.delete() }
        keys.clear()
        vaultKey = null
        openUid = ""
    }
}
