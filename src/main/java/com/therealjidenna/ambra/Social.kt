@file:OptIn(ExperimentalFoundationApi::class)

package com.therealjidenna.ambra

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import com.google.firebase.firestore.AggregateSource
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/*
 * The Social tab. Posts here are PUBLIC to everyone signed in to Ambra
 * and are not end-to-end encrypted, unlike chats.
 */

private const val PAGE = 20
private const val MAX_TEXT = 1000
private const val MAX_PHOTO_BYTES = 150_000
private const val MAX_PHOTOS = 4

private data class Post(
    val id: String,
    val owner: String,
    val username: String,
    val name: String,
    val text: String,
    val photo: Bitmap?,
    val at: Long,
    val likedBy: List<String> = emptyList(),
    val photoCount: Int = 0
)

private data class Comment(val id: String, val owner: String, val username: String, val text: String, val at: Long)

private data class Activity(val id: String, val from: String, val username: String, val type: String, val at: Long)

private fun postRef(postId: String) = db().collection("posts").document(postId)

private fun activityOf(uid: String) = db().collection("users").document(uid).collection("activity")

private fun activityLine(a: Activity): String = "@${a.username} " + when (a.type) {
    "like" -> "liked your post"
    "comment" -> "commented on your post"
    else -> "started following you"
}

/** Tells someone about a like, comment or follow. Failing here must not undo the action. */
private suspend fun tell(me: Me, owner: String, type: String, itemId: String) {
    if (owner == me.uid) return
    runCatching {
        withTimeout(10_000) {
            activityOf(owner).document(itemId).set(
                mapOf("from" to me.uid, "username" to me.username, "type" to type, "at" to FieldValue.serverTimestamp())
            ).await()
        }
    }
}

/** The number on the Comments button. Updates by itself while the post is on screen. */
@Composable
private fun commentCount(postId: String, blocked: Set<String>): Int {
    var owners by remember(postId) { mutableStateOf(listOf<String>()) }
    DisposableEffect(postId) {
        val sub = postRef(postId).collection("comments").addSnapshotListener { snap, _ ->
            if (snap != null) owners = snap.documents.map { it.getString("owner").orEmpty() }
        }
        onDispose { sub.remove() }
    }
    return owners.count { it !in blocked }
}

internal suspend fun deletePost(postId: String) {
    runCatching {
        postRef(postId).collection("comments").get().await().documents.forEach { it.reference.delete().await() }
    }
    // Extra photos go first: the rules need the post to know who owns them.
    val count = (postRef(postId).get().await().getLong("count") ?: 1L).toInt().coerceAtMost(MAX_PHOTOS)
    for (i in 1 until count) postRef(postId).collection("photos").document(i.toString()).delete().await()
    postRef(postId).delete().await()
}

private fun decodePhoto(data: String): Bitmap? = if (data.isEmpty()) null else runCatching {
    val bytes = Base64.decode(data, Base64.NO_WRAP)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

/** Photos 2 to 4 are stored apart, and only downloaded when someone swipes to them. */
private suspend fun loadExtraPhoto(postId: String, index: Int): Bitmap? = runCatching {
    val doc = withTimeout(20_000) { postRef(postId).collection("photos").document(index.toString()).get().await() }
    withContext(Dispatchers.Default) { decodePhoto(doc.getString("data").orEmpty()) }
}.getOrNull()

private fun postTime(millis: Long): String =
    if (millis <= 0L) "Now" else SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(millis))

/** Makes a small upright JPEG, so the feed does not eat data. */
private fun shrinkPostPhoto(bytes: ByteArray): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val biggest = maxOf(bounds.outWidth, bounds.outHeight)
    if (biggest <= 0) return null
    var sample = 1
    while (biggest / (sample * 2) >= 1080) sample *= 2
    val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null

    val degrees = runCatching {
        when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    }.getOrDefault(0f)

    for (side in intArrayOf(1080, 900, 720, 540)) {
        val ratio = minOf(1f, side.toFloat() / maxOf(raw.width, raw.height))
        val matrix = Matrix().apply { postScale(ratio, ratio); postRotate(degrees) }
        val shaped = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        for (quality in intArrayOf(75, 60, 45)) {
            val out = ByteArrayOutputStream()
            shaped.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MAX_PHOTO_BYTES) return out.toByteArray()
        }
    }
    return null
}

private fun followRef(me: String, other: String) = db().collection("follows").document("${me}_$other")

/** Removes your public posts and follows. Used when an account is deleted. */
suspend fun deleteMySocial(uid: String) {
    val posts = db().collection("posts").whereEqualTo("owner", uid).get().await()
    posts.documents.forEach { deletePost(it.id) }
    runCatching { activityOf(uid).get().await().documents.forEach { it.reference.delete().await() } }
    val follows = db().collection("follows").whereEqualTo("follower", uid).get().await()
    follows.documents.forEach { it.reference.delete().await() }
}

/** Turns stored posts into feed cards. Photos already decoded are reused. */
private fun toPosts(docs: List<DocumentSnapshot>, photos: MutableMap<String, Bitmap>): List<Post> = docs.map { d ->
    val first = photos[d.id] ?: decodePhoto(d.getString("photo").orEmpty())?.also { photos[d.id] = it }
    Post(
        d.id,
        d.getString("owner").orEmpty(),
        d.getString("username").orEmpty(),
        d.getString("name").orEmpty(),
        d.getString("text").orEmpty(),
        first,
        // A post you have just sent has no server time yet, so an estimate is used.
        d.getTimestamp("at", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toDate()?.time ?: 0L,
        (d.get("likedBy") as? List<*>).orEmpty().map { it.toString() },
        if (first == null) 0 else (d.getLong("count") ?: 1L).toInt().coerceIn(1, MAX_PHOTOS)
    )
}

private suspend fun publish(me: Me, text: String, photos: List<ByteArray>) {
    val post = db().collection("posts").document()
    val encoded = photos.map { Base64.encodeToString(it, Base64.NO_WRAP) }
    // All or nothing, so a post never appears with photos missing.
    val batch = db().batch()
    val fields = mutableMapOf<String, Any>(
        "owner" to me.uid,
        "username" to me.username,
        "name" to me.name,
        "text" to text,
        "photo" to (encoded.firstOrNull() ?: ""),
        "at" to FieldValue.serverTimestamp()
    )
    if (encoded.size > 1) fields["count"] = encoded.size
    batch.set(post, fields)
    for (i in 1 until encoded.size) batch.set(post.collection("photos").document(i.toString()), mapOf("data" to encoded[i]))
    withTimeout(60_000) { batch.commit().await() }
}

private suspend fun readBytes(context: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
}

@Composable
private fun SheetCard(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 520.dp).clip(RoundedCornerShape(24.dp)).background(Card)
                .border(BorderStroke(1.dp, Yellow.copy(alpha = 0.45f)), RoundedCornerShape(24.dp)).padding(16.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                LinkButton("Close", Grey) { onClose() }
            }
            content()
        }
    }
}

@Composable
private fun CommentsSheet(me: Me, post: Post, blocked: Set<String>, onProfile: (String) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var comments by remember { mutableStateOf(listOf<Comment>()) }
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("Loading...") }
    var busy by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf("") }
    val list = postRef(post.id).collection("comments")

    // New comments appear as they arrive.
    DisposableEffect(post.id) {
        val sub = list.orderBy("at").limitToLast(100).addSnapshotListener { snap, e ->
            if (snap != null) {
                comments = snap.documents.map { d ->
                    Comment(
                        d.id, d.getString("owner").orEmpty(), d.getString("username").orEmpty(), d.getString("text").orEmpty(),
                        d.getTimestamp("at", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toDate()?.time ?: 0L
                    )
                }
                note = if (comments.isEmpty()) "No comments yet." else ""
            } else if (e != null) {
                note = "Could not load comments. ${e.localizedMessage}"
            }
        }
        onDispose { sub.remove() }
    }

    fun add() {
        val text = draft.trim()
        if (busy || text.isEmpty()) return
        busy = true
        scope.launch {
            try {
                val ref = list.document()
                withTimeout(20_000) {
                    ref.set(mapOf("owner" to me.uid, "username" to me.username, "text" to text, "at" to FieldValue.serverTimestamp())).await()
                }
                draft = ""
                tell(me, post.owner, "comment", "comment_${ref.id}")
            } catch (e: Exception) {
                note = "Could not comment. ${e.localizedMessage}"
            }
            busy = false
        }
    }

    fun remove(id: String) {
        menuFor = ""
        scope.launch {
            try { withTimeout(20_000) { list.document(id).delete().await() } }
            catch (e: Exception) { note = "Could not delete. ${e.localizedMessage}" }
        }
    }

    fun report(c: Comment) {
        menuFor = ""
        scope.launch {
            try {
                withTimeout(20_000) {
                    db().collection("reports").add(
                        mapOf(
                            "reporter" to me.uid, "reported" to c.owner, "reportedUsername" to c.username,
                            "chatId" to "comment:${post.id}/${c.id}", "reason" to "Comment: ${c.text.take(100)}",
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                note = "Thanks. Your report was sent."
            } catch (e: Exception) {
                note = "Could not report. ${e.localizedMessage}"
            }
        }
    }

    SheetCard("Comments", onClose) {
        if (note.isNotEmpty()) Text(note, color = Grey, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(comments.filter { it.owner !in blocked }, key = { it.id }) { c ->
                Column(Modifier.fillMaxWidth().tap { menuFor = if (menuFor == c.id) "" else c.id }) {
                    Text("@${c.username} • ${postTime(c.at)}", color = Yellow, fontSize = 12.sp, modifier = Modifier.tap { onProfile(c.owner) })
                    Text(c.text, color = Color.White, fontSize = 15.sp)
                    if (menuFor == c.id) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        if (c.owner == me.uid || post.owner == me.uid) LinkButton("Delete", Red) { remove(c.id) }
                        if (c.owner != me.uid) LinkButton("Report") { report(c) }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = draft, onValueChange = { if (it.length <= 500) draft = it },
                textStyle = TextStyle(color = Color.White, fontSize = 15.sp), cursorBrush = SolidColor(Yellow),
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(Segment).padding(horizontal = 14.dp, vertical = 10.dp),
                decorationBox = { input -> if (draft.isEmpty()) Text("Add a comment", color = Grey, fontSize = 15.sp); input() }
            )
            Spacer(Modifier.width(10.dp))
            LinkButton(if (busy) "..." else "Send") { add() }
        }
    }
}

/** Sends the words of a post into one of your chats, encrypted like any message. */
@Composable
private fun ShareSheet(me: Me, post: Post, blocked: Set<String>, onDone: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chats by remember { mutableStateOf(listOf<Convo>()) }
    var note by remember { mutableStateOf("Loading your chats...") }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            val snap = withTimeout(20_000) { db().collection("chats").whereArrayContains("members", me.uid).get().await() }
            chats = snap.documents.map { convoFrom(it) }
                .filter { it.group || it.other(me.uid) !in blocked }
                .sortedByDescending { it.updatedAtMillis }
            note = if (chats.isEmpty()) "You have no chats yet." else ""
        } catch (e: Exception) {
            note = "Could not load your chats. ${e.localizedMessage}"
        }
    }

    SheetCard("Share to chat", onClose) {
        if (note.isNotEmpty()) Text(note, color = Grey, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(chats, key = { it.id }) { chat ->
                Text(
                    chat.title(me.uid), color = Color.White, fontSize = 16.sp,
                    modifier = Modifier.fillMaxWidth().tap {
                        if (!busy) {
                            busy = true; note = "Sending..."
                            val words = post.text.ifEmpty { "(photo post)" }.take(300)
                            val extra = if (post.photo != null && post.text.isNotEmpty()) "\n(has a photo)" else ""
                            scope.launch {
                                val sent = runCatching { sendTextTo(context, me, chat, "\uD83D\uDCCC Post by @${post.username}\n$words$extra") }.getOrDefault(false)
                                busy = false
                                if (sent) onDone("Shared to ${chat.title(me.uid)}.") else note = "Could not send it."
                            }
                        }
                    }.padding(vertical = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun Dots(count: Int, current: Int, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { Box(Modifier.size(7.dp).clip(CircleShape).background(if (it == current) Yellow else Grey)) }
    }
}

/** The photos on a post: swipe between them, tap to open, double-tap to like. */
@Composable
private fun PostPhotos(post: Post, onOpen: (Int) -> Unit, onDoubleTap: () -> Unit) {
    val first = post.photo ?: return
    val pager = rememberPagerState(pageCount = { post.photoCount })
    val open by rememberUpdatedState(onOpen)
    val like by rememberUpdatedState(onDoubleTap)
    val shape = (first.width.toFloat() / first.height).coerceIn(0.8f, 1.91f)

    Column(Modifier.padding(top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(pager, Modifier.fillMaxWidth().aspectRatio(shape).clip(RoundedCornerShape(14.dp))) { page ->
            val bmp by produceState(if (page == 0) first else null, post.id, page) {
                if (page > 0) value = loadExtraPhoto(post.id, page)
            }
            Box(
                Modifier.fillMaxSize().background(Segment).pointerInput(post.id, page) {
                    detectTapGestures(onTap = { open(page) }, onDoubleTap = { like() })
                },
                contentAlignment = Alignment.Center
            ) {
                val ready = bmp
                if (ready == null) Text("Loading photo...", color = Grey, fontSize = 13.sp)
                else Image(ready.asImageBitmap(), "Photo ${page + 1}", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        if (post.photoCount > 1) Dots(post.photoCount, pager.currentPage, Modifier.padding(top = 8.dp))
    }
}

/** A photo you can pinch to zoom and drag. Double-tap zooms in and out. */
@Composable
private fun ZoomPhoto(bmp: Bitmap, onZoom: (Boolean) -> Unit) {
    var scale by remember { mutableStateOf(1f) }
    var move by remember { mutableStateOf(Offset.Zero) }
    val zoomed by rememberUpdatedState(onZoom)

    fun apply(next: Float, by: Offset, width: Float, height: Float) {
        scale = next.coerceIn(1f, 4f)
        val x = width * (scale - 1f) / 2f
        val y = height * (scale - 1f) / 2f
        move = if (scale == 1f) Offset.Zero else Offset((move.x + by.x).coerceIn(-x, x), (move.y + by.y).coerceIn(-y, y))
        zoomed(scale > 1f)
    }

    Image(
        bmp.asImageBitmap(), "Photo", contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize()
            .pointerInput(bmp) {
                detectTapGestures(onDoubleTap = { apply(if (scale > 1f) 1f else 2.5f, Offset.Zero, size.width.toFloat(), size.height.toFloat()) })
            }
            .pointerInput(bmp) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        // One finger on an unzoomed photo is left alone, so swiping changes photo.
                        if (scale > 1f || event.changes.size > 1) {
                            apply(scale * event.calculateZoom(), event.calculatePan(), size.width.toFloat(), size.height.toFloat())
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = move.x; translationY = move.y }
    )
}

@Composable
private fun PhotoViewer(postId: String, first: Bitmap, count: Int, start: Int, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initialPage = start, pageCount = { count })
        var zoomed by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().background(Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed) { page ->
                val bmp by produceState(if (page == 0) first else null, postId, page) {
                    if (page > 0) value = loadExtraPhoto(postId, page)
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val ready = bmp
                    if (ready == null) Text("Loading photo...", color = Grey, fontSize = 13.sp)
                    else ZoomPhoto(ready) { zoomed = it }
                }
            }
            Box(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(16.dp)) { LinkButton("Close", Yellow, onClose) }
            if (count > 1) Dots(count, pager.currentPage, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp))
        }
    }
}

/** Every photo on a post, for the admin screen to check a report. */
@Composable
internal fun PostPhotosDialog(postId: String, onClose: () -> Unit) {
    var found by remember { mutableStateOf<Pair<Bitmap, Int>?>(null) }
    LaunchedEffect(postId) {
        val doc = runCatching { withTimeout(20_000) { postRef(postId).get().await() } }.getOrNull()
        val first = decodePhoto(doc?.getString("photo").orEmpty())
        if (first == null) onClose()
        else found = first to (doc?.getLong("count") ?: 1L).toInt().coerceIn(1, MAX_PHOTOS)
    }
    found?.let { (first, count) -> PhotoViewer(postId, first, count, 0, onClose) }
}

/** The top of a profile page: photo, name, bio and counts. */
@Composable
private fun ProfileHeader(uid: String, isMe: Boolean, followed: Boolean, postCount: Int?, onFollow: () -> Unit) {
    var name by remember(uid) { mutableStateOf("") }
    var username by remember(uid) { mutableStateOf("") }
    var bio by remember(uid) { mutableStateOf("") }
    var avatar by remember(uid) { mutableStateOf("") }
    var followers by remember(uid) { mutableStateOf<Long?>(null) }
    var followingCount by remember(uid) { mutableStateOf<Long?>(null) }

    LaunchedEffect(uid) {
        runCatching {
            val doc = withTimeout(20_000) { db().collection("users").document(uid).get().await() }
            name = doc.getString("name").orEmpty()
            username = doc.getString("username").orEmpty()
            bio = doc.getString("bio").orEmpty()
            avatar = doc.getString("avatarB64").orEmpty()
        }
    }
    // Counted again when you follow or unfollow.
    LaunchedEffect(uid, followed) {
        val follows = db().collection("follows")
        runCatching { followers = withTimeout(20_000) { follows.whereEqualTo("followed", uid).count().get(AggregateSource.SERVER).await() }.count }
        runCatching { followingCount = withTimeout(20_000) { follows.whereEqualTo("follower", uid).count().get(AggregateSource.SERVER).await() }.count }
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AvatarBadge(name.ifBlank { username }, avatar, 92, zoomable = true, uid = uid)
        Text(name.ifBlank { username }, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
        if (username.isNotEmpty()) Text("@$username", color = Grey, fontSize = 14.sp)
        if (bio.isNotBlank()) Text(bio, color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp, start = 20.dp, end = 20.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("Posts" to postCount?.toString(), "Followers" to followers?.toString(), "Following" to followingCount?.toString()).forEach { (label, value) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(value ?: "...", color = Yellow, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(label, color = Grey, fontSize = 12.sp)
                }
            }
        }
        if (!isMe) PrimaryButton(if (followed) "Unfollow" else "Follow", true) { onFollow() }
    }
}

@Composable
private fun Segmented(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Segment).padding(3.dp)) {
        labels.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(if (on) Yellow else Color.Transparent)
                    .tap { onSelect(i) }.padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) { Text(label, color = if (on) Black else Grey, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
fun SocialScreen(me: Me, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(1) }
    var posts by remember { mutableStateOf(listOf<Post>()) }
    var following by remember { mutableStateOf(setOf<String>()) }
    var blocked by remember { mutableStateOf(setOf<String>()) }
    var limit by remember { mutableStateOf(PAGE) }
    var refresh by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf("") }
    var composing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var photos by remember { mutableStateOf(listOf<ByteArray>()) }
    var viewing by remember { mutableStateOf<Pair<Post, Int>?>(null) }
    var posting by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf("") }
    var commentsFor by remember { mutableStateOf<Post?>(null) }
    var sharing by remember { mutableStateOf<Post?>(null) }
    var activity by remember { mutableStateOf(listOf<Activity>()) }
    var activityOpen by remember { mutableStateOf(false) }
    var profileUid by remember { mutableStateOf<String?>(null) }
    val feedState = rememberLazyListState()
    val profileState = remember(profileUid) { LazyListState() }
    val seenPrefs = remember { context.getSharedPreferences("ambra_social_${me.uid}", Context.MODE_PRIVATE) }
    var seenAt by remember { mutableStateOf(seenPrefs.getLong("activitySeen", 0L)) }

    // Updates by itself while Social is open.
    DisposableEffect(me.uid) {
        val sub = activityOf(me.uid).orderBy("at", Query.Direction.DESCENDING).limit(30)
            .addSnapshotListener { snap, _ ->
                if (snap != null) activity = snap.documents.map { d ->
                    Activity(d.id, d.getString("from").orEmpty(), d.getString("username").orEmpty(), d.getString("type").orEmpty(), d.getTimestamp("at")?.toDate()?.time ?: System.currentTimeMillis())
                }
            }
        onDispose { sub.remove() }
    }

    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) scope.launch {
            val room = MAX_PHOTOS - photos.size
            val added = uris.take(room).mapNotNull { uri ->
                runCatching {
                    val raw = readBytes(context, uri)
                    withContext(Dispatchers.Default) { raw?.let { shrinkPostPhoto(it) } }
                }.getOrNull()
            }
            photos = (photos + added).take(MAX_PHOTOS)
            note = when {
                uris.size > room -> "A post can have up to $MAX_PHOTOS photos."
                added.size < uris.size -> "Some photos could not be used."
                else -> ""
            }
        }
    }

    LaunchedEffect(refresh) {
        try {
            following = withTimeout(20_000) { db().collection("follows").whereEqualTo("follower", me.uid).get().await() }
                .documents.mapNotNull { it.getString("followed") }.toSet()
            blocked = withTimeout(20_000) { db().collection("users").document(me.uid).collection("blocked").get().await() }
                .documents.map { it.id }.toSet()
        } catch (e: Exception) {
            note = "Could not load your follows. ${e.localizedMessage}"
        }
    }

    // The feed listens for changes, so likes and new posts show without refreshing.
    var docs by remember { mutableStateOf<List<DocumentSnapshot>?>(null) }
    val decoded = remember { ConcurrentHashMap<String, Bitmap>() }
    DisposableEffect(refresh, limit, profileUid) {
        val all = db().collection("posts")
        val owner = profileUid
        // A profile shows all of that person's posts. They are put in order on the phone.
        val wanted = if (owner != null) all.whereEqualTo("owner", owner)
        else all.orderBy("at", Query.Direction.DESCENDING).limit(limit.toLong())
        val sub = wanted.addSnapshotListener { snap, e ->
            if (snap != null) docs = snap.documents
            else if (e != null) { note = "Could not load posts. ${e.localizedMessage}"; loading = false }
        }
        onDispose { sub.remove() }
    }
    LaunchedEffect(docs) {
        val latest = docs ?: return@LaunchedEffect
        posts = withContext(Dispatchers.Default) { toPosts(latest, decoded).sortedByDescending { it.at } }
        loading = false
    }

    fun showProfile(uid: String?) {
        activityOpen = false
        commentsFor = null
        menuFor = ""
        if (uid == profileUid) return
        composing = false
        docs = null
        posts = emptyList()
        loading = true
        profileUid = uid
    }
    BackHandler(enabled = profileUid != null) { showProfile(null) }

    fun send() {
        val text = draft.trim()
        if (posting || (text.isEmpty() && photos.isEmpty())) return
        posting = true
        scope.launch {
            try {
                publish(me, text, photos)
                draft = ""; photos = emptyList(); composing = false
            } catch (e: Exception) {
                note = "Could not post. ${e.localizedMessage}"
            }
            posting = false
        }
    }

    fun toggleFollow(owner: String) {
        scope.launch {
            try {
                if (owner in following) {
                    withTimeout(20_000) { followRef(me.uid, owner).delete().await() }
                    following = following - owner
                } else {
                    withTimeout(20_000) {
                        followRef(me.uid, owner).set(mapOf("follower" to me.uid, "followed" to owner, "at" to FieldValue.serverTimestamp())).await()
                    }
                    following = following + owner
                    tell(me, owner, "follow", "follow_${me.uid}")
                }
            } catch (e: Exception) {
                note = "Could not update follow. ${e.localizedMessage}"
            }
        }
    }

    fun delete(post: Post) {
        menuFor = ""
        scope.launch {
            try {
                withTimeout(20_000) { deletePost(post.id) }
                posts = posts.filterNot { it.id == post.id }
            } catch (e: Exception) {
                note = "Could not delete. ${e.localizedMessage}"
            }
        }
    }

    fun toggleLike(post: Post) {
        val liked = me.uid in post.likedBy
        scope.launch {
            try {
                // The feed listener shows the change at once, and undoes it if it is refused.
                val change = if (liked) FieldValue.arrayRemove(me.uid) else FieldValue.arrayUnion(me.uid)
                withTimeout(20_000) { postRef(post.id).update("likedBy", change).await() }
                if (!liked) tell(me, post.owner, "like", "like_${post.id}_${me.uid}")
            } catch (e: Exception) {
                note = "Could not like. ${e.localizedMessage}"
            }
        }
    }

    fun report(post: Post, reason: String) {
        menuFor = ""
        scope.launch {
            try {
                // Same fields as a chat report. "post:" tells the admin screen which post it is.
                withTimeout(20_000) {
                    db().collection("reports").add(
                        mapOf(
                            "reporter" to me.uid, "reported" to post.owner, "reportedUsername" to post.username,
                            "chatId" to "post:${post.id}", "reason" to "Post: $reason",
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                note = "Thanks. Your report was sent."
            } catch (e: Exception) {
                note = "Could not report. ${e.localizedMessage}"
            }
        }
    }

    fun block(owner: String) {
        menuFor = ""
        scope.launch {
            try {
                withTimeout(20_000) {
                    db().collection("users").document(me.uid).collection("blocked").document(owner)
                        .set(mapOf("at" to FieldValue.serverTimestamp())).await()
                }
                blocked = blocked + owner
                note = "Blocked. You can unblock them in Account & Profile."
                runCatching { followRef(me.uid, owner).delete().await() }
                following = following - owner
            } catch (e: Exception) {
                note = "Could not block. ${e.localizedMessage}"
            }
        }
    }

    val shown = posts.filter {
        it.owner !in blocked &&
            if (profileUid != null) it.owner == profileUid else tab == 1 || it.owner == me.uid || it.owner in following
    }

    val news = activity.filter { it.from !in blocked }
    val unseen = news.count { it.at > seenAt }

    fun openActivity() {
        activityOpen = true
        seenAt = news.maxOfOrNull { it.at } ?: seenAt
        seenPrefs.edit().putLong("activitySeen", seenAt).apply()
    }

    viewing?.let { (post, page) ->
        post.photo?.let { first -> PhotoViewer(post.id, first, post.photoCount, page) { viewing = null } }
    }
    commentsFor?.let { post ->
        CommentsSheet(me, post, blocked, onProfile = { showProfile(it) }) { commentsFor = null }
    }
    sharing?.let { post ->
        ShareSheet(me, post, blocked, onDone = { note = it; sharing = null }) { sharing = null }
    }
    if (activityOpen) SheetCard("Activity", { activityOpen = false }) {
        if (news.isEmpty()) Text("Likes, comments and new followers show here.", color = Grey, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(news, key = { it.id }) { a ->
                Column(Modifier.fillMaxWidth().tap { showProfile(a.from) }) {
                    Text(activityLine(a), color = Color.White, fontSize = 15.sp)
                    Text(postTime(a.at), color = Grey, fontSize = 12.sp)
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Black).padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LinkButton("Back", onClick = { if (profileUid != null) showProfile(null) else onBack() })
            Spacer(Modifier.weight(1f))
            LinkButton("Refresh", Grey) { refresh++ }
            if (profileUid == null) {
                Spacer(Modifier.width(18.dp))
                LinkButton("My profile", Grey) { showProfile(me.uid) }
                Spacer(Modifier.width(18.dp))
                LinkButton(if (composing) "Cancel" else "New post") { composing = !composing }
            }
        }
        if (profileUid == null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Title("Social") }
                LinkButton(if (unseen > 0) "Activity ($unseen)" else "Activity", if (unseen > 0) Yellow else Grey) { openActivity() }
            }
            Spacer(Modifier.height(10.dp))
            Segmented(listOf("Following", "Discover"), tab) { tab = it; menuFor = "" }
        }
        Spacer(Modifier.height(10.dp))
        if (note.isNotEmpty()) Text(note, color = Yellow, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))

        LazyColumn(
            Modifier.weight(1f), state = if (profileUid == null) feedState else profileState,
            verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            profileUid?.let { uid ->
                item(key = "profile") {
                    if (uid in blocked) Text("You blocked this person. You can unblock them in Account & Profile.", color = Grey, fontSize = 14.sp)
                    else ProfileHeader(uid, uid == me.uid, uid in following, if (loading) null else shown.size) { toggleFollow(uid) }
                }
            }
            if (composing) item(key = "composer") {
                Column {
                    BasicTextField(
                        value = draft, onValueChange = { if (it.length <= MAX_TEXT) draft = it },
                        textStyle = TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = SolidColor(Yellow),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp).clip(RoundedCornerShape(14.dp)).background(Card).padding(14.dp),
                        decorationBox = { input -> if (draft.isEmpty()) Text("What's new?", color = Grey, fontSize = 16.sp); input() }
                    )
                    if (photos.isNotEmpty()) Row(
                        Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        photos.forEachIndexed { i, bytes ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                val preview = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                                Image(preview.asImageBitmap(), "Photo ${i + 1}", contentScale = ContentScale.Crop, modifier = Modifier.size(110.dp).clip(RoundedCornerShape(14.dp)))
                                LinkButton("Remove", Red) { photos = photos.filterIndexed { n, _ -> n != i } }
                            }
                        }
                    }
                    if (photos.size < MAX_PHOTOS) LinkButton(if (photos.isEmpty()) "Add photos" else "Add more (${photos.size}/$MAX_PHOTOS)") {
                        AppLock.expectReturn(); pickPhotos.launch("image/*")
                    }
                    Text("Public: everyone on Ambra can see this. Posts are not end-to-end encrypted.", color = Grey, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(if (posting) "Posting..." else "Post", !posting && (draft.isNotBlank() || photos.isNotEmpty())) { send() }
                }
            }
            if (shown.isEmpty()) item(key = "empty") {
                Text(
                    if (loading) "Loading..." else if (profileUid != null) "No posts yet." else if (tab == 0) "Follow people in Discover to see their posts here." else "No posts yet.",
                    color = Grey, fontSize = 14.sp, modifier = Modifier.padding(vertical = 30.dp)
                )
            }
            items(shown, key = { it.id }) { post ->
                val mine = post.owner == me.uid
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Card)
                        .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(18.dp)).padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.tap { showProfile(post.owner) }.size(36.dp).clip(CircleShape).background(Yellow), contentAlignment = Alignment.Center) {
                            Text(post.name.ifBlank { post.username }.take(1).uppercase(), color = Black, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f).tap { showProfile(post.owner) }) {
                            Text(post.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text("@${post.username} • ${postTime(post.at)}", color = Grey, fontSize = 12.sp, maxLines = 1)
                        }
                        if (!mine) LinkButton(if (post.owner in following) "Following" else "Follow", if (post.owner in following) Grey else Yellow) { toggleFollow(post.owner) }
                        Spacer(Modifier.width(12.dp))
                        LinkButton("•••", Grey) { menuFor = if (menuFor == post.id) "" else post.id }
                    }
                    if (menuFor == post.id) {
                        if (mine) {
                            LinkButton("Delete post", Red) { delete(post) }
                        } else {
                            Text("Report this post", color = Grey, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                listOf("Spam", "Abuse", "Nudity", "Other").forEach { reason -> LinkButton(reason) { report(post, reason) } }
                            }
                            LinkButton("Block @${post.username}", Red) { block(post.owner) }
                        }
                    }
                    if (post.text.isNotEmpty()) Text(post.text, color = Color.White, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
                    PostPhotos(post, onOpen = { viewing = post to it }) { if (me.uid !in post.likedBy) toggleLike(post) }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        val liked = me.uid in post.likedBy
                        LinkButton((if (liked) "\u2665 " else "\u2661 ") + post.likedBy.size, if (liked) Yellow else Grey) { toggleLike(post) }
                        LinkButton("Comments ${commentCount(post.id, blocked)}", Grey) { commentsFor = post }
                        LinkButton("Share to chat", Grey) { sharing = post }
                    }
                }
            }
            if (profileUid == null && posts.size >= limit) item(key = "more") { LinkButton("Load more") { limit += PAGE } }
        }
    }
}
