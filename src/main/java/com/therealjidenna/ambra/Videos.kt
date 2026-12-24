package com.therealjidenna.ambra

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Videos are cut into encrypted pieces that sit in Firestore only until everyone has them.
 * The finished video is kept in Ambra's own storage on each phone.
 * The key to open the pieces travels inside the end-to-end encrypted message.
 */
class VideoInfo(val fileId: String, val ext: String, val size: Long, val pieces: Int, val key: String, val expires: Long) {
    fun toBytes(): ByteArray = JSONObject()
        .put("file", fileId).put("ext", ext).put("size", size).put("pieces", pieces).put("key", key).put("expires", expires)
        .toString().toByteArray(Charsets.UTF_8)

    val sizeLabel: String get() = String.format(java.util.Locale.US, "%.1f MB", size / 1_000_000.0)

    companion object {
        fun from(bytes: ByteArray?): VideoInfo? = runCatching {
            val o = JSONObject(String(bytes!!, Charsets.UTF_8))
            val id = o.getString("file")
            val ext = o.getString("ext")
            // These become part of a file name, so only plain characters are accepted.
            require(id.matches(Regex("[A-Za-z0-9]+")) && ext.matches(Regex("[a-z0-9]{1,5}")))
            VideoInfo(id, ext, o.getLong("size"), o.getInt("pieces"), o.getString("key"), o.optLong("expires"))
        }.getOrNull()
    }
}

/** Marks a document message whose file is stored in pieces. */
internal const val BIG_FILE_MARK = "AMBRA-BIG-FILE:"

/** The stored-file details inside a big document message, or null for any other document. */
internal fun bigFile(packed: ByteArray?): VideoInfo? = runCatching {
    val input = java.io.DataInputStream(java.io.ByteArrayInputStream(packed!!))
    input.readUTF()
    val rest = String(input.readBytes(), Charsets.UTF_8)
    if (rest.startsWith(BIG_FILE_MARK)) VideoInfo.from(rest.removePrefix(BIG_FILE_MARK).toByteArray(Charsets.UTF_8)) else null
}.getOrNull()

/** The stored file behind a message, for videos and big documents. */
internal fun storedFile(kind: String, bytes: ByteArray?): VideoInfo? = when (kind) {
    "video" -> VideoInfo.from(bytes)
    "document" -> bigFile(bytes)
    else -> null
}

object Videos {
    const val MAX_BYTES = 50_000_000L
    private const val PIECE = 700_000
    private const val KEEP_MILLIS = 7L * 24 * 60 * 60 * 1000

    /** 0..1 while a video is moving. Uploads use "up:chatId", downloads use the file id. */
    val progress = mutableStateMapOf<String, Float>()
    val problems = mutableStateMapOf<String, String>()

    // Not tied to a screen, so leaving a chat does not stop a transfer.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun folder(context: Context) = File(context.filesDir, "videos").apply { mkdirs() }

    fun file(context: Context, info: VideoInfo) = File(folder(context), "${info.fileId}_${info.expires}.${info.ext}")

    private fun ref(chatId: String, fileId: String) =
        db().collection("chats").document(chatId).collection("files").document(fileId)

    private fun cipher(mode: Int, key: ByteArray, index: Int): Cipher {
        // Each video has its own key, so the piece number is a safe, unique IV.
        val iv = ByteArray(12)
        for (i in 0 until 4) iv[11 - i] = (index ushr (8 * i)).toByte()
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
    }

    /**
     * Uploads a video, then calls [post] with the details to send as a message.
     * [post] returns false if the message could not be sent.
     */
    fun send(
        context: Context, uri: Uri, chatId: String, uid: String, others: List<String>,
        disappearSeconds: Long, post: suspend (ByteArray) -> Boolean
    ) {
        val app = context.applicationContext
        val slot = "up:$chatId"
        if (slot in progress) return
        progress[slot] = 0f
        problems.remove(slot)
        scope.launch {
            val temp = File(app.cacheDir, "video_${System.currentTimeMillis()}")
            val doc = db().collection("chats").document(chatId).collection("files").document()
            var count = 0
            var started = false
            try {
                val ext = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        temp.outputStream().use { out ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                total += n
                                if (total > MAX_BYTES) throw Exception("Files can be up to ${MAX_BYTES / 1_000_000} MB.")
                                out.write(buffer, 0, n)
                            }
                        }
                    } ?: throw Exception("Could not read that file.")
                    val type = app.contentResolver.getType(uri)
                    android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(type.orEmpty())
                        ?.takeIf { it.matches(Regex("[a-z0-9]{1,5}")) } ?: "bin"
                }
                val size = temp.length()
                if (size == 0L) throw Exception("That file is empty.")
                count = ((size + PIECE - 1) / PIECE).toInt()
                val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
                started = true
                withTimeout(30_000) {
                    doc.set(mapOf("from" to uid, "waiting" to others, "pieces" to count, "expiresAt" to System.currentTimeMillis() + KEEP_MILLIS)).await()
                }
                temp.inputStream().use { input ->
                    for (i in 0 until count) {
                        val sealed = withContext(Dispatchers.IO) {
                            val part = ByteArray(minOf(PIECE.toLong(), size - i.toLong() * PIECE).toInt())
                            var filled = 0
                            while (filled < part.size) {
                                val n = input.read(part, filled, part.size - filled)
                                if (n < 0) throw Exception("Could not read that file.")
                                filled += n
                            }
                            cipher(Cipher.ENCRYPT_MODE, key, i).doFinal(part)
                        }
                        withTimeout(120_000) {
                            doc.collection("pieces").document(i.toString()).set(mapOf("from" to uid, "data" to Blob.fromBytes(sealed))).await()
                        }
                        progress[slot] = (i + 1f) / count
                    }
                }
                val expires = if (disappearSeconds > 0L) System.currentTimeMillis() + disappearSeconds * 1000L else 0L
                val info = VideoInfo(doc.id, ext, size, count, Base64.encodeToString(key, Base64.NO_WRAP), expires)
                withContext(Dispatchers.IO) { temp.copyTo(file(app, info), overwrite = true) }
                if (!post(info.toBytes())) throw Exception("Could not send the file.")
            } catch (e: Exception) {
                problems[slot] = e.message ?: "Could not send the file."
                if (started) scope.launch { removeRemote(chatId, doc.id, count) }
            } finally {
                temp.delete()
                progress.remove(slot)
            }
        }
    }

    fun download(context: Context, chatId: String, uid: String, info: VideoInfo) {
        val app = context.applicationContext
        val target = file(app, info)
        if (info.fileId in progress || target.exists()) return
        progress[info.fileId] = 0f
        problems.remove(info.fileId)
        scope.launch {
            val part = File(folder(app), "${info.fileId}.part")
            try {
                val key = Base64.decode(info.key, Base64.NO_WRAP)
                part.outputStream().use { out ->
                    for (i in 0 until info.pieces) {
                        val piece = withTimeout(120_000) {
                            ref(chatId, info.fileId).collection("pieces").document(i.toString()).get(Source.SERVER).await()
                        }
                        val sealed = piece.getBlob("data")?.toBytes() ?: throw Exception("File no longer available.")
                        withContext(Dispatchers.IO) { out.write(cipher(Cipher.DECRYPT_MODE, key, i).doFinal(sealed)) }
                        progress[info.fileId] = (i + 1f) / info.pieces
                    }
                }
                if (!part.renameTo(target)) throw Exception("Could not save the file.")
                received(chatId, uid, info)
            } catch (e: Exception) {
                problems[info.fileId] = if (e.message?.startsWith("File") == true) e.message!! else "Download failed. Tap to retry."
            } finally {
                part.delete()
                progress.remove(info.fileId)
            }
        }
    }

    /** Takes me off the waiting list. The last person to do so clears the server copy. */
    private suspend fun received(chatId: String, uid: String, info: VideoInfo) {
        runCatching {
            val doc = ref(chatId, info.fileId)
            withTimeout(30_000) { doc.update("waiting", FieldValue.arrayRemove(uid)).await() }
            val now = withTimeout(30_000) { doc.get(Source.SERVER).await() }
            if ((now.get("waiting") as? List<*>)?.isEmpty() == true) removeRemote(chatId, info.fileId, info.pieces)
        }
    }

    private suspend fun removeRemote(chatId: String, fileId: String, pieces: Int) {
        val doc = ref(chatId, fileId)
        var allGone = true
        for (i in 0 until pieces) {
            runCatching { withTimeout(30_000) { doc.collection("pieces").document(i.toString()).delete().await() } }
                .onFailure { allGone = false }
        }
        // Kept if a piece is left, so a later clean-up can still find it.
        if (allGone) runCatching { withTimeout(30_000) { doc.delete().await() } }
    }

    /** "Delete for me": remove my copy and stop the server waiting for me. */
    fun forget(context: Context, chatId: String, uid: String, info: VideoInfo) {
        file(context, info).delete()
        scope.launch { received(chatId, uid, info) }
    }

    /** "Unsend": remove my copy and the server copy. */
    fun unsend(context: Context, chatId: String, info: VideoInfo) {
        file(context, info).delete()
        scope.launch { removeRemote(chatId, info.fileId, info.pieces) }
    }

    /** Clears videos whose message disappeared, and server copies older than 7 days. */
    fun cleanUp(context: Context, chatId: String) {
        val now = System.currentTimeMillis()
        folder(context).listFiles()?.forEach { f ->
            val expires = f.nameWithoutExtension.substringAfter('_', "0").toLongOrNull() ?: 0L
            if (expires in 1..now) f.delete()
        }
        scope.launch {
            runCatching {
                val old = withTimeout(30_000) {
                    db().collection("chats").document(chatId).collection("files").whereLessThan("expiresAt", now).get().await()
                }
                old.documents.forEach { removeRemote(chatId, it.id, (it.getLong("pieces") ?: 0L).toInt()) }
            }
        }
    }
}

/* ---------- Screens ---------- */

@Composable
fun VideoBubble(chatId: String, uid: String, mine: Boolean, info: VideoInfo?) {
    val context = LocalContext.current
    if (info == null) { Text("This video can't be opened.", color = Grey, fontSize = 14.sp); return }
    val amount = Videos.progress[info.fileId]
    val problem = Videos.problems[info.fileId]
    val file = Videos.file(context, info)
    val ready = amount == null && file.exists()

    LaunchedEffect(info.fileId) {
        if (!mine && problem == null) Videos.download(context, chatId, uid, info)
    }
    val frame by produceState<Bitmap?>(null, info.fileId, ready) {
        value = if (!ready) null else withContext(Dispatchers.IO) {
            val reader = MediaMetadataRetriever()
            try { reader.setDataSource(file.absolutePath); reader.frameAtTime } catch (_: Exception) { null } finally { reader.release() }
        }
    }

    Column(Modifier.width(240.dp)) {
        Box(Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(14.dp)).background(Black), contentAlignment = Alignment.Center) {
            frame?.let { Image(it.asImageBitmap(), "Video", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            Box(
                Modifier.size(52.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).border(1.dp, Yellow, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(if (amount != null) "${(amount * 100).toInt()}%" else if (ready) "\u25B6" else "\u2193", color = Yellow, fontSize = if (amount != null) 13.sp else 20.sp)
            }
        }
        if (amount != null) LinearProgressIndicator(progress = { amount }, color = Yellow, trackColor = Segment, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        val note = when {
            problem != null && !ready -> problem
            mine && !ready -> "Video  •  not on this phone"
            else -> "Video  •  ${info.sizeLabel}"
        }
        Text(note, color = Grey, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun BigFileBubble(chatId: String, uid: String, mine: Boolean, label: String, info: VideoInfo) {
    val context = LocalContext.current
    val amount = Videos.progress[info.fileId]
    val problem = Videos.problems[info.fileId]
    val ready = amount == null && Videos.file(context, info).exists()

    LaunchedEffect(info.fileId) {
        if (!mine && problem == null) Videos.download(context, chatId, uid, info)
    }

    Column(Modifier.width(240.dp)) {
        Text(label.substringBefore('\n'), color = Color.White, fontSize = 16.sp)
        if (amount != null) LinearProgressIndicator(progress = { amount }, color = Yellow, trackColor = Segment, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        val note = when {
            amount != null -> "Downloading ${(amount * 100).toInt()}%"
            ready -> "Tap to open"
            problem != null -> problem
            mine -> "Not on this phone"
            else -> "Tap to download"
        }
        Text(note, color = Grey, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun VideoPlayer(file: File, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Black), contentAlignment = Alignment.Center) {
            AndroidView(
                modifier = Modifier.fillMaxWidth(),
                factory = { context ->
                    VideoView(context).apply {
                        setVideoPath(file.absolutePath)
                        setOnPreparedListener { start() }
                        setOnClickListener { if (isPlaying) pause() else start() }
                    }
                }
            )
            Box(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(16.dp)) {
                LinkButton("Close", Yellow, onClose)
            }
        }
    }
}
