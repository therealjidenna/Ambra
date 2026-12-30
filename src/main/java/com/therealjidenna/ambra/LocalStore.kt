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
 * Messages and startup caches saved on this phone.
 *
 * Speed: the slow phone-security-chip (RSA) step runs only ONCE per app start to open a
 * private master key. Every message is then locked and unlocked with AES-GCM.
 */
object LocalStore {
    private const val PREFS = "ambra_storage_prefs"
    private const val AES = "AES/GCM/NoPadding"

    private val masterKeys = ConcurrentHashMap<String, SecretKeySpec>()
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

    private fun meFile(context: Context, uid: String): File =
        File(userDir(context, uid), "me.json")

    private fun chatsCacheFile(context: Context, uid: String): File =
        File(userDir(context, uid), "chats_cache.json")

    private fun avatarsCacheFile(context: Context, uid: String): File =
        File(userDir(context, uid), "avatars_cache.json")

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun unb64(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    @Synchronized
    fun loadMe(context: Context, uid: String): Me? {
        val file = meFile(context, uid)
        if (!file.exists()) return null
        return runCatching {
            val obj = JSONObject(file.readText())
            Me(
                uid = uid,
                username = obj.optString("username", ""),
                name = obj.optString("name", ""),
                bio = obj.optString("bio", ""),
                statusNote = obj.optString("statusNote", "Available"),
                avatarB64 = obj.optString("avatarB64", ""),
                pin = obj.optString("pin", "")
            )
        }.getOrNull()?.takeIf { it.username.isNotBlank() }
    }

    @Synchronized
    fun saveMe(context: Context, me: Me) {
        runCatching {
            val obj = JSONObject().apply {
                put("username", me.username)
                put("name", me.name)
                put("bio", me.bio)
                put("statusNote", me.statusNote)
                put("avatarB64", me.avatarB64)
                put("pin", me.pin)
            }
            meFile(context, me.uid).writeText(obj.toString())
        }
    }

    @Synchronized
    fun clearMe(context: Context, uid: String) {
        runCatching { meFile(context, uid).delete() }
    }

    private fun jsonToStringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = obj.optString(k, "")
        }
        return out
    }

    private fun jsonToLongMap(obj: JSONObject?): Map<String, Long> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, Long>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = obj.optLong(k, 0L)
        }
        return out
    }

    private fun stringListFromJson(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i -> arr.optString(i, "") }.filter { it.isNotEmpty() }
    }

    @Synchronized
    fun loadChats(context: Context, uid: String): List<Convo> {
        val file = chatsCacheFile(context, uid)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Convo(
                    id = o.optString("id", ""),
                    group = o.optBoolean("group", false),
                    groupName = o.optString("groupName", ""),
                    admin = o.optString("admin", ""),
                    members = stringListFromJson(o.optJSONArray("members")),
                    names = jsonToStringMap(o.optJSONObject("names")),
                    usernames = jsonToStringMap(o.optJSONObject("usernames")),
                    updatedAtMillis = o.optLong("updatedAtMillis", 0L),
                    lastSender = o.optString("lastSender", ""),
                    lastKind = o.optString("lastKind", ""),
                    lastIv = o.optString("lastIv", ""),
                    lastBody = o.optString("lastBody", ""),
                    lastKeys = jsonToStringMap(o.optJSONObject("lastKeys")),
                    lastReadMillis = jsonToLongMap(o.optJSONObject("lastReadMillis")),
                    typingMillis = jsonToLongMap(o.optJSONObject("typingMillis")),
                    disappearSeconds = o.optLong("disappearSeconds", 0L),
                    deliveredMillis = jsonToLongMap(o.optJSONObject("deliveredMillis")),
                    seenMillis = jsonToLongMap(o.optJSONObject("seenMillis")),
                    description = o.optString("description", ""),
                    shotLock = stringListFromJson(o.optJSONArray("shotLock"))
                )
            }.filter { it.id.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveChats(context: Context, uid: String, chats: List<Convo>) {
        runCatching {
            val arr = JSONArray()
            for (c in chats) {
                val o = JSONObject().apply {
                    put("id", c.id)
                    put("group", c.group)
                    put("groupName", c.groupName)
                    put("admin", c.admin)
                    put("members", JSONArray(c.members))
                    put("names", JSONObject(c.names))
                    put("usernames", JSONObject(c.usernames))
                    put("updatedAtMillis", c.updatedAtMillis)
                    put("lastSender", c.lastSender)
                    put("lastKind", c.lastKind)
                    put("lastIv", c.lastIv)
                    put("lastBody", c.lastBody)
                    put("lastKeys", JSONObject(c.lastKeys))
                    put("lastReadMillis", JSONObject(c.lastReadMillis))
                    put("typingMillis", JSONObject(c.typingMillis))
                    put("disappearSeconds", c.disappearSeconds)
                    put("deliveredMillis", JSONObject(c.deliveredMillis))
                    put("seenMillis", JSONObject(c.seenMillis))
                    put("description", c.description)
                    put("shotLock", JSONArray(c.shotLock))
                }
                arr.put(o)
            }
            chatsCacheFile(context, uid).writeText(arr.toString())
        }
    }

    @Synchronized
    fun loadAvatars(context: Context, uid: String): Map<String, String> {
        val file = avatarsCacheFile(context, uid)
        if (!file.exists()) return emptyMap()
        return runCatching { jsonToStringMap(JSONObject(file.readText())) }
            .getOrDefault(emptyMap())
    }

    @Synchronized
    fun saveAvatars(context: Context, uid: String, avatars: Map<String, String>) {
        runCatching {
            avatarsCacheFile(context, uid).writeText(JSONObject(avatars).toString())
        }
    }

    @Synchronized
    private fun masterKey(context: Context, uid: String): SecretKeySpec {
        masterKeys[uid]?.let { return it }
        val file = File(userDir(context, uid), "master.json")
        if (file.exists()) {
            val opened = runCatching {
                val obj = JSONObject(file.readText())
                val iv = obj.optString("iv", "")
                val body = obj.optString("body", "")
                val key = obj.optString("key", "")
                if (iv.isBlank() || body.isBlank() || key.isBlank()) null
                else Crypto.decrypt(uid, iv, unb64(body), key)
            }.getOrNull()
            if (opened != null) {
                val key = SecretKeySpec(opened, "AES")
                masterKeys[uid] = key
                return key
            }
        }
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val sealed = Crypto.encrypt(raw, mapOf(uid to Crypto.publicKey(uid)))
        val wrapped = sealed.keys[uid] ?: error("No wrapped master key for $uid")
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
    } catch (_: Exception) {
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
                val id = obj.optString("id", "")
                if (id.isEmpty()) continue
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
                val from = obj.optString("from", "")
                val at = obj.optLong("at", 0L)
                val kind = obj.optString("kind", "text")
                val iv = obj.optString("iv", "")
                if (iv.isBlank()) continue
                val bytes = bodyFile.readBytes()
                val isNew = obj.optInt("v", 1) >= 2

                if (isNew) {
                    val plain = aesDecrypt(master, iv, bytes) ?: continue
                    keptJson.put(obj)
                    out.add(StoredMessage(id, from, at, kind, plain, exp, obj.optString("reply", "")))
                } else {
                    val legacyKey = obj.optString("key", "")
                    if (legacyKey.isBlank()) continue
                    val plain = Crypto.decrypt(uid, iv, bytes, legacyKey) ?: continue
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
            if (changed) runCatching { file.writeText(keptJson.toString()) }
            val sorted = out.sortedBy { it.atMillis }
            memory[memoryKey(uid, chatId)] = sorted
            sorted
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(context: Context, uid: String, chatId: String, message: StoredMessage) {
        saveAll(context, uid, chatId, listOf(message))
    }

    /**
     * Saves many messages and writes the list of them once, which is much faster than one by one.
     * Returns false if they could not be saved, so the server copy must be kept.
     */
    @Synchronized
    fun saveAll(context: Context, uid: String, chatId: String, messages: List<StoredMessage>): Boolean = runCatching {
        val now = System.currentTimeMillis()
        val live = messages.filter { it.expiresAtMillis !in 1..now }
        if (live.isNotEmpty()) {
            val dir = chatDir(context, uid, chatId)
            val index = indexFile(context, uid, chatId)
            val existing = if (index.exists()) {
                runCatching { JSONArray(index.readText()) }.getOrDefault(JSONArray())
            } else {
                JSONArray()
            }
            val ids = live.map { it.id }.toSet()
            val nextArray = JSONArray()
            for (i in 0 until existing.length()) {
                val item = existing.getJSONObject(i)
                if (item.optString("id") !in ids) nextArray.put(item)
            }
            val master = masterKey(context, uid)
            for (message in live) {
                val sealed = aesEncrypt(master, message.data)
                File(dir, "${message.id}.bin").writeBytes(sealed.second)
                nextArray.put(JSONObject().apply {
                    put("id", message.id)
                    put("from", message.from)
                    put("at", message.atMillis)
                    put("kind", message.kind)
                    put("v", 2)
                    put("iv", sealed.first)
                    put("exp", message.expiresAtMillis)
                    put("reply", message.replyTo)
                })
            }
            // Written to a spare file first, so a crash cannot leave half a list.
            val spare = File(dir, "messages.tmp")
            spare.writeText(nextArray.toString())
            if (!spare.renameTo(index)) error("Could not save messages")

            val key = memoryKey(uid, chatId)
            memory[key]?.let { current ->
                memory[key] = (current.filter { it.id !in ids } + live).sortedBy { it.atMillis }
            }
        }
    }.isSuccess

    @Synchronized
    fun remove(context: Context, uid: String, chatId: String, messageId: String) {
        val dir = chatDir(context, uid, chatId)
        runCatching { File(dir, "$messageId.bin").delete() }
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
    fun clearChat(context: Context, uid: String, chatId: String) {
        runCatching { chatDir(context, uid, chatId).deleteRecursively() }
        memory.remove(memoryKey(uid, chatId))
    }

    @Synchronized
    fun clearAll(context: Context, uid: String) {
        val user = File(File(context.filesDir, "ambra_local"), uid)
        if (user.exists()) {
            user.listFiles()?.forEach { child ->
                if (child.name != "me.json" && child.name != "chats_cache.json" && child.name != "avatars_cache.json") {
                    runCatching { child.deleteRecursively() }
                }
            }
        }
        masterKeys.remove(uid)
        val prefix = "$uid/"
        val it = memory.keys.iterator()
        while (it.hasNext()) {
            if (it.next().startsWith(prefix)) it.remove()
        }
    }
}
