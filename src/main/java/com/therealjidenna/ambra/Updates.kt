package com.therealjidenna.ambra

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.firebase.firestore.DocumentSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val STATUS_LIFETIME_MILLIS = 24L * 60L * 60L * 1000L
private const val STATUS_PHOTO_BYTES = 450_000
private const val STATUS_SECONDS = 5

// Background and text colour pairs for text statuses.
private val STATUS_BACKGROUNDS = listOf(
    Color(0xFFFFD60A) to Color(0xFF000000),
    Color(0xFF0A84FF) to Color(0xFFFFFFFF),
    Color(0xFF30D158) to Color(0xFF000000),
    Color(0xFFBF5AF2) to Color(0xFFFFFFFF),
    Color(0xFFFF453A) to Color(0xFFFFFFFF),
    Color(0xFF2C2C2E) to Color(0xFFFFFFFF)
)

private class StatusItem(
    val id: String,
    val owner: String,
    val ownerName: String,
    val ownerUsername: String,
    val kind: String,
    val text: String,
    val photo: Bitmap?,
    val bg: Int,
    val createdAt: Long,
    val expiresAt: Long
)

private class StatusViewerRow(val uid: String, val name: String, val username: String, val at: Long)

/** Remembers on this phone which statuses you have already opened. */
private object SeenStatus {
    private const val PREFS = "ambra_seen_status"

    fun ids(context: Context, uid: String): Set<String> =
        (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(uid, null) ?: emptySet()).toSet()

    fun add(context: Context, uid: String, id: String) {
        val next = ids(context, uid) + id
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(uid, next).apply()
    }
}

private fun timeLabel(millis: Long): String =
    if (millis <= 0L) "" else SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))

private fun rotateStatusPhoto(original: ByteArray, bitmap: Bitmap): Bitmap {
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
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

/** Shrinks a photo so the encrypted status fits comfortably in one database document. */
private fun shrinkStatusPhoto(bytes: ByteArray): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val biggest = maxOf(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (biggest / (sample * 2) >= 1280) sample *= 2
    val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val longest = maxOf(raw.width, raw.height)
    val scaled = if (longest > 1280) {
        val ratio = 1280f / longest
        Bitmap.createScaledBitmap(raw, (raw.width * ratio).toInt().coerceAtLeast(1), (raw.height * ratio).toInt().coerceAtLeast(1), true)
    } else raw
    val upright = rotateStatusPhoto(bytes, scaled)
    var quality = 85
    val out = ByteArrayOutputStream()
    while (quality >= 35) {
        out.reset()
        upright.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (out.size() <= STATUS_PHOTO_BYTES) break
        quality -= 10
    }
    if (out.size() > STATUS_PHOTO_BYTES) return null
    return out.toByteArray()
}

/**
 * Encrypts the status for everyone you share a chat with (and for you), then saves it.
 * Returns a message for the screen. A later failure is reported through onFail.
 */
private suspend fun submitStatus(me: Me, kind: String, payload: ByteArray, bg: Int, onFail: (String) -> Unit): String {
    val snap = withTimeout(20_000) { db().collection("chats").whereArrayContains("members", me.uid).get().await() }
    val contacts = snap.documents.flatMap { convoFrom(it).members }
    val keys = publicKeysFor((contacts + me.uid).distinct())
    if (keys[me.uid] == null) return "Your encryption key isn't ready yet."
    val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(payload, keys) }
    val now = System.currentTimeMillis()
    val data = hashMapOf<String, Any>(
        "owner" to me.uid,
        "ownerName" to me.name,
        "ownerUsername" to me.username,
        "kind" to kind,
        "iv" to sealed.iv,
        "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
        "keys" to sealed.keys,
        "viewers" to keys.keys.toList(),
        "bg" to bg,
        "createdAt" to now,
        "expiresAt" to now + STATUS_LIFETIME_MILLIS
    )
    db().collection("statuses").add(data).addOnFailureListener { onFail("Could not post. ${it.localizedMessage}") }
    return "Posted. It disappears in 24 hours."
}

private suspend fun deleteStatusDoc(id: String) {
    val ref = db().collection("statuses").document(id)
    runCatching {
        val views = ref.collection("views").get().await()
        for (view in views.documents) view.reference.delete().await()
    }
    ref.delete().await()
}

@Composable
fun UpdatesScreen(me: Me, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var docs by remember { mutableStateOf(listOf<DocumentSnapshot>()) }
    var statuses by remember { mutableStateOf(listOf<StatusItem>()) }
    var note by remember { mutableStateOf("") }
    var composing by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<List<StatusItem>?>(null) }
    var seenTick by remember { mutableStateOf(0) }
    var nowTick by remember { mutableStateOf(System.currentTimeMillis()) }
    val cache = remember { mutableMapOf<String, StatusItem>() }

    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            nowTick = System.currentTimeMillis()
        }
    }

    DisposableEffect(me.uid) {
        val sub = db().collection("statuses").whereArrayContains("viewers", me.uid)
            .addSnapshotListener { snap, problem ->
                if (problem != null) note = "Could not load updates. Check your database rules."
                else if (snap != null) docs = snap.documents
            }
        onDispose { sub.remove() }
    }

    LaunchedEffect(docs) {
        val now = System.currentTimeMillis()
        for (doc in docs) {
            val exp = doc.getLong("expiresAt") ?: 0L
            if (doc.getString("owner") == me.uid && exp in 1..now) runCatching { deleteStatusDoc(doc.id) }
        }
        statuses = withContext(Dispatchers.Default) {
            docs.mapNotNull { doc ->
                val exp = doc.getLong("expiresAt") ?: 0L
                if (exp in 1..now) {
                    cache.remove(doc.id)
                    return@mapNotNull null
                }
                cache[doc.id]?.let { return@mapNotNull it }
                val iv = doc.getString("iv").orEmpty()
                val bodyText = doc.getString("body").orEmpty()
                val myKey = textMap(doc.get("keys"))[me.uid]
                if (iv.isEmpty() || bodyText.isEmpty() || myKey.isNullOrEmpty()) return@mapNotNull null
                val plain = Crypto.decrypt(me.uid, iv, Base64.decode(bodyText, Base64.NO_WRAP), myKey) ?: return@mapNotNull null
                val kind = doc.getString("kind") ?: "text"
                val item = StatusItem(
                    id = doc.id,
                    owner = doc.getString("owner").orEmpty(),
                    ownerName = doc.getString("ownerName").orEmpty(),
                    ownerUsername = doc.getString("ownerUsername").orEmpty(),
                    kind = kind,
                    text = if (kind == "text") String(plain, Charsets.UTF_8) else "",
                    photo = if (kind == "photo") BitmapFactory.decodeByteArray(plain, 0, plain.size) else null,
                    bg = (doc.getLong("bg") ?: 0L).toInt().coerceIn(0, STATUS_BACKGROUNDS.lastIndex),
                    createdAt = doc.getLong("createdAt") ?: 0L,
                    expiresAt = exp
                )
                cache[doc.id] = item
                item
            }.sortedBy { it.createdAt }
        }
    }

    val live = statuses.filter { it.expiresAt > nowTick || it.expiresAt == 0L }
    val mine = live.filter { it.owner == me.uid }
    val others = live.filter { it.owner != me.uid }
        .groupBy { it.owner }.values
        .sortedByDescending { it.last().createdAt }
    val seen = remember(seenTick, me.uid) { SeenStatus.ids(context, me.uid) }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            note = "Posting..."
            scope.launch {
                try {
                    val raw = withContext(Dispatchers.IO) {
                        runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                    }
                    val jpeg = withContext(Dispatchers.Default) { raw?.let { shrinkStatusPhoto(it) } }
                    note = if (jpeg == null) "Photo too large or unreadable."
                    else submitStatus(me, "photo", jpeg, 0) { note = it }
                } catch (e: Exception) {
                    note = "Could not post. ${e.localizedMessage}"
                }
            }
        }
    }

    fun postText(text: String, bg: Int) {
        composing = false
        note = "Posting..."
        scope.launch {
            try {
                note = submitStatus(me, "text", text.toByteArray(Charsets.UTF_8), bg) { note = it }
            } catch (e: Exception) {
                note = "Could not post. ${e.localizedMessage}"
            }
        }
    }

    fun markSeen(item: StatusItem) {
        if (item.owner == me.uid) return
        SeenStatus.add(context, me.uid, item.id)
        seenTick++
        if (AppSettings.readReceipts(context)) {
            db().collection("statuses").document(item.id).collection("views").document(me.uid)
                .set(mapOf("name" to me.name, "username" to me.username, "at" to System.currentTimeMillis()))
        }
    }

    fun removeStatus(item: StatusItem) {
        viewing = null
        cache.remove(item.id)
        statuses = statuses.filterNot { it.id == item.id }
        scope.launch { runCatching { deleteStatusDoc(item.id) }.onFailure { note = "Could not delete the update." } }
    }

    Column(Modifier.fillMaxSize().background(Black).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline), CircleShape)
                    .tap(onBack),
                contentAlignment = Alignment.Center
            ) { Text("\u2039", color = Color.White, fontSize = 22.sp) }
            Spacer(Modifier.width(14.dp))
            Column {
                Text("UPDATES", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                Text("Status", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        Spacer(Modifier.height(16.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Card)
                .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(22.dp))
                .tap { if (mine.isNotEmpty()) viewing = mine }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusAvatar(me.name, if (mine.isNotEmpty()) Yellow else Grey)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("My status", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (mine.isEmpty()) "Share a photo or text for 24 hours" else "${mine.size} update${if (mine.size > 1) "s" else ""}  •  ${timeLabel(mine.last().createdAt)}",
                    color = Grey, fontSize = 13.sp
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(18.dp))
                    .tap { composing = true }
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.Center
            ) { Text("Add text", color = Yellow, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(18.dp))
                    .tap { AppLock.expectReturn(); pickPhoto.launch("image/*") }
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.Center
            ) { Text("Add photo", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
        }
        if (note.isNotEmpty()) Text(note, color = Yellow, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))

        Spacer(Modifier.height(20.dp))
        Text("RECENT UPDATES", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
        Spacer(Modifier.height(10.dp))
        if (others.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
                    .padding(28.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "No updates from your chats yet.", color = Grey, fontSize = 15.sp, textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(others, key = { it.first().owner }) { group ->
                    val latest = group.last()
                    val unseen = group.any { it.id !in seen }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Card)
                            .border(BorderStroke(1.dp, if (unseen) Yellow.copy(alpha = 0.4f) else Hairline), RoundedCornerShape(18.dp))
                            .tap { viewing = group }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusAvatar(latest.ownerName, if (unseen) Yellow else Grey)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(latest.ownerName.ifBlank { latest.ownerUsername }, color = Color.White, fontSize = 16.sp, fontWeight = if (unseen) FontWeight.Bold else FontWeight.SemiBold)
                            Text(timeLabel(latest.createdAt), color = Grey, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    if (composing) TextStatusComposer({ composing = false }) { text, bg -> postText(text, bg) }

    viewing?.let { items ->
        if (items.isNotEmpty()) {
            val startAt = items.indexOfFirst { it.id !in seen }.let { if (it < 0 || items.first().owner == me.uid) 0 else it }
            StatusViewer(items, startAt, me, { markSeen(it) }, { removeStatus(it) }) { viewing = null }
        }
    }
}

@Composable
private fun StatusAvatar(name: String, ring: Color) {
    Box(
        Modifier.size(52.dp).border(2.dp, ring, CircleShape).padding(4.dp).clip(CircleShape).background(Segment),
        contentAlignment = Alignment.Center
    ) {
        Text(name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?", color = Yellow, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TextStatusComposer(onCancel: () -> Unit, onPost: (String, Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    var bgIndex by remember { mutableStateOf(0) }
    val (bg, fg) = STATUS_BACKGROUNDS[bgIndex]
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(bg)) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LinkButton("Cancel", fg) { onCancel() }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    STATUS_BACKGROUNDS.forEachIndexed { idx, pair ->
                        Box(
                            Modifier
                                .size(if (idx == bgIndex) 24.dp else 18.dp)
                                .clip(CircleShape)
                                .background(pair.first)
                                .border(BorderStroke(1.5.dp, fg.copy(alpha = if (idx == bgIndex) 0.95f else 0.4f)), CircleShape)
                                .tap { bgIndex = idx }
                        )
                    }
                }
                LinkButton("Post", fg) { if (text.isNotBlank()) onPost(text.trim(), bgIndex) }
            }
            Box(Modifier.align(Alignment.Center).padding(32.dp)) {
                if (text.isEmpty()) {
                    Text(
                        "Type a status", color = fg.copy(alpha = 0.55f), fontSize = 28.sp, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { if (it.length <= 200) text = it },
                    textStyle = TextStyle(color = fg, fontSize = 28.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                    cursorBrush = SolidColor(fg),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun StatusViewer(
    items: List<StatusItem>,
    startAt: Int,
    me: Me,
    onSeen: (StatusItem) -> Unit,
    onDelete: (StatusItem) -> Unit,
    onClose: () -> Unit
) {
    var index by remember { mutableStateOf(startAt.coerceIn(0, items.lastIndex)) }
    val current = items[index.coerceIn(0, items.lastIndex)]
    val isMine = current.owner == me.uid
    var viewers by remember { mutableStateOf(listOf<StatusViewerRow>()) }
    var showViewers by remember { mutableStateOf(false) }
    var progress by remember(index) { mutableStateOf(0f) }
    val (textBg, textFg) = STATUS_BACKGROUNDS[current.bg]
    val onText = current.kind == "text"
    val ink = if (onText) textFg else Color.White

    LaunchedEffect(current.id) { onSeen(current) }

    LaunchedEffect(index, showViewers) {
        if (showViewers) return@LaunchedEffect
        val total = STATUS_SECONDS * 1000L
        var elapsed = (progress * total).toLong()
        while (elapsed < total) {
            delay(50)
            elapsed += 50
            progress = elapsed / total.toFloat()
        }
        if (index < items.lastIndex) index++ else onClose()
    }

    DisposableEffect(current.id, isMine) {
        val sub = if (isMine) {
            db().collection("statuses").document(current.id).collection("views").addSnapshotListener { snap, _ ->
                if (snap != null) {
                    viewers = snap.documents.map { d ->
                        StatusViewerRow(d.id, d.getString("name").orEmpty(), d.getString("username").orEmpty(), d.getLong("at") ?: 0L)
                    }.sortedByDescending { it.at }
                }
            }
        } else null
        onDispose { sub?.remove() }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(if (onText) textBg else Black)) {
            if (onText) {
                Text(
                    current.text, color = textFg, fontSize = 28.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp)
                )
            } else {
                current.photo?.let { bmp ->
                    Image(bmp.asImageBitmap(), "Status photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
            }

            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight().tap { if (index > 0) index-- })
                Box(Modifier.weight(2f).fillMaxHeight().tap { if (index < items.lastIndex) index++ else onClose() })
            }

            Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    items.indices.forEach { i ->
                        Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(ink.copy(alpha = 0.3f))) {
                            Box(
                                Modifier.fillMaxHeight()
                                    .fillMaxWidth(if (i < index) 1f else if (i == index) progress else 0f)
                                    .background(ink)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (isMine) "My status" else current.ownerName.ifBlank { current.ownerUsername }, color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(timeLabel(current.createdAt), color = ink.copy(alpha = 0.7f), fontSize = 12.sp)
                    }
                    LinkButton("Close", ink) { onClose() }
                }
            }

            if (isMine) {
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Black.copy(alpha = 0.75f))
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        LinkButton("Seen by ${viewers.size}", Yellow) { showViewers = !showViewers }
                        LinkButton("Delete", Red) { onDelete(current) }
                    }
                    if (showViewers) {
                        Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                            if (viewers.isEmpty()) Text("No one has seen this yet.", color = Grey, fontSize = 14.sp)
                            viewers.forEach { v ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(v.name.ifBlank { "@${v.username}" }, color = Color.White, fontSize = 15.sp)
                                    Text(timeLabel(v.at), color = Grey, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
