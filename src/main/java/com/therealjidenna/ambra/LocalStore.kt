package com.therealjidenna.ambra

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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

object LocalStore {
    private const val PREFS = "ambra_storage_prefs"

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

    private fun chatDir(context: Context, uid: String, chatId: String): File =
        File(File(File(context.filesDir, "ambra_local"), uid), chatId).apply { mkdirs() }

    private fun indexFile(context: Context, uid: String, chatId: String): File =
        File(chatDir(context, uid, chatId), "messages.json")

    fun load(context: Context, uid: String, chatId: String): List<StoredMessage> {
        val file = indexFile(context, uid, chatId)
        if (!file.exists()) return emptyList()
        val now = System.currentTimeMillis()
        return try {
            val array = JSONArray(file.readText())
            val keptJson = JSONArray()
            val out = mutableListOf<StoredMessage>()
            var changed = false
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
                val wrappedKey = obj.getString("key")
                val plain = Crypto.decrypt(uid, iv, bodyFile.readBytes(), wrappedKey) ?: continue
                keptJson.put(obj)
                out.add(StoredMessage(id, from, at, kind, plain, exp, obj.optString("reply", "")))
            }
            if (changed) file.writeText(keptJson.toString())
            out.sortedBy { it.atMillis }
        } catch (e: Exception) {
            emptyList()
        }
    }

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

        val myPub = Crypto.publicKey(uid)
        val sealed = Crypto.encrypt(message.data, mapOf(uid to myPub))
        val wrapped = sealed.keys[uid] ?: return
        bodyFile.writeBytes(sealed.body)

        val entry = JSONObject().apply {
            put("id", message.id)
            put("from", message.from)
            put("at", message.atMillis)
            put("kind", message.kind)
            put("iv", sealed.iv)
            put("key", wrapped)
            put("exp", message.expiresAtMillis)
            put("reply", message.replyTo)
        }
        nextArray.put(entry)
        index.writeText(nextArray.toString())
    }

    fun remove(context: Context, uid: String, chatId: String, messageId: String) {
        val dir = chatDir(context, uid, chatId)
        File(dir, "$messageId.bin").delete()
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

    fun clearAll(context: Context, uid: String) {
        File(File(context.filesDir, "ambra_local"), uid).deleteRecursively()
    }
}
