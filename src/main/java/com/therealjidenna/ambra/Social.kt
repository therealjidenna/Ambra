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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.google.firebase.firestore.AggregateSource
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * The Social tab. Posts here are PUBLIC to everyone signed in to Ambra
 * and are not end-to-end encrypted, unlike chats.
 */

private const val PAGE = 20
private const val MAX_TEXT = 1000
private const val MAX_PHOTO_BYTES = 150_000

private data class Post(
    val id: String,
    val owner: String,
    val username: String,
    val name: String,
    val text: String,
    val photo: Bitmap?,
    val at: Long,
    val likedBy: List<String> = emptyList(),
    val comments: Long = 0L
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

private suspend fun countComments(postId: String): Long = runCatching {
    withTimeout(10_000) { postRef(postId).collection("comments").count().get(AggregateSource.SERVER).await() }.count
}.getOrDefault(0L)

private suspend fun deletePost(postId: String) {
    runCatching {
        postRef(postId).collection("comments").get().await().documents.forEach { it.reference.delete().await() }
    }
    postRef(postId).delete().await()
}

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

private suspend fun loadPosts(limit: Int): List<Post> {
    val snap = withTimeout(20_000) {
        db().collection("posts").orderBy("at", Query.Direction.DESCENDING).limit(limit.toLong()).get().await()
    }
    return withContext(Dispatchers.Default) {
        snap.documents.map { d ->
            val photo = d.getString("photo").orEmpty()
            Post(
                d.id,
                d.getString("owner").orEmpty(),
                d.getString("username").orEmpty(),
                d.getString("name").orEmpty(),
                d.getString("text").orEmpty(),
                if (photo.isEmpty()) null else runCatching {
                    val bytes = Base64.decode(photo, Base64.NO_WRAP)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull(),
                d.getTimestamp("at")?.toDate()?.time ?: 0L,
                (d.get("likedBy") as? List<*>).orEmpty().map { it.toString() }
            )
        }
    }.let { list ->
        // Comment counts are fetched together, so the feed does not wait for them one by one.
        coroutineScope { list.map { async { it.copy(comments = countComments(it.id)) } }.awaitAll() }
    }
}

private suspend fun publish(me: Me, text: String, photo: ByteArray?) {
    withTimeout(20_000) {
        db().collection("posts").add(
            mapOf(
                "owner" to me.uid,
                "username" to me.username,
                "name" to me.name,
                "text" to text,
                "photo" to (photo?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: ""),
                "at" to FieldValue.serverTimestamp()
            )
        ).await()
    }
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
private fun CommentsSheet(me: Me, post: Post, blocked: Set<String>, onCount: (Long) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var comments by remember { mutableStateOf(listOf<Comment>()) }
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("Loading...") }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var menuFor by remember { mutableStateOf("") }
    val list = postRef(post.id).collection("comments")

    LaunchedEffect(refresh) {
        try {
            val snap = withTimeout(20_000) { list.orderBy("at").limitToLast(100).get().await() }
            comments = snap.documents.map { d ->
                Comment(d.id, d.getString("owner").orEmpty(), d.getString("username").orEmpty(), d.getString("text").orEmpty(), d.getTimestamp("at")?.toDate()?.time ?: 0L)
            }
            note = if (comments.isEmpty()) "No comments yet." else ""
            onCount(countComments(post.id))
        } catch (e: Exception) {
            note = "Could not load comments. ${e.localizedMessage}"
        }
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
                draft = ""; refresh++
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
            try { withTimeout(20_000) { list.document(id).delete().await() }; refresh++ }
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
                    Text("@${c.username} • ${postTime(c.at)}", color = Yellow, fontSize = 12.sp)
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
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    var posting by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf("") }
    var commentsFor by remember { mutableStateOf<Post?>(null) }
    var sharing by remember { mutableStateOf<Post?>(null) }
    var activity by remember { mutableStateOf(listOf<Activity>()) }
    var activityOpen by remember { mutableStateOf(false) }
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

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val small = runCatching {
                val raw = readBytes(context, uri)
                withContext(Dispatchers.Default) { raw?.let { shrinkPostPhoto(it) } }
            }.getOrNull()
            if (small == null) note = "Could not use that photo." else photo = small
        }
    }

    LaunchedEffect(refresh, limit) {
        loading = true
        try {
            following = withTimeout(20_000) { db().collection("follows").whereEqualTo("follower", me.uid).get().await() }
                .documents.mapNotNull { it.getString("followed") }.toSet()
            blocked = withTimeout(20_000) { db().collection("users").document(me.uid).collection("blocked").get().await() }
                .documents.map { it.id }.toSet()
            posts = loadPosts(limit)
            note = ""
        } catch (e: Exception) {
            note = "Could not load posts. ${e.localizedMessage}"
        }
        loading = false
    }

    fun send() {
        val text = draft.trim()
        if (posting || (text.isEmpty() && photo == null)) return
        posting = true
        scope.launch {
            try {
                publish(me, text, photo)
                draft = ""; photo = null; composing = false; refresh++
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
        fun show(on: Boolean) {
            posts = posts.map {
                if (it.id != post.id) it
                else it.copy(likedBy = if (on) (it.likedBy + me.uid).distinct() else it.likedBy - me.uid)
            }
        }
        show(!liked) // Changes at once, and goes back if it fails.
        scope.launch {
            try {
                val change = if (liked) FieldValue.arrayRemove(me.uid) else FieldValue.arrayUnion(me.uid)
                withTimeout(20_000) { postRef(post.id).update("likedBy", change).await() }
                if (!liked) tell(me, post.owner, "like", "like_${post.id}_${me.uid}")
            } catch (e: Exception) {
                show(liked)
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

    val shown = posts.filter { it.owner !in blocked && (tab == 1 || it.owner == me.uid || it.owner in following) }

    val news = activity.filter { it.from !in blocked }
    val unseen = news.count { it.at > seenAt }

    fun openActivity() {
        activityOpen = true
        seenAt = news.maxOfOrNull { it.at } ?: seenAt
        seenPrefs.edit().putLong("activitySeen", seenAt).apply()
    }

    commentsFor?.let { post ->
        CommentsSheet(me, post, blocked, onCount = { n -> posts = posts.map { if (it.id == post.id) it.copy(comments = n) else it } }) { commentsFor = null }
    }
    sharing?.let { post ->
        ShareSheet(me, post, blocked, onDone = { note = it; sharing = null }) { sharing = null }
    }
    if (activityOpen) SheetCard("Activity", { activityOpen = false }) {
        if (news.isEmpty()) Text("Likes, comments and new followers show here.", color = Grey, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(news, key = { it.id }) { a ->
                Column {
                    Text(activityLine(a), color = Color.White, fontSize = 15.sp)
                    Text(postTime(a.at), color = Grey, fontSize = 12.sp)
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Black).padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LinkButton("Back", onClick = onBack)
            Spacer(Modifier.weight(1f))
            LinkButton("Refresh", Grey) { refresh++ }
            Spacer(Modifier.width(18.dp))
            LinkButton(if (composing) "Cancel" else "New post") { composing = !composing }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Title("Social") }
            LinkButton(if (unseen > 0) "Activity ($unseen)" else "Activity", if (unseen > 0) Yellow else Grey) { openActivity() }
        }
        Spacer(Modifier.height(10.dp))
        Segmented(listOf("Following", "Discover"), tab) { tab = it; menuFor = "" }
        Spacer(Modifier.height(10.dp))
        if (note.isNotEmpty()) Text(note, color = Yellow, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (composing) item(key = "composer") {
                Column {
                    BasicTextField(
                        value = draft, onValueChange = { if (it.length <= MAX_TEXT) draft = it },
                        textStyle = TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = SolidColor(Yellow),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp).clip(RoundedCornerShape(14.dp)).background(Card).padding(14.dp),
                        decorationBox = { input -> if (draft.isEmpty()) Text("What's new?", color = Grey, fontSize = 16.sp); input() }
                    )
                    photo?.let { bytes ->
                        val preview = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                        Image(preview.asImageBitmap(), "Photo", contentScale = ContentScale.Crop, modifier = Modifier.padding(top = 8.dp).fillMaxWidth().height(180.dp).clip(RoundedCornerShape(14.dp)))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        LinkButton(if (photo == null) "Add photo" else "Change photo") { AppLock.expectReturn(); pickPhoto.launch("image/*") }
                        if (photo != null) LinkButton("Remove", Red) { photo = null }
                    }
                    Text("Public: everyone on Ambra can see this. Posts are not end-to-end encrypted.", color = Grey, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton(if (posting) "Posting..." else "Post", !posting && (draft.isNotBlank() || photo != null)) { send() }
                }
            }
            if (shown.isEmpty()) item(key = "empty") {
                Text(
                    if (loading) "Loading..." else if (tab == 0) "Follow people in Discover to see their posts here." else "No posts yet.",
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
                        Box(Modifier.size(36.dp).clip(CircleShape).background(Yellow), contentAlignment = Alignment.Center) {
                            Text(post.name.ifBlank { post.username }.take(1).uppercase(), color = Black, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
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
                    post.photo?.let { bmp ->
                        Image(bmp.asImageBitmap(), "Photo", contentScale = ContentScale.FillWidth, modifier = Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)))
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        val liked = me.uid in post.likedBy
                        LinkButton((if (liked) "\u2665 " else "\u2661 ") + post.likedBy.size, if (liked) Yellow else Grey) { toggleLike(post) }
                        LinkButton("Comments ${post.comments}", Grey) { commentsFor = post }
                        LinkButton("Share to chat", Grey) { sharing = post }
                    }
                }
            }
            if (posts.size >= limit) item(key = "more") { LinkButton("Load more") { limit += PAGE } }
        }
    }
}
