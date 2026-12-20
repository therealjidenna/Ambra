package com.therealjidenna.ambra

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class StorageMode(val title: String) {
    CLOUD("Cloud"),
    PHONE("Phone")
}

class StoredMessage(
    val id: String,
    val from: String,
    val atMillis: Long,
    val kind: String,
    val data: ByteArray,
    val expiresAtMillis: Long = 0L,
    val replyTo: String = ""
)

/**
 * Messages saved on this phone.
 *
 * Speed: the slow phone-security-chip (RSA) step now runs only ONCE per app start, to open a
 * private master key. Every message is then locked and unlocked with that master key using plain
 * AES, which takes a tiny fraction of a millisecond. Messages saved by the older version are
 * converted automatically the first time they are loaded.
 */
object LocalStore {
    private const val PREFS = "ambra_storage_prefs"
    private const val AES = "AES/GCM/NoPadding"

    // Master key per account, kept in memory after the first unlock.
    private val masterKeys = ConcurrentHashMap<String, SecretKeySpec>()

    // Loaded messages per chat, kept in memory so reopening a chat is instant.
    private val memory = ConcurrentHashMap<String, List<StoredMessage>>()

    private fun memoryKey(uid: String, chatId: String) = "$uid/$chatId"

    fun hasPickedMode(context: Context, uid: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .contains("mode_$uid")

    fun mode(context: Context, uid: String): StorageMode {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("mode_$uid", StorageMode.CLOUD.name)
        return runCatching { StorageMode.valueOf(raw ?: StorageMode.CLOUD.name) }
            .getOrDefault(StorageMode.CLOUD)
    }

    fun setMode(context: Context, uid: String, mode: StorageMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("mode_$uid", mode.name)
            .apply()
    }

    private fun userDir(context: Context, uid: String): File =
        File(File(context.filesDir, "ambra_local"), uid).apply { mkdirs() }

    private fun chatDir(context: Context, uid: String, chatId: String): File =
        File(userDir(context, uid), chatId).apply { mkdirs() }

    private fun indexFile(context: Context, uid: String, chatId: String): File =
        File(chatDir(context, uid, chatId), "messages.json")

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun unb64(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    /** Opens (or creates) this account's master key. Only the first call per app start is slow. */
    @Synchronized
    private fun masterKey(context: Context, uid: String): SecretKeySpec {
        masterKeys[uid]?.let { return it }
        val file = File(userDir(context, uid), "master.json")
        if (file.exists()) {
            val opened = runCatching {
                val obj = JSONObject(file.readText())
                Crypto.decrypt(uid, obj.getString("iv"), unb64(obj.getString("body")), obj.getString("key"))
            }.getOrNull()
            if (opened != null) {
                val key = SecretKeySpec(opened, "AES")
                masterKeys[uid] = key
                return key
            }
        }
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val sealed = Crypto.encrypt(raw, mapOf(uid to Crypto.publicKey(uid)))
        val wrapped = sealed.keys[uid] ?: throw IllegalStateException("No key")
        val obj = JSONObject().apply {
            put("iv", sealed.iv)
            put("body", b64(sealed.body))
            put("key", wrapped)
        }
        file.writeText(obj.toString())
        val key = SecretKeySpec(raw, "AES")
        masterKeys[uid] = key
        return key
    }

    private fun aesEncrypt(key: SecretKeySpec, data: ByteArray): Pair<String, ByteArray> {
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val body = cipher.doFinal(data)
        return b64(cipher.iv) to body
    }

    private fun aesDecrypt(key: SecretKeySpec, iv: String, body: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, unb64(iv)))
        cipher.doFinal(body)
    } catch (e: Exception) {
        null
    }

    @Synchronized
    fun load(context: Context, uid: String, chatId: String): List<StoredMessage> {
        val now = System.currentTimeMillis()
        memory[memoryKey(uid, chatId)]?.let { cached ->
            return cached.filter { it.expiresAtMillis !in 1..now }
        }
        val file = indexFile(context, uid, chatId)
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONArray(file.readText())
            val keptJson = JSONArray()
            val out = mutableListOf<StoredMessage>()
            var changed = false
            val master = masterKey(context, uid)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val id = obj.getString("id")
                val exp = obj.optLong("exp", 0L)
                val bodyFile = File(chatDir(context, uid, chatId), "$id.bin")
                if (exp in 1..now) {
                    bodyFile.delete()
                    changed = true
                    continue
                }
                if (!bodyFile.exists()) {
                    changed = true
                    continue
                }
                val from = obj.getString("from")
                val at = obj.optLong("at", 0L)
                val kind = obj.optString("kind", "text")
                val iv = obj.getString("iv")
                val bytes = bodyFile.readBytes()
                val isNew = obj.optInt("v", 1) >= 2

                if (isNew) {
                    val plain = aesDecrypt(master, iv, bytes) ?: continue
                    keptJson.put(obj)
                    out.add(StoredMessage(id, from, at, kind, plain, exp, obj.optString("reply", "")))
                } else {
                    // Older message: unlock once the slow way, then convert it so it is fast from now on.
                    val plain = Crypto.decrypt(uid, iv, bytes, obj.getString("key")) ?: continue
                    val sealed = aesEncrypt(master, plain)
                    bodyFile.writeBytes(sealed.second)
                    val upgraded = JSONObject(obj.toString()).apply {
                        put("v", 2)
                        put("iv", sealed.first)
                        remove("key")
                    }
                    keptJson.put(upgraded)
                    changed = true
                    out.add(StoredMessage(id, from, at, kind, plain, exp, obj.optString("reply", "")))
                }
            }
            if (changed) file.writeText(keptJson.toString())
            val sorted = out.sortedBy { it.atMillis }
            memory[memoryKey(uid, chatId)] = sorted
            sorted
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun save(context: Context, uid: String, chatId: String, message: StoredMessage) {
        if (message.expiresAtMillis in 1..System.currentTimeMillis()) return
        val dir = chatDir(context, uid, chatId)
        val bodyFile = File(dir, "${message.id}.bin")
        val index = indexFile(context, uid, chatId)
        val existing = if (index.exists()) {
            runCatching { JSONArray(index.readText()) }.getOrDefault(JSONArray())
        } else {
            JSONArray()
        }
        val nextArray = JSONArray()
        for (i in 0 until existing.length()) {
            val item = existing.getJSONObject(i)
            if (item.optString("id") != message.id) {
                nextArray.put(item)
            }
        }

        val sealed = aesEncrypt(masterKey(context, uid), message.data)
        bodyFile.writeBytes(sealed.second)

        val entry = JSONObject().apply {
            put("id", message.id)
            put("from", message.from)
            put("at", message.atMillis)
            put("kind", message.kind)
            put("v", 2)
            put("iv", sealed.first)
            put("exp", message.expiresAtMillis)
            put("reply", message.replyTo)
        }
        nextArray.put(entry)
        index.writeText(nextArray.toString())

        // Keep the in-memory copy in step so the next open is instant.
        val key = memoryKey(uid, chatId)
        memory[key]?.let { current ->
            memory[key] = (current.filter { it.id != message.id } + message).sortedBy { it.atMillis }
        }
    }

    @Synchronized
    fun remove(context: Context, uid: String, chatId: String, messageId: String) {
        val dir = chatDir(context, uid, chatId)
        File(dir, "$messageId.bin").delete()
        val key = memoryKey(uid, chatId)
        memory[key]?.let { current -> memory[key] = current.filter { it.id != messageId } }
        val index = indexFile(context, uid, chatId)
        if (!index.exists()) return
        runCatching {
            val existing = JSONArray(index.readText())
            val nextArray = JSONArray()
            for (i in 0 until existing.length()) {
                val item = existing.getJSONObject(i)
                if (item.optString("id") != messageId) nextArray.put(item)
            }
            index.writeText(nextArray.toString())
        }
    }

    @Synchronized
    fun clearAll(context: Context, uid: String) {
        File(File(context.filesDir, "ambra_local"), uid).deleteRecursively()
        masterKeys.remove(uid)
        memory.keys.removeAll { it.startsWith("$uid/") }
    }
}
