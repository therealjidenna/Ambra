package com.therealjidenna.ambra

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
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
        val privateKey = store().getKey(alias(uid), null) as PrivateKey
        val rsa = Cipher.getInstance(RSA)
        rsa.init(Cipher.DECRYPT_MODE, privateKey, oaep)
        val key = SecretKeySpec(rsa.doFinal(decode(wrappedKey)), "AES")
        val aes = Cipher.getInstance(AES)
        aes.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, decode(iv)))
        aes.doFinal(body)
    } catch (e: Exception) {
        null
    }
}
