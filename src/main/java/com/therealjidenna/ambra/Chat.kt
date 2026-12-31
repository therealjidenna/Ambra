package com.therealjidenna.ambra

import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.location.LocationManager
import android.media.ExifInterface
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.firebase.firestore.DocumentSnapshot
import androidx.fragment.app.FragmentActivity
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

private const val MAX_PHOTO_BYTES = 700_000
private const val MAX_AUDIO_BYTES = 760_000
private const val MAX_RECORD_MILLIS = 300_000L
private const val MAX_DOC_BYTES = 600_000
private val STICKERS = listOf(
    "😀", "😂", "😍", "😎", "🥳", "😭", "😡", "🤔", "🙏", "👏", "💪", "🔥",
    "❤️", "💔", "🎉", "🎂", "🎁", "🌹", "☀️", "🌙", "⭐", "🍕", "🍔", "⚽",
    "🚗", "✈️", "🏠", "📍", "💯", "✅", "👀", "🤝"
)
private val WALLPAPERS = listOf(
    "Black" to Color(0xFF000000),
    "Midnight" to Color(0xFF0B1424),
    "Forest" to Color(0xFF0A1A12),
    "Wine" to Color(0xFF1C0D14),
    "Graphite" to Color(0xFF151517)
)
private val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "🔥")

private enum class QuoteMode(val wire: String, val badge: String, val label: String) {
    REPLY("reply", "Replying to", "Reply"),
    QUOTE("quote", "Quoted", "Quote"),
    THREAD("thread", "Thread", "Thread");

    companion object {
        fun fromWire(value: String?): QuoteMode = when (value?.lowercase()) {
            "quote" -> QUOTE
            "thread" -> THREAD
            else -> REPLY
        }
    }
}

private data class QuoteRef(
    val messageId: String,
    val mode: QuoteMode = QuoteMode.QUOTE,
    val fromName: String = "",
    val kind: String = "text",
    val snippet: String = "",
    val sourceChatId: String = "",
    val sourceChatTitle: String = ""
)

@Composable
fun PhotoViewer(bytes: ByteArray, onClose: () -> Unit) {
    val bitmap by produceState<Bitmap?>(null, bytes) {
        value = withContext(Dispatchers.Default) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    }
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val context = LocalContext.current
    val saveScope = rememberCoroutineScope()
    var saveNote by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Black)
        ) {
            val shown = bitmap
            if (shown == null) {
                Text("Opening...", color = Grey, modifier = Modifier.align(Alignment.Center))
            } else {
                Image(
                    bitmap = shown.asImageBitmap(),
                    contentDescription = "Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                if (scale > 1f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            })
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val next = (scale * zoom).coerceIn(1f, 5f)
                                scale = next
                                val limitX = size.width * (next - 1f) / 2f
                                val limitY = size.height * (next - 1f) / 2f
                                offset = Offset(
                                    (offset.x + pan.x).coerceIn(-limitX, limitX),
                                    (offset.y + pan.y).coerceIn(-limitY, limitY)
                                )
                            }
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )
            }
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Card)
                        .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(18.dp))
                        .tap {
                            saveScope.launch {
                                saveNote = withContext(Dispatchers.IO) { savePhotoToGallery(context, bytes) }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) { Text("Save", color = Yellow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Card)
                        .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(18.dp))
                        .tap { onClose() }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) { Text("Close", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            }
            if (saveNote.isNotEmpty()) {
                Text(
                    saveNote,
                    color = Yellow,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Card)
                        .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(14.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
        }
    }
}

private class Message(
    val id: String,
    val from: String,
    val kind: String,
    val text: String,
    val mediaBytes: ByteArray?,
    val edited: Boolean = false,
    val reactions: Map<String, String> = emptyMap(),
    val expiresAtMillis: Long = 0L
) {
    // Decoded the first time it is needed, so a long chat does not open every photo at once.
    val photo: Bitmap? by lazy { if (kind == "photo") mediaBytes?.let { picture(it, 2) } else null }
}

private fun tickState(chat: Convo, me: String, at: Long, receipts: Boolean): Int {
    if (at <= 0L) return 0
    val others = chat.members.filter { it != me }
    if (others.isEmpty()) return 1
    val read = receipts && others.all { (chat.seenMillis[it] ?: 0L) >= at }
    if (read) return 3
    val delivered = others.all {
        (chat.deliveredMillis[it] ?: 0L) >= at || (chat.lastReadMillis[it] ?: 0L) >= at
    }
    return if (delivered) 2 else 1
}

private fun snippetOf(msg: Message): String = when (msg.kind) {
    "once" -> "View once photo"
    "once_audio" -> "View once voice note"
    "photo" -> "Photo"
    "audio" -> "Voice note"
    "video" -> "Video"
    "capsule" -> "Time capsule"
    "location" -> "Location"
    "document" -> "Document"
    "poll" -> "Poll: " + msg.text.lineSequence().first()
    else -> msg.text.replace('\n', ' ')
}

private fun packDoc(name: String, data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    java.io.DataOutputStream(out).use { it.writeUTF(name); it.write(data) }
    return out.toByteArray()
}

internal fun unpackDocName(bytes: ByteArray): String =
    runCatching { java.io.DataInputStream(ByteArrayInputStream(bytes)).readUTF() }.getOrDefault("Document")

private fun unpackDocData(bytes: ByteArray): ByteArray? = runCatching {
    val input = java.io.DataInputStream(ByteArrayInputStream(bytes))
    input.readUTF()
    input.readBytes()
}.getOrNull()

private fun docLabel(bytes: ByteArray): String {
    bigFile(bytes)?.let { return "\uD83D\uDCC4 ${unpackDocName(bytes)} (${it.sizeLabel})\nTap to open" }
    val kb = (bytes.size + 1023) / 1024
    return "\uD83D\uDCC4 ${unpackDocName(bytes)} ($kb KB)\nTap to open"
}

private fun richMessage(
    id: String, from: String, kind: String, data: ByteArray, expMillis: Long,
    edited: Boolean = false, reactions: Map<String, String> = emptyMap()
): Message =
    if (kind == "document") Message(id, from, "document", docLabel(data), data, edited, reactions, expMillis)
    else Message(id, from, "poll", String(data, Charsets.UTF_8), null, edited, reactions, expMillis)

private fun isStickerText(text: String): Boolean =
    text.isNotBlank() && text.length <= 8 && text.none { it.isLetterOrDigit() || it.isWhitespace() }

private data class SharedNote(val id: String, val text: String, val done: Boolean)
private data class ScheduledItem(val id: String, val text: String, val sendAtMillis: Long)

private object ScheduleStore {
    private const val PREFS = "ambra_scheduled_msgs"

    fun load(context: Context, uid: String, chatId: String): List<ScheduledItem> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("${uid}_$chatId", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                ScheduledItem(obj.getString("id"), obj.getString("text"), obj.getLong("at"))
            }.sortedBy { it.sendAtMillis }
        }.getOrDefault(emptyList())
    }

    fun saveAll(context: Context, uid: String, chatId: String, items: List<ScheduledItem>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("text", item.text)
                put("at", item.sendAtMillis)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("${uid}_$chatId", arr.toString()).apply()
    }
}

private fun picture(bytes: ByteArray, sample: Int): Bitmap? {
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private fun rotateForExif(original: ByteArray, bitmap: Bitmap): Bitmap {
    val degrees = try {
        val exif = ExifInterface(ByteArrayInputStream(original))
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } catch (_: Exception) {
        0f
    }
    if (degrees == 0f) return bitmap
    val matrix = Matrix().apply { postRotate(degrees) }
    val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (turned !== bitmap) bitmap.recycle()
    return turned
}

private fun shrinkPhoto(bytes: ByteArray): ByteArray? {
    var sample = 1
    while (sample <= 16) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth / sample <= 1280 && bounds.outHeight / sample <= 1280) break
        sample *= 2
    }
    val raw = picture(bytes, sample) ?: return null
    val longest = maxOf(raw.width, raw.height)
    val scaled = if (longest > 1280) {
        val ratio = 1280f / longest
        Bitmap.createScaledBitmap(raw, (raw.width * ratio).toInt().coerceAtLeast(1), (raw.height * ratio).toInt().coerceAtLeast(1), true)
    } else raw
    val upright = rotateForExif(bytes, scaled)
    var quality = 85
    val out = ByteArrayOutputStream()
    while (quality >= 35) {
        out.reset()
        upright.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (out.size() <= MAX_PHOTO_BYTES) break
        quality -= 10
    }
    if (scaled !== raw) raw.recycle()
    if (out.size() > MAX_PHOTO_BYTES) return null
    return out.toByteArray()
}

private const val PAGE_SIZE = 60

/** Messages can only be edited for this long after sending. */
private const val EDIT_WINDOW_MILLIS = 15 * 60_000L

/** A time of 0 means it is still on its way to the server. */
private fun canStillEdit(sentAt: Long): Boolean =
    sentAt <= 0L || System.currentTimeMillis() - sentAt < EDIT_WINDOW_MILLIS
private const val FIRST_BATCH = 15
private const val ALL_MESSAGES = Int.MAX_VALUE

private val chatCaches = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, Pair<String, Message>>>()
private val keyCache = java.util.concurrent.ConcurrentHashMap<String, String>()
private val keyFetchedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

private const val KEY_CACHE_MILLIS = 60_000L

fun withMyKey(myUid: String, keys: Map<String, String>): Map<String, String> =
    keys + (myUid to Crypto.publicKey(myUid))

suspend fun publicKeysFor(uids: List<String>): Map<String, String> = withTimeout(20_000) {
    val wanted = uids.distinct()
    val now = System.currentTimeMillis()
    val missing = wanted.filter { keyCache[it] == null || now - (keyFetchedAt[it] ?: 0L) > KEY_CACHE_MILLIS }
    if (missing.isNotEmpty()) {
        coroutineScope {
            missing.map { uid ->
                async {
                    val doc = db().collection("users").document(uid).get().await()
                    val username = doc.getString("username").orEmpty()
                    if (username.isNotEmpty()) {
                        val keyDoc = db().collection("usernames").document(username).get().await()
                        val key = keyDoc.getString("publicKey")
                        if (!key.isNullOrBlank()) {
                            keyCache[uid] = key
                            keyFetchedAt[uid] = System.currentTimeMillis()
                        }
                    }
                }
            }.awaitAll()
        }
    }
    val result = mutableMapOf<String, String>()
    for (uid in wanted) {
        val key = keyCache[uid]
        if (key != null) result[uid] = key
    }
    result
}

private fun markRead(context: Context, chatId: String, uid: String) {
    val nowMillis = System.currentTimeMillis()
    val fields = mutableMapOf<String, Any>("lastRead" to mapOf(uid to nowMillis))
    if (AppSettings.readReceipts(context)) fields["seen"] = mapOf(uid to nowMillis)
    db().collection("chats").document(chatId).set(fields, SetOptions.merge())
}

private fun setTyping(chatId: String, uid: String, active: Boolean) {
    val value: Any = if (active) System.currentTimeMillis() else FieldValue.delete()
    db().collection("chats").document(chatId)
        .set(mapOf("typing" to mapOf(uid to value)), SetOptions.merge())
}

private fun disappearLabel(seconds: Long): String = when (seconds) {
    86_400L -> "24h"
    604_800L -> "7d"
    else -> "Off"
}

private fun hasAudioPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun hasLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

@SuppressLint("MissingPermission")
private fun readCurrentLocation(context: Context): String? {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
    val best = providers.mapNotNull { provider ->
        runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
    }.maxByOrNull { it.time } ?: return null
    val lat = String.format(Locale.US, "%.5f", best.latitude)
    val lng = String.format(Locale.US, "%.5f", best.longitude)
    return "Check-in: $lat, $lng"
}

private fun inferOtherUid(chatId: String, myUid: String): String =
    chatId.split("_").firstOrNull { it.isNotBlank() && it != myUid }.orEmpty()

private enum class CmpGlyphKind { PHOTO, CAMERA, PIN, PLUS, VOICE, LOCK }

@Composable
private fun CmpAttachTile(label: String, kind: CmpGlyphKind, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(64.dp).tap(onClick)) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(Segment).border(BorderStroke(1.dp, Hairline), CircleShape),
            contentAlignment = Alignment.Center
        ) { CmpGlyph(kind, Yellow, Modifier.size(22.dp)) }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Color.White, fontSize = 12.sp)
    }
}

@Composable
private fun CmpEmojiTile(label: String, emoji: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(64.dp).tap(onClick)) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(Segment).border(BorderStroke(1.dp, Hairline), CircleShape),
            contentAlignment = Alignment.Center
        ) { Text(emoji, fontSize = 22.sp) }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Color.White, fontSize = 12.sp)
    }
}

@Composable
private fun CmpGlyph(kind: CmpGlyphKind, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val strokeScale = if (kind == CmpGlyphKind.VOICE) 0.125f else 0.105f
        val stroke = Stroke(width = w * strokeScale, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (kind) {
            CmpGlyphKind.PLUS -> {
                drawLine(color, Offset(w * 0.5f, h * 0.18f), Offset(w * 0.5f, h * 0.82f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.18f, h * 0.5f), Offset(w * 0.82f, h * 0.5f), stroke.width, StrokeCap.Round)
            }
            CmpGlyphKind.PHOTO -> {
                drawRoundRect(color, Offset(w * 0.12f, h * 0.18f), Size(w * 0.76f, h * 0.64f), CornerRadius(w * 0.12f, w * 0.12f), style = stroke)
                drawCircle(color, radius = w * 0.08f, center = Offset(w * 0.34f, h * 0.38f))
                val path = Path().apply {
                    moveTo(w * 0.18f, h * 0.74f); lineTo(w * 0.42f, h * 0.52f); lineTo(w * 0.58f, h * 0.66f); lineTo(w * 0.70f, h * 0.54f); lineTo(w * 0.82f, h * 0.74f)
                }
                drawPath(path, color, style = stroke)
            }
            CmpGlyphKind.CAMERA -> {
                drawRoundRect(color, Offset(w * 0.12f, h * 0.28f), Size(w * 0.76f, h * 0.52f), CornerRadius(w * 0.12f, w * 0.12f), style = stroke)
                val bump = Path().apply {
                    moveTo(w * 0.34f, h * 0.28f); lineTo(w * 0.42f, h * 0.18f); lineTo(w * 0.58f, h * 0.18f); lineTo(w * 0.66f, h * 0.28f)
                }
                drawPath(bump, color, style = stroke)
                drawCircle(color, radius = w * 0.15f, center = Offset(w * 0.5f, h * 0.54f), style = stroke)
            }
            CmpGlyphKind.PIN -> {
                drawCircle(color, radius = w * 0.24f, center = Offset(w * 0.5f, h * 0.38f), style = stroke)
                drawCircle(color, radius = w * 0.08f, center = Offset(w * 0.5f, h * 0.38f))
                val tail = Path().apply {
                    moveTo(w * 0.30f, h * 0.50f); lineTo(w * 0.5f, h * 0.86f); lineTo(w * 0.70f, h * 0.50f)
                }
                drawPath(tail, color, style = stroke)
            }
            CmpGlyphKind.VOICE -> {
                val head = Path().apply {
                    moveTo(w * 0.42f, h * 0.10f)
                    cubicTo(w * 0.49f, h * 0.22f, w * 0.53f, h * 0.32f, w * 0.56f, h * 0.38f)
                    lineTo(w * 0.61f, h * 0.44f)
                    cubicTo(w * 0.62f, h * 0.47f, w * 0.59f, h * 0.49f, w * 0.55f, h * 0.49f)
                    cubicTo(w * 0.50f, h * 0.49f, w * 0.48f, h * 0.53f, w * 0.52f, h * 0.56f)
                    cubicTo(w * 0.56f, h * 0.59f, w * 0.55f, h * 0.64f, w * 0.49f, h * 0.66f)
                    cubicTo(w * 0.42f, h * 0.68f, w * 0.39f, h * 0.75f, w * 0.37f, h * 0.84f)
                    lineTo(w * 0.33f, h * 0.92f)
                    moveTo(w * 0.35f, h * 0.75f); lineTo(w * 0.24f, h * 0.70f)
                    cubicTo(w * 0.18f, h * 0.67f, w * 0.15f, h * 0.62f, w * 0.18f, h * 0.57f)
                }
                drawPath(head, color, style = stroke)
                drawArc(color, -35f, 70f, false, Offset(w * 0.52f, h * 0.30f), Size(w * 0.24f, h * 0.42f), style = stroke)
                drawArc(color, -35f, 70f, false, Offset(w * 0.61f, h * 0.22f), Size(w * 0.28f, h * 0.58f), style = stroke)
            }
            CmpGlyphKind.LOCK -> {
                val shackle = Path().apply {
                    moveTo(w * 0.30f, h * 0.46f); lineTo(w * 0.30f, h * 0.32f)
                    cubicTo(w * 0.30f, h * 0.15f, w * 0.70f, h * 0.15f, w * 0.70f, h * 0.32f)
                    lineTo(w * 0.70f, h * 0.46f)
                }
                drawPath(shackle, color, style = stroke)
                drawRoundRect(color, Offset(w * 0.22f, h * 0.46f), Size(w * 0.56f, h * 0.40f), CornerRadius(w * 0.10f, w * 0.10f), style = stroke)
            }
        }
    }
}

@Composable
private fun CmpRecordingStrip(
    millis: Long,
    levels: List<Float>,
    slideDx: Float,
    slideDy: Float,
    cancelling: Boolean,
    locked: Boolean,
    onCancelLocked: () -> Unit,
    onSendLocked: () -> Unit,
    modifier: Modifier = Modifier
) {
    val secs = (millis / 1000L).toInt()
    val timer = "%d:%02d".format(secs / 60, secs % 60)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(26.dp))
            .background(Segment)
            .border(BorderStroke(1.dp, if (cancelling) Red.copy(alpha = 0.6f) else Yellow.copy(alpha = 0.45f)), RoundedCornerShape(26.dp))
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (cancelling) Red else Yellow))
        Spacer(Modifier.width(10.dp))
        Text(timer, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(12.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            levels.takeLast(24).forEach { lvl ->
                Box(Modifier.width(2.5.dp).height((7f + lvl * 22f).dp).clip(RoundedCornerShape(1.5.dp)).background(if (cancelling) Red else Yellow))
            }
        }
        Spacer(Modifier.width(10.dp))
        if (locked) {
            LinkButton("Cancel", Red) { onCancelLocked() }
            Spacer(Modifier.width(12.dp))
            LinkButton("Send", Yellow) { onSendLocked() }
        } else {
            val lockHint = slideDy < -12f
            Text(
                when { cancelling -> "Release to cancel"; lockHint -> "↑ Lock"; else -> "< Cancel" },
                color = if (cancelling) Red else if (lockHint) Yellow else Grey,
                fontSize = 13.sp,
                modifier = Modifier.graphicsLayer { translationX = slideDx.coerceAtMost(0f) * 0.15f }
            )
        }
    }
}

@Composable
private fun HeaderCircle(symbol: String, size: Int, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Segment)
            .border(BorderStroke(1.dp, Hairline), CircleShape)
            .tap(onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = Color.White, fontSize = size.sp)
    }
}

@Composable
private fun VoiceRow(playing: Boolean, speed: Float, onPlay: () -> Unit, onSpeed: () -> Unit) {
    Row(Modifier.width(224.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(Yellow).tap(onPlay), contentAlignment = Alignment.Center) {
            Text(if (playing) "\u25A0" else "\u25B6", color = Black, fontSize = 14.sp)
        }
        Spacer(Modifier.width(10.dp))
        Row(Modifier.weight(1f).height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            listOf(35, 70, 50, 95, 60, 80, 40, 85, 60, 45, 75, 50, 30, 65).forEachIndexed { i, h ->
                Box(Modifier.width(3.dp).fillMaxHeight(h / 100f).clip(RoundedCornerShape(2.dp)).background(if (playing || i < 7) Yellow else Segment))
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            (if (speed == 1.5f) "1.5" else speed.toInt().toString()) + "x",
            color = Color.White, fontSize = 11.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(Black)
                .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(6.dp))
                .tap(onSpeed)
                .padding(horizontal = 6.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun SwipeToQuoteRow(
    enabled: Boolean = true,
    onSwipeAction: () -> Unit,
    content: @Composable (Modifier) -> Unit
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val thresholdPx = with(density) { 72.dp.toPx() }
    val maxDragPx = with(density) { 108.dp.toPx() }

    val offsetX = remember { Animatable(0f) }
    var triggered by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Box(Modifier.fillMaxWidth()) {
        val progress = (abs(offsetX.value) / thresholdPx).coerceIn(0f, 1f)
        if (offsetX.value != 0f) {
            Box(
                Modifier
                    .align(if (offsetX.value > 0f) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 16.dp)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(if (triggered) Yellow.copy(alpha = 0.22f) else Card)
                    .border(BorderStroke(1.dp, if (triggered) Yellow else Hairline), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "\u21A9",
                    color = if (triggered) Yellow else Grey,
                    fontSize = 15.sp,
                    modifier = Modifier.graphicsLayer {
                        alpha = progress
                        scaleX = 0.7f + (0.3f * progress)
                        scaleY = 0.7f + (0.3f * progress)
                    }
                )
            }
        }

        val dragModifier = if (!enabled) Modifier else Modifier.pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragStart = { triggered = false },
                onDragEnd = {
                    if (triggered) onSwipeAction()
                    triggered = false
                    scope.launch { offsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) }
                },
                onDragCancel = {
                    triggered = false
                    scope.launch { offsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) }
                },
                onHorizontalDrag = { change, dragAmount ->
                    change.consume()
                    val next = (offsetX.value + dragAmount).coerceIn(-maxDragPx, maxDragPx)
                    scope.launch { offsetX.snapTo(next) }
                    if (!triggered && abs(next) >= thresholdPx) {
                        triggered = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                }
            )
        }

        content(dragModifier.graphicsLayer { translationX = offsetX.value })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    me: Me,
    start: Convo,
    onBack: () -> Unit,
    onOpenChat: (Convo, String) -> Unit = { _, _ -> },
    pendingCrossQuote: PendingCrossQuote? = null,
    onConsumePendingQuote: () -> Unit = {},
    onStageCrossQuote: (PendingCrossQuote) -> Unit = {},
    initialHighlightId: String = ""
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val storageMode = remember { LocalStore.mode(context, me.uid) }
    var chat by remember { mutableStateOf(start) }
    DisposableEffect(start.id) {
        AppState.openChat = start.id
        onDispose { if (AppState.openChat == start.id) AppState.openChat = "" }
    }
    // Someone who has left a group no longer counts.
    val shotsLocked = chat.shotLock.any { chat.members.isEmpty() || it in chat.members }
    DisposableEffect(shotsLocked) {
        val window = (context as? FragmentActivity)?.window
        window?.let { AppSettings.applyScreenshotBlock(context, it, shotsLocked) }
        // Leaving the chat goes back to this phone's own setting.
        onDispose { window?.let { AppSettings.applyScreenshotBlock(context, it) } }
    }
    var documents by remember { mutableStateOf(listOf<DocumentSnapshot>()) }
    var documentsArrived by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf(true) }
    var localMessages by remember { mutableStateOf(listOf<Message>()) }
    var messages by remember { mutableStateOf(listOf<Message>()) }
    var draft by remember { mutableStateOf("") }
    var editingMsg by remember { mutableStateOf<Message?>(null) }
    var status by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }

    val otherUid = remember(chat) {
        if (chat.group) "" else chat.other(me.uid).ifBlank { inferOtherUid(chat.id, me.uid) }
    }
    val otherUsername = remember(chat, otherUid) {
        if (otherUid.isEmpty()) "" else chat.usernames[otherUid].orEmpty()
    }

    var memberOfChat by remember {
        mutableStateOf(
            if (start.group) start.members.contains(me.uid)
            else start.members.contains(me.uid) || inferOtherUid(start.id, me.uid).isNotEmpty()
        )
    }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    var reportNote by remember { mutableStateOf("") }
    var renamingGroup by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf(start.groupName) }
    var addingMember by remember { mutableStateOf(false) }
    var addMemberInput by remember { mutableStateOf("") }
    var selectedMsg by remember { mutableStateOf<Message?>(null) }
    var infoMsg by remember { mutableStateOf<Message?>(null) }
    var lastTypingPing by remember { mutableStateOf(0L) }

    var schedulePickerOpen by remember { mutableStateOf(false) }
    var capsulePickerOpen by remember { mutableStateOf(false) }
    val waitingItems = rememberWaiting(me.uid)
    var attachOpen by remember { mutableStateOf(false) }
    var viewingPhoto by remember { mutableStateOf<ByteArray?>(null) }
    var viewingOnce by remember { mutableStateOf<ByteArray?>(null) }
    var playingOnce by remember { mutableStateOf<ByteArray?>(null) }
    // When on, the next voice note can only be played once.
    var voiceOnce by remember { mutableStateOf(false) }
    var playingVideo by remember { mutableStateOf<File?>(null) }
    LaunchedEffect(start.id) { Videos.cleanUp(context, start.id) }
    var quotingDraft by remember { mutableStateOf<QuoteRef?>(null) }
    var highlightedMsgId by remember { mutableStateOf(initialHighlightId) }
    val quoteMap = remember { mutableStateMapOf<String, QuoteRef>() }
    val atMap = remember { mutableStateMapOf<String, Long>() }
    var starredIds by remember { mutableStateOf(Stars.ids(context, me.uid)) }

    var forwardingMsg by remember { mutableStateOf<Message?>(null) }
    var forwardTargets by remember { mutableStateOf(listOf<Convo>()) }
    var forwardNote by remember { mutableStateOf("") }

    var quoteTargetMsg by remember { mutableStateOf<Message?>(null) }
    var quoteTargets by remember { mutableStateOf(listOf<Convo>()) }
    var quoteTargetNote by remember { mutableStateOf("") }

    var searching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var peerShow by remember { mutableStateOf(false) }
    var peerOnline by remember { mutableStateOf(false) }
    var peerSeen by remember { mutableStateOf(0L) }
    var peerAvatar by remember(otherUid) { mutableStateOf(LocalStore.loadAvatars(context, me.uid)[otherUid].orEmpty()) }
    var profileOpen by remember { mutableStateOf(false) }
    var profileTab by remember { mutableStateOf("Media") }
    val focus = LocalFocusManager.current
    var nowTick by remember { mutableStateOf(System.currentTimeMillis()) }
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    var scheduledItems by remember { mutableStateOf(ScheduleStore.load(context, me.uid, start.id)) }
    var stickersOpen by remember { mutableStateOf(false) }
    var pollOpen by remember { mutableStateOf(false) }
    var pollQuestion by remember { mutableStateOf("") }
    val pollOptions = remember { mutableStateListOf("", "") }
    var contactPickerOpen by remember { mutableStateOf(false) }
    var contactTargets by remember { mutableStateOf(listOf<Convo>()) }
    var mediaPanel by remember { mutableStateOf("") }

    // Cloud chats load the newest messages first. Phone storage keeps loading everything,
    // because each message must be downloaded to be saved.
    var pageSize by remember(start.id) {
        mutableStateOf(if (storageMode == StorageMode.PHONE || initialHighlightId.isNotEmpty()) ALL_MESSAGES else PAGE_SIZE)
    }
    var scrollAnchorId by remember { mutableStateOf<String?>(null) }
    var pendingJumpId by remember { mutableStateOf<String?>(null) }
    // Search and the media lists need the whole chat.
    LaunchedEffect(searching, mediaPanel, profileOpen) {
        if (searching || mediaPanel.isNotEmpty() || profileOpen) pageSize = ALL_MESSAGES
    }

    var wallpaper by remember { mutableStateOf(ChatPrefs.wallpaper(context, me.uid, start.id).coerceIn(0, WALLPAPERS.size - 1)) }
    var muted by remember { mutableStateOf(ChatPrefs.isMuted(context, me.uid, start.id)) }
    var editingAbout by remember { mutableStateOf(false) }
    var aboutDraft by remember { mutableStateOf("") }

    var recording by remember { mutableStateOf(false) }
    var recordingLocked by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordFile by remember { mutableStateOf<File?>(null) }
    var playingMsgId by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var voiceSpeed by remember { mutableStateOf(1f) }
    var recordMillis by remember { mutableStateOf(0L) }
    var slideDx by remember { mutableStateOf(0f) }
    var slideDy by remember { mutableStateOf(0f) }
    val levels = remember { mutableStateListOf<Float>() }
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val cancelPx = with(density) { 90.dp.toPx() }
    val lockPx = with(density) { 68.dp.toPx() }

    var notesOpen by remember { mutableStateOf(false) }
    var sharedNotes by remember { mutableStateOf(listOf<SharedNote>()) }
    var noteDraft by remember { mutableStateOf("") }

    val cache = remember(start.id) { chatCaches.getOrPut(start.id) { java.util.concurrent.ConcurrentHashMap<String, Pair<String, Message>>() } }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val isAdmin = chat.group && chat.admin == me.uid

    LaunchedEffect(pendingCrossQuote?.messageId) {
        val staged = pendingCrossQuote ?: return@LaunchedEffect
        quotingDraft = QuoteRef(
            messageId = staged.messageId,
            mode = QuoteMode.fromWire(staged.modeWire),
            fromName = staged.fromName,
            kind = staged.kind,
            snippet = staged.snippet,
            sourceChatId = staged.sourceChatId,
            sourceChatTitle = staged.sourceChatTitle
        )
        onConsumePendingQuote()
    }

    fun nameOf(msg: Message): String =
        if (msg.from == me.uid) "You" else chat.names[msg.from] ?: chat.usernames[msg.from] ?: "Contact"

    fun buildQuoteRef(msg: Message, mode: QuoteMode): QuoteRef =
        QuoteRef(
            messageId = msg.id,
            mode = mode,
            fromName = nameOf(msg),
            kind = msg.kind,
            snippet = snippetOf(msg),
            sourceChatId = chat.id,
            sourceChatTitle = chat.title(me.uid)
        )

    fun jumpToSourceChat(sourceChatId: String, messageId: String) {
        if (sourceChatId.isBlank() || sourceChatId == chat.id) {
            val idx = messages.indexOfFirst { it.id == messageId }
            if (idx >= 0) {
                highlightedMsgId = messageId
                scope.launch { listState.animateScrollToItem(idx + 1) }
            } else if (pageSize != ALL_MESSAGES) {
                pendingJumpId = messageId
                pageSize = ALL_MESSAGES
            }
            return
        }
        scope.launch {
            val targetConvo = runCatching {
                val doc = db().collection("chats").document(sourceChatId).get().await()
                if (doc.exists()) convoFrom(doc) else null
            }.getOrNull() ?: Convo(
                id = sourceChatId,
                group = false,
                groupName = "",
                admin = "",
                members = emptyList(),
                names = emptyMap(),
                usernames = emptyMap()
            )
            onOpenChat(targetConvo, messageId)
        }
    }

    LaunchedEffect(highlightedMsgId) {
        if (highlightedMsgId.isNotEmpty()) {
            delay(1_500L)
            highlightedMsgId = ""
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            nowTick = System.currentTimeMillis()
        }
    }

    DisposableEffect(otherUid) {
        val sub = if (otherUid.isNotEmpty()) {
            db().collection("users").document(otherUid).addSnapshotListener { snap, _ ->
                peerShow = snap?.getBoolean("showPresence") != false
                peerOnline = snap?.getBoolean("online") == true
                peerSeen = snap?.getTimestamp("lastSeen")?.toDate()?.time ?: 0L
                if (snap != null && snap.exists()) {
                    val av = snap.getString("avatarB64").orEmpty()
                    peerAvatar = av
                    scope.launch(Dispatchers.IO) { storeAvatar(context, me.uid, otherUid, av) }
                }
            }
        } else null
        onDispose { sub?.remove() }
    }
    val presenceLabel = if (chat.group || otherUid.isEmpty()) "" else {
        presenceText(AppSettings.presence(context), peerShow, peerOnline, peerSeen, nowTick)
    }

    LaunchedEffect(forwardingMsg) {
        if (forwardingMsg == null) return@LaunchedEffect
        try {
            val snap = withTimeout(20_000) {
                db().collection("chats").whereArrayContains("members", me.uid).get().await()
            }
            forwardTargets = snap.documents.map { convoFrom(it) }.filter { it.id != chat.id }
        } catch (_: Exception) {
            forwardNote = "Could not load your chats."
        }
    }

    LaunchedEffect(quoteTargetMsg) {
        if (quoteTargetMsg == null) return@LaunchedEffect
        try {
            val snap = withTimeout(20_000) {
                db().collection("chats").whereArrayContains("members", me.uid).get().await()
            }
            quoteTargets = snap.documents.map { convoFrom(it) }.filter { it.id != chat.id }
        } catch (_: Exception) {
            quoteTargetNote = "Could not load your chats."
        }
    }

    LaunchedEffect(contactPickerOpen) {
        if (!contactPickerOpen) return@LaunchedEffect
        try {
            val snap = withTimeout(20_000) {
                db().collection("chats").whereArrayContains("members", me.uid).get().await()
            }
            contactTargets = snap.documents.map { convoFrom(it) }.filterNot { it.group }
        } catch (_: Exception) {
            status = "Could not load your contacts."
        }
    }

    val typingLabel = remember(chat.typingMillis, me.uid, chat.group, chat.names, chat.usernames) {
        val now = System.currentTimeMillis()
        val activeTypers = chat.typingMillis.filter { (uid, ts) -> uid != me.uid && (now - ts) < 6_000L }.keys
        when {
            activeTypers.isEmpty() -> ""
            !chat.group -> "typing..."
            activeTypers.size == 1 -> {
                val u = activeTypers.first()
                "${chat.names[u] ?: chat.usernames[u] ?: "Someone"} is typing..."
            }
            else -> "${activeTypers.size} people typing..."
        }
    }

    fun stopPlayback() {
        runCatching { player?.stop(); player?.release() }
        player = null
        playingMsgId = null
    }

    fun playAudio(msg: Message) {
        val bytes = msg.mediaBytes ?: return
        if (playingMsgId == msg.id) { stopPlayback(); return }
        stopPlayback()
        try {
            val temp = File.createTempFile("ambra_play_", ".m4a", context.cacheDir)
            temp.writeBytes(bytes)
            val mp = MediaPlayer().apply {
                setDataSource(temp.absolutePath)
                prepare()
                start()
                runCatching { if (voiceSpeed != 1f) playbackParams = playbackParams.setSpeed(voiceSpeed) }
                setOnCompletionListener {
                    runCatching { release() }
                    runCatching { temp.delete() }
                    player = null
                    playingMsgId = null
                }
            }
            player = mp
            playingMsgId = msg.id
        } catch (_: Exception) {
            status = "Could not play voice note."
            playingMsgId = null
        }
    }

    suspend fun dispatchPayload(kind: String, payloadBytes: ByteArray, previewLabel: String, capsuleText: String? = null, openAtMillis: Long = 0L): Boolean {
        val baseMembers = if (chat.members.isNotEmpty()) chat.members else listOfNotNull(me.uid, otherUid.takeIf { it.isNotEmpty() })
        val recipients = (baseMembers + me.uid).distinct()
        val keys = withMyKey(me.uid, publicKeysFor(recipients))
        if (recipients.any { it !in keys }) {
            status = "One of the recipients hasn't set up encryption yet."
            return false
        }
        val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(payloadBytes, keys) }
        val previewSealed = withContext(Dispatchers.Default) { Crypto.encrypt(previewLabel.toByteArray(Charsets.UTF_8), keys) }
        val chatRef = db().collection("chats").document(chat.id)
        val msgRef = chatRef.collection("messages").document()
        val nowMillis = System.currentTimeMillis()
        val expMillis = if (chat.disappearSeconds > 0L && kind != "capsule") nowMillis + chat.disappearSeconds * 1000L else 0L
        if (capsuleText != null) createCapsule(msgRef.id, me.uid, recipients, keys, capsuleText, openAtMillis)
        val chatData = mapOf(
            "isGroup" to chat.group,
            "groupName" to chat.groupName,
            "admin" to chat.admin,
            "members" to recipients,
            "names" to chat.names + mapOf(me.uid to me.name),
            "usernames" to chat.usernames + mapOf(me.uid to me.username),
            "updatedAt" to FieldValue.serverTimestamp(),
            "lastSender" to me.uid,
            "lastKind" to kind,
            "lastIv" to previewSealed.iv,
            "lastBody" to Base64.encodeToString(previewSealed.body, Base64.NO_WRAP),
            "lastKeys" to previewSealed.keys,
            "lastRead" to mapOf(me.uid to nowMillis),
            "typing" to mapOf(me.uid to FieldValue.delete())
        )
        val msgPayload = mutableMapOf<String, Any>(
            "from" to me.uid,
            "kind" to kind,
            "iv" to sealed.iv,
            "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
            "keys" to sealed.keys,
            "at" to FieldValue.serverTimestamp()
        )
        if (expMillis > 0L) msgPayload["expiresAtMillis"] = expMillis
        val activeQuote = quotingDraft
        val replyId = activeQuote?.messageId.orEmpty()
        if (activeQuote != null && replyId.isNotEmpty()) {
            msgPayload["replyTo"] = replyId
            msgPayload["quoteMode"] = activeQuote.mode.wire
            msgPayload["quoteFrom"] = activeQuote.fromName
            msgPayload["quoteKind"] = activeQuote.kind
            msgPayload["quoteSnippet"] = activeQuote.snippet
            msgPayload["quoteSourceChatId"] = activeQuote.sourceChatId.ifBlank { chat.id }
            msgPayload["quoteSourceChatTitle"] = activeQuote.sourceChatTitle.ifBlank { chat.title(me.uid) }
            quoteMap[msgRef.id] = activeQuote
        }
        quotingDraft = null
        if (replyId.isNotEmpty()) clearWaiting(chat.id, replyId, me.uid)

        val batch = db().batch()
        batch.set(chatRef, chatData, SetOptions.merge())
        batch.set(msgRef, msgPayload)
        batch.commit().addOnFailureListener { status = "Could not send. ${it.localizedMessage}" }

        // View once photos are never kept on the phone.
        if (storageMode == StorageMode.PHONE && !isViewOnce(kind)) {
            LocalStore.save(context, me.uid, chat.id, StoredMessage(msgRef.id, me.uid, nowMillis, kind, payloadBytes, expMillis, replyId))
            atMap[msgRef.id] = nowMillis
            val built = when (kind) {
                "photo" -> Message(msgRef.id, me.uid, "photo", "", payloadBytes, expiresAtMillis = expMillis)
                "audio" -> Message(msgRef.id, me.uid, "audio", "Voice note", payloadBytes, expiresAtMillis = expMillis)
                "video" -> Message(msgRef.id, me.uid, "video", "Video", payloadBytes, expiresAtMillis = expMillis)
                "capsule" -> Message(msgRef.id, me.uid, "capsule", "", payloadBytes)
                "location" -> Message(msgRef.id, me.uid, "location", String(payloadBytes, Charsets.UTF_8), null, expiresAtMillis = expMillis)
                "document", "poll" -> richMessage(msgRef.id, me.uid, kind, payloadBytes, expMillis)
                else -> Message(msgRef.id, me.uid, "text", String(payloadBytes, Charsets.UTF_8), null, expiresAtMillis = expMillis)
            }
            localMessages = (localMessages + built).distinctBy { it.id }
        }
        return true
    }

    fun scheduleDraft(delayMillis: Long) {
        val clean = draft.trim()
        if (clean.isEmpty() || blocked || !memberOfChat) return
        val next = (scheduledItems + ScheduledItem(UUID.randomUUID().toString(), clean, System.currentTimeMillis() + delayMillis)).sortedBy { it.sendAtMillis }
        scheduledItems = next
        ScheduleStore.saveAll(context, me.uid, chat.id, next)
        draft = ""; schedulePickerOpen = false; lastTypingPing = 0L; setTyping(chat.id, me.uid, false)
    }

    fun sendCapsule(openAtMillis: Long) {
        val clean = draft.trim()
        capsulePickerOpen = false
        if (clean.isEmpty() || sending || blocked || !memberOfChat) return
        sending = true; status = ""; schedulePickerOpen = false
        scope.launch {
            try {
                if (dispatchPayload("capsule", openAtMillis.toString().toByteArray(Charsets.UTF_8), "\u231B Time capsule", clean, openAtMillis)) {
                    draft = ""; lastTypingPing = 0L; setTyping(chat.id, me.uid, false)
                }
            } catch (e: Exception) {
                status = "Could not lock the capsule. ${e.localizedMessage}"
            }
            sending = false
        }
    }

    fun cancelScheduled(id: String) {
        val next = scheduledItems.filterNot { it.id == id }
        scheduledItems = next
        ScheduleStore.saveAll(context, me.uid, chat.id, next)
    }

    fun sendScheduledNow(item: ScheduledItem) {
        if (sending || blocked || !memberOfChat) return
        cancelScheduled(item.id)
        sending = true; status = ""
        scope.launch {
            runCatching { dispatchPayload("text", item.text.toByteArray(Charsets.UTF_8), item.text.replace('\n', ' ')) }
                .onFailure { status = "Could not send scheduled message. ${it.localizedMessage}" }
            sending = false
        }
    }

    LaunchedEffect(scheduledItems, blocked, memberOfChat) {
        if (scheduledItems.isEmpty() || blocked || !memberOfChat) return@LaunchedEffect
        while (scheduledItems.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val due = scheduledItems.filter { it.sendAtMillis <= now }
            if (due.isNotEmpty()) {
                val remaining = scheduledItems.filter { it.sendAtMillis > now }
                scheduledItems = remaining
                ScheduleStore.saveAll(context, me.uid, chat.id, remaining)
                for (item in due) {
                    val sent = runCatching { dispatchPayload("text", item.text.toByteArray(Charsets.UTF_8), item.text.replace('\n', ' ')) }.getOrDefault(false)
                    if (!sent) {
                        val retry = item.copy(sendAtMillis = System.currentTimeMillis() + 30_000L)
                        scheduledItems = (scheduledItems + retry).sortedBy { it.sendAtMillis }
                        ScheduleStore.saveAll(context, me.uid, chat.id, scheduledItems)
                    }
                }
            } else {
                val nextAt = scheduledItems.minOfOrNull { it.sendAtMillis } ?: break
                delay((nextAt - now).coerceIn(500L, 15_000L))
            }
        }
    }

    fun startRecording() {
        if (sending || blocked || !memberOfChat || recording) return
        status = ""
        try {
            val outFile = File.createTempFile("ambra_voice_", ".m4a", context.cacheDir)
            @Suppress("DEPRECATION")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
            mr.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                // Small mono voice sound, so 5 minutes still fits in one message.
                setAudioChannels(1)
                setAudioSamplingRate(16_000)
                setAudioEncodingBitRate(16_000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            recorder = mr; recordFile = outFile; recordingLocked = false; recording = true
        } catch (_: Exception) {
            status = "Could not start recording."; recording = false; recordingLocked = false
        }
    }

    fun cancelRecording() {
        if (!recording) return
        recording = false; recordingLocked = false
        val mr = recorder; val file = recordFile
        recorder = null; recordFile = null
        runCatching { mr?.stop(); mr?.release() }
        file?.delete()
    }

    fun stopAndSendRecording() {
        if (!recording) return
        recording = false; recordingLocked = false
        val mr = recorder; val file = recordFile
        recorder = null; recordFile = null
        runCatching { mr?.stop(); mr?.release() }
        if (file == null || !file.exists()) return
        sending = true
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                file.delete()
                if (bytes.isEmpty() || bytes.size > MAX_AUDIO_BYTES) status = "Voice note too long or empty."
                else {
                    val once = voiceOnce
                    if (dispatchPayload(if (once) "once_audio" else "audio", bytes, if (once) "View once voice note" else "Voice note")) voiceOnce = false
                }
            } catch (e: Exception) {
                status = "Could not send voice note. ${e.localizedMessage}"
            }
            sending = false
        }
    }

    val audioPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) status = "Microphone permission needed for voice notes."
    }

    LaunchedEffect(recording) {
        if (!recording) { recordMillis = 0L; slideDx = 0f; slideDy = 0f; levels.clear(); return@LaunchedEffect }
        val begun = System.currentTimeMillis()
        while (recording) {
            recordMillis = System.currentTimeMillis() - begun
            val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
            levels.add(sqrt(amp / 32767f).coerceIn(0.08f, 1f))
            if (levels.size > 48) levels.removeAt(0)
            if (recordMillis >= MAX_RECORD_MILLIS) { stopAndSendRecording(); break }
            delay(80)
        }
    }

    val onMicDown by rememberUpdatedState(newValue = fun(): Boolean {
        if (recordingLocked || sending || blocked || !memberOfChat) return false
        if (!hasAudioPermission(context)) { audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO); return false }
        startRecording()
        if (recording) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        return recording
    })

    val onMicRelease by rememberUpdatedState(newValue = fun(heldMillis: Long, dx: Float, dy: Float) {
        if (!recording || recordingLocked) return
        when {
            dx <= -cancelPx -> { cancelRecording(); haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
            dy <= -lockPx -> { recordingLocked = true; slideDx = 0f; slideDy = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
            heldMillis < 500L -> { cancelRecording(); status = "Hold to record, slide up to lock, or release to send." }
            else -> { stopAndSendRecording(); haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        }
    })

    val locationPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasLocationPermission(context)) {
            val loc = readCurrentLocation(context)
            if (loc == null) status = "Could not read location. Turn on Location."
            else {
                sending = true
                scope.launch {
                    runCatching { dispatchPayload("location", loc.toByteArray(Charsets.UTF_8), "Check-in location") }
                        .onFailure { status = "Could not send location." }
                    sending = false
                }
            }
        } else status = "Location permission needed to check in."
    }

    fun sendCheckIn() {
        if (sending || blocked || !memberOfChat) return
        if (!hasLocationPermission(context)) {
            locationPermLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        val loc = readCurrentLocation(context) ?: run { status = "Could not read location. Turn on Location."; return }
        sending = true; status = ""
        scope.launch {
            runCatching { dispatchPayload("location", loc.toByteArray(Charsets.UTF_8), "Check-in location") }
                .onFailure { e -> status = "Could not send location. ${e.localizedMessage}" }
            sending = false
        }
    }

    fun sendPhotoUri(uri: Uri, tempFile: File? = null, once: Boolean = false) {
        if (sending || blocked || !memberOfChat) { tempFile?.delete(); return }
        sending = true; status = ""
        scope.launch {
            try {
                val raw = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
                val jpeg = withContext(Dispatchers.Default) { raw?.let { shrinkPhoto(it) } }
                if (jpeg == null) status = "Photo too large or unreadable." else dispatchPayload(if (once) "once" else "photo", jpeg, if (once) "View once photo" else "Photo")
            } catch (e: Exception) {
                status = "Could not send photo. ${e.localizedMessage}"
            }
            tempFile?.delete(); sending = false
        }
    }

    fun sendDocUri(uri: Uri) {
        if (sending || blocked || !memberOfChat) return
        sending = true; status = ""
        scope.launch {
            try {
                var display = "file"
                var size = -1L
                withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                            if (c.moveToFirst()) {
                                display = c.getString(0) ?: "file"
                                if (!c.isNull(1)) size = c.getLong(1)
                            }
                        }
                    }
                }
                if (size in 0L..MAX_DOC_BYTES.toLong()) {
                    // Small files travel inside the message itself.
                    val raw = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
                    when {
                        raw == null -> status = "Could not read that file."
                        raw.size > MAX_DOC_BYTES -> status = "Could not send that file."
                        else -> dispatchPayload("document", packDoc(display, raw), "Document")
                    }
                } else if ("up:${chat.id}" in Videos.progress) {
                    status = "Wait for the current upload to finish."
                } else {
                    // Big files go up in encrypted pieces, the same way videos do.
                    val members = if (chat.members.isNotEmpty()) chat.members else listOfNotNull(me.uid, otherUid.takeIf { it.isNotEmpty() })
                    val name = display.take(200)
                    Videos.send(context, uri, chat.id, me.uid, members.distinct() - me.uid, chat.disappearSeconds) { details ->
                        dispatchPayload("document", packDoc(name, BIG_FILE_MARK.toByteArray(Charsets.UTF_8) + details), "Document")
                    }
                }
            } catch (e: Exception) {
                status = "Could not send the file. ${e.localizedMessage}"
            }
            sending = false
        }
    }

    fun sendVideoUri(uri: Uri) {
        if (blocked || !memberOfChat) return
        status = ""
        val members = if (chat.members.isNotEmpty()) chat.members else listOfNotNull(me.uid, otherUid.takeIf { it.isNotEmpty() })
        Videos.send(context, uri, chat.id, me.uid, members.distinct() - me.uid, chat.disappearSeconds) { details ->
            dispatchPayload("video", details, "Video")
        }
    }

    fun openDocument(msg: Message) {
        val packed = msg.mediaBytes ?: return
        val name = unpackDocName(packed)
        val big = bigFile(packed)
        val saved = big?.let { Videos.file(context, it) }
        if (big != null && saved?.exists() != true) { Videos.download(context, chat.id, me.uid, big); return }
        val data = if (big == null) unpackDocData(packed) else null
        if (big == null && data == null) { status = "Could not open the file."; return }
        try {
            val dir = File(context.cacheDir, "docs").apply { mkdirs() }
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "file" }
            val file = File(dir, safe)
            if (saved != null) saved.copyTo(file, overwrite = true) else file.writeBytes(data!!)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val ext = safe.substringAfterLast('.', "").lowercase()
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            AppLock.expectReturn()
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            status = "No app on this phone can open that file."
        }
    }

    fun openLink(url: String) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { status = "Could not open that link." }
    }

    val pickDocument = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> if (uri != null) sendDocUri(uri) }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> if (uri != null) sendVideoUri(uri) }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> if (uri != null) sendPhotoUri(uri) }
    val pickOncePhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> if (uri != null) sendPhotoUri(uri, once = true) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved: Boolean ->
        val path = cameraFile; cameraFile = null
        if (path != null) {
            val file = File(path)
            if (saved && file.exists() && file.length() > 0L) sendPhotoUri(Uri.fromFile(file), file) else file.delete()
        }
    }

    fun openCamera() {
        if (sending || blocked || !memberOfChat) return
        try {
            val dir = File(context.cacheDir, "camera").apply { mkdirs() }
            val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
            cameraFile = file.absolutePath
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            AppLock.expectReturn()
            takePhoto.launch(uri)
        } catch (e: Exception) {
            cameraFile = null; status = "Could not open the camera. ${e.localizedMessage}"
        }
    }

    var localLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        markRead(context, start.id, me.uid)
        localMessages = withContext(Dispatchers.IO) {
            LocalStore.load(context, me.uid, start.id).map { stored ->
                if (stored.replyTo.isNotEmpty()) {
                    quoteMap.putIfAbsent(stored.id, QuoteRef(stored.replyTo, QuoteMode.REPLY))
                }
                atMap[stored.id] = stored.atMillis
                when (stored.kind) {
                    "photo" -> Message(stored.id, stored.from, "photo", "", stored.data, expiresAtMillis = stored.expiresAtMillis)
                    "audio" -> Message(stored.id, stored.from, "audio", "Voice note", stored.data, expiresAtMillis = stored.expiresAtMillis)
                    "video" -> Message(stored.id, stored.from, "video", "Video", stored.data, expiresAtMillis = stored.expiresAtMillis)
                    "capsule" -> Message(stored.id, stored.from, "capsule", "", stored.data)
                    "location" -> Message(stored.id, stored.from, "location", String(stored.data, Charsets.UTF_8), null, expiresAtMillis = stored.expiresAtMillis)
                    "document", "poll" -> richMessage(stored.id, stored.from, stored.kind, stored.data, stored.expiresAtMillis)
                    else -> Message(stored.id, stored.from, "text", String(stored.data, Charsets.UTF_8), null, expiresAtMillis = stored.expiresAtMillis)
                }
            }
        }
        localLoaded = true
    }

    var chatReady by remember { mutableStateOf(start.updatedAtMillis > 0L) }

    DisposableEffect(chat.id, me.uid) {
        val chatSub = db().collection("chats").document(chat.id).addSnapshotListener { snap, _ ->
            if (snap != null && snap.exists()) {
                val updated = convoFrom(snap)
                chat = updated
                memberOfChat = if (updated.group) updated.members.contains(me.uid) else true
                chatReady = true
            }
        }
        onDispose { chatSub.remove() }
    }

    DisposableEffect(chat.id, me.uid, chatReady, pageSize) {
        val ordered = db().collection("chats").document(chat.id).collection("messages").orderBy("at")
        val wanted = if (pageSize == ALL_MESSAGES) ordered else ordered.limitToLast(pageSize.toLong())
        val msgSub = wanted
            .addSnapshotListener { snap, problem ->
                if (problem != null) { if (chatReady) { opening = false; status = "Could not load messages. Check your database rules." } }
                else if (snap != null) { documents = snap.documents; documentsArrived = true }
            }
        val notesSub = if (chatReady) {
            db().collection("chats").document(chat.id).collection("notes").addSnapshotListener { snap, _ ->
                if (snap != null) sharedNotes = snap.documents.mapNotNull { d ->
                    val t = d.getString("text").orEmpty()
                    if (t.isBlank()) null else SharedNote(d.id, t, d.getBoolean("done") == true)
                }
            }
        } else null
        val blockSub = if (otherUid.isNotEmpty()) {
            db().collection("users").document(me.uid).collection("blocked").document(otherUid)
                .addSnapshotListener { snap, _ -> blocked = snap?.exists() == true }
        } else null
        onDispose { msgSub.remove(); notesSub?.remove(); blockSub?.remove() }
    }

    DisposableEffect(chat.id, me.uid) {
        onDispose {
            stopPlayback()
            runCatching { recorder?.stop(); recorder?.release() }
            recordFile?.delete()
            setTyping(chat.id, me.uid, false)
        }
    }

    LaunchedEffect(documents, documentsArrived, storageMode, localLoaded) {
        val now = System.currentTimeMillis()
        val presentIds = documents.map { it.id }.toSet()
        suspend fun decodeDocs(list: List<DocumentSnapshot>): List<Message> = withContext(Dispatchers.Default) {
            // Phone storage: collected here, saved in one go, and only then cleared from the server.
            val toStore = mutableListOf<StoredMessage>()
            val toClear = mutableListOf<Pair<DocumentSnapshot, Pair<String, Message>>>()
            val result = list.mapNotNull { doc ->
                val expMillis = doc.getLong("expiresAtMillis") ?: 0L
                if (expMillis in 1..now) {
                    cache.remove(doc.id)
                    LocalStore.remove(context, me.uid, chat.id, doc.id)
                    doc.reference.delete() // Not waited for: Firestore sends it when it can.
                    return@mapNotNull null
                }
                val from = doc.getString("from").orEmpty()
                val kind = doc.getString("kind") ?: "text"
                val iv = doc.getString("iv").orEmpty()
                val bodyText = doc.getString("body").orEmpty()
                val keys = textMap(doc.get("keys"))
                val replyId = doc.getString("replyTo").orEmpty()
                if (replyId.isNotEmpty()) {
                    quoteMap[doc.id] = QuoteRef(
                        messageId = replyId,
                        mode = QuoteMode.fromWire(doc.getString("quoteMode")),
                        fromName = doc.getString("quoteFrom").orEmpty(),
                        kind = doc.getString("quoteKind") ?: "text",
                        snippet = doc.getString("quoteSnippet").orEmpty(),
                        sourceChatId = doc.getString("quoteSourceChatId").orEmpty(),
                        sourceChatTitle = doc.getString("quoteSourceChatTitle").orEmpty()
                    )
                }
                if (isViewOnce(kind)) {
                    val openedBy = (doc.get("openedBy") as? List<*>).orEmpty()
                    val opened = if (from == me.uid) openedBy.isNotEmpty() else me.uid in openedBy
                    atMap[doc.id] = if (doc.metadata.hasPendingWrites()) 0L else (doc.getTimestamp("at")?.toDate()?.time ?: 0L)
                    return@mapNotNull Message(doc.id, from, kind, viewOnceLabel(kind, from == me.uid, opened), null, false, textMap(doc.get("reactions")), expMillis)
                }
                val myKey = keys[me.uid]
                if (iv.isEmpty() || bodyText.isEmpty() || myKey.isNullOrEmpty()) {
                    cache.remove(doc.id)
                    return@mapNotNull null
                }
                val edited = doc.getBoolean("edited") == true
                val reactions = textMap(doc.get("reactions"))
                val fingerprint = "$iv|$edited|$reactions"
                atMap[doc.id] = if (doc.metadata.hasPendingWrites()) 0L else (doc.getTimestamp("at")?.toDate()?.time ?: 0L)
                cache[doc.id]?.takeIf { it.first == fingerprint }?.let { return@mapNotNull it.second }

                val body = Base64.decode(bodyText, Base64.NO_WRAP)
                val plain = Crypto.decrypt(me.uid, iv, body, myKey)
                val atMillis = doc.getTimestamp("at")?.toDate()?.time ?: now
                val msg = if (plain == null) {
                    Message(doc.id, from, "text", "Can't read this message on this phone.", null, edited, reactions, expMillis)
                } else when (kind) {
                    "photo" -> Message(doc.id, from, "photo", "", plain, edited, reactions, expMillis)
                    "audio" -> Message(doc.id, from, "audio", "Voice note", plain, edited, reactions, expMillis)
                    "video" -> Message(doc.id, from, "video", "Video", plain, edited, reactions, expMillis)
                    "capsule" -> Message(doc.id, from, "capsule", "", plain, edited, reactions, expMillis)
                    "location" -> Message(doc.id, from, "location", String(plain, Charsets.UTF_8), null, edited, reactions, expMillis)
                    "document", "poll" -> richMessage(doc.id, from, kind, plain, expMillis, edited, reactions)
                    else -> Message(doc.id, from, "text", String(plain, Charsets.UTF_8), null, edited, reactions, expMillis)
                }
                if (storageMode == StorageMode.PHONE && plain != null) {
                    val storedKind = if (kind in setOf("photo", "audio", "video", "capsule", "location", "document", "poll")) kind else "text"
                    toStore.add(StoredMessage(doc.id, from, atMillis, storedKind, plain, expMillis, replyId))
                    toClear.add(doc to (fingerprint to msg))
                } else {
                    cache[doc.id] = fingerprint to msg
                }
                msg
            }
            if (toStore.isNotEmpty() && LocalStore.saveAll(context, me.uid, chat.id, toStore)) {
                toClear.forEach { (doc, entry) ->
                    cache[doc.id] = entry
                    val remainingKeys = textMap(doc.get("keys")).keys - me.uid
                    if (remainingKeys.isEmpty()) doc.reference.delete()
                    else doc.reference.update("keys.${me.uid}", FieldValue.delete())
                }
            }
            // The newest photos are opened here, off the screen thread, so they show without a stutter.
            result.takeLast(12).forEach { it.photo }
            result
        }
        fun show(decoded: List<Message>) {
            if (storageMode == StorageMode.PHONE && decoded.isNotEmpty()) {
                val known = LinkedHashMap<String, Message>()
                for (m in localMessages) known[m.id] = m
                for (m in decoded) known[m.id] = m
                localMessages = known.values.toList()
            }
            val activeLocal = localMessages.filter { it.expiresAtMillis == 0L || it.expiresAtMillis > now }
            val byId = LinkedHashMap<String, Message>()
            if (storageMode == StorageMode.PHONE) {
                for (m in activeLocal) byId[m.id] = m
            } else {
                for (m in activeLocal.filter { it.id !in presentIds }) byId[m.id] = m
            }
            for (m in decoded) byId[m.id] = m
            messages = byId.values.toList()
            if (decoded.isNotEmpty()) markRead(context, chat.id, me.uid)
        }
        // On first open, show the newest messages while the older ones are still being unlocked.
        val early = messages.isEmpty() && storageMode != StorageMode.PHONE && documents.size > FIRST_BATCH
        if (early) show(decodeDocs(documents.takeLast(FIRST_BATCH)))
        show(decodeDocs(documents))
        if (early && initialHighlightId.isEmpty() && messages.isNotEmpty()) listState.scrollToItem(messages.size)
        if (documentsArrived) opening = false
    }

    var firstScrollDone by remember { mutableStateOf(false) }
    val animatedIds = remember { HashSet<String>() }
    var highlightScrolled by remember { mutableStateOf(false) }
    // The newest message the last time the chat was at the bottom. Anything after it is unread on screen.
    var seenLastId by remember(start.id) { mutableStateOf<String?>(null) }
    var previousLastId by remember(start.id) { mutableStateOf<String?>(null) }
    // Scroll down only when the newest message changes, not when older ones are added.
    LaunchedEffect(messages.lastOrNull()?.id, initialHighlightId) {
        if (messages.isEmpty()) return@LaunchedEffect
        val last = messages.last()
        // Were we at the bottom before this message arrived?
        val wasAtBottom = !listState.canScrollForward ||
            listState.layoutInfo.visibleItemsInfo.any { it.key == previousLastId }
        previousLastId = last.id
        val highlightIdx = if (initialHighlightId.isNotEmpty() && !highlightScrolled) messages.indexOfFirst { it.id == initialHighlightId } else -1
        if (highlightIdx >= 0) {
            highlightScrolled = true
            firstScrollDone = true
            listState.animateScrollToItem(highlightIdx + 1)
        } else if (!firstScrollDone) {
            listState.scrollToItem(messages.size)
            firstScrollDone = true
        } else if (wasAtBottom || last.from == me.uid) {
            // Someone reading older messages is left where they are.
            listState.animateScrollToItem(messages.size)
        }
    }

    // After older messages arrive, stay where you were or go to the one you asked for.
    LaunchedEffect(messages.size) {
        val jump = pendingJumpId
        val anchor = scrollAnchorId
        if (jump != null) {
            val idx = messages.indexOfFirst { it.id == jump }
            if (idx >= 0) {
                pendingJumpId = null
                highlightedMsgId = jump
                listState.animateScrollToItem(idx + 1)
            }
        } else if (anchor != null) {
            val idx = messages.indexOfFirst { it.id == anchor }
            if (idx > 0) {
                scrollAnchorId = null
                listState.scrollToItem(idx)
            }
        }
    }

    fun toggleStar(msg: Message) {
        if (msg.id in starredIds) Stars.remove(context, me.uid, msg.id)
        else Stars.add(context, me.uid, StarItem(chat.id, chat.title(me.uid), msg.id, nameOf(msg), msg.kind, if (msg.kind == "photo" || msg.kind == "audio") "" else msg.text, System.currentTimeMillis()))
        starredIds = Stars.ids(context, me.uid)
        selectedMsg = null
    }

    suspend fun forwardTo(target: Convo, msg: Message): Boolean {
        val kind = if (msg.kind in setOf("photo", "audio", "location", "document")) msg.kind else "text"
        val bytes = if (kind == "photo" || kind == "audio" || kind == "document") msg.mediaBytes ?: return false else msg.text.toByteArray(Charsets.UTF_8)
        val label = when (kind) { "photo" -> "Photo"; "audio" -> "Voice note"; "document" -> "Document"; "location" -> "Check-in location"; else -> msg.text.replace('\n', ' ') }
        val recipients = (target.members + me.uid).distinct()
        val keys = withMyKey(me.uid, publicKeysFor(recipients))
        if (recipients.any { it !in keys }) { forwardNote = "Someone in that chat hasn't set up encryption yet."; return false }
        val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(bytes, keys) }
        val previewSealed = withContext(Dispatchers.Default) { Crypto.encrypt(label.toByteArray(Charsets.UTF_8), keys) }
        val chatRef = db().collection("chats").document(target.id)
        val msgRef = chatRef.collection("messages").document()
        val nowMillis = System.currentTimeMillis()
        val expMillis = if (target.disappearSeconds > 0L) nowMillis + target.disappearSeconds * 1000L else 0L
        val batch = db().batch()
        batch.set(chatRef, mapOf(
            "isGroup" to target.group, "groupName" to target.groupName, "admin" to target.admin, "members" to recipients,
            "names" to target.names + mapOf(me.uid to me.name), "usernames" to target.usernames + mapOf(me.uid to me.username),
            "updatedAt" to FieldValue.serverTimestamp(), "lastSender" to me.uid, "lastKind" to kind,
            "lastIv" to previewSealed.iv, "lastBody" to Base64.encodeToString(previewSealed.body, Base64.NO_WRAP),
            "lastKeys" to previewSealed.keys, "lastRead" to mapOf(me.uid to nowMillis)
        ), SetOptions.merge())
        val payload = mutableMapOf<String, Any>("from" to me.uid, "kind" to kind, "iv" to sealed.iv, "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP), "keys" to sealed.keys, "at" to FieldValue.serverTimestamp())
        if (expMillis > 0L) payload["expiresAtMillis"] = expMillis
        batch.set(msgRef, payload)
        withTimeout(20_000) { batch.commit().await() }
        if (storageMode == StorageMode.PHONE) LocalStore.save(context, me.uid, target.id, StoredMessage(msgRef.id, me.uid, nowMillis, kind, bytes, expMillis))
        return true
    }

    fun send() {
        val text = draft.trim()
        if (text.isEmpty() || sending || blocked || !memberOfChat) return
        val targetEdit = editingMsg
        if (targetEdit != null && !canStillEdit(atMap[targetEdit.id] ?: 0L)) {
            editingMsg = null; draft = ""
            status = "Messages can only be edited for 15 minutes."
            return
        }
        sending = true; status = ""
        scope.launch {
            try {
                if (targetEdit != null) {
                    val baseMembers = if (chat.members.isNotEmpty()) chat.members else listOfNotNull(me.uid, otherUid.takeIf { it.isNotEmpty() })
                    val recipients = (baseMembers + me.uid).distinct()
                    val keys = withMyKey(me.uid, publicKeysFor(recipients))
                    if (recipients.any { it !in keys }) { status = "One of the recipients hasn't set up encryption yet."; sending = false; return@launch }
                    val plainBytes = text.toByteArray(Charsets.UTF_8)
                    val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(plainBytes, keys) }
                    withTimeout(20_000) {
                        db().collection("chats").document(chat.id).collection("messages").document(targetEdit.id)
                            .update(mapOf("iv" to sealed.iv, "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP), "keys" to sealed.keys, "edited" to true)).await()
                    }
                    if (storageMode == StorageMode.PHONE) {
                        LocalStore.save(context, me.uid, chat.id, StoredMessage(targetEdit.id, me.uid, atMap[targetEdit.id] ?: System.currentTimeMillis(), "text", plainBytes, targetEdit.expiresAtMillis, quoteMap[targetEdit.id]?.messageId.orEmpty()))
                        localMessages = localMessages.map { if (it.id == targetEdit.id) Message(it.id, it.from, "text", text, null, true, it.reactions, it.expiresAtMillis) else it }
                    }
                    editingMsg = null; draft = ""; lastTypingPing = 0L; setTyping(chat.id, me.uid, false)
                } else {
                    draft = ""; schedulePickerOpen = false; lastTypingPing = 0L
                    dispatchPayload("text", text.toByteArray(Charsets.UTF_8), text.replace('\n', ' '))
                }
            } catch (e: Exception) {
                status = "Could not send. ${e.localizedMessage}"
            }
            sending = false
        }
    }

    // Closes the edit box by itself when the 15 minutes run out.
    LaunchedEffect(editingMsg) {
        val target = editingMsg ?: return@LaunchedEffect
        val sentAt = atMap[target.id] ?: 0L
        if (sentAt <= 0L) return@LaunchedEffect
        delay((sentAt + EDIT_WINDOW_MILLIS - System.currentTimeMillis()).coerceAtLeast(0L))
        editingMsg = null; draft = ""
        status = "Messages can only be edited for 15 minutes."
    }

    fun addSharedNote() {
        val clean = noteDraft.trim(); if (clean.isEmpty()) return; noteDraft = ""
        scope.launch { runCatching { db().collection("chats").document(chat.id).collection("notes").add(mapOf("text" to clean, "done" to false, "by" to me.uid)).await() } }
    }

    fun toggleSharedNote(note: SharedNote) {
        scope.launch { runCatching { db().collection("chats").document(chat.id).collection("notes").document(note.id).update("done", !note.done).await() } }
    }

    fun deleteSharedNote(note: SharedNote) {
        scope.launch { runCatching { db().collection("chats").document(chat.id).collection("notes").document(note.id).delete().await() } }
    }

    fun toggleReaction(msg: Message, emoji: String) {
        selectedMsg = null
        val currentEmoji = msg.reactions[me.uid]
        val nextReactions = if (currentEmoji == emoji) msg.reactions - me.uid else msg.reactions + (me.uid to emoji)
        messages = messages.map { if (it.id == msg.id) Message(it.id, it.from, it.kind, it.text, it.mediaBytes, it.edited, nextReactions, it.expiresAtMillis) else it }
        scope.launch {
            runCatching {
                val fv: Any = if (currentEmoji == emoji) FieldValue.delete() else emoji
                db().collection("chats").document(chat.id).collection("messages").document(msg.id).update("reactions.${me.uid}", fv).await()
            }
        }
    }

    fun voteOnPoll(msg: Message, index: Int) = toggleReaction(msg, "#$index")

    fun createPoll() {
        val question = pollQuestion.trim()
        val options = pollOptions.map { it.trim() }.filter { it.isNotEmpty() }
        if (question.isEmpty() || options.size < 2 || sending || blocked || !memberOfChat) return
        sending = true; status = ""
        scope.launch {
            try {
                dispatchPayload("poll", (listOf(question) + options).joinToString("\n").toByteArray(Charsets.UTF_8), "Poll: $question")
            } catch (e: Exception) {
                status = "Could not send the poll. ${e.localizedMessage}"
            }
            pollQuestion = ""; pollOptions.clear(); pollOptions.addAll(listOf("", "")); pollOpen = false
            sending = false
        }
    }

    fun sendSticker(emoji: String) {
        if (sending || blocked || !memberOfChat) return
        stickersOpen = false
        sending = true; status = ""
        scope.launch {
            try { dispatchPayload("text", emoji.toByteArray(Charsets.UTF_8), emoji) }
            catch (e: Exception) { status = "Could not send. ${e.localizedMessage}" }
            sending = false
        }
    }

    fun sendContactCard(target: Convo) {
        if (sending || blocked || !memberOfChat) return
        val peer = target.other(me.uid)
        val name = target.names[peer] ?: target.usernames[peer] ?: return
        val username = target.usernames[peer].orEmpty()
        val card = "\uD83D\uDC64 Contact: $name" + if (username.isNotEmpty()) "\n@$username" else ""
        contactPickerOpen = false
        sending = true; status = ""
        scope.launch {
            try { dispatchPayload("text", card.toByteArray(Charsets.UTF_8), "Contact: $name") }
            catch (e: Exception) { status = "Could not send. ${e.localizedMessage}" }
            sending = false
        }
    }

    fun saveGroupAbout() {
        if (!isAdmin) return
        val clean = aboutDraft.trim()
        scope.launch {
            try {
                db().collection("chats").document(chat.id).update("groupDescription", clean).await()
                editingAbout = false
            } catch (_: Exception) { status = "Could not save the description." }
        }
    }

    fun deleteForMe(msg: Message) {
        if (playingMsgId == msg.id) stopPlayback()
        storedFile(msg.kind, msg.mediaBytes)?.let { Videos.forget(context, chat.id, me.uid, it) }
        selectedMsg = null
        LocalStore.remove(context, me.uid, chat.id, msg.id)
        localMessages = localMessages.filterNot { it.id == msg.id }
        messages = messages.filterNot { it.id == msg.id }
        cache.remove(msg.id)
        scope.launch {
            runCatching { db().collection("chats").document(chat.id).collection("messages").document(msg.id).update("keys.${me.uid}", FieldValue.delete()).await() }
        }
    }

    suspend fun syncChatPreviewAfterUnsend(deletedId: String) {
        val chatRef = db().collection("chats").document(chat.id)
        val remaining = runCatching {
            chatRef.collection("messages")
                .orderBy("at", Query.Direction.DESCENDING)
                .limit(5)
                .get().await()
                .documents.filterNot { it.id == deletedId }
        }.getOrDefault(emptyList())

        val prev = remaining.firstOrNull()
        if (prev == null) {
            chatRef.set(
                mapOf(
                    "lastSender" to me.uid,
                    "lastKind" to "deleted",
                    "lastIv" to "",
                    "lastBody" to "",
                    "lastKeys" to emptyMap<String, String>()
                ),
                SetOptions.merge()
            ).await()
            return
        }

        val prevFrom = prev.getString("from").orEmpty()
        val prevKind = prev.getString("kind") ?: "text"
        val prevIv = prev.getString("iv").orEmpty()
        val prevBody = prev.getString("body").orEmpty()
        val prevKeys = textMap(prev.get("keys"))
        val prevPlain = runCatching {
            val myKey = prevKeys[me.uid] ?: return@runCatching null
            Crypto.decrypt(me.uid, prevIv, Base64.decode(prevBody, Base64.NO_WRAP), myKey)
        }.getOrNull()
        val label = when (prevKind) {
            "photo" -> "Photo"
            "audio" -> "Voice note"
            "video" -> "Video"
            "location" -> "Check-in location"
            "document" -> "Document"
            "poll" -> "Poll"
            else -> prevPlain?.let { String(it, Charsets.UTF_8).replace('\n', ' ') } ?: "Message"
        }
        val baseMembers = if (chat.members.isNotEmpty()) chat.members else listOfNotNull(me.uid, otherUid.takeIf { it.isNotEmpty() })
        val recipients = (baseMembers + me.uid).distinct()
        val keys = withMyKey(me.uid, publicKeysFor(recipients))
        if (recipients.all { it in keys }) {
            val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(label.toByteArray(Charsets.UTF_8), keys) }
            chatRef.set(
                mapOf(
                    "lastSender" to prevFrom,
                    "lastKind" to prevKind,
                    "lastIv" to sealed.iv,
                    "lastBody" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
                    "lastKeys" to sealed.keys
                ),
                SetOptions.merge()
            ).await()
        }
    }

    fun unsendForEveryone(msg: Message) {
        if (msg.from != me.uid) return
        if (msg.kind == "capsule") deleteCapsule(msg.id)
        if (waitingItems.any { it.chatId == chat.id && it.messageId == msg.id }) db().collection("waiting").document("${chat.id}_${msg.id}").delete()
        if (playingMsgId == msg.id) stopPlayback()
        storedFile(msg.kind, msg.mediaBytes)?.let { Videos.unsend(context, chat.id, it) }
        selectedMsg = null
        LocalStore.remove(context, me.uid, chat.id, msg.id)
        localMessages = localMessages.filterNot { it.id == msg.id }
        messages = messages.filterNot { it.id == msg.id }
        cache.remove(msg.id)
        scope.launch {
            try {
                db().collection("chats").document(chat.id).collection("messages").document(msg.id).delete().await()
                runCatching { syncChatPreviewAfterUnsend(msg.id) }
            } catch (_: Exception) {
                status = "Could not unsend message."
            }
        }
    }

    fun cycleDisappear() {
        val next = when (chat.disappearSeconds) { 0L -> 86_400L; 86_400L -> 604_800L; else -> 0L }
        scope.launch { runCatching { db().collection("chats").document(chat.id).set(mapOf("disappearSeconds" to next), SetOptions.merge()).await() } }
    }

    fun toggleShotLock() {
        val change = if (me.uid in chat.shotLock) FieldValue.arrayRemove(me.uid) else FieldValue.arrayUnion(me.uid)
        scope.launch {
            try { db().collection("chats").document(chat.id).set(mapOf("shotLock" to change), SetOptions.merge()).await() }
            catch (_: Exception) { status = "Could not change screenshot blocking." }
        }
    }

    fun saveGroupRename() {
        val clean = newGroupName.trim(); if (!isAdmin || clean.isEmpty()) return
        scope.launch {
            try { db().collection("chats").document(chat.id).update("groupName", clean).await(); renamingGroup = false }
            catch (_: Exception) { status = "Could not rename group." }
        }
    }

    fun addGroupMember() {
        if (!isAdmin) return
        scope.launch {
            try {
                val person = findPerson(addMemberInput)
                when {
                    person == null -> status = "No one has that username."
                    chat.members.contains(person.uid) -> status = "Already in the group."
                    chat.members.size >= MAX_GROUP -> status = "A group can have up to $MAX_GROUP people."
                    else -> {
                        db().collection("chats").document(chat.id).update(
                            mapOf("members" to FieldValue.arrayUnion(person.uid), "names.${person.uid}" to person.name, "usernames.${person.uid}" to person.username)
                        ).await()
                        addMemberInput = ""; addingMember = false; status = ""
                    }
                }
            } catch (_: Exception) { status = "Could not add member." }
        }
    }

    fun removeGroupMember(targetUid: String) {
        if (!isAdmin || targetUid == me.uid) return
        scope.launch { runCatching { db().collection("chats").document(chat.id).update("members", FieldValue.arrayRemove(targetUid)).await() } }
    }

    fun sendReport(reason: String) {
        scope.launch {
            try {
                withTimeout(20_000) {
                    db().collection("reports").add(mapOf("reporter" to me.uid, "reported" to otherUid, "reportedUsername" to otherUsername, "chatId" to chat.id, "reason" to reason, "createdAt" to FieldValue.serverTimestamp())).await()
                }
                reporting = false; reportNote = "Thanks. Your report was sent. You can also block this user."
            } catch (e: Exception) { reportNote = "Could not send the report. ${e.localizedMessage}" }
        }
    }

    fun toggleBlock() {
        if (otherUid.isEmpty()) return
        scope.launch {
            try {
                val ref = db().collection("users").document(me.uid).collection("blocked").document(otherUid)
                if (blocked) ref.delete().await() else ref.set(mapOf("at" to FieldValue.serverTimestamp())).await()
                confirmBlock = false; menuOpen = false
            } catch (_: Exception) { status = "Could not update block list." }
        }
    }

    fun leave() {
        scope.launch {
            try { leaveGroup(chat, me.uid).await(); confirmLeave = false; menuOpen = false; onBack() }
            catch (_: Exception) { status = "Could not leave group." }
        }
    }

    @Composable
    fun SharedContent(tab: String) {
        when (tab) {
            "Media" -> {
                val photos = messages.filter { it.kind == "photo" }
                val videos = messages.filter { it.kind == "video" }
                if (photos.isEmpty() && videos.isEmpty()) Text("No photos or videos in this chat yet.", color = Grey, fontSize = 14.sp)
                photos.chunked(4).forEach { rowItems ->
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowItems.forEach { m ->
                            m.photo?.let { bmp ->
                                Image(bitmap = bmp.asImageBitmap(), contentDescription = "Photo", contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)).tap { viewingPhoto = m.mediaBytes })
                            }
                        }
                    }
                }
                videos.forEach { m ->
                    VideoInfo.from(m.mediaBytes)?.let { info ->
                        val percent = Videos.progress[info.fileId]
                        val label = if (percent != null) "Downloading ${(percent * 100).toInt()}%" else "\u25B6 Video  •  ${info.sizeLabel}"
                        Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().tap {
                            val saved = Videos.file(context, info)
                            if (saved.exists()) playingVideo = saved else Videos.download(context, chat.id, me.uid, info)
                        }.padding(vertical = 8.dp))
                    }
                }
            }
            "Docs" -> {
                val docs = messages.filter { it.kind == "document" }
                if (docs.isEmpty()) Text("No documents in this chat yet.", color = Grey, fontSize = 14.sp)
                docs.forEach { m ->
                    val percent = bigFile(m.mediaBytes)?.let { Videos.progress[it.fileId] }
                    val label = m.text.lineSequence().first() + (percent?.let { "  ${(it * 100).toInt()}%" } ?: "")
                    Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().tap { openDocument(m) }.padding(vertical = 8.dp))
                }
            }
            else -> {
                val linkRegex = Regex("https?://\\S+")
                val links = messages.filter { it.kind == "text" }.flatMap { m -> linkRegex.findAll(m.text).map { it.value }.toList() }.distinct()
                if (links.isEmpty()) Text("No links in this chat yet.", color = Grey, fontSize = 14.sp)
                links.forEach { url ->
                    Text(url, color = Yellow, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().tap { openLink(url) }.padding(vertical = 8.dp))
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(Black)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(32.dp))
                .background(Card)
                .border(1.dp, Hairline, RoundedCornerShape(32.dp))
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HeaderCircle("\u2039", 26, onBack)
            Spacer(Modifier.width(10.dp))
            Row(
                Modifier.weight(1f).tap {
                    focus.clearFocus()
                    if (chat.group) menuOpen = true else if (otherUid.isNotEmpty()) profileOpen = true
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(36.dp).clip(CircleShape).border(1.dp, Yellow.copy(alpha = 0.45f), CircleShape)) {
                    AvatarBadge(chat.title(me.uid), if (chat.group) "" else peerAvatar, 36)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(chat.title(me.uid), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = buildString {
                        if (typingLabel.isNotEmpty()) append(typingLabel)
                        else if (chat.group) append("Group  •  ${chat.members.size} members")
                        else if (otherUsername.isNotEmpty()) append("@$otherUsername")
                        else append("Direct chat")
                        if (typingLabel.isEmpty() && presenceLabel.isNotEmpty()) append("  •  $presenceLabel")
                        if (chat.disappearSeconds > 0L) append("  •  ${disappearLabel(chat.disappearSeconds)}")
                    }
                    Text(sub, color = Yellow, fontSize = 11.sp, maxLines = 1, modifier = Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE))
                }
            }
            HeaderCircle("\u270E", 17) { notesOpen = !notesOpen }
            if (chat.group || otherUid.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                HeaderCircle("\u22EE", 20) { confirmLeave = false; confirmBlock = false; renamingGroup = false; addingMember = false; menuOpen = !menuOpen }
            }
        }

        AnimatedVisibility(visible = notesOpen) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline))
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("SHARED NOTES & TASKS", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                    LinkButton("Close", Grey) { notesOpen = false }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        value = noteDraft, onValueChange = { noteDraft = it },
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp), cursorBrush = SolidColor(Yellow),
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Segment).border(BorderStroke(1.dp, Hairline), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                        decorationBox = { input -> if (noteDraft.isEmpty()) Text("Add shared note or task...", color = Grey, fontSize = 14.sp); input() }
                    )
                    Spacer(Modifier.width(8.dp))
                    LinkButton("Add", Yellow) { addSharedNote() }
                }
                sharedNotes.forEach { note ->
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text((if (note.done) "✓ " else "○ ") + note.text, color = if (note.done) Grey else Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f).tap { toggleSharedNote(note) })
                        Spacer(Modifier.width(8.dp))
                        LinkButton("Del", Red) { deleteSharedNote(note) }
                    }
                }
            }
        }

        AnimatedVisibility(visible = menuOpen) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                LinkButton("Search in chat", Yellow) { searching = true; menuOpen = false }
                LinkButton("Media, links and docs", Yellow) { mediaPanel = "Media"; menuOpen = false }
                LinkButton("Disappearing messages: ${disappearLabel(chat.disappearSeconds)}", Yellow) { cycleDisappear() }
                LinkButton(
                    when {
                        me.uid in chat.shotLock -> "Block screenshots for everyone: On"
                        shotsLocked -> "Screenshots blocked by someone here (tap to add yours)"
                        else -> "Block screenshots for everyone: Off"
                    },
                    Yellow
                ) { toggleShotLock() }
                LinkButton("Wallpaper: ${WALLPAPERS[wallpaper].first} (tap to change)", Yellow) {
                    wallpaper = (wallpaper + 1) % WALLPAPERS.size
                    ChatPrefs.setWallpaper(context, me.uid, chat.id, wallpaper)
                }
                LinkButton(if (muted) "Unmute notifications" else "Mute notifications", Yellow) {
                    if (muted) ChatPrefs.unmute(context, me.uid, chat.id) else ChatPrefs.mute(context, me.uid, chat.id, Long.MAX_VALUE)
                    muted = ChatPrefs.isMuted(context, me.uid, chat.id)
                }
                if (chat.group) {
                    Text("About this group", color = Grey, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                    if (editingAbout) {
                        Group { Field(aboutDraft, { if (it.length <= 200) aboutDraft = it }, "Group description") }
                        Row { LinkButton("Save", Yellow) { saveGroupAbout() }; Spacer(Modifier.width(20.dp)); LinkButton("Cancel", Grey) { editingAbout = false } }
                    } else {
                        Text(chat.description.ifEmpty { "No description yet." }, color = Color.White, fontSize = 14.sp)
                        if (isAdmin) LinkButton("Edit description", Yellow) { aboutDraft = chat.description; editingAbout = true }
                    }
                    Text(
                        "Members (${chat.members.size}): " + chat.members.joinToString(", ") { uid ->
                            (chat.names[uid] ?: chat.usernames[uid] ?: "Member") + if (uid == chat.admin) " (admin)" else ""
                        },
                        color = Grey, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
                    )
                }
                if (isAdmin) {
                    if (renamingGroup) {
                        Group { Field(newGroupName, { if (it.length <= 40) newGroupName = it }, "Group name") }
                        Row { LinkButton("Save", Yellow) { saveGroupRename() }; Spacer(Modifier.width(20.dp)); LinkButton("Cancel", Grey) { renamingGroup = false } }
                    } else LinkButton("Rename group", Yellow) { newGroupName = chat.groupName; renamingGroup = true }
                    if (addingMember) {
                        Group { Field(addMemberInput, { addMemberInput = it }, "Friend's username") }
                        Row { LinkButton("Add", Yellow) { addGroupMember() }; Spacer(Modifier.width(20.dp)); LinkButton("Cancel", Grey) { addingMember = false } }
                    } else LinkButton("Add member", Yellow) { addMemberInput = ""; addingMember = true }
                    chat.members.filter { it != me.uid }.forEach { memberUid ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(chat.names[memberUid] ?: chat.usernames[memberUid] ?: memberUid, color = Color.White, fontSize = 14.sp)
                            LinkButton("Remove", Red) { removeGroupMember(memberUid) }
                        }
                    }
                }
                if (otherUid.isNotEmpty()) {
                    if (confirmBlock) {
                        Text(if (blocked) "Unblock @$otherUsername?" else "Block @$otherUsername?", color = Color.White, fontSize = 15.sp)
                        Row { LinkButton(if (blocked) "Unblock" else "Block", Red) { toggleBlock() }; Spacer(Modifier.width(20.dp)); LinkButton("Cancel") { confirmBlock = false } }
                    } else LinkButton(if (blocked) "Unblock user" else "Block user", Red) { confirmBlock = true }
                    if (reporting) {
                        Text("Report @$otherUsername for:", color = Color.White, fontSize = 15.sp)
                        listOf("Spam", "Harassment or threats", "Fake account", "Something else").forEach { reason -> LinkButton(reason, Yellow) { sendReport(reason) } }
                        LinkButton("Cancel") { reporting = false }
                    } else LinkButton("Report user", Red) { reportNote = ""; reporting = true }
                    if (reportNote.isNotEmpty()) Text(reportNote, color = Yellow, fontSize = 13.sp)
                }
                if (chat.group && memberOfChat) {
                    if (confirmLeave) {
                        Text("Leave ${chat.groupName}?", color = Color.White, fontSize = 15.sp)
                        Row { LinkButton("Leave", Red) { leave() }; Spacer(Modifier.width(20.dp)); LinkButton("Cancel") { confirmLeave = false } }
                    } else LinkButton("Leave group", Red) { confirmLeave = true }
                }
            }
        }

        if (mediaPanel.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        listOf("Media", "Docs", "Links").forEach { tab ->
                            LinkButton(tab, if (mediaPanel == tab) Yellow else Grey) { mediaPanel = tab }
                        }
                    }
                    LinkButton("Close", Grey) { mediaPanel = "" }
                }
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    SharedContent(mediaPanel)
                }
            }
        }

        if (scheduledItems.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("SCHEDULED (${scheduledItems.size})", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                scheduledItems.forEach { item ->
                    val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(item.sendAtMillis))
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("\"${item.text}\" at $timeStr", color = Color.White, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp)); LinkButton("Now", Yellow) { sendScheduledNow(item) }
                        Spacer(Modifier.width(12.dp)); LinkButton("Cancel", Red) { cancelScheduled(item.id) }
                    }
                }
            }
        }

        val menuMsg = selectedMsg?.let { picked -> messages.firstOrNull { it.id == picked.id } }
        if (menuMsg != null) {
            val own = menuMsg.from == me.uid
            val canSend = !blocked && memberOfChat
            val isMedia = menuMsg.kind == "photo" || menuMsg.kind == "audio" || menuMsg.kind == "document" || menuMsg.kind == "video"
            val bigDoc = if (menuMsg.kind == "document") bigFile(menuMsg.mediaBytes) else null
            val videoFile = storedFile(menuMsg.kind, menuMsg.mediaBytes)?.let { Videos.file(context, it) }?.takeIf { it.exists() }
            val fileName: String
            val fileBytes: ByteArray?
            val raw = menuMsg.mediaBytes
            when {
                !isMedia || raw == null || menuMsg.kind == "video" || bigDoc != null -> { fileName = ""; fileBytes = null }
                menuMsg.kind == "document" -> { fileName = unpackDocName(raw); fileBytes = unpackDocData(raw) }
                menuMsg.kind == "photo" -> { fileName = "Ambra_${menuMsg.id}.jpg"; fileBytes = raw }
                else -> { fileName = "Ambra_${menuMsg.id}.m4a"; fileBytes = raw }
            }
            fun answer(mode: QuoteMode): (() -> Unit)? =
                if (canSend) ({ quotingDraft = buildQuoteRef(menuMsg, mode) }) else null

            MessageMenu(
                sender = nameOf(menuMsg),
                preview = snippetOf(menuMsg),
                mine = own,
                saved = menuMsg.id in starredIds,
                myReaction = menuMsg.reactions[me.uid],
                quickReactions = QUICK_REACTIONS,
                onDismiss = { selectedMsg = null },
                actions = MenuActions(
                    react = if (menuMsg.kind == "poll") null else ({ emoji -> toggleReaction(menuMsg, emoji) }),
                    reply = answer(QuoteMode.REPLY),
                    thread = answer(QuoteMode.THREAD),
                    quote = answer(QuoteMode.QUOTE),
                    quoteToChat = if (menuMsg.kind == "poll" || menuMsg.kind == "capsule" || isViewOnce(menuMsg.kind)) null else ({ quoteTargetNote = ""; quoteTargetMsg = menuMsg }),
                    forward = if (menuMsg.kind == "poll" || isViewOnce(menuMsg.kind) || menuMsg.kind == "capsule" || menuMsg.kind == "video" || bigDoc != null) null else ({ forwardNote = ""; forwardingMsg = menuMsg }),
                    toggleSave = if (isViewOnce(menuMsg.kind)) null else ({ toggleStar(menuMsg) }),
                    copy = if (!isMedia && !isViewOnce(menuMsg.kind) && menuMsg.text.isNotEmpty()) ({ clipboard.setText(AnnotatedString(menuMsg.text)) }) else null,
                    edit = if (own && canSend && menuMsg.kind == "text" && canStillEdit(atMap[menuMsg.id] ?: 0L)) ({ editingMsg = menuMsg; draft = menuMsg.text }) else null,
                    download = if (fileBytes == null && videoFile == null) null else ({
                        val name = if (bigDoc != null) unpackDocName(menuMsg.mediaBytes!!) else videoFile?.let { "Ambra_${menuMsg.id}.${it.extension}" } ?: fileName
                        scope.launch {
                            val note = withContext(Dispatchers.IO) {
                                val data = fileBytes ?: videoFile!!.readBytes()
                                if (menuMsg.kind == "photo") savePhotoToGallery(context, data) else saveToDownloads(context, name, data)
                            }
                            Toast.makeText(context, note, Toast.LENGTH_SHORT).show()
                        }
                    }),
                    share = if (fileBytes == null && videoFile == null) null else ({
                        val name = if (bigDoc != null) unpackDocName(menuMsg.mediaBytes!!) else videoFile?.let { "Ambra_${menuMsg.id}.${it.extension}" } ?: fileName
                        if (!shareFile(context, name, fileBytes ?: videoFile!!.readBytes())) status = "Could not share the file."
                    }),
                    info = if (own) ({ infoMsg = menuMsg }) else null,
                    needsReply = if (own && canSend && menuMsg.kind != "poll" && menuMsg.kind != "capsule") ({
                        scope.launch {
                            val done = runCatching { markNeedsReply(chat.id, menuMsg.id, me.uid, chat.members, snippetOf(menuMsg)) }
                            done.onSuccess { Toast.makeText(context, "Marked as needs reply", Toast.LENGTH_SHORT).show() }
                                .onFailure { status = "Could not mark it. ${it.localizedMessage}" }
                        }
                    }) else null,
                    deleteForMe = { deleteForMe(menuMsg) },
                    unsend = if (own) ({ unsendForEveryone(menuMsg) }) else null
                )
            )
        }

        val pendingQuoteMsg = quoteTargetMsg
        if (pendingQuoteMsg != null) {
            Column(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("QUOTE INTO CHAT", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                    LinkButton("Close", Grey) { quoteTargetMsg = null; quoteTargetNote = "" }
                }
                if (quoteTargetNote.isNotEmpty()) Text(quoteTargetNote, color = Yellow, fontSize = 13.sp)
                if (quoteTargets.isEmpty()) Text("No other chats yet.", color = Grey, fontSize = 13.sp)
                Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    quoteTargets.forEach { target ->
                        Text(target.title(me.uid), color = Color.White, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().tap {
                            val ref = buildQuoteRef(pendingQuoteMsg, QuoteMode.QUOTE)
                            quoteTargetMsg = null
                            onStageCrossQuote(
                                PendingCrossQuote(
                                    targetChatId = target.id,
                                    sourceChatId = ref.sourceChatId,
                                    sourceChatTitle = ref.sourceChatTitle,
                                    messageId = ref.messageId,
                                    modeWire = ref.mode.wire,
                                    fromName = ref.fromName,
                                    kind = ref.kind,
                                    snippet = ref.snippet
                                )
                            )
                        }.padding(vertical = 8.dp))
                    }
                }
            }
        }

        infoMsg?.let { msg ->
            val sentAt = atMap[msg.id] ?: 0L
            val receipts = AppSettings.readReceipts(context)
            val people = chat.members.filter { it != me.uid }.map { uid ->
                val delivered = sentAt > 0L && ((chat.deliveredMillis[uid] ?: 0L) >= sentAt || (chat.lastReadMillis[uid] ?: 0L) >= sentAt)
                val read = sentAt > 0L && receipts && (chat.seenMillis[uid] ?: 0L) >= sentAt
                val state = when { read -> "Read"; delivered -> "Delivered"; sentAt > 0L -> "Sent"; else -> "Sending" }
                (chat.names[uid] ?: chat.usernames[uid] ?: "Contact") to state
            }
            MessageInfoDialog(
                if (sentAt > 0L) SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(sentAt)) else "Sending...",
                people
            ) { infoMsg = null }
        }

        val forwardMsg = forwardingMsg
        if (forwardMsg != null) {
            Column(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("FORWARD TO", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                    LinkButton("Close", Grey) { forwardingMsg = null; forwardNote = "" }
                }
                if (forwardNote.isNotEmpty()) Text(forwardNote, color = Yellow, fontSize = 13.sp)
                if (forwardTargets.isEmpty()) Text("No other chats yet.", color = Grey, fontSize = 13.sp)
                Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    forwardTargets.forEach { target ->
                        Text(target.title(me.uid), color = Color.White, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().tap {
                            scope.launch {
                                forwardNote = "Sending..."
                                runCatching { if (forwardTo(target, forwardMsg)) forwardNote = "Forwarded to ${target.title(me.uid)}." }
                                    .onFailure { forwardNote = "Could not forward. ${it.localizedMessage}" }
                            }
                        }.padding(vertical = 8.dp))
                    }
                }
            }
        }

        val shownMessages = if (searching && searchQuery.isNotBlank()) messages.filter { it.text.contains(searchQuery.trim(), ignoreCase = true) } else messages
        if (searching) {
            Row(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = searchQuery, onValueChange = { searchQuery = it },
                    textStyle = TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = SolidColor(Yellow),
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Segment).padding(horizontal = 12.dp, vertical = 8.dp),
                    decorationBox = { input -> if (searchQuery.isEmpty()) Text("Search messages", color = Grey, fontSize = 16.sp); input() }
                )
                Spacer(Modifier.width(10.dp)); LinkButton("Close", Grey) { searching = false; searchQuery = "" }
            }
            if (searchQuery.isNotBlank()) Text("${shownMessages.size} found", color = Grey, fontSize = 12.sp, modifier = Modifier.padding(start = 16.dp, top = 4.dp))
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().background(WALLPAPERS[wallpaper].second).padding(horizontal = 16.dp)
                    // Stays hidden for the moment it takes to reach the bottom, so there is no jump.
                    .graphicsLayer { alpha = if (firstScrollDone || messages.isEmpty()) 1f else 0f },
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "lock-pill") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            "\uD83D\uDD12  END-TO-END ENCRYPTED",
                            color = Grey,
                            fontSize = 10.sp,
                            letterSpacing = 1.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Card)
                                .border(1.dp, Hairline, RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    if (opening && messages.isEmpty()) {
                        Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) {
                            Text("Opening messages\u2026", color = Grey, fontSize = 13.sp)
                        }
                    }
                    if (pageSize != ALL_MESSAGES && documents.size >= pageSize) {
                        Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
                            LinkButton("Load earlier messages", Yellow) {
                                scrollAnchorId = messages.firstOrNull()?.id
                                pageSize += PAGE_SIZE
                            }
                        }
                    }
                }
                items(shownMessages, key = { it.id }) { msg ->
                    val mine = msg.from == me.uid
                    val senderName = if (chat.group && !mine) chat.names[msg.from] ?: chat.usernames[msg.from] ?: "Member" else ""
                    val isHighlighted = highlightedMsgId == msg.id || selectedMsg?.id == msg.id
                    var entered by remember(msg.id) {
                        mutableStateOf(!(firstScrollDone && msg.id == messages.lastOrNull()?.id && msg.id !in animatedIds))
                    }
                    LaunchedEffect(msg.id) { animatedIds.add(msg.id); entered = true }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = entered,
                        enter = fadeIn(tween(180)) + slideInVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) { it / 3 }
                    ) {
                        SwipeToQuoteRow(
                            enabled = !blocked && memberOfChat,
                            onSwipeAction = {
                                val mode = if (mine) QuoteMode.THREAD else QuoteMode.QUOTE
                                quotingDraft = buildQuoteRef(msg, mode)
                                selectedMsg = null
                            }
                        ) { dragModifier ->
                            Column(
                                modifier = dragModifier.fillMaxWidth().animateContentSize(tween(180)),
                                horizontalAlignment = if (mine) Alignment.End else Alignment.Start
                            ) {
                                if (senderName.isNotEmpty()) Text(senderName, color = Grey, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                                val bubble = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomEnd = if (mine) 4.dp else 22.dp, bottomStart = if (mine) 22.dp else 4.dp)
                                Box(
                                    modifier = Modifier
                                        .widthIn(max = 284.dp)
                                        .clip(bubble)
                                        .background(
                                            when {
                                                isHighlighted -> Yellow.copy(alpha = 0.22f)
                                                mine -> Color(0xFF1A1A1E)
                                                else -> Card
                                            }
                                        )
                                        .border(
                                            1.dp,
                                            when {
                                                isHighlighted -> Yellow
                                                mine -> Yellow.copy(alpha = 0.42f)
                                                else -> Hairline
                                            },
                                            bubble
                                        )
                                        .combinedClickable(
                                            onClick = { val bytes = msg.mediaBytes; if (msg.kind == "audio") playAudio(msg) else if (msg.kind == "document") openDocument(msg) else if (msg.kind == "video") {
                                                val info = VideoInfo.from(msg.mediaBytes)
                                                if (info != null) {
                                                    val saved = Videos.file(context, info)
                                                    if (saved.exists()) { playingVideo = saved } else { Videos.download(context, chat.id, me.uid, info) }
                                                }
                                            } else if (msg.kind == "photo" && bytes != null) viewingPhoto = bytes else if (isViewOnce(msg.kind) && !mine) {
                                                scope.launch {
                                                    try {
                                                        val picture = openViewOnce(chat.id, msg.id, me.uid)
                                                        if (picture == null) status = "This was already opened."
                                                        else if (msg.kind == "once_audio") { stopPlayback(); playingOnce = picture }
                                                        else viewingOnce = picture
                                                    } catch (_: Exception) {
                                                        status = "Connect to the internet to open this."
                                                    }
                                                }
                                            } },
                                            onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); selectedMsg = msg }
                                        )
                                        .padding(if (msg.kind == "photo") 6.dp else 12.dp)
                                ) {
                                    Column {
                                        val quotedRef = quoteMap[msg.id]
                                        if (quotedRef != null) {
                                            val isCrossChat = quotedRef.sourceChatId.isNotBlank() && quotedRef.sourceChatId != chat.id
                                            val quoted = if (!isCrossChat) messages.firstOrNull { it.id == quotedRef.messageId } else null
                                            val author = quoted?.let(::nameOf) ?: quotedRef.fromName.ifBlank { "Member" }
                                            val preview = quoted?.let(::snippetOf) ?: quotedRef.snippet.ifBlank { "Post unavailable" }
                                            val headerLabel = if (isCrossChat && quotedRef.sourceChatTitle.isNotBlank()) {
                                                "${quotedRef.mode.badge} · $author · ${quotedRef.sourceChatTitle}"
                                            } else {
                                                "${quotedRef.mode.badge} · $author"
                                            }
                                            Column(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .background(Black.copy(alpha = 0.45f))
                                                    .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(14.dp))
                                                    .tap {
                                                        if (isCrossChat) {
                                                            jumpToSourceChat(quotedRef.sourceChatId, quotedRef.messageId)
                                                        } else {
                                                            val targetIndex = shownMessages.indexOfFirst { it.id == quotedRef.messageId }
                                                            if (targetIndex >= 0) {
                                                                highlightedMsgId = quotedRef.messageId
                                                                scope.launch { listState.animateScrollToItem(targetIndex + 1) }
                                                            } else if (pageSize != ALL_MESSAGES) {
                                                                pendingJumpId = quotedRef.messageId
                                                                pageSize = ALL_MESSAGES
                                                            }
                                                        }
                                                    }
                                                    .padding(horizontal = 10.dp, vertical = 7.dp)
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Box(
                                                        Modifier
                                                            .width(3.dp)
                                                            .height(12.dp)
                                                            .clip(RoundedCornerShape(2.dp))
                                                            .background(if (isCrossChat || quotedRef.mode == QuoteMode.QUOTE) Yellow else Grey)
                                                    )
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(headerLabel, color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                Spacer(Modifier.height(3.dp))
                                                Text(preview, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                if (isCrossChat && quotedRef.sourceChatTitle.isNotBlank()) {
                                                    Spacer(Modifier.height(4.dp))
                                                    Text("↗ Jump to ${quotedRef.sourceChatTitle}", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                                }
                                            }
                                            Spacer(Modifier.height(6.dp))
                                        }
                                        if (msg.kind == "photo" && msg.photo == null) Text("Photo could not open.", color = Grey, fontSize = 14.sp)
                                        msg.photo?.let { bmp ->
                                            Image(bitmap = bmp.asImageBitmap(), contentDescription = "Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(14.dp)))
                                        }
                                        if (msg.kind == "audio") {
                                            VoiceRow(playingMsgId == msg.id, voiceSpeed, { playAudio(msg) }) { voiceSpeed = if (voiceSpeed == 1f) 1.5f else if (voiceSpeed == 1.5f) 2f else 1f; player?.let { p -> runCatching { if (p.isPlaying) p.playbackParams = p.playbackParams.setSpeed(voiceSpeed) } } }
                                        } else if (msg.kind == "capsule") {
                                            val openAt = msg.mediaBytes?.let { String(it, Charsets.UTF_8).toLongOrNull() } ?: 0L
                                            CapsuleBubble(msg.id, openAt, mine, me.uid, chat.id)
                                        } else if (msg.kind == "video") {
                                            VideoBubble(chat.id, me.uid, mine, remember(msg.id) { VideoInfo.from(msg.mediaBytes) })
                                        } else if (msg.kind == "document" && bigFile(msg.mediaBytes) != null) {
                                            BigFileBubble(chat.id, me.uid, mine, msg.text, remember(msg.id) { bigFile(msg.mediaBytes)!! })
                                        } else if (msg.kind == "poll") {
                                            val pollLines = msg.text.split("\n")
                                            val myVote = msg.reactions[me.uid]
                                            val totalVotes = msg.reactions.values.count { it.startsWith("#") }
                                            Text("\uD83D\uDCCA " + pollLines.first(), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                            pollLines.drop(1).forEachIndexed { i, option ->
                                                val votes = msg.reactions.values.count { it == "#$i" }
                                                val chosen = myVote == "#$i"
                                                Row(
                                                    Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(10.dp))
                                                        .background(Segment)
                                                        .border(BorderStroke(1.dp, if (chosen) Yellow.copy(alpha = 0.5f) else Hairline), RoundedCornerShape(10.dp))
                                                        .tap { voteOnPoll(msg, i) }.padding(horizontal = 10.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text((if (chosen) "\u25CF " else "\u25CB ") + option, color = Color.White, fontSize = 15.sp, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                                                    Text("$votes", color = if (chosen) Yellow else Grey, fontSize = 14.sp)
                                                }
                                            }
                                            Text("$totalVotes vote" + if (totalVotes == 1) "" else "s", color = Grey, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                                        } else if (msg.text.isNotEmpty()) {
                                            val big = msg.kind == "text" && isStickerText(msg.text)
                                            Text(msg.text, color = Color.White, fontSize = if (big) 44.sp else 16.sp, modifier = if (msg.kind == "photo") Modifier.padding(top = 6.dp, start = 6.dp, end = 6.dp) else Modifier)
                                        }
                                        if (waitingItems.any { it.chatId == chat.id && it.messageId == msg.id }) Text("\u23F3 Needs reply", color = Yellow, fontSize = 11.sp)
                                        if (msg.id in starredIds) Text("★", color = Yellow, fontSize = 11.sp)
                                        if (msg.edited) Text("edited", color = Grey, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                                    }
                                }
                                Row(Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val sentAt = atMap[msg.id] ?: 0L
                                    if (sentAt > 0L) Text(SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(sentAt)), color = Grey, fontSize = 10.sp)
                                    if (mine) {
                                        val state = tickState(chat, me.uid, sentAt, AppSettings.readReceipts(context))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            when (state) { 0 -> "\u25F7"; 1 -> "\u2713"; else -> "\u2713\u2713" },
                                            color = if (state == 3) Yellow else Grey,
                                            fontSize = 11.sp, fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                if (msg.reactions.isNotEmpty() && msg.kind != "poll") {
                                    Row(modifier = Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        msg.reactions.values.groupingBy { it }.eachCount().forEach { (emoji, count) ->
                                            Box(
                                                Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Segment)
                                                    .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(10.dp))
                                                    .tap { toggleReaction(msg, emoji) }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text(if (count > 1) "$emoji $count" else emoji, color = Color.White, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val showJump by remember {
                derivedStateOf {
                    val info = listState.layoutInfo
                    val lastVisible = info.visibleItemsInfo.lastOrNull()
                    lastVisible != null && (
                        lastVisible.index < info.totalItemsCount - 1 ||
                            lastVisible.offset + lastVisible.size - info.viewportEndOffset > 200
                        )
                }
            }
            LaunchedEffect(listState.canScrollForward, messages.lastOrNull()?.id) {
                if (!listState.canScrollForward) seenLastId = messages.lastOrNull()?.id
            }
            val seenIdx = messages.indexOfLast { it.id == seenLastId }
            val unseen = if (seenIdx < 0) 0 else messages.drop(seenIdx + 1).count { it.from != me.uid }

            JumpToLatestButton(
                visible = showJump && firstScrollDone && !searching,
                unseen = unseen,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 10.dp)
            ) {
                scope.launch { listState.animateScrollToItem(messages.size) }
            }
        }

        if (capsulePickerOpen) CapsulePicker(onPick = { sendCapsule(it) }, onDismiss = { capsulePickerOpen = false })
        viewingPhoto?.let { bytes -> PhotoViewer(bytes) { viewingPhoto = null } }
        viewingOnce?.let { bytes -> ViewOnceViewer(bytes) { viewingOnce = null } }
        playingOnce?.let { bytes -> ViewOnceVoicePlayer(bytes) { playingOnce = null } }
        playingVideo?.let { file -> VideoPlayer(file) { playingVideo = null } }
        Videos.progress["up:${chat.id}"]?.let { amount ->
            Column(Modifier.fillMaxWidth().background(Card).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Sending file ${(amount * 100).toInt()}%  •  keep Ambra open", color = Yellow, fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
                androidx.compose.material3.LinearProgressIndicator(progress = { amount }, color = Yellow, trackColor = Segment, modifier = Modifier.fillMaxWidth())
            }
        }
        Videos.problems["up:${chat.id}"]?.let { Text(it, color = Red, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).tap { Videos.problems.remove("up:${chat.id}") }) }
        if (status.isNotEmpty()) Text(status, color = Red, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))

        AnimatedVisibility(visible = voiceOnce) {
            Row(Modifier.fillMaxWidth().background(Card).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("\u2460  Next voice note plays once", color = Yellow, fontSize = 13.sp)
                LinkButton("Cancel", Grey) { voiceOnce = false }
            }
        }

        AnimatedVisibility(visible = editingMsg != null) {
            Row(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Editing message", color = Yellow, fontSize = 13.sp)
                LinkButton("Cancel", Grey) { editingMsg = null; draft = "" }
            }
        }

        AnimatedVisibility(visible = schedulePickerOpen && editingMsg == null) {
            Row(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Schedule:", color = Grey, fontSize = 13.sp)
                LinkButton("15m", Yellow) { scheduleDraft(15 * 60_000L) }
                LinkButton("1h", Yellow) { scheduleDraft(60 * 60_000L) }
                LinkButton("3h", Yellow) { scheduleDraft(3 * 60 * 60_000L) }
                LinkButton("\u231B Capsule", Yellow) { if (draft.isBlank()) status = "Type the capsule message first." else capsulePickerOpen = true }
                LinkButton("Close", Grey) { schedulePickerOpen = false }
            }
        }

        AnimatedVisibility(visible = attachOpen && editingMsg == null && !recording, enter = expandVertically(tween(180)) + fadeIn(tween(180)), exit = shrinkVertically(tween(150)) + fadeOut(tween(150))) {
            Column(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    CmpAttachTile("Photos", CmpGlyphKind.PHOTO) { attachOpen = false; if (!sending) { AppLock.expectReturn(); pickPhoto.launch("image/*") } }
                    CmpAttachTile("Camera", CmpGlyphKind.CAMERA) { attachOpen = false; openCamera() }
                    CmpAttachTile("Location", CmpGlyphKind.PIN) { attachOpen = false; sendCheckIn() }
                    CmpEmojiTile("Document", "\uD83D\uDCC4") { attachOpen = false; if (!sending) { AppLock.expectReturn(); pickDocument.launch("*/*") } }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    CmpEmojiTile("Video", "\uD83C\uDFAC") { attachOpen = false; if (!sending) { AppLock.expectReturn(); pickVideo.launch("video/*") } }
                    CmpEmojiTile("Contact", "\uD83D\uDC64") { attachOpen = false; contactPickerOpen = true; stickersOpen = false; pollOpen = false }
                    CmpEmojiTile("Poll", "\uD83D\uDCCA") { attachOpen = false; pollOpen = true; stickersOpen = false; contactPickerOpen = false }
                    CmpEmojiTile("Stickers", "\uD83D\uDE0A") { attachOpen = false; stickersOpen = true; pollOpen = false; contactPickerOpen = false }
                }
                Row(Modifier.fillMaxWidth()) {
                    CmpEmojiTile("Once photo", "\u2460") { attachOpen = false; if (!sending) { AppLock.expectReturn(); pickOncePhoto.launch("image/*") } }
                    Spacer(Modifier.width(24.dp))
                    CmpEmojiTile("Once voice", "\uD83C\uDFA4") { attachOpen = false; voiceOnce = true }
                }
            }
        }

        if (stickersOpen) {
            Column(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("STICKERS", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                    LinkButton("Close", Grey) { stickersOpen = false }
                }
                Column(Modifier.heightIn(max = 210.dp).verticalScroll(rememberScrollState())) {
                    STICKERS.chunked(6).forEach { rowItems ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            rowItems.forEach { e -> Text(e, fontSize = 32.sp, modifier = Modifier.tap { sendSticker(e) }.padding(6.dp)) }
                        }
                    }
                }
            }
        }

        if (contactPickerOpen) {
            Column(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("SHARE A CONTACT", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                    LinkButton("Close", Grey) { contactPickerOpen = false }
                }
                if (contactTargets.isEmpty()) Text("No contacts to share yet.", color = Grey, fontSize = 13.sp)
                Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    contactTargets.forEach { target ->
                        Text(target.title(me.uid), color = Color.White, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().tap { sendContactCard(target) }.padding(vertical = 8.dp))
                    }
                }
            }
        }

        if (pollOpen) {
            Column(Modifier.fillMaxWidth().background(Card).border(BorderStroke(1.dp, Hairline)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("NEW POLL", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                    LinkButton("Close", Grey) { pollOpen = false }
                }
                Group { Field(pollQuestion, { if (it.length <= 120) pollQuestion = it }, "Question") }
                pollOptions.forEachIndexed { i, option ->
                    Spacer(Modifier.height(6.dp))
                    Group { Field(option, { v -> if (v.length <= 60) pollOptions[i] = v }, "Option ${i + 1}") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (pollOptions.size < 4) { LinkButton("Add option", Yellow) { pollOptions.add("") }; Spacer(Modifier.width(20.dp)) }
                    LinkButton("Send poll", Yellow) { createPoll() }
                }
            }
        }

        quotingDraft?.let { draftQuote ->
            val isCross = draftQuote.sourceChatId.isNotBlank() && draftQuote.sourceChatId != chat.id
            val bannerTitle = if (isCross && draftQuote.sourceChatTitle.isNotBlank()) {
                "Quoting ${draftQuote.fromName.ifBlank { "Member" }} · ${draftQuote.sourceChatTitle}"
            } else {
                "${draftQuote.mode.badge} · ${draftQuote.fromName.ifBlank { "Member" }}"
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Card)
                    .border(BorderStroke(1.dp, if (isCross) Yellow.copy(alpha = 0.5f) else Hairline))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(bannerTitle, color = Yellow, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        QuoteMode.entries.forEach { mode ->
                            val active = draftQuote.mode == mode
                            Text(
                                mode.label,
                                color = if (active) Black else Grey,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) Yellow else Segment)
                                    .tap { quotingDraft = draftQuote.copy(mode = mode) }
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(draftQuote.snippet, color = Grey, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                LinkButton("Cancel", Grey) { quotingDraft = null }
            }
        }

        when {
            chat.group && !memberOfChat -> Text("You are no longer in this group.", color = Grey, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
            blocked -> Text("You blocked this user.", color = Grey, fontSize = 14.sp, modifier = Modifier.padding(16.dp))
            else -> {
                val plusTurn by animateFloatAsState(if (attachOpen) 45f else 0f, tween(180), label = "plusTurn")
                val micScale by animateFloatAsState(if (recording) 1.28f else 1f, tween(160), label = "micScale")
                val showMic = editingMsg == null && draft.isBlank()

                Column(Modifier.fillMaxWidth().background(Black)) {
                    AnimatedVisibility(
                        visible = recording && !recordingLocked,
                        modifier = Modifier.fillMaxWidth().height(0.dp).wrapContentHeight(Alignment.Bottom, unbounded = true),
                        enter = fadeIn(tween(160)),
                        exit = fadeOut(tween(120))
                    ) {
                        Box(Modifier.fillMaxWidth().padding(end = 12.dp, top = 6.dp), contentAlignment = Alignment.CenterEnd) {
                            val lockActive = slideDy <= -lockPx
                            Box(
                                Modifier
                                    .graphicsLayer { translationY = (slideDy.coerceIn(-lockPx, 0f)) * 0.25f }
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(if (lockActive) Yellow else Card)
                                    .border(BorderStroke(1.dp, if (lockActive) Yellow else Hairline), RoundedCornerShape(22.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                CmpGlyph(CmpGlyphKind.LOCK, if (lockActive) Black else Yellow, Modifier.size(20.dp))
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.Bottom) {
                        Box(Modifier.weight(1f)) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .graphicsLayer { alpha = if (recording) 0f else 1f }
                                    .clip(RoundedCornerShape(26.dp))
                                    .background(Card)
                                    .border(1.dp, Hairline, RoundedCornerShape(26.dp))
                                    .padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (editingMsg == null) {
                                    Box(Modifier.size(40.dp).clip(CircleShape).background(if (attachOpen) Yellow.copy(alpha = 0.18f) else Segment).tap { if (!sending) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); attachOpen = !attachOpen } }, contentAlignment = Alignment.Center) {
                                        CmpGlyph(CmpGlyphKind.PLUS, if (attachOpen) Yellow else Color.White, Modifier.size(20.dp).graphicsLayer { rotationZ = plusTurn })
                                    }
                                    Spacer(Modifier.width(10.dp))
                                }
                                Box(Modifier.weight(1f).padding(vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
                                    if (draft.isEmpty()) Text("Message", color = Grey.copy(alpha = 0.8f), fontSize = 18.sp)
                                    BasicTextField(
                                        value = draft,
                                        onValueChange = { next ->
                                            draft = next
                                            if (editingMsg == null) {
                                                val now = System.currentTimeMillis()
                                                if (next.isNotBlank() && now - lastTypingPing > 3_000L) { lastTypingPing = now; setTyping(chat.id, me.uid, true) }
                                                else if (next.isBlank() && lastTypingPing != 0L) { lastTypingPing = 0L; setTyping(chat.id, me.uid, false) }
                                            }
                                        },
                                        textStyle = TextStyle(color = Color.White, fontSize = 18.sp), cursorBrush = SolidColor(Yellow), maxLines = 5, modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (editingMsg == null && draft.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Box(Modifier.size(36.dp).clip(CircleShape).tap { schedulePickerOpen = !schedulePickerOpen }, contentAlignment = Alignment.Center) {
                                        Text("⏱", color = Yellow, fontSize = 18.sp)
                                    }
                                }
                            }
                            if (recording) {
                                CmpRecordingStrip(recordMillis, levels, slideDx, slideDy, slideDx <= -cancelPx, recordingLocked, { cancelRecording() }, { stopAndSendRecording() }, Modifier.fillMaxWidth().height(52.dp).pointerInput(Unit) {})
                            }
                        }

                        Spacer(Modifier.width(8.dp))

                        if (showMic && !recordingLocked) {
                            Box(
                                Modifier
                                    .size(52.dp)
                                    .graphicsLayer { scaleX = micScale; scaleY = micScale }
                                    .clip(CircleShape)
                                    .background(Yellow)
                                    .pointerInput(Unit) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            if (!onMicDown()) { waitForUpOrCancellation(); return@awaitEachGesture }
                                            val downTime = System.currentTimeMillis(); var dx = 0f; var dy = 0f
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull() ?: break
                                                if (!change.pressed) break
                                                dx += change.position.x - change.previousPosition.x; dy += change.position.y - change.previousPosition.y
                                                slideDx = dx; slideDy = dy; change.consume()
                                            }
                                            onMicRelease(System.currentTimeMillis() - downTime, dx, dy)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) { CmpGlyph(CmpGlyphKind.VOICE, Black, Modifier.size(30.dp)) }
                        } else if (!recordingLocked) {
                            Box(Modifier.size(52.dp).clip(CircleShape).background(Yellow).tap { send() }, contentAlignment = Alignment.Center) {
                                Text(if (sending) "…" else "↑", color = Black, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }

    if (profileOpen && otherUid.isNotEmpty()) {
        BackHandler { profileOpen = false }
        // Drawn over the chat, so the draft and scroll position are kept.
        Box(Modifier.fillMaxSize().background(Black).pointerInput(Unit) {}) {
            ContactProfileScreen(
                chat = chat,
                myUid = me.uid,
                onBack = { profileOpen = false },
                peerUid = otherUid,
                shared = {
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        listOf("Media", "Docs", "Links").forEach { tab ->
                            LinkButton(tab, if (profileTab == tab) Yellow else Grey) { profileTab = tab }
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) { SharedContent(profileTab) }
                },
                onMessage = { profileOpen = false }
            )
        }
    }
    }
}

/** Floating round button that takes the chat back to the newest message. */
@Composable
private fun JumpToLatestButton(
    visible: Boolean,
    unseen: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(160)) + scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), initialScale = 0.6f),
        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.6f)
    ) {
        Box(Modifier.size(width = 48.dp, height = 50.dp)) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Black.copy(alpha = 0.82f))
                    .border(1.dp, Yellow.copy(alpha = 0.35f), CircleShape)
                    .tap(onClick),
                contentAlignment = Alignment.Center
            ) {
                val tint = Yellow
                Canvas(Modifier.size(18.dp)) {
                    val w = size.width
                    val h = size.height
                    val line = 2.dp.toPx()
                    drawLine(tint, Offset(w * 0.5f, h * 0.1f), Offset(w * 0.5f, h * 0.88f), line, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.18f, h * 0.56f), Offset(w * 0.5f, h * 0.88f), line, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.82f, h * 0.56f), Offset(w * 0.5f, h * 0.88f), line, StrokeCap.Round)
                }
            }
            if (unseen > 0) {
                Text(
                    if (unseen > 99) "99+" else unseen.toString(),
                    color = Black,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Yellow)
                        .padding(horizontal = 6.dp, vertical = 1.dp)
                )
            }
        }
    }
}
