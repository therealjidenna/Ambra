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
private val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "🔥")

private class Message(
    val id: String,
    val from: String,
    val text: String,
    val photoBytes: ByteArray?,
    val photo: Bitmap?,
    val edited: Boolean = false,
    val reactions: Map<String, String> = emptyMap(),
    val expiresAtMillis: Long = 0L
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

private fun disappearLabel(seconds: Long): String = when (seconds) {
    86_400L -> "24h"
    604_800L -> "7d"
    else -> "Off"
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
    var editingMsg by remember { mutableStateOf<Message?>(null) }
    var status by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    var memberOfChat by remember { mutableStateOf(start.members.contains(me.uid)) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var renamingGroup by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf(start.groupName) }
    var addingMember by remember { mutableStateOf(false) }
    var addMemberInput by remember { mutableStateOf("") }
    var selectedMsg by remember { mutableStateOf<Message?>(null) }
    var lastTypingPing by remember { mutableStateOf(0L) }
    val cache = remember { mutableMapOf<String, Pair<String, Message>>() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val isAdmin = chat.group && chat.admin == me.uid
    val otherUid = remember(chat) { if (chat.group) "" else chat.other(me.uid) }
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
                val expMillis = if (chat.disappearSeconds > 0L) nowMillis + chat.disappearSeconds * 1000L else 0L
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
                val msgPayload = mutableMapOf<String, Any>(
                    "from" to me.uid,
                    "kind" to "photo",
                    "iv" to sealed.iv,
                    "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
                    "keys" to sealed.keys,
                    "at" to FieldValue.serverTimestamp()
                )
                if (expMillis > 0L) msgPayload["expiresAtMillis"] = expMillis
                batch.set(msgRef, msgPayload)
                withTimeout(20_000) { batch.commit().await() }
                if (storageMode == StorageMode.PHONE) {
                    LocalStore.save(
                        context,
                        me.uid,
                        chat.id,
                        StoredMessage(msgRef.id, me.uid, nowMillis, "photo", jpeg, expMillis)
                    )
                    val preview = withContext(Dispatchers.Default) { picture(jpeg, 2) }
                    val localMsg = Message(
                        msgRef.id,
                        me.uid,
                        if (preview == null) "Photo could not open." else "",
                        jpeg,
                        preview,
                        expiresAtMillis = expMillis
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
                        preview,
                        expiresAtMillis = stored.expiresAtMillis
                    )
                } else {
                    Message(
                        stored.id,
                        stored.from,
                        String(stored.data, Charsets.UTF_8),
                        null,
                        null,
                        expiresAtMillis = stored.expiresAtMillis
                    )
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
        val now = System.currentTimeMillis()
        val presentIds = documents.map { it.id }.toSet()
        val decoded = withContext(Dispatchers.Default) {
            documents.mapNotNull { doc ->
                val expMillis = doc.getLong("expiresAtMillis") ?: 0L
                if (expMillis in 1..now) {
                    cache.remove(doc.id)
                    LocalStore.remove(context, me.uid, chat.id, doc.id)
                    runCatching { doc.reference.delete().await() }
                    return@mapNotNull null
                }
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
                val edited = doc.getBoolean("edited") == true
                val reactions = textMap(doc.get("reactions"))
                val fingerprint = "$iv|$edited|$reactions"
                val cached = cache[doc.id]
                if (cached != null && cached.first == fingerprint) {
                    return@mapNotNull cached.second
                }

                val body = Base64.decode(bodyText, Base64.NO_WRAP)
                val plain = Crypto.decrypt(me.uid, iv, body, myKey)
                val atMillis = doc.getTimestamp("at")?.toDate()?.time ?: now
                val msg = if (plain == null) {
                    Message(doc.id, from, "Can't read this message on this phone.", null, null, edited, reactions, expMillis)
                } else if (kind == "photo") {
                    if (storageMode == StorageMode.PHONE) {
                        LocalStore.save(context, me.uid, chat.id, StoredMessage(doc.id, from, atMillis, "photo", plain, expMillis))
                    }
                    val preview = picture(plain, 2)
                    Message(doc.id, from, if (preview == null) "Photo could not open." else "", plain, preview, edited, reactions, expMillis)
                } else {
                    if (storageMode == StorageMode.PHONE) {
                        LocalStore.save(context, me.uid, chat.id, StoredMessage(doc.id, from, atMillis, "text", plain, expMillis))
                    }
                    Message(doc.id, from, String(plain, Charsets.UTF_8), null, null, edited, reactions, expMillis)
                }
                cache[doc.id] = fingerprint to msg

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
        val activeLocal = localMessages.filter { it.expiresAtMillis == 0L || it.expiresAtMillis > now }
        messages = if (storageMode == StorageMode.PHONE) {
            val byId = LinkedHashMap<String, Message>()
            for (m in activeLocal) byId[m.id] = m
            for (m in decoded) byId[m.id] = m
            byId.values.toList()
        } else {
            val keptLocal = activeLocal.filter { it.id !in presentIds }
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
        val targetEdit = editingMsg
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
                val chatRef = db().collection("chats").document(chat.id)
                val nowMillis = System.currentTimeMillis()

                if (targetEdit != null) {
                    val msgRef = chatRef.collection("messages").document(targetEdit.id)
                    withTimeout(20_000) {
                        msgRef.update(
                            mapOf(
                                "iv" to sealed.iv,
                                "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
                                "keys" to sealed.keys,
                                "edited" to true
                            )
                        ).await()
                    }
                    if (storageMode == StorageMode.PHONE) {
                        LocalStore.save(
                            context,
                            me.uid,
                            chat.id,
                            StoredMessage(targetEdit.id, me.uid, nowMillis, "text", plainBytes, targetEdit.expiresAtMillis)
                        )
                        localMessages = localMessages.map {
                            if (it.id == targetEdit.id) Message(it.id, it.from, text, null, null, true, it.reactions, it.expiresAtMillis)
                            else it
                        }
                    }
                    editingMsg = null
                    draft = ""
                    lastTypingPing = 0L
                    setTyping(chat.id, me.uid, false)
                    sending = false
                    return@launch
                }

                val previewSealed = withContext(Dispatchers.Default) { Crypto.encrypt(plainBytes, keys) }
                val msgRef = chatRef.collection("messages").document()
                val expMillis = if (chat.disappearSeconds > 0L) nowMillis + chat.disappearSeconds * 1000L else 0L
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
                val msgPayload = mutableMapOf<String, Any>(
                    "from" to me.uid,
                    "kind" to "text",
                    "iv" to sealed.iv,
                    "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
                    "keys" to sealed.keys,
                    "at" to FieldValue.serverTimestamp()
                )
                if (expMillis > 0L) msgPayload["expiresAtMillis"] = expMillis
                batch.set(msgRef, msgPayload)
                withTimeout(20_000) { batch.commit().await() }
                if (storageMode == StorageMode.PHONE) {
                    LocalStore.save(
                        context,
                        me.uid,
                        chat.id,
                        StoredMessage(msgRef.id, me.uid, nowMillis, "text", plainBytes, expMillis)
                    )
                    localMessages = (localMessages + Message(msgRef.id, me.uid, text, null, null, expiresAtMillis = expMillis))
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

    fun toggleReaction(msg: Message, emoji: String) {
        selectedMsg = null
        val currentEmoji = msg.reactions[me.uid]
        val nextReactions = if (currentEmoji == emoji) msg.reactions - me.uid else msg.reactions + (me.uid to emoji)
        messages = messages.map {
            if (it.id == msg.id) Message(it.id, it.from, it.text, it.photoBytes, it.photo, it.edited, nextReactions, it.expiresAtMillis)
            else it
        }
        scope.launch {
            runCatching {
                val fieldValue: Any = if (currentEmoji == emoji) FieldValue.delete() else emoji
                db().collection("chats").document(chat.id)
                    .collection("messages").document(msg.id)
                    .update("reactions.${me.uid}", fieldValue).await()
            }
        }
    }

    fun deleteForMe(msg: Message) {
        selectedMsg = null
        LocalStore.remove(context, me.uid, chat.id, msg.id)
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
        LocalStore.remove(context, me.uid, chat.id, msg.id)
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

    fun cycleDisappear() {
        val next = when (chat.disappearSeconds) {
            0L -> 86_400L
            86_400L -> 604_800L
            else -> 0L
        }
        scope.launch {
            runCatching {
                db().collection("chats").document(chat.id)
                    .set(mapOf("disappearSeconds" to next), SetOptions.merge()).await()
            }
        }
    }

    fun saveGroupRename() {
        val clean = newGroupName.trim()
        if (!isAdmin || clean.isEmpty()) return
        scope.launch {
            try {
                db().collection("chats").document(chat.id)
                    .update("groupName", clean).await()
                renamingGroup = false
            } catch (e: Exception) {
                status = "Could not rename group."
            }
        }
    }

    fun addGroupMember() {
        if (!isAdmin) return
        scope.launch {
            try {
                val person = findPerson(addMemberInput)
                if (person == null) {
                    status = "No one has that username."
                } else if (chat.members.contains(person.uid)) {
                    status = "Already in the group."
                } else if (chat.members.size >= MAX_GROUP) {
                    status = "A group can have up to $MAX_GROUP people."
                } else {
                    db().collection("chats").document(chat.id).update(
                        mapOf(
                            "members" to FieldValue.arrayUnion(person.uid),
                            "names.${person.uid}" to person.name,
                            "usernames.${person.uid}" to person.username
                        )
                    ).await()
                    addMemberInput = ""
                    addingMember = false
                    status = ""
                }
            } catch (e: Exception) {
                status = "Could not add member."
            }
        }
    }

    fun removeGroupMember(targetUid: String) {
        if (!isAdmin || targetUid == me.uid) return
        scope.launch {
            runCatching {
                db().collection("chats").document(chat.id).update(
                    mapOf("members" to FieldValue.arrayRemove(targetUid))
                ).await()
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
                val sub = buildString {
                    if (typingLabel.isNotEmpty()) append(typingLabel)
                    else if (chat.group) append("Group  •  ${chat.members.size} members")
                    else if (otherUsername.isNotEmpty()) append("@$otherUsername")
                    else append("Direct chat")
                    if (chat.disappearSeconds > 0L) append("  •  ${disappearLabel(chat.disappearSeconds)}")
                }
                Text(
                    sub,
                    color = if (typingLabel.isNotEmpty() || chat.disappearSeconds > 0L) Yellow else Grey,
                    fontSize = 13.sp
                )
            }
            if (chat.group || otherUid.isNotEmpty()) {
                LinkButton("More") {
                    confirmLeave = false
                    confirmBlock = false
                    renamingGroup = false
                    addingMember = false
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
                LinkButton("Disappearing messages: ${disappearLabel(chat.disappearSeconds)}", Yellow) {
                    cycleDisappear()
                }

                if (isAdmin) {
                    if (renamingGroup) {
                        Group { Field(newGroupName, { if (it.length <= 40) newGroupName = it }, "Group name") }
                        Row {
                            LinkButton("Save", Yellow) { saveGroupRename() }
                            Spacer(Modifier.width(20.dp))
                            LinkButton("Cancel", Grey) { renamingGroup = false }
                        }
                    } else {
                        LinkButton("Rename group", Yellow) {
                            newGroupName = chat.groupName
                            renamingGroup = true
                        }
                    }

                    if (addingMember) {
                        Group { Field(addMemberInput, { addMemberInput = it }, "Friend's username") }
                        Row {
                            LinkButton("Add", Yellow) { addGroupMember() }
                            Spacer(Modifier.width(20.dp))
                            LinkButton("Cancel", Grey) { addingMember = false }
                        }
                    } else {
                        LinkButton("Add member", Yellow) {
                            addMemberInput = ""
                            addingMember = true
                        }
                    }

                    chat.members.filter { it != me.uid }.forEach { memberUid ->
                        val memberLabel = chat.names[memberUid] ?: chat.usernames[memberUid] ?: memberUid
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(memberLabel, color = Color.White, fontSize = 14.sp)
                            LinkButton("Remove", Red) { removeGroupMember(memberUid) }
                        }
                    }
                }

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
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    QUICK_REACTIONS.forEach { emoji ->
                        Text(
                            emoji,
                            fontSize = 22.sp,
                            modifier = Modifier.tap { toggleReaction(activeActionMsg, emoji) }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (activeActionMsg.text.isNotEmpty()) {
                        LinkButton("Copy", Yellow) {
                            clipboard.setText(AnnotatedString(activeActionMsg.text))
                            selectedMsg = null
                        }
                        Spacer(Modifier.width(16.dp))
                    }
                    if (activeActionMsg.from == me.uid && activeActionMsg.photo == null && activeActionMsg.text.isNotEmpty()) {
                        LinkButton("Edit", Yellow) {
                            editingMsg = activeActionMsg
                            draft = activeActionMsg.text
                            selectedMsg = null
                        }
                        Spacer(Modifier.width(16.dp))
                    }
                    LinkButton("Delete for me", Red) { deleteForMe(activeActionMsg) }
                    if (activeActionMsg.from == me.uid) {
                        Spacer(Modifier.width(16.dp))
                        LinkButton("Unsend", Red) { unsendForEveryone(activeActionMsg) }
                    }
                    Spacer(Modifier.width(16.dp))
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
                            if (msg.edited) {
                                Text(
                                    "edited",
                                    color = if (mine) Black.copy(alpha = 0.65f) else Grey,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                        }
                    }
                    if (msg.reactions.isNotEmpty()) {
                        val grouped = msg.reactions.values.groupingBy { it }.eachCount()
                        Row(
                            modifier = Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            grouped.forEach { (emoji, count) ->
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Segment)
                                        .tap { toggleReaction(msg, emoji) }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        if (count > 1) "$emoji $count" else emoji,
                                        color = Color.White,
                                        fontSize = 12.sp
                                    )
                                }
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

        if (editingMsg != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Segment)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Editing message", color = Yellow, fontSize = 13.sp)
                LinkButton("Cancel", Grey) {
                    editingMsg = null
                    draft = ""
                }
            }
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
                if (editingMsg == null) {
                    LinkButton("+") { if (!sending) pickPhoto.launch("image/*") }
                    Spacer(Modifier.width(8.dp))
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { next ->
                        draft = next
                        if (editingMsg == null) {
                            val now = System.currentTimeMillis()
                            if (next.isNotBlank() && now - lastTypingPing > 3_000L) {
                                lastTypingPing = now
                                setTyping(chat.id, me.uid, true)
                            } else if (next.isBlank() && lastTypingPing != 0L) {
                                lastTypingPing = 0L
                                setTyping(chat.id, me.uid, false)
                            }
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
                LinkButton(if (sending) "..." else if (editingMsg != null) "Save" else "Send") {
                    if (!sending) send()
                }
            }
        }
    }
}
