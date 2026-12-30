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
    val at: Long
)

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
    posts.documents.forEach { it.reference.delete().await() }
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
                d.getTimestamp("at")?.toDate()?.time ?: 0L
            )
        }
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
                withTimeout(20_000) { db().collection("posts").document(post.id).delete().await() }
                posts = posts.filterNot { it.id == post.id }
            } catch (e: Exception) {
                note = "Could not delete. ${e.localizedMessage}"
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

    Column(Modifier.fillMaxSize().background(Black).padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LinkButton("Back", onClick = onBack)
            Spacer(Modifier.weight(1f))
            LinkButton("Refresh", Grey) { refresh++ }
            Spacer(Modifier.width(18.dp))
            LinkButton(if (composing) "Cancel" else "New post") { composing = !composing }
        }
        Title("Social")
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
                }
            }
            if (posts.size >= limit) item(key = "more") { LinkButton("Load more") { limit += PAGE } }
        }
    }
}
