package com.therealjidenna.ambra

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val MAX_GROUP = 20
private const val MAX_AVATAR_BYTES = 100_000
private const val MAX_FULL_PHOTO_BYTES = 700_000

data class Me(
    val uid: String,
    val username: String,
    val name: String,
    val bio: String = "",
    val statusNote: String = "Available",
    val avatarB64: String = "",
    val pin: String = ""
)

data class Person(val uid: String, val username: String, val name: String)

data class PendingCrossQuote(
    val targetChatId: String,
    val sourceChatId: String,
    val sourceChatTitle: String,
    val messageId: String,
    val modeWire: String,
    val fromName: String,
    val kind: String,
    val snippet: String
)

data class OpenChatRequest(
    val chat: Convo,
    val pendingQuote: PendingCrossQuote? = null,
    val highlightId: String = ""
)

data class Convo(
    val id: String,
    val group: Boolean,
    val groupName: String,
    val admin: String,
    val members: List<String>,
    val names: Map<String, String>,
    val usernames: Map<String, String>,
    val updatedAtMillis: Long = 0L,
    val lastSender: String = "",
    val lastKind: String = "",
    val lastIv: String = "",
    val lastBody: String = "",
    val lastKeys: Map<String, String> = emptyMap(),
    val lastReadMillis: Map<String, Long> = emptyMap(),
    val typingMillis: Map<String, Long> = emptyMap(),
    val disappearSeconds: Long = 0L,
    val deliveredMillis: Map<String, Long> = emptyMap(),
    val seenMillis: Map<String, Long> = emptyMap(),
    val description: String = "",
    // People who have blocked screenshots for this chat.
    val shotLock: List<String> = emptyList()
) {
    fun other(myUid: String): String = members.firstOrNull { it != myUid }.orEmpty()
    fun title(myUid: String): String = if (group) groupName else names[other(myUid)] ?: "Chat"
}

private class MessageHit(val chat: Convo, val snippet: String)
private class UsernameTaken : Exception("That username is taken. Try another.")
private val usernameRule = Regex("[a-z0-9_]{3,20}")

fun db() = FirebaseFirestore.getInstance()

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        if (task.isSuccessful) cont.resume(task.result)
        else cont.resumeWithException(task.exception ?: Exception("Cancelled"))
    }
}

fun textMap(value: Any?): Map<String, String> =
    (value as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value.toString() }

private fun longMap(value: Any?): Map<String, Long> =
    (value as? Map<*, *>).orEmpty().entries.mapNotNull { (k, v) ->
        val key = k?.toString() ?: return@mapNotNull null
        val millis = when (v) {
            is com.google.firebase.Timestamp -> v.toDate().time
            is Long -> v
            is Double -> v.toLong()
            is Number -> v.toLong()
            else -> null
        } ?: return@mapNotNull null
        key to millis
    }.toMap()

private fun decodeAvatarBitmap(b64: String): Bitmap? {
    if (b64.isBlank()) return null
    return runCatching {
        val bytes = Base64.decode(b64, Base64.NO_WRAP)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

private fun encodeAvatarBitmap(rawBytes: ByteArray): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 1440 || bounds.outHeight / sample > 1440) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val side = minOf(decoded.width, decoded.height)
    val cropped = Bitmap.createBitmap(decoded, ((decoded.width - side) / 2).coerceAtLeast(0), ((decoded.height - side) / 2).coerceAtLeast(0), side, side)
    if (decoded !== cropped) decoded.recycle()
    for (target in intArrayOf(400, 320, 256)) {
        val targetSide = minOf(side, target)
        val scaled = if (side > targetSide) Bitmap.createScaledBitmap(cropped, targetSide, targetSide, true) else cropped
        var quality = 90
        val out = ByteArrayOutputStream()
        while (quality >= 55) {
            out.reset()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MAX_AVATAR_BYTES) break
            quality -= 7
        }
        if (scaled !== cropped) scaled.recycle()
        if (out.size() <= MAX_AVATAR_BYTES) {
            cropped.recycle()
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }
    }
    cropped.recycle()
    return null
}

private fun encodeFullPhoto(rawBytes: ByteArray): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 3200 || bounds.outHeight / sample > 3200) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    for (longSide in intArrayOf(1600, 1280, 1024, 800)) {
        val big = maxOf(decoded.width, decoded.height)
        val ratio = if (big > longSide) longSide.toFloat() / big else 1f
        val scaled = if (ratio < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * ratio).toInt().coerceAtLeast(1), (decoded.height * ratio).toInt().coerceAtLeast(1), true) else decoded
        var quality = 94
        val out = ByteArrayOutputStream()
        while (quality >= 70) {
            out.reset()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MAX_FULL_PHOTO_BYTES) break
            quality -= 6
        }
        if (scaled !== decoded) scaled.recycle()
        if (out.size() <= MAX_FULL_PHOTO_BYTES) {
            decoded.recycle()
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }
    }
    decoded.recycle()
    return null
}

@Composable
internal fun AvatarBadge(label: String, avatarB64: String, sizeDp: Int = 42, zoomable: Boolean = false, uid: String = "") {
    val bmp = remember(avatarB64) { decodeAvatarBitmap(avatarB64) }
    val initial = label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    var viewing by remember { mutableStateOf(false) }
    var fullBmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(viewing, uid) {
        if (viewing && uid.isNotEmpty() && fullBmp == null) {
            val b64 = runCatching { db().collection("users").document(uid).get().await().getString("avatarFullB64").orEmpty() }.getOrDefault("")
            if (b64.isNotEmpty()) fullBmp = withContext(Dispatchers.Default) { decodeAvatarBitmap(b64) }
        }
    }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(), contentDescription = "Avatar", contentScale = ContentScale.Crop,
            modifier = Modifier.size(sizeDp.dp).clip(CircleShape).then(if (zoomable) Modifier.tap { viewing = true } else Modifier)
        )
    } else {
        Box(Modifier.size(sizeDp.dp).clip(CircleShape).background(Card).border(1.dp, Hairline, CircleShape), contentAlignment = Alignment.Center) {
            Text(initial, color = Yellow, fontSize = (sizeDp * 0.42f).sp, fontWeight = FontWeight.Bold)
        }
    }
    if (viewing && bmp != null) {
        Dialog(onDismissRequest = { viewing = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Black).tap { viewing = false }, contentAlignment = Alignment.Center) {
                Image(bitmap = (fullBmp ?: bmp).asImageBitmap(), contentDescription = "Photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    LinkButton("Close", Yellow) { viewing = false }
                }
            }
        }
    }
}

fun convoFrom(doc: DocumentSnapshot) = Convo(
    id = doc.id,
    group = doc.getBoolean("isGroup") == true,
    groupName = doc.getString("groupName").orEmpty(),
    admin = doc.getString("admin").orEmpty(),
    members = (doc.get("members") as? List<*>).orEmpty().map { it.toString() },
    names = textMap(doc.get("names")),
    usernames = textMap(doc.get("usernames")),
    updatedAtMillis = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L,
    lastSender = doc.getString("lastSender").orEmpty(),
    lastKind = doc.getString("lastKind").orEmpty(),
    lastIv = doc.getString("lastIv").orEmpty(),
    lastBody = doc.getString("lastBody").orEmpty(),
    lastKeys = textMap(doc.get("lastKeys")),
    lastReadMillis = longMap(doc.get("lastRead")),
    typingMillis = longMap(doc.get("typing")),
    disappearSeconds = doc.getLong("disappearSeconds") ?: 0L,
    deliveredMillis = longMap(doc.get("delivered")),
    seenMillis = longMap(doc.get("seen")),
    description = doc.getString("groupDescription").orEmpty(),
    shotLock = (doc.get("shotLock") as? List<*>).orEmpty().map { it.toString() }
)

private fun formatPreviewTime(millis: Long): String {
    if (millis <= 0L) return ""
    val diff = (System.currentTimeMillis() - millis).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> "Now"
        diff < 24 * 60 * 60_000L -> SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))
        diff < 7 * 24 * 60 * 60_000L -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(millis))
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(millis))
    }
}

// Kept while the app is running, so coming back from a chat doesn't redo the work.
private val chatListMemory = java.util.concurrent.ConcurrentHashMap<String, List<Convo>>()
private val previewMemory = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
private val previewTexts = java.util.concurrent.ConcurrentHashMap<String, String>()

private fun cachedPreviewText(uid: String, chat: Convo): String {
    val key = "$uid|${chat.id}|${chat.lastIv}|${chat.lastKind}|${chat.lastSender}"
    previewTexts[key]?.let { return it }
    val text = decryptPreviewText(uid, chat)
    if (text.isNotEmpty()) previewTexts[key] = text
    return text
}

private fun decryptPreviewText(uid: String, chat: Convo): String {
    if (chat.lastKind == "deleted") return "Message deleted"
    if (chat.lastBody.isEmpty() || chat.lastIv.isEmpty()) return ""
    val wrapped = chat.lastKeys[uid] ?: return ""
    val plain = runCatching { Crypto.decrypt(uid, chat.lastIv, Base64.decode(chat.lastBody, Base64.NO_WRAP), wrapped) }.getOrNull() ?: return ""
    val prefix = if (chat.lastSender == uid) "You: " else ""
    return when (chat.lastKind) {
        "photo" -> "${prefix}Photo"
        "audio" -> "${prefix}Voice note"
        "location" -> "${prefix}Check-in location"
        "document" -> "${prefix}Document"
        "poll" -> "${prefix}Poll"
        "once" -> "${prefix}View once photo"
        "once_audio" -> "${prefix}View once voice note"
        "capsule" -> "${prefix}\u231B Time capsule"
        "bluetooth_beam" -> "${prefix}Bluetooth beam"
        else -> prefix + String(plain, Charsets.UTF_8).replace('\n', ' ')
    }
}

private const val PIN_LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
private val pinRule = Regex("[A-Z0-9]{8}")

/** Keeps the one saved copy of each person's photo up to date. An empty value means the photo was removed. */
@Synchronized
internal fun storeAvatar(context: android.content.Context, myUid: String, uid: String, avatarB64: String) {
    val all = LocalStore.loadAvatars(context, myUid).toMutableMap()
    if (all[uid].orEmpty() == avatarB64) return
    if (avatarB64.isEmpty()) all.remove(uid) else all[uid] = avatarB64
    LocalStore.saveAvatars(context, myUid, all)
}

fun formatPin(pin: String): String = pin.chunked(4).joinToString("-")

suspend fun findPerson(text: String): Person? {
    val typed = text.trim().removePrefix("@")
    val pin = typed.uppercase().replace("-", "").replace(" ", "")
    if (pin.matches(pinRule)) {
        val hit = withTimeout(20_000) { db().collection("pins").document(pin).get().await() }
        val pinUid = hit.getString("uid")
        if (pinUid != null) {
            val pinUsername = hit.getString("username").orEmpty()
            return Person(pinUid, pinUsername, hit.getString("name") ?: pinUsername)
        }
    }
    val wanted = typed.lowercase()
    if (!wanted.matches(usernameRule)) return null
    val found = withTimeout(20_000) { db().collection("usernames").document(wanted).get().await() }
    val uid = found.getString("uid") ?: return null
    return Person(uid, wanted, found.getString("name") ?: wanted)
}

fun leaveGroup(chat: Convo, myUid: String): Task<Void> {
    val changes = mutableMapOf<String, Any>("members" to FieldValue.arrayRemove(myUid))
    val remaining = chat.members - myUid
    if (chat.admin == myUid && remaining.isNotEmpty()) changes["admin"] = remaining.first()
    return db().collection("chats").document(chat.id).update(changes)
}

private const val NAME_CHANGES_PER_MONTH = 4
private const val USERNAME_CHANGES_PER_MONTH = 2
private const val MONTH_MS = 30L * 24 * 60 * 60 * 1000

private fun recentChanges(doc: DocumentSnapshot, field: String): List<Long> {
    val now = System.currentTimeMillis()
    return (doc.get(field) as? List<*>).orEmpty().mapNotNull { (it as? Number)?.toLong() }.filter { now - it < MONTH_MS }
}

private fun nextChangeText(recent: List<Long>): String =
    SimpleDateFormat("d MMM", Locale.getDefault()).format(Date((recent.minOrNull() ?: 0L) + MONTH_MS))

private suspend fun syncChatIdentity(uid: String, name: String?, username: String?) {
    val mine = db().collection("chats").whereArrayContains("members", uid).get().await()
    for (doc in mine.documents) {
        val changes = mutableMapOf<String, Any>()
        if (name != null) changes["names.$uid"] = name
        if (username != null) changes["usernames.$uid"] = username
        if (changes.isNotEmpty()) runCatching { doc.reference.update(changes).await() }
    }
}

private suspend fun changeUsername(user: FirebaseUser, me: Me, wanted: String): Me {
    val publicKey = withContext(Dispatchers.Default) { Crypto.publicKey(user.uid) }
    val oldEntry = db().collection("usernames").document(me.username)
    val newEntry = db().collection("usernames").document(wanted)
    val profile = db().collection("users").document(user.uid)
    var limitText = ""
    val done = withTimeout(20_000) {
        db().runTransaction { transaction ->
            val mine = transaction.get(profile)
            val recent = recentChanges(mine, "usernameChanges")
            val owner = transaction.get(newEntry).getString("uid")
            if (recent.size >= USERNAME_CHANGES_PER_MONTH) { limitText = nextChangeText(recent); false }
            else if (owner != null && owner != user.uid) false
            else {
                transaction.set(newEntry, mapOf("uid" to user.uid, "name" to me.name, "publicKey" to publicKey))
                transaction.delete(oldEntry)
                transaction.set(profile, mapOf("username" to wanted, "usernameChanges" to (recent + System.currentTimeMillis())), SetOptions.merge())
                true
            }
        }.await()
    }
    if (!done) {
        if (limitText.isNotEmpty()) throw Exception("You can change your username $USERNAME_CHANGES_PER_MONTH times a month. Try again on $limitText.")
        throw UsernameTaken()
    }
    if (me.pin.isNotEmpty()) runCatching { db().collection("pins").document(me.pin).set(mapOf("username" to wanted), SetOptions.merge()).await() }
    runCatching { syncChatIdentity(user.uid, null, wanted) }
    return me.copy(username = wanted)
}

private suspend fun claim(user: FirebaseUser, username: String): Me {
    val name = user.displayName.orEmpty().ifBlank { username }
    val publicKey = withContext(Dispatchers.Default) { Crypto.publicKey(user.uid) }
    val entry = db().collection("usernames").document(username)
    val profile = db().collection("users").document(user.uid)
    var bio = ""; var statusNote = "Available"; var avatarB64 = ""
    val claimed = withTimeout(20_000) {
        db().runTransaction { transaction ->
            val existingProfile = transaction.get(profile)
            bio = existingProfile.getString("bio").orEmpty()
            statusNote = existingProfile.getString("statusNote").orEmpty().ifBlank { "Available" }
            avatarB64 = existingProfile.getString("avatarB64").orEmpty()
            val owner = transaction.get(entry).getString("uid")
            if (owner != null && owner != user.uid) false
            else {
                transaction.set(entry, mapOf("uid" to user.uid, "name" to name, "publicKey" to publicKey))
                val mergedName = existingProfile.getString("name").orEmpty().ifBlank { name }
                transaction.set(profile, mapOf("name" to mergedName, "username" to username, "statusNote" to statusNote), SetOptions.merge())
                true
            }
        }.await()
    }
    if (!claimed) throw UsernameTaken()
    val pin = ensurePin(user.uid, name, username, publicKey)
    return Me(user.uid, username, name, bio, statusNote, avatarB64, pin)
}

private suspend fun syncPublicKey(uid: String, username: String) {
    val publicKey = withContext(Dispatchers.Default) { Crypto.publicKey(uid) }
    val entry = db().collection("usernames").document(username)
    withTimeout(20_000) {
        db().runTransaction { transaction ->
            val saved = transaction.get(entry)
            if (saved.getString("uid") == uid && saved.getString("publicKey") != publicKey) {
                transaction.set(entry, mapOf("publicKey" to publicKey), SetOptions.merge())
            }
            true
        }.await()
    }
}

private suspend fun ensurePin(uid: String, name: String, username: String, publicKey: String): String {
    val profile = db().collection("users").document(uid)
    val secret = profile.collection("private").document("info")
    val saved = withTimeout(20_000) { secret.get().await() }.getString("pin")
    if (!saved.isNullOrEmpty()) return saved
    val old = withTimeout(20_000) { profile.get().await() }.getString("pin")
    if (!old.isNullOrEmpty()) {
        runCatching {
            secret.set(mapOf("pin" to old)).await()
            profile.update("pin", FieldValue.delete()).await()
        }
        return old
    }
    val random = SecureRandom()
    repeat(8) {
        val pin = (1..8).map { PIN_LETTERS[random.nextInt(PIN_LETTERS.length)] }.joinToString("")
        val entry = db().collection("pins").document(pin)
        val made = withTimeout(20_000) {
            db().runTransaction { transaction ->
                if (transaction.get(entry).exists()) false
                else {
                    transaction.set(entry, mapOf("uid" to uid, "name" to name, "username" to username, "publicKey" to publicKey))
                    transaction.set(secret, mapOf("pin" to pin))
                    true
                }
            }.await()
        }
        if (made) return pin
    }
    throw Exception("Could not create your PIN. Try again.")
}

@Composable
private fun UsernameScreen(auth: FirebaseAuth, user: FirebaseUser, onSignedOut: () -> Unit, onClaimed: (Me) -> Unit) {
    val context = LocalContext.current
    var username by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(40.dp))
        Title("Choose a Username")
        Subtitle("Pick a unique username so friends can find you.")
        Spacer(Modifier.height(24.dp))
        Group { Field(username, { username = it }, "Username") }
        ErrorText(error)
        Spacer(Modifier.height(20.dp))
        PrimaryButton(if (busy) "Please wait..." else "Continue", !busy) {
            val wanted = username.trim().removePrefix("@").lowercase()
            if (!wanted.matches(usernameRule)) { error = "Username: 3 to 20 lowercase letters, numbers or _."; return@PrimaryButton }
            error = ""; busy = true
            scope.launch {
                try {
                    val claimedMe = claim(user, wanted)
                    withContext(Dispatchers.IO) { LocalStore.saveMe(context, claimedMe) }
                    onClaimed(claimedMe)
                }
                catch (e: UsernameTaken) { error = e.message ?: "That username is taken."; busy = false }
                catch (e: Exception) { error = "Could not save username. ${e.localizedMessage}"; busy = false }
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LinkButton("Log out") { auth.signOut(); onSignedOut() } }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StoragePickerScreen(me: Me, onDone: (StorageMode) -> Unit) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(LocalStore.mode(context, me.uid)) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(40.dp))
        Title("Where to Store Chats?")
        Subtitle("Choose how messages are kept for @${me.username}. You can change this anytime in Account.")
        Spacer(Modifier.height(24.dp))
        StorageMode.entries.forEach { mode ->
            val active = mode == selected
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(if (active) Segment else Card)
                    .border(1.dp, if (active) Yellow else Hairline, RoundedCornerShape(18.dp))
                    .tap { selected = mode }.padding(16.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(if (mode == StorageMode.CLOUD) "Cloud Storage" else "Phone Storage", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Box(Modifier.size(12.dp).clip(CircleShape).background(if (active) Yellow else Grey.copy(alpha = 0.35f)))
                }
                Spacer(Modifier.height(6.dp))
                Text(if (mode == StorageMode.CLOUD) "Encrypted chat history stays stored in the cloud." else "Messages are saved locally on this phone and removed from the server once delivered.", color = Grey, fontSize = 14.sp)
            }
            Spacer(Modifier.height(12.dp))
        }
        Spacer(Modifier.height(16.dp))
        PrimaryButton("Continue", true) { LocalStore.setMode(context, me.uid, selected); onDone(selected) }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun HomeScreen(auth: FirebaseAuth, user: FirebaseUser, onSignedOut: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ThemeStore.load(context) }
    remember { KeyVault.init(context); true }

    var me by remember(user.uid) { mutableStateOf<Me?>(null) }
    var cacheChecked by remember(user.uid) { mutableStateOf(false) }
    var needsName by remember(user.uid) { mutableStateOf(false) }
    var needsStoragePick by remember(user.uid) { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var attempt by remember { mutableStateOf(0) }
    var openReq by remember { mutableStateOf<OpenChatRequest?>(null) }
    var newGroup by remember { mutableStateOf(false) }
    var profileChat by remember { mutableStateOf<Convo?>(null) }
    var showAccount by remember { mutableStateOf(false) }
    var showBluetooth by remember { mutableStateOf(false) }
    var showUpdates by remember { mutableStateOf(false) }
    var showSocial by remember { mutableStateOf(false) }
    var showAdmin by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showStarred by remember { mutableStateOf(false) }
    var showBroadcast by remember { mutableStateOf(false) }
    var showNewChat by remember { mutableStateOf(false) }
    var showMyProfile by remember { mutableStateOf(false) }
    var adminUser by remember { mutableStateOf(false) }
    LaunchedEffect(user.uid) { adminUser = isAdmin(user.uid) }

    val fallbackMe = remember(user.uid, user.email, user.displayName) {
        val handle = user.email.orEmpty().substringBefore("@").ifBlank { "user" }
        Me(user.uid, handle, user.displayName.orEmpty().ifBlank { handle })
    }

    LaunchedEffect(user.uid) {
        val cached = withContext(Dispatchers.IO) { LocalStore.loadMe(context, user.uid) }
        if (cached != null && me == null) {
            me = cached
            needsStoragePick = !LocalStore.hasPickedMode(context, user.uid)
        }
        cacheChecked = true
    }

    LaunchedEffect(user.uid, attempt) {
        error = ""
        try {
            val profile = withTimeout(20_000) { db().collection("users").document(user.uid).get().await() }
            val saved = profile.getString("username").orEmpty()
            if (saved.isBlank()) {
                if (me == null) needsName = true
                return@LaunchedEffect
            }
            val docName = profile.getString("name").orEmpty().ifBlank {
                user.displayName.orEmpty().ifBlank { saved }
            }
            val existingPin = me?.pin.orEmpty()
            val hydrated = Me(
                uid = user.uid,
                username = saved,
                name = docName,
                bio = profile.getString("bio").orEmpty(),
                statusNote = profile.getString("statusNote").orEmpty().ifBlank { "Available" },
                avatarB64 = profile.getString("avatarB64").orEmpty(),
                pin = existingPin
            )
            me = hydrated
            needsName = false
            needsStoragePick = !LocalStore.hasPickedMode(context, user.uid)
            withContext(Dispatchers.IO) { LocalStore.saveMe(context, hydrated) }

            if (existingPin.isBlank()) {
                runCatching {
                    val secretPin = db().collection("users").document(user.uid)
                        .collection("private").document("info").get().await()
                        .getString("pin").orEmpty()
                    if (secretPin.isNotBlank()) {
                        val withPin = hydrated.copy(pin = secretPin)
                        me = withPin
                        withContext(Dispatchers.IO) { LocalStore.saveMe(context, withPin) }
                    }
                }
            }
        } catch (e: Exception) {
            if (me == null && cacheChecked) error = "Could not connect. ${e.localizedMessage}"
        }
    }

    val myUsername = me?.username.orEmpty()
    LaunchedEffect(user.uid, myUsername) {
        if (myUsername.isBlank()) return@LaunchedEffect
        while (true) {
            val failure = runCatching { syncPublicKey(user.uid, myUsername) }.exceptionOrNull() ?: break
            if ((failure as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                Toast.makeText(context, "Could not update your encryption key. Check your database rules.", Toast.LENGTH_LONG).show()
                break
            }
            delay(15_000)
        }
    }

    val current = me
    val quoteScope = rememberCoroutineScope()
    val activeReq = openReq
    when {
        showBluetooth -> { BackHandler { BluetoothMesh.disconnect(); showBluetooth = false }; BluetoothScreen(current ?: fallbackMe) { showBluetooth = false } }
        current == null && needsName -> UsernameScreen(auth, user, onSignedOut) { claimed ->
            me = claimed
            needsName = false
            needsStoragePick = !LocalStore.hasPickedMode(context, user.uid)
        }
        current != null && needsStoragePick -> StoragePickerScreen(current) { needsStoragePick = false }
        current == null -> Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            if (error.isEmpty()) Text("Connecting...", color = Grey, fontSize = 17.sp)
            else { ErrorText(error); Spacer(Modifier.height(12.dp)); LinkButton("Use Bluetooth (Offline)", Yellow) { showBluetooth = true }; LinkButton("Try again") { attempt++ }; LinkButton("Log out") { auth.signOut(); onSignedOut() } }
        }
        activeReq != null -> key(activeReq.chat.id) {
            BackHandler { openReq = null }
            ChatScreen(
                me = current,
                start = activeReq.chat,
                pendingCrossQuote = activeReq.pendingQuote,
                onConsumePendingQuote = { openReq = activeReq.copy(pendingQuote = null) },
                onBack = { openReq = null },
                onOpenChat = { target, messageId -> openReq = OpenChatRequest(target, highlightId = messageId) },
                onStageCrossQuote = { quote ->
                    quoteScope.launch {
                        try {
                            val doc = db().collection("chats").document(quote.targetChatId).get().await()
                            if (doc.exists()) openReq = OpenChatRequest(convoFrom(doc), quote)
                        } catch (_: Exception) {
                            Toast.makeText(context, "Could not open that chat.", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                initialHighlightId = activeReq.highlightId
            )
        }
        profileChat != null -> {
            val chatForProfile = profileChat!!
            BackHandler { profileChat = null }
            ContactProfileScreen(chatForProfile, current.uid, { profileChat = null }) { profileChat = null; openReq = OpenChatRequest(chatForProfile) }
        }
        showNewChat -> {
            BackHandler { showNewChat = false }
            NewMessageScreen(current, { showNewChat = false }, { showNewChat = false; newGroup = true }, { showNewChat = false; showBroadcast = true }, { showNewChat = false; showBluetooth = true }) { showNewChat = false; openReq = OpenChatRequest(it) }
        }
        newGroup -> { BackHandler { newGroup = false }; NewGroupScreen(current, { newGroup = false }) { newGroup = false; openReq = OpenChatRequest(it) } }
        showSocial -> { BackHandler { showSocial = false }; SocialScreen(current) { showSocial = false } }
        showUpdates -> { BackHandler { showUpdates = false }; UpdatesScreen(current) { showUpdates = false } }
        showBroadcast -> { BackHandler { showBroadcast = false }; BroadcastScreen(current) { showBroadcast = false } }
        showAdmin -> { BackHandler { showAdmin = false }; AdminScreen(current) { showAdmin = false } }
        showAccount -> { BackHandler { showAccount = false }; AccountScreen(auth, user, current, { updated -> me = updated; LocalStore.saveMe(context, updated) }, { showAccount = false }, onSignedOut) { showAdmin = true } }
        showStarred -> { BackHandler { showStarred = false }; StarredScreen(current, { showStarred = false }) { showStarred = false; showSettings = false; openReq = OpenChatRequest(it) } }
        showSettings -> { BackHandler { showSettings = false }; SettingsScreen(current, adminUser, { showSettings = false }, { showAccount = true }, { showStarred = true }) { showAdmin = true } }
        showMyProfile -> {
            BackHandler { showMyProfile = false }
            MyProfileScreen(current, adminUser, { showMyProfile = false }, { showSettings = true }, { showAccount = true }, { showAdmin = true }) { updated -> me = updated; LocalStore.saveMe(context, updated) }
        }
        else -> ChatListScreen(current, { showSettings = true }, { showMyProfile = true }, { showBluetooth = true }, { showUpdates = true }, { showSocial = true }, { newGroup = true }, { showNewChat = true }, { showBroadcast = true }, { showStarred = true }, { profileChat = it }, onOpenAt = { chat, messageId -> openReq = OpenChatRequest(chat, highlightId = messageId) }) { openReq = OpenChatRequest(it) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatListScreen(
    me: Me,
    onSettings: () -> Unit,
    onMyProfile: () -> Unit,
    onBluetooth: () -> Unit,
    onUpdates: () -> Unit,
    onSocial: () -> Unit,
    onNewGroup: () -> Unit,
    onNewChat: () -> Unit,
    onBroadcast: () -> Unit,
    onStarred: () -> Unit,
    onProfile: (Convo) -> Unit,
    onOpenAt: (Convo, String) -> Unit,
    onOpen: (Convo) -> Unit
) {
    val context = LocalContext.current
    var error by remember { mutableStateOf("") }
    var chats by remember(me.uid) { mutableStateOf(chatListMemory[me.uid].orEmpty()) }
    var previews by remember(me.uid) { mutableStateOf(previewMemory[me.uid].orEmpty()) }
    var chatsLoaded by remember(me.uid) { mutableStateOf(chatListMemory.containsKey(me.uid)) }
    var avatars by remember(me.uid) { mutableStateOf(mapOf<String, String>()) }
    val scope = rememberCoroutineScope()
    var chatSearch by remember { mutableStateOf("") }
    var prefsTick by remember { mutableStateOf(0) }
    var actionChat by remember { mutableStateOf<String?>(null) }
    var muteChoiceFor by remember { mutableStateOf<String?>(null) }
    var confirmDeleteChat by remember { mutableStateOf<String?>(null) }
    var showArchived by remember { mutableStateOf(false) }
    var messageHits by remember { mutableStateOf(listOf<MessageHit>()) }
    var foundPerson by remember { mutableStateOf<Person?>(null) }
    var filter by remember { mutableStateOf("All") }
    var fieldView by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(me.uid) {
        val cachedChats = withContext(Dispatchers.IO) { LocalStore.loadChats(context, me.uid) }
        if (cachedChats.isNotEmpty() && chats.isEmpty()) { chats = cachedChats; chatsLoaded = true }
        val cachedAvatars = withContext(Dispatchers.IO) { LocalStore.loadAvatars(context, me.uid) }
        if (cachedAvatars.isNotEmpty()) avatars = cachedAvatars + avatars
    }

    val pinned = remember(prefsTick, me.uid) { ChatPrefs.pinned(context, me.uid) }
    val archived = remember(prefsTick, me.uid) { ChatPrefs.archived(context, me.uid) }
    val favorites = remember(prefsTick, me.uid) { ChatPrefs.favorites(context, me.uid) }
    val query = chatSearch.trim()
    val visibleChats = remember(chats, previews, pinned, archived, favorites, filter, showArchived, query) {
        val base = if (query.isEmpty()) chats.filter { (it.id in archived) == showArchived }.filter { c ->
            when (filter) {
                "Unread" -> c.updatedAtMillis > (c.lastReadMillis[me.uid] ?: 0L) && c.lastSender.isNotEmpty() && c.lastSender != me.uid
                "Favorites" -> c.id in favorites
                "Groups" -> c.group
                else -> true
            }
        }
        else chats.filter { c -> c.title(me.uid).contains(query, ignoreCase = true) || c.usernames.values.any { it.contains(query, ignoreCase = true) } || previews[c.id].orEmpty().contains(query, ignoreCase = true) }
        base.sortedByDescending { it.id in pinned }
    }

    LaunchedEffect(query) {
        foundPerson = null
        if (query.length < 3) return@LaunchedEffect
        delay(500)
        foundPerson = runCatching { findPerson(query)?.takeIf { it.uid != me.uid } }.getOrNull()
    }

    fun applyMute(chatId: String, millis: Long) {
        ChatPrefs.mute(context, me.uid, chatId, millis)
        prefsTick++; actionChat = null; muteChoiceFor = null
    }

    fun deleteChat(chat: Convo) {
        val next = chats.filterNot { it.id == chat.id }
        chats = next
        previews = previews - chat.id
        actionChat = null; confirmDeleteChat = null
        scope.launch(Dispatchers.IO) {
            LocalStore.saveChats(context, me.uid, next)
            LocalStore.clearChat(context, me.uid, chat.id)
        }
        scope.launch {
            runCatching {
                if (chat.group) leaveGroup(chat, me.uid).await()
                else db().collection("chats").document(chat.id).delete().await()
            }.onFailure { error = "Could not delete chat." }
        }
    }

    LaunchedEffect(query, chats) {
        if (query.length < 2) { messageHits = emptyList(); return@LaunchedEffect }
        delay(350)
        messageHits = withContext(Dispatchers.IO) {
            val found = mutableListOf<MessageHit>()
            for (chat in chats) {
                for (stored in LocalStore.load(context, me.uid, chat.id)) {
                    if (stored.kind != "text") continue
                    val text = String(stored.data, Charsets.UTF_8)
                    if (text.contains(query, ignoreCase = true)) {
                        found.add(MessageHit(chat, text.replace('\n', ' ').take(80)))
                        if (found.size >= 30) return@withContext found
                    }
                }
            }
            found
        }
    }

    DisposableEffect(me.uid) {
        val listener = db().collection("chats").whereArrayContains("members", me.uid)
            .addSnapshotListener { snapshot, problem ->
                if (problem != null) { chatsLoaded = true; error = "Could not load chats. Check your database rules." }
                else if (snapshot != null) {
                    val mapped = snapshot.documents
                        .sortedByDescending { it.getTimestamp("updatedAt")?.seconds ?: Long.MAX_VALUE }
                        .map { convoFrom(it) }
                    chats = mapped
                    chatsLoaded = true
                    scope.launch(Dispatchers.IO) { LocalStore.saveChats(context, me.uid, mapped) }
                }
            }
        onDispose { listener.remove() }
    }

    // Live photos: a change or removal shows up without reopening the app.
    val peerUids = remember(chats, me.uid) {
        chats.filterNot { it.group }.map { it.other(me.uid) }.filter { it.isNotEmpty() }.distinct().sorted()
    }
    DisposableEffect(peerUids) {
        val subs = peerUids.map { uid ->
            db().collection("users").document(uid).addSnapshotListener { snap, _ ->
                if (snap != null && snap.exists()) {
                    val av = snap.getString("avatarB64").orEmpty()
                    avatars = if (av.isEmpty()) avatars - uid else avatars + (uid to av)
                    scope.launch(Dispatchers.IO) { storeAvatar(context, me.uid, uid, av) }
                }
            }
        }
        onDispose { subs.forEach { it.remove() } }
    }

    LaunchedEffect(chats, me.uid, me.avatarB64) {
        avatars = if (me.avatarB64.isEmpty()) avatars - me.uid else avatars + (me.uid to me.avatarB64)

        previews = withContext(Dispatchers.Default) {
            chats.associate { chat ->
                val text = cachedPreviewText(me.uid, chat)
                val fallback = if (chat.group) "Group  •  ${chat.members.size} members" else "No messages yet"
                chat.id to (text.ifEmpty { fallback })
            }
        }
        chatListMemory[me.uid] = chats
        previewMemory[me.uid] = previews
    }

    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var previewChat by remember { mutableStateOf<Convo?>(null) }

    previewChat?.let { pc ->
        val big = if (pc.group) "" else avatars[pc.other(me.uid)].orEmpty()
        val bigBitmap = remember(big) { decodeAvatarBitmap(big) }
        Dialog(onDismissRequest = { previewChat = null }) {
            Column(Modifier.width(300.dp).clip(RoundedCornerShape(20.dp)).background(Card).border(1.dp, Hairline, RoundedCornerShape(20.dp))) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Segment)) {
                    if (bigBitmap != null) Image(bigBitmap.asImageBitmap(), "Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Text(pc.title(me.uid).trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?", color = Yellow, fontSize = 96.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
                    Box(Modifier.fillMaxWidth().background(Black.copy(alpha = 0.55f)).padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(pc.title(me.uid), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    LinkButton("Message") { previewChat = null; onOpen(pc) }
                    if (!pc.group) LinkButton("Profile") { previewChat = null; onProfile(pc) }
                }
            }
        }
    }

    val fabActions = listOf(
        FabAction("\uD83D\uDCAC", "New chat") { onNewChat() },
        FabAction("\uD83D\uDC65", "New group") { onNewGroup() },
        FabAction("\uD83D\uDCE2", "New broadcast") { onBroadcast() },
        FabAction("\u2605", "Starred messages") { onStarred() },
        FabAction("\uD83D\uDCC2", if (showArchived) "Back to chats" else "Archived chats") { showArchived = !showArchived; actionChat = null },
        FabAction("\u25CE", "Updates") { onUpdates() },
        FabAction("\uD83D\uDCE1", "Bluetooth beam") { onBluetooth() },
        FabAction("\u2699", "Settings") { onSettings() }
    )

    val chatActions: @Composable (Convo) -> Unit = { chat ->
        val isPinned = chat.id in pinned
        val isArchived = chat.id in archived
        val isMuted = ChatPrefs.isMuted(context, me.uid, chat.id)
        val isFavorite = chat.id in favorites
        Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                LinkButton(if (isPinned) "Unpin" else "Pin", Yellow) { ChatPrefs.setPinned(context, me.uid, chat.id, !isPinned); prefsTick++; actionChat = null }
                LinkButton(if (isMuted) "Unmute" else "Mute", Yellow) { if (isMuted) { ChatPrefs.unmute(context, me.uid, chat.id); prefsTick++; actionChat = null } else muteChoiceFor = chat.id }
                LinkButton(if (isArchived) "Unarchive" else "Archive", Yellow) { ChatPrefs.setArchived(context, me.uid, chat.id, !isArchived); prefsTick++; actionChat = null }
                LinkButton("Delete", Red) { confirmDeleteChat = chat.id }
                LinkButton("Close", Grey) { actionChat = null; muteChoiceFor = null; confirmDeleteChat = null }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                LinkButton(if (isFavorite) "Remove favorite" else "Add to favorites", Yellow) { ChatPrefs.setFavorite(context, me.uid, chat.id, !isFavorite); prefsTick++; actionChat = null }
            }
            if (confirmDeleteChat == chat.id) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (chat.group) "Leave & remove group?" else "Delete this chat?", color = Color.White, fontSize = 13.sp)
                    LinkButton("Confirm", Red) { deleteChat(chat) }
                    LinkButton("Cancel", Grey) { confirmDeleteChat = null }
                }
            }
            if (muteChoiceFor == chat.id) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Mute for:", color = Grey, fontSize = 13.sp)
                    LinkButton("8 hours", Yellow) { applyMute(chat.id, 8 * 3_600_000L) }
                    LinkButton("1 week", Yellow) { applyMute(chat.id, 7 * 86_400_000L) }
                    LinkButton("Always", Yellow) { applyMute(chat.id, Long.MAX_VALUE) }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp)) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("AMBRA", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 6.sp)
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.size(8.dp).clip(CircleShape).background(Yellow))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(Card).border(1.dp, Hairline, CircleShape).tap { actionChat = null; searchOpen = true }, contentAlignment = Alignment.Center) {
                            Magnifier(Color.White)
                        }
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.tap { onMyProfile() }.clip(CircleShape).border(1.5.dp, Yellow, CircleShape).padding(3.dp)) { AvatarBadge(me.name, me.avatarB64, 34) }
                    }
                }
                Spacer(Modifier.height(14.dp))
                ErrorText(error)
                if (query.isEmpty() && !showArchived) WaitingCard(me.uid, chats, onOpenAt) { target, note -> sendTextTo(context, me, target, note) }
                if (query.isEmpty() && filter == "All" && !showArchived && chats.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(if (fieldView) "ACTIVE ORBIT" else "ALL CHATS", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 2.sp)
                        Row(Modifier.clip(RoundedCornerShape(20.dp)).background(Card).border(1.dp, Hairline, RoundedCornerShape(20.dp)).padding(3.dp)) {
                            listOf(true to "Field", false to "Stream").forEach { (value, label) ->
                                Box(Modifier.clip(RoundedCornerShape(16.dp)).background(if (fieldView == value) Segment else Color.Transparent).tap { fieldView = value; actionChat = null }.padding(horizontal = 14.dp, vertical = 5.dp)) {
                                    Text(label, color = if (fieldView == value) Color.White else Grey, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                val archivedCount = chats.count { it.id in archived }
                if (query.isEmpty() && (archivedCount > 0 || showArchived)) {
                    LinkButton(if (showArchived) "Back to chats" else "Archived ($archivedCount)", Grey) { showArchived = !showArchived; actionChat = null }
                }
                if (visibleChats.isEmpty() && messageHits.isEmpty()) {
                    Text(if (!chatsLoaded) "Loading chats\u2026" else if (query.isNotEmpty()) "Nothing found." else if (showArchived) "No archived chats." else if (filter != "All") "No $filter chats." else "No chats yet.", color = Grey, fontSize = 17.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 40.dp))
                } else {
                    val orbit = if (fieldView && query.isEmpty() && filter == "All" && !showArchived) visibleChats.take(3) else emptyList()
                    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 110.dp)) {
                        if (orbit.isNotEmpty()) item(key = "orbit") {
                            val card: @Composable (Convo, Boolean, Modifier) -> Unit = { chat, hero, modifier ->
                                val unread = chat.updatedAtMillis > (chat.lastReadMillis[me.uid] ?: 0L) && chat.lastSender.isNotEmpty() && chat.lastSender != me.uid
                                val avatar = if (chat.group) "" else avatars[chat.other(me.uid)].orEmpty()
                                val shape = RoundedCornerShape(26.dp)
                                Column(
                                    modifier.clip(shape).background(Card).border(1.dp, if (unread) Yellow.copy(alpha = 0.55f) else Hairline, shape)
                                        .combinedClickable(
                                            onClick = { if (actionChat == chat.id) actionChat = null else onOpen(chat) },
                                            onLongClick = { actionChat = chat.id; muteChoiceFor = null; confirmDeleteChat = null }
                                        ).padding(14.dp),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        AvatarBadge(chat.title(me.uid), avatar, if (hero) 48 else 30)
                                        if (unread) Box(Modifier.size(9.dp).clip(CircleShape).background(Yellow))
                                        else Text(formatPreviewTime(chat.updatedAtMillis), color = Grey, fontSize = 11.sp, maxLines = 1)
                                    }
                                    Column {
                                        Text(chat.title(me.uid), color = Color.White, fontSize = if (hero) 17.sp else 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Spacer(Modifier.height(3.dp))
                                        Text(previews[chat.id] ?: "No messages yet", color = Grey, fontSize = if (hero) 13.sp else 11.sp, maxLines = if (hero) 3 else 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            Column {
                                Row(Modifier.fillMaxWidth().height(228.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    card(orbit[0], true, Modifier.weight(7f).fillMaxHeight())
                                    if (orbit.size > 1) Column(Modifier.weight(5f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        orbit.drop(1).forEach { card(it, false, Modifier.weight(1f).fillMaxWidth()) }
                                    }
                                }
                                orbit.firstOrNull { it.id == actionChat }?.let { chatActions(it) }
                                if (visibleChats.size > orbit.size) {
                                    Spacer(Modifier.height(18.dp))
                                    Text("RECENT CHATS", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 2.sp)
                                }
                            }
                        }
                        items(visibleChats.drop(orbit.size), key = { it.id }) { chat ->
                            val lastRead = chat.lastReadMillis[me.uid] ?: 0L
                            val unread = chat.updatedAtMillis > lastRead && chat.lastSender.isNotEmpty() && chat.lastSender != me.uid
                            val previewText = previews[chat.id] ?: if (chat.group) "Group  •  ${chat.members.size} members" else "No messages yet"
                            val timeText = formatPreviewTime(chat.updatedAtMillis)
                            val peerId = if (chat.group) chat.groupName else chat.other(me.uid)
                            val peerAvatar = if (chat.group) "" else avatars[peerId].orEmpty()

                            Row(
                                Modifier.fillMaxWidth().combinedClickable(
                                    onClick = { if (actionChat == chat.id) actionChat = null else onOpen(chat) },
                                    onLongClick = { actionChat = chat.id; muteChoiceFor = null; confirmDeleteChat = null }
                                ).padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.tap { previewChat = chat }) { AvatarBadge(chat.title(me.uid), peerAvatar, 42) }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(chat.title(me.uid), color = Color.White, fontSize = 17.sp, fontWeight = if (unread) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        if (chat.id in favorites) { Spacer(Modifier.width(6.dp)); Text("★", color = Yellow, fontSize = 12.sp) }
                                        if (chat.id in pinned) { Spacer(Modifier.width(6.dp)); Text("📌", fontSize = 12.sp) }
                                        if (ChatPrefs.isMuted(context, me.uid, chat.id)) { Spacer(Modifier.width(6.dp)); Text("🔕", fontSize = 12.sp) }
                                        if (timeText.isNotEmpty()) { Spacer(Modifier.width(8.dp)); Text(timeText, color = if (unread) Yellow else Grey, fontSize = 13.sp) }
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    Text(previewText, color = if (unread) Color.White else Grey, fontSize = 15.sp, fontWeight = if (unread) FontWeight.Medium else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (unread) { Spacer(Modifier.width(10.dp)); Box(Modifier.size(9.dp).clip(CircleShape).background(Yellow)) }
                            }

                            if (actionChat == chat.id) chatActions(chat)
                            Line()
                        }
                        if (messageHits.isNotEmpty()) {
                            item { Text("Messages on this phone", color = Grey, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)) }
                            items(messageHits) { hit ->
                                Column(Modifier.fillMaxWidth().tap { onOpen(hit.chat) }.padding(vertical = 8.dp)) {
                                    Text(hit.chat.title(me.uid), color = Yellow, fontSize = 13.sp)
                                    Text(hit.snippet, color = Color.White, fontSize = 15.sp)
                                }
                                Line()
                            }
                        }
                    }
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).clip(RoundedCornerShape(36.dp))
                .background(Card).border(1.dp, Hairline, RoundedCornerShape(36.dp)).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DockItem(DockIcon.CHATS, "Chats", true) {}
            DockItem(DockIcon.UPDATES, "Updates", false) { onUpdates() }
            Spacer(Modifier.width(68.dp))
            DockItem(DockIcon.BLUETOOTH, "Beam", false) { onBluetooth() }
            DockItem(DockIcon.SOCIAL, "Social", false) { onSocial() }
        }
        FabMenu(fabActions, Modifier.fillMaxSize(), bottomOffset = 16.dp, centered = true)
        if (searchOpen) SearchScreen(me, chats, previews, avatars, { searchOpen = false }, onOpen)
    }
}

@Composable
private fun NewMessageScreen(
    me: Me,
    onClose: () -> Unit,
    onNewGroup: () -> Unit,
    onBroadcast: () -> Unit,
    onBluetooth: () -> Unit,
    onOpen: (Convo) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var chats by remember { mutableStateOf(listOf<Convo>()) }
    var avatars by remember { mutableStateOf(mapOf<String, String>()) }
    var found by remember { mutableStateOf<Person?>(null) }
    LaunchedEffect(me.uid) {
        chats = withContext(Dispatchers.IO) { LocalStore.loadChats(context, me.uid) }.filterNot { it.group }
        avatars = withContext(Dispatchers.IO) { LocalStore.loadAvatars(context, me.uid) }
    }
    val typed = query.trim()
    LaunchedEffect(typed) {
        found = null
        if (typed.length < 3) return@LaunchedEffect
        delay(500)
        found = runCatching { findPerson(typed)?.takeIf { it.uid != me.uid } }.getOrNull()
    }
    val shown = chats.filter { c -> typed.isEmpty() || c.title(me.uid).contains(typed, ignoreCase = true) || c.usernames.values.any { it.contains(typed, ignoreCase = true) } }
    val shape = RoundedCornerShape(20.dp)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).clip(CircleShape).background(Card).border(1.dp, Hairline, CircleShape).tap(onClose), contentAlignment = Alignment.Center) {
                Text("\u2715", color = Color.White, fontSize = 15.sp)
            }
            Spacer(Modifier.width(16.dp))
            Text("NEW MESSAGE", color = Grey, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 3.sp)
        }
        Spacer(Modifier.height(10.dp))
        Field(query, { query = it }, "Username or PIN")
        Line()
        var showMyQr by remember { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            LinkButton("Scan QR code", Yellow) { scanAmbraQr(context) { query = it } }
            if (me.pin.isNotEmpty()) LinkButton("My QR code", Yellow) { showMyQr = true }
        }
        if (showMyQr) MyQrDialog(me.name, me.pin) { showMyQr = false }
        found?.let { person ->
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().clip(shape).background(Card).border(1.dp, Yellow, shape).tap {
                val members = listOf(me.uid, person.uid).sorted()
                onOpen(Convo(members.joinToString("_"), false, "", "", members, mapOf(me.uid to me.name, person.uid to person.name), mapOf(me.uid to me.username, person.uid to person.username)))
            }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(person.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("@${person.username}", color = Grey, fontSize = 13.sp)
                }
                Text("Start chat", color = Yellow, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(Triple("\uD83D\uDC65", "New group", onNewGroup), Triple("\uD83D\uDCE2", "Broadcast", onBroadcast), Triple("\uD83D\uDCE1", "Bluetooth", onBluetooth)).forEach { (icon, label, action) ->
                Column(Modifier.weight(1f).clip(shape).background(Card).border(1.dp, Hairline, shape).tap(action).padding(14.dp)) {
                    Text(icon, fontSize = 20.sp)
                    Spacer(Modifier.height(12.dp))
                    Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        if (typed.isEmpty() && chats.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            Text("RECENT PEOPLE", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 2.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val recent = chats.sortedByDescending { it.updatedAtMillis }.take(3)
                recent.forEach { chat ->
                    Column(Modifier.weight(1f).clip(shape).background(Card).border(1.dp, Hairline, shape).tap { onOpen(chat) }.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AvatarBadge(chat.title(me.uid), avatars[chat.other(me.uid)].orEmpty(), 44)
                        Spacer(Modifier.height(8.dp))
                        Text(chat.title(me.uid), color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                repeat(3 - recent.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (shown.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            Text("DIRECTORY", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 2.sp)
            shown.sortedBy { it.title(me.uid).lowercase() }.forEach { chat ->
                Row(Modifier.fillMaxWidth().tap { onOpen(chat) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    AvatarBadge(chat.title(me.uid), avatars[chat.other(me.uid)].orEmpty(), 42)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(chat.title(me.uid), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("@${chat.usernames[chat.other(me.uid)].orEmpty()}", color = Grey, fontSize = 12.sp)
                    }
                    Text("\u203A", color = Grey, fontSize = 22.sp)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Magnifier(color: Color) {
    Canvas(Modifier.size(18.dp)) {
        val stroke = 2.dp.toPx()
        drawCircle(color, radius = size.width * 0.34f, center = Offset(size.width * 0.42f, size.height * 0.42f), style = Stroke(width = stroke))
        drawLine(color, Offset(size.width * 0.68f, size.height * 0.68f), Offset(size.width * 0.94f, size.height * 0.94f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

private class FileHit(val chat: Convo, val name: String, val kind: String)

@Composable
private fun SearchScreen(
    me: Me,
    chats: List<Convo>,
    previews: Map<String, String>,
    avatars: Map<String, String>,
    onClose: () -> Unit,
    onOpen: (Convo) -> Unit
) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var lens by rememberSaveable { mutableStateOf("All") }
    var found by remember { mutableStateOf<Person?>(null) }
    var messages by remember { mutableStateOf(listOf<MessageHit>()) }
    var files by remember { mutableStateOf(listOf<FileHit>()) }
    val focus = remember { FocusRequester() }
    BackHandler { onClose() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    val typed = text.trim()
    LaunchedEffect(typed) {
        found = null
        if (typed.length < 3) return@LaunchedEffect
        delay(500)
        found = runCatching { findPerson(typed)?.takeIf { it.uid != me.uid } }.getOrNull()
    }
    LaunchedEffect(typed, chats) {
        delay(300)
        val result = withContext(Dispatchers.IO) {
            val hits = mutableListOf<MessageHit>()
            val saved = mutableListOf<FileHit>()
            for (chat in chats) {
                for (stored in LocalStore.load(context, me.uid, chat.id)) {
                    if (stored.kind == "text" && typed.length >= 2 && hits.size < 30) {
                        val body = String(stored.data, Charsets.UTF_8)
                        if (body.contains(typed, ignoreCase = true)) hits.add(MessageHit(chat, body.replace('\n', ' ').take(80)))
                    } else if (stored.kind == "photo" || stored.kind == "document") {
                        val name = if (stored.kind == "photo") "Photo" else unpackDocName(stored.data)
                        if (saved.size < 60 && (typed.isEmpty() || name.contains(typed, ignoreCase = true) || chat.title(me.uid).contains(typed, ignoreCase = true))) saved.add(FileHit(chat, name, stored.kind))
                    }
                }
            }
            hits to saved
        }
        messages = result.first
        files = result.second
    }

    val matching = chats.filter { c -> typed.isEmpty() || c.title(me.uid).contains(typed, ignoreCase = true) || c.usernames.values.any { it.contains(typed, ignoreCase = true) } || previews[c.id].orEmpty().contains(typed, ignoreCase = true) }
    val people = if (lens == "All" && typed.isNotEmpty() || lens == "People") matching.filterNot { it.group } else emptyList()
    val groups = if (lens == "All" && typed.isNotEmpty() || lens == "Pods") matching.filter { it.group } else emptyList()
    val signals = if (lens == "All" || lens == "Signals") messages else emptyList()
    val shownFiles = files.filter { f -> (lens == "All" && typed.isNotEmpty()) || (lens == "Media" && f.kind == "photo") || (lens == "Files" && f.kind == "document") }
    val person = if (lens == "All" || lens == "People") found else null
    val pill = RoundedCornerShape(28.dp)

    Column(Modifier.fillMaxSize().background(Black).clickable(interactionSource = null, indication = null) {}.padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(52.dp).clip(pill).background(Card).border(1.dp, Hairline, pill).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Magnifier(Yellow)
                Spacer(Modifier.width(12.dp))
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                    cursorBrush = SolidColor(Yellow),
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    decorationBox = { inner ->
                        Box {
                            if (text.isEmpty()) Text("Search people, signals, pods...", color = Grey, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            inner()
                        }
                    }
                )
            }
            Text("Done", color = Grey, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.tap(onClose).padding(start = 14.dp, top = 8.dp, bottom = 8.dp))
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            listOf("All", "People", "Signals", "Media", "Files", "Pods").forEach { label ->
                val on = lens == label
                Column(Modifier.width(IntrinsicSize.Max).tap { lens = label }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label, color = if (on) Color.White else Grey, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) Yellow else Color.Transparent))
                }
            }
        }
        Line()
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 10.dp)) {
            if (person != null) item {
                SearchRow(person.name, "@${person.username}  •  Start chat") {
                    val members = listOf(me.uid, person.uid).sorted()
                    onClose()
                    onOpen(Convo(members.joinToString("_"), false, "", "", members, mapOf(me.uid to me.name, person.uid to person.name), mapOf(me.uid to me.username, person.uid to person.username)))
                }
            }
            items(people + groups) { chat ->
                SearchRow(chat.title(me.uid), previews[chat.id].orEmpty(), if (chat.group) "" else avatars[chat.other(me.uid)].orEmpty()) { onClose(); onOpen(chat) }
            }
            items(signals) { hit -> SearchRow(hit.chat.title(me.uid), hit.snippet) { onClose(); onOpen(hit.chat) } }
            items(shownFiles) { file -> SearchRow(file.name, file.chat.title(me.uid)) { onClose(); onOpen(file.chat) } }
            if (person == null && people.isEmpty() && groups.isEmpty() && signals.isEmpty() && shownFiles.isEmpty()) item {
                Text(if (typed.isEmpty() && lens == "All") "Type a name, username, PIN or message." else "Nothing found.", color = Grey, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 36.dp))
            }
        }
    }
}

@Composable
private fun SearchRow(title: String, detail: String, avatarB64: String = "", onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().tap(onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        AvatarBadge(title, avatarB64, 42)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = Grey, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MyProfileScreen(
    me: Me,
    admin: Boolean,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onAccount: () -> Unit,
    onAdmin: () -> Unit,
    onProfileUpdated: (Me) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    var people by remember { mutableStateOf(0) }
    var groups by remember { mutableStateOf(0) }
    var stored by remember { mutableStateOf("...") }
    LaunchedEffect(me.uid) {
        val chats = withContext(Dispatchers.IO) { LocalStore.loadChats(context, me.uid) }
        people = chats.count { !it.group }
        groups = chats.count { it.group }
        val bytes = withContext(Dispatchers.IO) { context.filesDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        stored = if (bytes >= 1_048_576L) "${bytes / 1_048_576L} MB" else "${bytes / 1024L} KB"
    }
    val current = me.statusNote.ifBlank { "Available" }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            RoundIcon("\u2039", 26, onBack)
            Text("IDENTITY", color = Grey, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 4.sp)
            RoundIcon("\u2699", 19, onSettings)
        }
        Spacer(Modifier.height(22.dp))
        Box(Modifier.clip(CircleShape).border(2.dp, Yellow, CircleShape).padding(5.dp)) {
            AvatarBadge(me.name, me.avatarB64, 88, zoomable = true, uid = me.uid)
        }
        Spacer(Modifier.height(14.dp))
        Text(me.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text("@${me.username}", color = Grey, fontSize = 13.sp)
        if (me.pin.isNotEmpty()) Text("PIN ${formatPin(me.pin)}", color = Grey, fontSize = 13.sp)
        if (me.bio.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Text(me.bio, color = Grey, fontSize = 13.sp, textAlign = TextAlign.Center) }

        Spacer(Modifier.height(24.dp))
        Text("PRESENCE MODE", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 3.sp)
        Spacer(Modifier.height(10.dp))
        STATUS_PRESETS.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { preset ->
                    val on = preset == current
                    val shape = RoundedCornerShape(18.dp)
                    Row(
                        Modifier.weight(1f).height(44.dp).clip(shape).background(if (on) Segment else Card).border(1.dp, if (on) Yellow else Hairline, shape).tap {
                            error = ""
                            scope.launch {
                                runCatching {
                                    db().collection("users").document(me.uid).set(mapOf("statusNote" to preset), SetOptions.merge()).await()
                                    onProfileUpdated(me.copy(statusNote = preset))
                                }.onFailure { error = "Could not change your status." }
                            }
                        },
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (on) { Box(Modifier.size(7.dp).clip(CircleShape).background(Yellow)); Spacer(Modifier.width(8.dp)) }
                        Text(preset, color = if (on) Color.White else Grey, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            }
        }
        ErrorText(error)

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("$people" to "Connections", "$groups" to "Groups", stored to "On phone").forEach { (value, label) ->
                val shape = RoundedCornerShape(18.dp)
                Column(Modifier.weight(1f).clip(shape).background(Card).border(1.dp, Hairline, shape).padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(value, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(label, color = Grey, fontSize = 11.sp, maxLines = 1)
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        ProfileRow("\uD83D\uDC64", "Edit profile", onAccount)
        var showMyQr by remember { mutableStateOf(false) }
        if (me.pin.isNotEmpty()) ProfileRow("\uD83D\uDD33", "My QR code") { showMyQr = true }
        if (showMyQr) MyQrDialog(me.name, me.pin) { showMyQr = false }
        if (me.pin.isNotEmpty()) ProfileRow("\uD83D\uDD17", "Share my PIN") {
            val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "Add me on Ambra. My PIN is ${formatPin(me.pin)}") }
            AppLock.expectReturn()
            context.startActivity(Intent.createChooser(send, "Share your PIN").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        ProfileRow("\uD83C\uDFA8", "Appearance and storage", onAccount)
        if (admin) ProfileRow("\uD83D\uDEE1", "Admin panel", onAdmin)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun RoundIcon(symbol: String, size: Int, onClick: () -> Unit) {
    Box(Modifier.size(42.dp).clip(CircleShape).background(Card).border(1.dp, Hairline, CircleShape).tap(onClick), contentAlignment = Alignment.Center) {
        Text(symbol, color = Color.White, fontSize = size.sp)
    }
}

@Composable
private fun ProfileRow(icon: String, label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(shape).background(Card).border(1.dp, Hairline, shape).tap(onClick).padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(icon, fontSize = 16.sp)
        Spacer(Modifier.width(14.dp))
        Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text("\u203A", color = Grey, fontSize = 20.sp)
    }
}

private enum class DockIcon { CHATS, UPDATES, BLUETOOTH, SOCIAL }

@Composable
private fun DockItem(icon: DockIcon, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(62.dp).height(52.dp).clip(RoundedCornerShape(26.dp))
            .background(if (selected) Segment else Color.Transparent).tap(onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val tint = if (selected) Yellow else Grey
        Canvas(Modifier.size(22.dp)) {
            val w = size.width
            val line = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun path(build: Path.() -> Unit) = drawPath(Path().apply(build), tint, style = line)
            when (icon) {
                DockIcon.CHATS -> {
                    drawCircle(tint, radius = w * 0.42f, style = line)
                    path { moveTo(w * 0.2f, w * 0.78f); lineTo(w * 0.08f, w * 0.94f); lineTo(w * 0.38f, w * 0.89f) }
                }
                DockIcon.UPDATES -> {
                    drawCircle(tint, radius = w * 0.42f, style = line)
                    drawCircle(tint, radius = w * 0.16f)
                }
                DockIcon.BLUETOOTH -> path {
                    moveTo(w * 0.25f, w * 0.3f); lineTo(w * 0.75f, w * 0.7f); lineTo(w * 0.5f, w * 0.94f)
                    lineTo(w * 0.5f, w * 0.06f); lineTo(w * 0.75f, w * 0.3f); lineTo(w * 0.25f, w * 0.7f)
                }
                DockIcon.SOCIAL -> {
                    drawCircle(tint, radius = w * 0.17f, center = Offset(w * 0.36f, w * 0.3f), style = line)
                    path { moveTo(w * 0.06f, w * 0.88f); quadraticBezierTo(w * 0.36f, w * 0.34f, w * 0.66f, w * 0.88f) }
                    drawCircle(tint, radius = w * 0.12f, center = Offset(w * 0.74f, w * 0.36f), style = line)
                    path { moveTo(w * 0.68f, w * 0.62f); quadraticBezierTo(w * 0.88f, w * 0.56f, w * 0.96f, w * 0.82f) }
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(label, color = if (selected) Color.White else Grey, fontSize = 10.sp, maxLines = 1)
    }
}

@Composable
internal fun ContactProfileScreen(
    chat: Convo,
    myUid: String,
    onBack: () -> Unit,
    peerUid: String = chat.other(myUid),
    shared: @Composable () -> Unit = {},
    onMessage: () -> Unit
) {
    val context = LocalContext.current
    var name by remember(peerUid) { mutableStateOf(chat.names[peerUid] ?: chat.title(myUid)) }
    var username by remember(peerUid) { mutableStateOf(chat.usernames[peerUid].orEmpty()) }
    var bio by remember(peerUid) { mutableStateOf("") }
    var statusNote by remember(peerUid) { mutableStateOf("") }
    var avatar by remember(peerUid) { mutableStateOf(LocalStore.loadAvatars(context, myUid)[peerUid].orEmpty()) }
    var theyShow by remember(peerUid) { mutableStateOf(false) }
    var online by remember(peerUid) { mutableStateOf(false) }
    var lastSeen by remember(peerUid) { mutableStateOf(0L) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var loaded by remember(peerUid) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DisposableEffect(peerUid) {
        val sub = db().collection("users").document(peerUid).addSnapshotListener { doc, _ ->
            if (doc != null && doc.exists()) {
                name = doc.getString("name").orEmpty().ifBlank { name }
                username = doc.getString("username").orEmpty().ifBlank { username }
                bio = doc.getString("bio").orEmpty()
                statusNote = doc.getString("statusNote").orEmpty()
                avatar = doc.getString("avatarB64").orEmpty()
                theyShow = doc.getBoolean("showPresence") != false
                online = doc.getBoolean("online") == true
                lastSeen = doc.getTimestamp("lastSeen")?.toDate()?.time ?: 0L
                val latest = avatar
                scope.launch(Dispatchers.IO) { storeAvatar(context, myUid, peerUid, latest) }
            }
            loaded = true
        }
        onDispose { sub.remove() }
    }
    LaunchedEffect(Unit) {
        while (true) { delay(30_000); now = System.currentTimeMillis() }
    }
    // Empty when either person has hidden their status.
    val presence = presenceText(AppSettings.presence(context), theyShow, online, lastSeen, now)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(12.dp)); Row(Modifier.fillMaxWidth()) { LinkButton("Back", onClick = onBack) }
        Spacer(Modifier.height(16.dp)); AvatarBadge(name, avatar, 140, zoomable = true, uid = peerUid)
        Spacer(Modifier.height(16.dp)); Text(name, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        if (username.isNotEmpty()) Text("@$username", color = Yellow, fontSize = 16.sp)
        if (presence.isNotEmpty()) { Spacer(Modifier.height(4.dp)); Text(presence, color = Grey, fontSize = 13.sp) }
        if (statusNote.isNotEmpty()) { Spacer(Modifier.height(6.dp)); Text(statusNote, color = Grey, fontSize = 14.sp) }
        Spacer(Modifier.height(18.dp))
        Group { Text("About", color = Grey, fontSize = 13.sp); Spacer(Modifier.height(4.dp)); Text(if (bio.isNotEmpty()) bio else if (loaded) "No bio yet." else "Loading...", color = Color.White, fontSize = 16.sp) }
        shared()
        Spacer(Modifier.height(18.dp)); LinkButton("Send message", onClick = onMessage)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun NewGroupScreen(me: Me, onBack: () -> Unit, onCreated: (Convo) -> Unit) {
    var groupName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var people by remember { mutableStateOf(listOf<Person>()) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(12.dp)); LinkButton("Back", onClick = onBack); Title("New Group")
        Spacer(Modifier.height(16.dp)); Group { Field(groupName, { if (it.length <= 40) groupName = it }, "Group name") }
        Spacer(Modifier.height(16.dp)); Group { Field(username, { username = it }, "Friend's PIN or username") }
        LinkButton("Add person") {
            if (busy) return@LinkButton
            error = ""; busy = true
            scope.launch {
                try {
                    val person = findPerson(username)
                    when {
                        person == null -> error = "No one has that PIN or username."
                        person.uid == me.uid || people.any { it.uid == person.uid } -> error = "Already in the group."
                        people.size + 1 >= MAX_GROUP -> error = "A group can have up to $MAX_GROUP people."
                        else -> { people = people + person; username = "" }
                    }
                } catch (_: Exception) { error = "Could not search. Check your connection." }
                busy = false
            }
        }
        people.forEach { person ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${person.name}  @${person.username}", color = Color.White, fontSize = 16.sp)
                LinkButton("Remove", Red) { people = people - person }
            }
        }
        ErrorText(error); Spacer(Modifier.height(20.dp))
        PrimaryButton(if (busy) "Please wait..." else "Create group", !busy) {
            if (groupName.isBlank()) { error = "Name your group."; return@PrimaryButton }
            if (people.isEmpty()) { error = "Add at least one person."; return@PrimaryButton }
            error = ""; busy = true
            scope.launch {
                try {
                    val doc = db().collection("chats").document()
                    val chat = Convo(doc.id, true, groupName.trim(), me.uid, listOf(me.uid) + people.map { it.uid }, mapOf(me.uid to me.name) + people.associate { it.uid to it.name }, mapOf(me.uid to me.username) + people.associate { it.uid to it.username })
                    withTimeout(20_000) { doc.set(mapOf("isGroup" to true, "groupName" to chat.groupName, "admin" to chat.admin, "members" to chat.members, "names" to chat.names, "usernames" to chat.usernames, "updatedAt" to FieldValue.serverTimestamp())).await() }
                    onCreated(chat)
                } catch (e: Exception) { error = "Could not create the group. ${e.localizedMessage}"; busy = false }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private val STATUS_PRESETS = listOf("Available", "Busy", "Offline / Low data", "In transit")

@Composable
private fun AccountScreen(auth: FirebaseAuth, user: FirebaseUser, me: Me, onProfileUpdated: (Me) -> Unit, onBack: () -> Unit, onSignedOut: () -> Unit, onAdmin: () -> Unit) {
    val context = LocalContext.current
    var admin by remember { mutableStateOf(false) }
    LaunchedEffect(me.uid) { admin = isAdmin(me.uid) }
    var activeTheme by remember { mutableStateOf(ThemeStore.current) }
    var storageMode by remember { mutableStateOf(LocalStore.mode(context, me.uid)) }
    var clearedNote by remember { mutableStateOf("") }
    var editingName by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf(me.name) }
    var draftBio by remember { mutableStateOf(me.bio) }
    var draftStatus by remember { mutableStateOf(me.statusNote.ifBlank { "Available" }) }
    var avatarB64 by remember { mutableStateOf(me.avatarB64) }
    var nameNote by remember { mutableStateOf("") }
    var savingName by remember { mutableStateOf(false) }
    var editingUsername by remember { mutableStateOf(false) }
    var draftUsername by remember { mutableStateOf("") }
    var savingUsername by remember { mutableStateOf(false) }
    var blockedIds by remember { mutableStateOf(listOf<String>()) }
    var blockedPeople by remember { mutableStateOf(mapOf<String, Person>()) }
    var deleting by remember { mutableStateOf(false) }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val usesPassword = methodOf(user) == Method.EMAIL
    val label = if (usesPassword) "Password" else "PIN"

    val pickAvatar = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        nameNote = ""
        scope.launch {
            val raw = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
            val encoded = withContext(Dispatchers.Default) { raw?.let { encodeAvatarBitmap(it) } }
            val full = withContext(Dispatchers.Default) { raw?.let { encodeFullPhoto(it) } }
            if (encoded == null || full == null) nameNote = "Image too large or unreadable."
            else {
                avatarB64 = encoded
                runCatching {
                    db().collection("users").document(me.uid).set(mapOf("avatarB64" to encoded, "avatarFullB64" to full), SetOptions.merge()).await()
                    onProfileUpdated(me.copy(avatarB64 = encoded)); nameNote = "Avatar updated."
                }.onFailure { nameNote = "Could not save avatar." }
            }
        }
    }

    DisposableEffect(me.uid) {
        val sub = db().collection("users").document(me.uid).collection("blocked").addSnapshotListener { snap, _ -> blockedIds = snap?.documents?.map { it.id }.orEmpty() }
        onDispose { sub.remove() }
    }

    LaunchedEffect(blockedIds) {
        if (blockedIds.isEmpty()) { blockedPeople = emptyMap(); return@LaunchedEffect }
        val loaded = mutableMapOf<String, Person>()
        for (uid in blockedIds) runCatching {
            val doc = db().collection("users").document(uid).get().await()
            val uname = doc.getString("username").orEmpty()
            loaded[uid] = Person(uid, uname, doc.getString("name").orEmpty().ifBlank { uname.ifBlank { uid } })
        }
        blockedPeople = loaded
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(12.dp)); LinkButton("Back", onClick = onBack); Title("Account & Profile"); Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AvatarBadge(me.name, avatarB64, 56, zoomable = true, uid = me.uid); Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(me.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("@${me.username}  •  $draftStatus", color = Yellow, fontSize = 13.sp)
                Text(shownId(user), color = Grey, fontSize = 12.sp)
                if (me.pin.isNotEmpty()) Text("Your PIN: ${formatPin(me.pin)}", color = Color.White, fontSize = 13.sp)
            }
        }
        if (me.pin.isNotEmpty()) LinkButton("Share my PIN", Yellow) {
            val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "Add me on Ambra. My PIN is ${formatPin(me.pin)}") }
            AppLock.expectReturn(); context.startActivity(Intent.createChooser(send, "Share your PIN").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            LinkButton("Change photo") { AppLock.expectReturn(); pickAvatar.launch("image/*") }
            if (avatarB64.isNotEmpty()) { Spacer(Modifier.width(20.dp)); LinkButton("Remove photo", Red) { avatarB64 = ""; scope.launch { runCatching { db().collection("users").document(me.uid).set(mapOf("avatarB64" to "", "avatarFullB64" to ""), SetOptions.merge()).await(); onProfileUpdated(me.copy(avatarB64 = "")); nameNote = "Avatar removed." } } } }
        }
        if (draftBio.isNotEmpty() && !editingName) { Spacer(Modifier.height(4.dp)); Text(draftBio, color = Grey, fontSize = 14.sp) }
        Spacer(Modifier.height(10.dp)); Text("Status", color = Grey, fontSize = 14.sp); Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            STATUS_PRESETS.forEach { preset ->
                val active = preset == draftStatus
                Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (active) Yellow else Card).tap {
                    draftStatus = preset
                    scope.launch { runCatching { db().collection("users").document(me.uid).set(mapOf("statusNote" to preset), SetOptions.merge()).await(); onProfileUpdated(me.copy(statusNote = preset)) } }
                }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Text(preset.substringBefore(" "), color = if (active) Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        LinkButton(if (editingUsername) "Cancel username change" else "Change username", if (editingUsername) Grey else Yellow) { editingUsername = !editingUsername; draftUsername = me.username; nameNote = "" }
        if (editingUsername) {
            Group { Field(draftUsername, { draftUsername = it.lowercase().removePrefix("@") }, "New username") }
            LinkButton(if (savingUsername) "Saving..." else "Save username", Yellow) {
                val wanted = draftUsername.trim().removePrefix("@").lowercase()
                if (savingUsername) return@LinkButton
                if (wanted == me.username) nameNote = "That is already your username."
                else if (!wanted.matches(usernameRule)) nameNote = "Use 3 to 20 letters, numbers or underscores."
                else {
                    savingUsername = true; nameNote = ""
                    scope.launch {
                        try { val updated = changeUsername(user, me, wanted); onProfileUpdated(updated); editingUsername = false; nameNote = "Username changed to @$wanted." }
                        catch (e: Exception) { nameNote = e.message ?: "Could not change username." }
                        savingUsername = false
                    }
                }
            }
        }
        if (editingName) {
            Spacer(Modifier.height(12.dp))
            Group { Field(draftName, { if (it.length <= 40) draftName = it }, "Your name") }
            Spacer(Modifier.height(8.dp)); Group { Field(draftBio, { if (it.length <= 120) draftBio = it }, "Bio / about") }
            Spacer(Modifier.height(8.dp)); Group { Field(draftStatus, { if (it.length <= 30) draftStatus = it }, "Status") }
            Row {
                LinkButton(if (savingName) "Saving..." else "Save profile", Yellow) {
                    if (savingName) return@LinkButton
                    val cleanName = draftName.trim(); val cleanBio = draftBio.trim(); val cleanStatus = draftStatus.trim().ifBlank { "Available" }
                    if (cleanName.isEmpty()) { nameNote = "Enter your name."; return@LinkButton }
                    savingName = true; nameNote = ""
                    scope.launch {
                        try {
                            val nameChanged = cleanName != me.name
                            var changes = listOf<Long>()
                            if (nameChanged) {
                                val recent = recentChanges(withTimeout(20_000) { db().collection("users").document(me.uid).get().await() }, "nameChanges")
                                if (recent.size >= NAME_CHANGES_PER_MONTH) { nameNote = "Limit reached. Try again on ${nextChangeText(recent)}."; savingName = false; return@launch }
                                changes = recent + System.currentTimeMillis()
                            }
                            user.updateProfile(UserProfileChangeRequest.Builder().setDisplayName(cleanName).build()).await()
                            withTimeout(20_000) {
                                val fields = mutableMapOf<String, Any>("name" to cleanName, "bio" to cleanBio, "statusNote" to cleanStatus, "avatarB64" to avatarB64)
                                if (nameChanged) fields["nameChanges"] = changes
                                db().collection("users").document(me.uid).set(fields, SetOptions.merge()).await()
                                db().collection("usernames").document(me.username).set(mapOf("name" to cleanName), SetOptions.merge()).await()
                                if (me.pin.isNotEmpty()) db().collection("pins").document(me.pin).set(mapOf("name" to cleanName), SetOptions.merge()).await()
                            }
                            if (nameChanged) runCatching { syncChatIdentity(me.uid, cleanName, null) }
                            onProfileUpdated(me.copy(name = cleanName, bio = cleanBio, statusNote = cleanStatus, avatarB64 = avatarB64))
                            editingName = false; nameNote = "Profile saved."
                        } catch (e: Exception) { nameNote = "Could not update profile. ${e.localizedMessage}" }
                        savingName = false
                    }
                }
                Spacer(Modifier.width(20.dp)); LinkButton("Cancel", Grey) { editingName = false; draftName = me.name; draftBio = me.bio; draftStatus = me.statusNote.ifBlank { "Available" }; nameNote = "" }
            }
        } else LinkButton("Edit profile (name & bio)") { draftName = me.name; draftBio = me.bio; draftStatus = me.statusNote.ifBlank { "Available" }; nameNote = ""; editingName = true }
        if (nameNote.isNotEmpty()) Text(nameNote, color = Yellow, fontSize = 13.sp)

        Spacer(Modifier.height(20.dp)); Text("Theme", color = Grey, fontSize = 14.sp); Spacer(Modifier.height(8.dp))
        ThemePreset.entries.chunked(4).forEach { rowPresets ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowPresets.forEach { preset ->
                    val selected = preset == activeTheme
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (selected) preset.accent else Card).tap { ThemeStore.select(context, preset); activeTheme = preset }.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(18.dp).clip(CircleShape).background(if (selected) Black else preset.accent))
                        Spacer(Modifier.height(5.dp))
                        Text(preset.title.substringBefore(" "), color = if (selected) Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                repeat(4 - rowPresets.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        Spacer(Modifier.height(20.dp)); Text("Security", color = Grey, fontSize = 14.sp); Spacer(Modifier.height(6.dp))
        var lockOn by remember { mutableStateOf(AppLock.isEnabled(context)) }
        var lockTimeout by remember { mutableStateOf(AppLock.timeout(context)) }
        var lockNote by remember { mutableStateOf("") }
        LinkButton(if (lockOn) "App lock is on (tap to turn off)" else "Turn on app lock", Yellow) {
            val activity = context as? FragmentActivity; lockNote = ""
            if (activity == null) lockNote = "Could not open the unlock screen."
            else if (lockOn) AppLock.prompt(activity, "Turn off app lock", { AppLock.setEnabled(context, false); lockOn = false }, { lockNote = it })
            else if (!AppLock.canAuthenticate(context)) lockNote = "Set up a screen lock or fingerprint in your phone's Settings first."
            else AppLock.prompt(activity, "Turn on app lock", { AppLock.setEnabled(context, true); lockOn = true }, { lockNote = it })
        }
        if (lockOn) LinkButton("Lock after: ${AppLock.timeoutLabel(lockTimeout)} (tap to change)", Yellow) { lockTimeout = AppLock.nextTimeout(context) }
        if (lockNote.isNotEmpty()) Text(lockNote, color = Yellow, fontSize = 13.sp)

        Spacer(Modifier.height(20.dp)); Text("Message Storage", color = Grey, fontSize = 14.sp); Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Card).padding(3.dp)) {
            StorageMode.entries.forEach { mode ->
                val on = mode == storageMode
                Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(if (on) Yellow else Card).border(1.dp, if (on) Yellow else Hairline, RoundedCornerShape(8.dp)).tap { storageMode = mode; LocalStore.setMode(context, me.uid, mode); clearedNote = "" }.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Text(mode.title, color = if (on) Black else Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (storageMode == StorageMode.PHONE) {
            LinkButton("Clear phone messages", Red) { LocalStore.clearAll(context, me.uid); clearedNote = "Phone messages cleared." }
            if (clearedNote.isNotEmpty()) Text(clearedNote, color = Yellow, fontSize = 13.sp)
        }

        Spacer(Modifier.height(24.dp)); Text("Blocked Users", color = Grey, fontSize = 14.sp); Spacer(Modifier.height(6.dp))
        if (blockedIds.isEmpty()) Text("No blocked users.", color = Grey, fontSize = 14.sp)
        else blockedIds.forEach { uid ->
            val person = blockedPeople[uid]
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(if (person != null && person.username.isNotEmpty()) "${person.name}  @${person.username}" else person?.name ?: uid, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp)); LinkButton("Unblock", Yellow) { scope.launch { runCatching { db().collection("users").document(me.uid).collection("blocked").document(uid).delete().await() } } }
            }
        }

        if (admin) { Spacer(Modifier.height(24.dp)); LinkButton("Admin panel", Yellow) { onAdmin() } }
        Spacer(Modifier.height(28.dp)); LinkButton("Log out") { auth.signOut(); onSignedOut() }
        if (deleting) {
            Group { Field(secret, { secret = it }, label, if (usesPassword) KeyboardType.Password else KeyboardType.NumberPassword, true) }
            ErrorText(error)
            LinkButton(if (busy) "Deleting..." else "Permanently delete my account", Red) {
                if (busy) return@LinkButton
                if (secret.isEmpty()) { error = "Enter your $label."; return@LinkButton }
                busy = true
                scope.launch {
                    try {
                        user.reauthenticate(EmailAuthProvider.getCredential(user.email.orEmpty(), secret)).await()
                        withTimeout(30_000) {
                            val mine = db().collection("chats").whereArrayContains("members", me.uid).get().await()
                            mine.documents.map { convoFrom(it) }.filter { it.group }.forEach { leaveGroup(it, me.uid).await() }
                            if (me.pin.isNotEmpty()) db().collection("pins").document(me.pin).delete().await()
                            runCatching { deleteMySocial(me.uid) }
                            db().collection("usernames").document(me.username).delete().await()
                            runCatching { db().collection("users").document(me.uid).collection("private").document("info").delete().await() }
                            db().collection("users").document(me.uid).delete().await()
                        }
                        user.delete().await(); Crypto.deleteKey(me.uid); LocalStore.clearMe(context, me.uid); onSignedOut()
                    } catch (e: Exception) { error = friendly(e); busy = false }
                }
            }
            LinkButton("Cancel") { if (!busy) { deleting = false; secret = ""; error = "" } }
        } else LinkButton("Delete account", Red) { deleting = true }
        Spacer(Modifier.height(24.dp))
    }
}

/* ---------- Broadcast: one message sent to many people, each as their own private chat ---------- */

internal suspend fun sendTextTo(context: android.content.Context, me: Me, target: Convo, text: String): Boolean {
    val bytes = text.toByteArray(Charsets.UTF_8)
    val recipients = (target.members + me.uid).distinct()
    val keys = publicKeysFor(recipients)
    if (recipients.any { it !in keys }) return false
    val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(bytes, keys) }
    val previewSealed = withContext(Dispatchers.Default) { Crypto.encrypt(text.replace('\n', ' ').toByteArray(Charsets.UTF_8), keys) }
    val chatRef = db().collection("chats").document(target.id)
    val msgRef = chatRef.collection("messages").document()
    val nowMillis = System.currentTimeMillis()
    val expMillis = if (target.disappearSeconds > 0L) nowMillis + target.disappearSeconds * 1000L else 0L
    val batch = db().batch()
    batch.set(chatRef, mapOf(
        "isGroup" to target.group, "groupName" to target.groupName, "admin" to target.admin, "members" to recipients,
        "names" to target.names + mapOf(me.uid to me.name), "usernames" to target.usernames + mapOf(me.uid to me.username),
        "updatedAt" to FieldValue.serverTimestamp(), "lastSender" to me.uid, "lastKind" to "text",
        "lastIv" to previewSealed.iv, "lastBody" to Base64.encodeToString(previewSealed.body, Base64.NO_WRAP),
        "lastKeys" to previewSealed.keys, "lastRead" to mapOf(me.uid to nowMillis)
    ), SetOptions.merge())
    val payload = mutableMapOf<String, Any>(
        "from" to me.uid, "kind" to "text", "iv" to sealed.iv,
        "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP), "keys" to sealed.keys,
        "at" to FieldValue.serverTimestamp()
    )
    if (expMillis > 0L) payload["expiresAtMillis"] = expMillis
    batch.set(msgRef, payload)
    withTimeout(20_000) { batch.commit().await() }
    if (LocalStore.mode(context, me.uid) == StorageMode.PHONE) {
        LocalStore.save(context, me.uid, target.id, StoredMessage(msgRef.id, me.uid, nowMillis, "text", bytes, expMillis))
    }
    return true
}

@Composable
private fun BroadcastScreen(me: Me, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chats by remember { mutableStateOf(listOf<Convo>()) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var text by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(me.uid) {
        try {
            val snap = withTimeout(20_000) { db().collection("chats").whereArrayContains("members", me.uid).get().await() }
            chats = snap.documents.map { convoFrom(it) }.filterNot { it.group }
        } catch (_: Exception) {
            note = "Could not load your chats."
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(12.dp))
        LinkButton("Back", onClick = onBack)
        Title("New broadcast")
        Subtitle("Send one message to many people. Each person gets it in your private chat with them.")
        Spacer(Modifier.height(16.dp))
        Text("Recipients (${picked.size} selected)", color = Grey, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        if (chats.isEmpty()) {
            Text("You have no direct chats yet.", color = Grey, fontSize = 15.sp)
        } else {
            Group {
                chats.forEachIndexed { index, chat ->
                    val on = chat.id in picked
                    Row(
                        Modifier.fillMaxWidth().tap { picked = if (on) picked - chat.id else picked + chat.id }.padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(chat.title(me.uid), color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Text(if (on) "Selected" else "", color = Yellow, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (index < chats.lastIndex) Line()
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Group { Field(text, { text = it }, "Message") }
        ErrorText(note)
        Spacer(Modifier.height(14.dp))
        PrimaryButton(if (busy) "Sending..." else "Send to ${picked.size}", !busy && picked.isNotEmpty() && text.isNotBlank()) {
            val message = text.trim()
            val targets = chats.filter { it.id in picked }
            busy = true; note = ""
            scope.launch {
                var sent = 0
                for (target in targets) {
                    val ok = runCatching { sendTextTo(context, me, target, message) }.getOrDefault(false)
                    if (ok) sent++
                }
                busy = false
                if (sent == targets.size) { text = ""; picked = emptySet(); Toast.makeText(context, "Sent to $sent.", Toast.LENGTH_SHORT).show() }
                else note = "Sent to $sent of ${targets.size}. Some people haven't set up encryption yet or the network failed."
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
