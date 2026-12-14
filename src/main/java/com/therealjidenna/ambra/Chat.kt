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
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private class Message(
    val id: String,
    val from: String,
    val text: String,
    val photo: ByteArray?,
    val preview: ImageBitmap?
)

/* ---------- Photos ---------- */

private const val MAX_SIDE = 1280
private const val MAX_BYTES = 350_000

/** Shrinks a picked photo so it fits in the database. This also removes location data. */
private fun shrinkPhoto(context: Context, uri: Uri): ByteArray? = try {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }

    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    var bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }!!

    val orientation = resolver.openInputStream(uri)?.use {
        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
    val matrix = Matrix().apply {
        postScale(scale, scale)
        postRotate(degrees)
    }
    bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)

    var quality = 80
    var bytes: ByteArray
    while (true) {
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
        bytes = output.toByteArray()
        if (bytes.size <= MAX_BYTES) break
        if (quality > 40) {
            quality -= 15
        } else {
            bitmap = Bitmap.createScaledBitmap(bitmap, bitmap.width * 3 / 4, bitmap.height * 3 / 4, true)
        }
    }
    bytes
} catch (e: Exception) {
    null
} catch (e: OutOfMemoryError) {
    null
}

private fun picture(bytes: ByteArray, sample: Int): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

private fun open(doc: DocumentSnapshot, myUid: String): Message? {
    val wrapped = (doc.get("keys") as? Map<*, *>)?.get(myUid) as? String ?: return null
    val body = doc.getBlob("body")?.toBytes()
        ?: Base64.decode(doc.getString("text").orEmpty(), Base64.NO_WRAP)
    val data = Crypto.decrypt(myUid, doc.getString("iv").orEmpty(), body, wrapped)
    val from = doc.getString("from").orEmpty()
    return when {
        data == null -> Message(doc.id, from, "Can't read this message on this phone.", null, null)
        doc.getString("kind") == "photo" -> {
            val preview = picture(data, 2)
            Message(doc.id, from, if (preview == null) "Photo could not open." else "", data, preview)
        }
        else -> Message(doc.id, from, String(data, Charsets.UTF_8), null, null)
    }
}

/* ---------- One chat ---------- */

@Composable
fun ChatScreen(me: Me, start: Convo, onBack: () -> Unit) {
    var chat by remember { mutableStateOf(start) }
    val reference = remember { db().collection("chats").document(start.id) }
    val blockedList = remember { db().collection("users").document(me.uid).collection("blocked") }
    val cache = remember { mutableMapOf<String, Message>() }
    var documents by remember { mutableStateOf(listOf<DocumentSnapshot>()) }
    var messages by remember { mutableStateOf(listOf<Message>()) }
    var keys by remember { mutableStateOf<Map<String, String>?>(null) }
    var blocked by remember { mutableStateOf(setOf<String>()) }
    var draft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<ByteArray?>(null) }
    var showInfo by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val peer = if (chat.group) "" else chat.other(me.uid)
    val peerBlocked = !chat.group && peer in blocked

    DisposableEffect(Unit) {
        val messageListener = reference.collection("messages")
            .orderBy("at", Query.Direction.ASCENDING)
            .limitToLast(50)
            .addSnapshotListener { snapshot, problem ->
                if (problem != null) {
                    error = "Could not load messages."
                } else if (snapshot != null) {
                    documents = snapshot.documents
                }
            }
        val blockListener = blockedList.addSnapshotListener { snapshot, _ ->
            if (snapshot != null) blocked = snapshot.documents.map { it.id }.toSet()
        }
        // Groups change while open: people are added, removed or leave.
        val chatListener = if (start.group) {
            reference.addSnapshotListener { snapshot, problem ->
                if (problem != null) {
                    // You were removed from the group.
                    onBack()
                } else if (snapshot != null && snapshot.exists()) {
                    val latest = convoFrom(snapshot)
                    if (me.uid in latest.members) {
                        chat = latest
                    } else {
                        onBack()
                    }
                }
            }
        } else {
            null
        }
        onDispose {
            messageListener.remove()
            blockListener.remove()
            chatListener?.remove()
        }
    }

    // Fetch the public key of everyone who should be able to read the next message.
    LaunchedEffect(chat.members) {
        keys = null
        try {
            val found = mutableMapOf<String, String>()
            withTimeout(30_000) {
                for (uid in chat.members) {
                    if (uid == me.uid) continue
                    val username = chat.usernames[uid] ?: continue
                    val entry = db().collection("usernames").document(username).get().await()
                    val key = entry.getString("publicKey")
                    if (entry.getString("uid") == uid && key != null) found[uid] = key
                }
            }
            if (!chat.group && found.isEmpty()) {
                error = "This account no longer exists."
            } else {
                found[me.uid] = withContext(Dispatchers.Default) { Crypto.publicKey(me.uid) }
                keys = found
            }
        } catch (e: Exception) {
            error = "Could not connect. Go back and try again."
        }
    }

    LaunchedEffect(documents) {
        messages = withContext(Dispatchers.Default) {
            documents.mapNotNull { doc ->
                cache[doc.id] ?: open(doc, me.uid)?.also { cache[doc.id] = it }
            }
        }
    }

    fun send(kind: String, data: ByteArray, onFail: () -> Unit) {
        val publicKeys = keys ?: return
        error = ""
        try {
            val sealed = Crypto.encrypt(data, publicKeys)
            val message = mapOf(
                "from" to me.uid,
                "at" to FieldValue.serverTimestamp(),
                "kind" to kind,
                "iv" to sealed.iv,
                "body" to Blob.fromBytes(sealed.body),
                "keys" to sealed.keys
            )
            val batch = db().batch()
            if (chat.group) {
                batch.update(reference, "updatedAt", FieldValue.serverTimestamp())
            } else {
                batch.set(
                    reference,
                    mapOf(
                        "members" to chat.members,
                        "names" to chat.names,
                        "usernames" to chat.usernames,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.set(reference.collection("messages").document(), message)
            batch.commit().addOnFailureListener {
                error = if (chat.group) "Not sent." else "Not sent. You may have been blocked."
                onFail()
            }
        } catch (e: Exception) {
            error = "Could not encrypt the message."
            onFail()
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val bytes = withContext(Dispatchers.IO) { shrinkPhoto(context, uri) }
                if (bytes == null) error = "Could not read that photo."
                else send("photo", bytes) {}
                busy = false
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                LinkButton("Back", onClick = onBack)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(chat.title(me.uid), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (chat.group) "${chat.members.size} members"
                        else "@${chat.usernames[peer].orEmpty()}",
                        color = Grey,
                        fontSize = 13.sp
                    )
                }
                if (chat.group) {
                    LinkButton("Info") { showInfo = true }
                } else {
                    LinkButton(if (peerBlocked) "Unblock" else "Block", if (peerBlocked) Yellow else Red) {
                        if (peerBlocked) blockedList.document(peer).delete()
                        else blockedList.document(peer).set(mapOf("at" to FieldValue.serverTimestamp()))
                    }
                }
            }
            Line()

            val visible = if (chat.group) messages.filter { it.from !in blocked } else messages
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true) {
                items(visible.asReversed(), key = { it.id }) { message ->
                    val sender = if (chat.group && message.from != me.uid) {
                        chat.names[message.from] ?: "Former member"
                    } else {
                        null
                    }
                    Bubble(message, message.from == me.uid, sender) { viewing = message.photo }
                }
            }

            ErrorText(error)
            if (peerBlocked) {
                Text(
                    "You blocked this person.",
                    color = Grey,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(16.dp)
                )
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LinkButton(if (busy) "..." else "Photo", if (keys == null) Grey else Yellow) {
                        if (!busy && keys != null) {
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(24.dp))
                            .background(Card)
                    ) {
                        Field(draft, { if (it.length <= 2000) draft = it }, "Message", KeyboardType.Text)
                    }
                    Spacer(Modifier.width(10.dp))
                    LinkButton("Send", if (keys == null) Grey else Yellow) {
                        val text = draft.trim()
                        if (text.isNotEmpty() && keys != null) {
                            draft = ""
                            send("text", text.toByteArray(Charsets.UTF_8)) { draft = text }
                        }
                    }
                }
            }
        }

        if (showInfo) {
            BackHandler { showInfo = false }
            GroupInfo(me, chat, blocked, onClose = { showInfo = false }, onLeft = onBack)
        }

        val shown = viewing
        if (shown != null) {
            BackHandler { viewing = null }
            val full = remember(shown) { picture(shown, 1) }
            Box(
                Modifier.fillMaxSize().background(Black).tap { viewing = null },
                contentAlignment = Alignment.Center
            ) {
                if (full != null) {
                    Image(full, "Photo", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
            }
        }
    }
}

@Composable
private fun Bubble(message: Message, mine: Boolean, sender: String?, onPhoto: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start
    ) {
        if (sender != null) {
            Text(sender, color = Yellow, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp))
        }
        if (message.preview != null) {
            Image(
                message.preview,
                "Photo",
                Modifier
                    .widthIn(max = 240.dp)
                    .heightIn(max = 320.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .tap(onClick = onPhoto),
                contentScale = ContentScale.Fit
            )
        } else {
            Text(
                message.text,
                color = if (mine) Black else Color.White,
                fontSize = 17.sp,
                modifier = Modifier
                    .widthIn(max = 280.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (mine) Yellow else Segment)
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            )
        }
    }
}

/* ---------- Group info ---------- */

@Composable
private fun GroupInfo(
    me: Me,
    chat: Convo,
    blocked: Set<String>,
    onClose: () -> Unit,
    onLeft: () -> Unit
) {
    var username by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val admin = chat.admin == me.uid
    val reference = db().collection("chats").document(chat.id)
    val blockedList = db().collection("users").document(me.uid).collection("blocked")

    fun add() {
        error = ""
        busy = true
        scope.launch {
            try {
                val person = findPerson(username)
                if (person == null) {
                    error = "No one has that username."
                } else if (person.uid in chat.members) {
                    error = "Already in the group."
                } else if (chat.members.size >= MAX_GROUP) {
                    error = "A group can have up to $MAX_GROUP people."
                } else {
                    reference.update(
                        mapOf(
                            "members" to FieldValue.arrayUnion(person.uid),
                            "names.${person.uid}" to person.name,
                            "usernames.${person.uid}" to person.username
                        )
                    ).addOnFailureListener { error = "Could not add them." }
                    username = ""
                }
            } catch (e: Exception) {
                error = "Could not search. Check your connection."
            }
            busy = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Black)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        LinkButton("Back", onClick = onClose)
        Title(chat.groupName)
        Subtitle("${chat.members.size} members")
        Spacer(Modifier.height(16.dp))

        chat.members.forEach { uid ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                val tags = (if (uid == me.uid) "  (you)" else "") + (if (uid == chat.admin) "  • admin" else "")
                Text("${chat.names[uid].orEmpty()}$tags", color = Color.White, fontSize = 17.sp)
                Text("@${chat.usernames[uid].orEmpty()}", color = Grey, fontSize = 14.sp)
                if (uid != me.uid) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        LinkButton(if (uid in blocked) "Unblock" else "Block") {
                            if (uid in blocked) blockedList.document(uid).delete()
                            else blockedList.document(uid).set(mapOf("at" to FieldValue.serverTimestamp()))
                        }
                        if (admin) {
                            LinkButton("Remove", Red) {
                                reference.update("members", FieldValue.arrayRemove(uid))
                                    .addOnFailureListener { error = "Could not remove them." }
                            }
                        }
                    }
                }
            }
            Line()
        }

        if (admin) {
            Spacer(Modifier.height(16.dp))
            Group { Field(username, { username = it }, "Username to add") }
            LinkButton(if (busy) "Searching..." else "Add person") { if (!busy) add() }
        }
        ErrorText(error)
        Spacer(Modifier.height(16.dp))
        LinkButton(if (confirmLeave) "Tap again to leave" else "Leave group", Red) {
            if (confirmLeave) {
                leaveGroup(chat, me.uid).addOnFailureListener { error = "Could not leave." }
                onLeft()
            } else {
                confirmLeave = true
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
