package com.therealjidenna.ambra

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream

private const val MAX_PHOTO_BYTES = 700_000

private class Message(
    val id: String,
    val from: String,
    val text: String,
    val photoBytes: ByteArray?,
    val photo: Bitmap?
)

private fun picture(bytes: ByteArray, sample: Int): Bitmap? {
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private fun shrinkPhoto(bytes: ByteArray): ByteArray? {
    var sample = 1
    var width = 0
    var height = 0
    while (sample <= 16) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        width = bounds.outWidth
        height = bounds.outHeight
        if (width / sample <= 1280 && height / sample <= 1280) break
        sample *= 2
    }
    val raw = picture(bytes, sample) ?: return null
    val longest = maxOf(raw.width, raw.height)
    val scaled = if (longest > 1280) {
        val ratio = 1280f / longest
        Bitmap.createScaledBitmap(
            raw,
            (raw.width * ratio).toInt().coerceAtLeast(1),
            (raw.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    } else {
        raw
    }
    var quality = 85
    val out = ByteArrayOutputStream()
    while (quality >= 35) {
        out.reset()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (out.size() <= MAX_PHOTO_BYTES) break
        quality -= 10
    }
    if (scaled !== raw) raw.recycle()
    if (out.size() > MAX_PHOTO_BYTES) return null
    return out.toByteArray()
}

private suspend fun publicKeysFor(uids: List<String>): Map<String, String> = withTimeout(20_000) {
    val result = mutableMapOf<String, String>()
    for (uid in uids.distinct()) {
        val doc = db().collection("users").document(uid).get().await()
        val username = doc.getString("username").orEmpty()
        if (username.isNotEmpty()) {
            val keyDoc = db().collection("usernames").document(username).get().await()
            val key = keyDoc.getString("publicKey")
            if (!key.isNullOrBlank()) result[uid] = key
        }
    }
    result
}

private fun markRead(chatId: String, uid: String) {
    val nowMillis = System.currentTimeMillis()
    db().collection("chats").document(chatId)
        .set(mapOf("lastRead" to mapOf(uid to nowMillis)), SetOptions.merge())
}

private fun setTyping(chatId: String, uid: String, active: Boolean) {
    val value: Any = if (active) System.currentTimeMillis() else FieldValue.delete()
    db().collection("chats").document(chatId)
        .set(mapOf("typing" to mapOf(uid to value)), SetOptions.merge())
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(me: Me, start: Convo, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val storageMode = remember { LocalStore.mode(context, me.uid) }
    var chat by remember { mutableStateOf(start) }
    var documents by remember { mutableStateOf(listOf<DocumentSnapshot>()) }
    var localMessages by remember { mutableStateOf(listOf<Message>()) }
    var messages by remember { mutableStateOf(listOf<Message>()) }
    var draft by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    var memberOfChat by remember { mutableStateOf(start.members.contains(me.uid)) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var selectedMsg by remember { mutableStateOf<Message?>(null) }
    var lastTypingPing by remember { mutableStateOf(0L) }
    val cache = remember { mutableMapOf<String, Message>() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val otherUid = remember(chat) { if (chat.group) "" else chat.other(me.uid) }
    val otherName = remember(chat, otherUid) {
        if (otherUid.isEmpty()) "" else chat.names[otherUid] ?: "User"
    }
    val otherUsername = remember(chat, otherUid) {
        if (otherUid.isEmpty()) "" else chat.usernames[otherUid].orEmpty()
    }

    val typingLabel = remember(chat.typingMillis, me.uid, chat.group, chat.names, chat.usernames) {
        val now = System.currentTimeMillis()
        val activeTypers = chat.typingMillis
            .filter { (uid, ts) -> uid != me.uid && (now - ts) < 6_000L }
            .keys
        when {
            activeTypers.isEmpty() -> ""
            !chat.group -> "typing..."
            activeTypers.size == 1 -> {
                val u = activeTypers.first()
                val label = chat.names[u] ?: chat.usernames[u] ?: "Someone"
                "$label is typing..."
            }
            else -> "${activeTypers.size} people typing..."
        }
    }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null || sending || blocked || !memberOfChat) return@rememberLauncherForActivityResult
        sending = true
        status = ""
        scope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }
                val jpeg = withContext(Dispatchers.Default) { raw?.let { shrinkPhoto(it) } }
                if (jpeg == null) {
                    status = "Photo too large or unreadable."
                    sending = false
                    return@launch
                }
                val recipients = (chat.members + me.uid).distinct()
                val keys = publicKeysFor(recipients)
                val missing = recipients.filter { it !in keys }
                if (missing.isNotEmpty()) {
                    status = "One of the recipients hasn't set up encryption yet."
                    sending = false
                    return@launch
                }
                val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(jpeg, keys) }
                val previewPayload = "Photo".toByteArray(Charsets.UTF_8)
                val previewSealed = withContext(Dispatchers.Default) { Crypto.encrypt(previewPayload, keys) }
                val chatRef = db().collection("chats").document(chat.id)
                val msgRef = chatRef.collection("messages").document()
                val nowMillis = System.currentTimeMillis()
                val batch = db().batch()
                batch.set(
                    chatRef,
                    mapOf(
                        "isGroup" to chat.group,
                        "groupName" to chat.groupName,
                        "admin" to chat.admin,
                        "members" to recipients,
                        "names" to chat.names + mapOf(me.uid to me.name),
                        "usernames" to chat.usernames + mapOf(me.uid to me.username),
                        "updatedAt" to FieldValue.serverTimestamp(),
                        "lastSender" to me.uid,
                        "lastKind" to "photo",
                        "lastIv" to previewSealed.iv,
                        "lastBody" to Base64.encodeToString(previewSealed.body, Base64.NO_WRAP),
                        "lastKeys" to previewSealed.keys,
                        "lastRead" to mapOf(me.uid to nowMillis),
                        "typing" to mapOf(me.uid to FieldValue.delete())
                    ),
                    SetOptions.merge()
                )
                batch.set(
                    msgRef,
                    mapOf(
                        "from" to me.uid,
                        "kind" to "photo",
                        "iv" to sealed.iv,
                        "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
                        "keys" to sealed.keys,
                        "at" to FieldValue.serverTimestamp()
                    )
                )
                withTimeout(20_000) { batch.commit().await() }
                if (storageMode == StorageMode.PHONE) {
                    LocalStore.save(
                        context,
                        me.uid,
                        chat.id,
                        StoredMessage(msgRef.id, me.uid, nowMillis, "photo", jpeg)
                    )
                    val preview = withContext(Dispatchers.Default) { picture(jpeg, 2) }
                    val localMsg = Message(
                        msgRef.id,
                        me.uid,
                        if (preview == null) "Photo could not open." else "",
                        jpeg,
                        preview
                    )
                    localMessages = (localMessages + localMsg).distinctBy { it.id }
                }
            } catch (e: Exception) {
                status = "Could not send photo. ${e.localizedMessage}"
            }
            sending = false
        }
    }

    LaunchedEffect(Unit) {
        markRead(start.id, me.uid)
        localMessages = withContext(Dispatchers.IO) {
            LocalStore.load(context, me.uid, start.id).map { stored ->
                if (stored.kind == "photo") {
                    val preview = picture(stored.data, 2)
                    Message(
                        stored.id,
                        stored.from,
                        if (preview == null) "Photo could not open." else "",
                        stored.data,
                        preview
                    )
                } else {
                    Message(stored.id, stored.from, String(stored.data, Charsets.UTF_8), null, null)
                }
            }
        }
    }

    DisposableEffect(chat.id, me.uid) {
        val chatSub = db().collection("chats").document(chat.id)
            .addSnapshotListener { snap, _ ->
                if (snap != null && snap.exists()) {
                    val updated = convoFrom(snap)
                    chat = updated
                    memberOfChat = updated.members.contains(me.uid)
                }
            }
        val msgSub = db().collection("chats").document(chat.id)
            .collection("messages")
            .orderBy("at")
            .addSnapshotListener { snap, problem ->
                if (problem != null) {
                    status = "Could not load messages. Check your database rules."
                } else if (snap != null) {
                    documents = snap.documents
                }
            }
        val blockSub = if (otherUid.isNotEmpty()) {
            db().collection("users").document(me.uid).collection("blocked").document(otherUid)
                .addSnapshotListener { snap, _ -> blocked = snap?.exists() == true }
        } else {
            null
        }
        onDispose {
            chatSub.remove()
            msgSub.remove()
            blockSub?.remove()
            setTyping(chat.id, me.uid, false)
        }
    }

    LaunchedEffect(documents, storageMode) {
        val presentIds = documents.map { it.id }.toSet()
        val decoded = withContext(Dispatchers.Default) {
            documents.mapNotNull { doc ->
                val from = doc.getString("from").orEmpty()
                val kind = doc.getString("kind") ?: "text"
                val iv = doc.getString("iv").orEmpty()
                val bodyText = doc.getString("body").orEmpty()
                val keys = textMap(doc.get("keys"))
                val myKey = keys[me.uid]
                if (iv.isEmpty() || bodyText.isEmpty() || myKey.isNullOrEmpty()) {
                    cache.remove(doc.id)
                    return@mapNotNull null
                }
                cache[doc.id]?.let { return@mapNotNull it }
                val body = Base64.decode(bodyText, Base64.NO_WRAP)
                val plain = Crypto.decrypt(me.uid, iv, body, myKey)
                val atMillis = doc.getTimestamp("at")?.toDate()?.time ?: System.currentTimeMillis()
                val msg = if (plain == null) {
                    Message(doc.id, from, "Can't read this message on this phone.", null, null)
                } else if (kind == "photo") {
                    if (storageMode == StorageMode.PHONE) {
                        LocalStore.save(context, me.uid, chat.id, StoredMessage(doc.id, from, atMillis, "photo", plain))
                    }
                    val preview = picture(plain, 2)
                    Message(doc.id, from, if (preview == null) "Photo could not open." else "", plain, preview)
                } else {
                    if (storageMode == StorageMode.PHONE) {
                        LocalStore.save(context, me.uid, chat.id, StoredMessage(doc.id, from, atMillis, "text", plain))
                    }
                    Message(doc.id, from, String(plain, Charsets.UTF_8), null, null)
                }
                cache[doc.id] = msg

                if (storageMode == StorageMode.PHONE && plain != null) {
                    val remainingKeys = keys.keys - me.uid
                    if (remainingKeys.isEmpty()) {
                        runCatching { doc.reference.delete().await() }
                    } else {
                        runCatching { doc.reference.update("keys.${me.uid}", FieldValue.delete()).await() }
                    }
                }
                msg
            }
        }
        messages = if (storageMode == StorageMode.PHONE) {
            val byId = LinkedHashMap<String, Message>()
            for (m in localMessages) byId[m.id] = m
            for (m in decoded) byId[m.id] = m
            byId.values.toList()
        } else {
            val keptLocal = localMessages.filter { it.id !in presentIds }
            val byId = LinkedHashMap<String, Message>()
            for (m in keptLocal) byId[m.id] = m
            for (m in decoded) byId[m.id] = m
            byId.values.toList()
        }
        if (decoded.isNotEmpty()) {
            markRead(chat.id, me.uid)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    fun send() {
        val text = draft.trim()
        if (text.isEmpty() || sending || blocked || !memberOfChat) return
        sending = true
        status = ""
        scope.launch {
            try {
                val recipients = (chat.members + me.uid).distinct()
                val keys = publicKeysFor(recipients)
                val missing = recipients.filter { it !in keys }
                if (missing.isNotEmpty()) {
                    status = "One of the recipients hasn't set up encryption yet."
                    sending = false
                    return@launch
                }
                val plainBytes = text.toByteArray(Charsets.UTF_8)
                val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(plainBytes, keys) }
                val previewSealed = withContext(Dispatchers.Default) { Crypto.encrypt(plainBytes, keys) }
                val chatRef = db().collection("chats").document(chat.id)
                val msgRef = chatRef.collection("messages").document()
                val nowMillis = System.currentTimeMillis()
                val batch = db().batch()
                batch.set(
                    chatRef,
                    mapOf(
                        "isGroup" to chat.group,
                        "groupName" to chat.groupName,
                        "admin" to chat.admin,
                        "members" to recipients,
                        "names" to chat.names + mapOf(me.uid to me.name),
                        "usernames" to chat.usernames + mapOf(me.uid to me.username),
                        "updatedAt" to FieldValue.serverTimestamp(),
                        "lastSender" to me.uid,
                        "lastKind" to "text",
                        "lastIv" to previewSealed.iv,
                        "lastBody" to Base64.encodeToString(previewSealed.body, Base64.NO_WRAP),
                        "lastKeys" to previewSealed.keys,
                        "lastRead" to mapOf(me.uid to nowMillis),
                        "typing" to mapOf(me.uid to FieldValue.delete())
                    ),
                    SetOptions.merge()
                )
                batch.set(
                    msgRef,
                    mapOf(
                        "from" to me.uid,
                        "kind" to "text",
                        "iv" to sealed.iv,
                        "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
                        "keys" to sealed.keys,
                        "at" to FieldValue.serverTimestamp()
                    )
                )
                withTimeout(20_000) { batch.commit().await() }
                if (storageMode == StorageMode.PHONE) {
                    LocalStore.save(
                        context,
                        me.uid,
                        chat.id,
                        StoredMessage(msgRef.id, me.uid, nowMillis, "text", plainBytes)
                    )
                    localMessages = (localMessages + Message(msgRef.id, me.uid, text, null, null))
                        .distinctBy { it.id }
                }
                draft = ""
                lastTypingPing = 0L
            } catch (e: Exception) {
                status = "Could not send. ${e.localizedMessage}"
            }
            sending = false
        }
    }

    fun deleteForMe(msg: Message) {
        selectedMsg = null
        localMessages = localMessages.filterNot { it.id == msg.id }
        messages = messages.filterNot { it.id == msg.id }
        cache.remove(msg.id)
        scope.launch {
            runCatching {
                db().collection("chats").document(chat.id)
                    .collection("messages").document(msg.id)
                    .update("keys.${me.uid}", FieldValue.delete()).await()
            }
        }
    }

    fun unsendForEveryone(msg: Message) {
        if (msg.from != me.uid) return
        selectedMsg = null
        localMessages = localMessages.filterNot { it.id == msg.id }
        messages = messages.filterNot { it.id == msg.id }
        cache.remove(msg.id)
        scope.launch {
            try {
                db().collection("chats").document(chat.id)
                    .collection("messages").document(msg.id)
                    .delete().await()
            } catch (e: Exception) {
                status = "Could not unsend message."
            }
        }
    }

    fun toggleBlock() {
        if (otherUid.isEmpty()) return
        scope.launch {
            try {
                val ref = db().collection("users").document(me.uid).collection("blocked").document(otherUid)
                if (blocked) ref.delete().await()
                else ref.set(mapOf("at" to FieldValue.serverTimestamp())).await()
                confirmBlock = false
                menuOpen = false
            } catch (e: Exception) {
                status = "Could not update block list."
            }
        }
    }

    fun leave() {
        scope.launch {
            try {
                leaveGroup(chat, me.uid).await()
                confirmLeave = false
                menuOpen = false
                onBack()
            } catch (e: Exception) {
                status = "Could not leave group."
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Card)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LinkButton("Back", onClick = onBack)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    chat.title(me.uid),
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (typingLabel.isNotEmpty()) typingLabel
                    else if (chat.group) "Group  •  ${chat.members.size} members"
                    else if (otherUsername.isNotEmpty()) "@$otherUsername" else "Direct chat",
                    color = if (typingLabel.isNotEmpty()) Yellow else Grey,
                    fontSize = 13.sp
                )
            }
            if (chat.group || otherUid.isNotEmpty()) {
                LinkButton("More") {
                    confirmLeave = false
                    confirmBlock = false
                    menuOpen = !menuOpen
                }
            }
        }

        if (menuOpen) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Card)
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                if (otherUid.isNotEmpty()) {
                    if (confirmBlock) {
                        Text(
                            if (blocked) "Unblock @$otherUsername?" else "Block @$otherUsername?",
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        Row {
                            LinkButton(if (blocked) "Unblock" else "Block", Red) { toggleBlock() }
                            Spacer(Modifier.width(20.dp))
                            LinkButton("Cancel") { confirmBlock = false }
                        }
                    } else {
                        LinkButton(if (blocked) "Unblock user" else "Block user", Red) {
                            confirmBlock = true
                        }
                    }
                }
                if (chat.group && memberOfChat) {
                    if (confirmLeave) {
                        Text("Leave ${chat.groupName}?", color = Color.White, fontSize = 15.sp)
                        Row {
                            LinkButton("Leave", Red) { leave() }
                            Spacer(Modifier.width(20.dp))
                            LinkButton("Cancel") { confirmLeave = false }
                        }
                    } else {
                        LinkButton("Leave group", Red) { confirmLeave = true }
                    }
                }
            }
        }

        val activeActionMsg = selectedMsg
        if (activeActionMsg != null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Segment)
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(
                    if (activeActionMsg.text.isNotEmpty()) "Message options" else "Photo options",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (activeActionMsg.text.isNotEmpty()) {
                        LinkButton("Copy", Yellow) {
                            clipboard.setText(AnnotatedString(activeActionMsg.text))
                            selectedMsg = null
                        }
                        Spacer(Modifier.width(20.dp))
                    }
                    LinkButton("Delete for me", Red) { deleteForMe(activeActionMsg) }
                    if (activeActionMsg.from == me.uid) {
                        Spacer(Modifier.width(20.dp))
                        LinkButton("Unsend", Red) { unsendForEveryone(activeActionMsg) }
                    }
                    Spacer(Modifier.width(20.dp))
                    LinkButton("Close", Grey) { selectedMsg = null }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                val mine = msg.from == me.uid
                val senderName = if (chat.group && !mine) {
                    chat.names[msg.from] ?: chat.usernames[msg.from] ?: "Member"
                } else {
                    ""
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = if (mine) Alignment.End else Alignment.Start
                ) {
                    if (senderName.isNotEmpty()) {
                        Text(
                            senderName,
                            color = Grey,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .widthIn(max = 280.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (mine) Yellow else Card)
                            .combinedClickable(
                                onClick = {},
                                onLongClick = { selectedMsg = msg }
                            )
                            .padding(if (msg.photo != null) 6.dp else 12.dp)
                    ) {
                        Column {
                            val bmp = msg.photo
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "Photo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 260.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                )
                            }
                            if (msg.text.isNotEmpty()) {
                                Text(
                                    msg.text,
                                    color = if (mine) Black else Color.White,
                                    fontSize = 16.sp,
                                    modifier = if (bmp != null) Modifier.padding(top = 6.dp, start = 6.dp, end = 6.dp) else Modifier
                                )
                            }
                        }
                    }
                }
            }
        }

        if (status.isNotEmpty()) {
            Text(
                status,
                color = Red,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        when {
            !memberOfChat -> Text(
                "You are no longer in this group.",
                color = Grey,
                fontSize = 14.sp,
                modifier = Modifier.padding(16.dp)
            )
            blocked -> Text(
                "You blocked this user.",
                color = Grey,
                fontSize = 14.sp,
                modifier = Modifier.padding(16.dp)
            )
            else -> Row(
                Modifier
                    .fillMaxWidth()
                    .background(Card)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LinkButton("+") { if (!sending) pickPhoto.launch("image/*") }
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = draft,
                    onValueChange = { next ->
                        draft = next
                        val now = System.currentTimeMillis()
                        if (next.isNotBlank() && now - lastTypingPing > 3_000L) {
                            lastTypingPing = now
                            setTyping(chat.id, me.uid, true)
                        } else if (next.isBlank() && lastTypingPing != 0L) {
                            lastTypingPing = 0L
                            setTyping(chat.id, me.uid, false)
                        }
                    },
                    textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                    cursorBrush = SolidColor(Yellow),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Segment)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    decorationBox = { input ->
                        if (draft.isEmpty()) Text("Message", color = Grey, fontSize = 16.sp)
                        input()
                    }
                )
                Spacer(Modifier.width(8.dp))
                LinkButton(if (sending) "..." else "Send") { if (!sending) send() }
            }
        }
    }
}
