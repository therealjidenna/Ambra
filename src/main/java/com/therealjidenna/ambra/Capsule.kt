package com.therealjidenna.ambra

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private fun dateLabel(millis: Long): String =
    SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(Date(millis))

/* ---------- Time capsule ---------- */

/** The locked text lives in its own document, which the database rules hide until openAt. */
suspend fun createCapsule(
    messageId: String, from: String, members: List<String>,
    keys: Map<String, String>, text: String, openAtMillis: Long
) {
    val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(text.toByteArray(Charsets.UTF_8), keys) }
    withTimeout(20_000) {
        db().collection("capsules").document(messageId).set(
            mapOf(
                "from" to from,
                "members" to members,
                "iv" to sealed.iv,
                "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP),
                "keys" to sealed.keys,
                "openAt" to Timestamp(Date(openAtMillis))
            )
        ).await()
    }
}

fun deleteCapsule(messageId: String) {
    db().collection("capsules").document(messageId).delete()
}

private suspend fun readCapsule(messageId: String, uid: String): String? = runCatching {
    val doc = withTimeout(20_000) { db().collection("capsules").document(messageId).get().await() }
    val wrapped = (doc.get("keys") as? Map<*, *>)?.get(uid) as? String ?: return null
    val body = Base64.decode(doc.getString("body").orEmpty(), Base64.NO_WRAP)
    Crypto.decrypt(uid, doc.getString("iv").orEmpty(), body, wrapped)?.let { String(it, Charsets.UTF_8) }
}.getOrNull()

private fun countdown(millis: Long): String {
    val s = millis / 1000
    val days = s / 86_400
    val clock = String.format(Locale.US, "%02d:%02d:%02d", s % 86_400 / 3600, s % 3600 / 60, s % 60)
    return if (days > 0) "${days}d $clock" else clock
}

@Composable
fun CapsuleBubble(messageId: String, openAtMillis: Long, mine: Boolean, myUid: String, chatId: String) {
    val context = LocalContext.current
    var now by remember(messageId) { mutableStateOf(System.currentTimeMillis()) }
    var text by remember(messageId) { mutableStateOf<String?>(null) }
    var failed by remember(messageId) { mutableStateOf(false) }
    var attempt by remember(messageId) { mutableStateOf(0) }
    val open = now >= openAtMillis

    LaunchedEffect(messageId) {
        if (!mine && openAtMillis > System.currentTimeMillis()) scheduleCapsuleAlarm(context, chatId, messageId, openAtMillis)
        while (System.currentTimeMillis() < openAtMillis) {
            delay(1_000L)
            now = System.currentTimeMillis()
        }
        now = System.currentTimeMillis()
    }
    LaunchedEffect(messageId, open, attempt) {
        if (!open && !mine) return@LaunchedEffect
        failed = false
        val result = readCapsule(messageId, myUid)
        if (result == null) failed = true else text = result
    }

    Column(Modifier.widthIn(min = 200.dp)) {
        Text(if (open) "\u231B TIME CAPSULE" else "\uD83D\uDD12 TIME CAPSULE", color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
        Spacer(Modifier.height(6.dp))
        if (!open) {
            Text(countdown(openAtMillis - now), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("Opens ${dateLabel(openAtMillis)}", color = Grey, fontSize = 12.sp)
        }
        val shown = text
        if (shown != null && (open || mine)) {
            Spacer(Modifier.height(4.dp))
            Text(shown, color = Color.White, fontSize = 16.sp)
        } else if (open) {
            if (failed) LinkButton("Could not open. Try again", Yellow) { attempt++ }
            else Text("Opening...", color = Grey, fontSize = 13.sp)
        }
    }
}

/** Offers ready-made dates and a calendar. onPick gets the opening time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CapsulePicker(onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    var calendarOpen by remember { mutableStateOf(false) }
    val gold = darkColorScheme(
        primary = Yellow, onPrimary = Black, surface = Card, onSurface = Color.White,
        surfaceContainerHigh = Card, onSurfaceVariant = Grey
    )
    MaterialTheme(colorScheme = gold) {
        if (calendarOpen) {
            val state = rememberDatePickerState()
            DatePickerDialog(
                onDismissRequest = onDismiss,
                confirmButton = {
                    TextButton(onClick = {
                        val picked = state.selectedDateMillis ?: return@TextButton
                        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = picked }
                        val local = Calendar.getInstance().apply {
                            clear()
                            set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH))
                        }
                        if (local.timeInMillis > System.currentTimeMillis()) onPick(local.timeInMillis)
                    }) { Text("Lock it") }
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
            ) { DatePicker(state) }
        } else {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Open this capsule...") },
                text = {
                    Column {
                        LinkButton("In 1 hour") { onPick(System.currentTimeMillis() + 3_600_000L) }
                        LinkButton("Tomorrow, same time") { onPick(System.currentTimeMillis() + 86_400_000L) }
                        LinkButton("New Year, 12:00 AM") {
                            val next = Calendar.getInstance()
                            val year = next.get(Calendar.YEAR) + 1
                            next.clear()
                            next.set(year, Calendar.JANUARY, 1)
                            onPick(next.timeInMillis)
                        }
                        LinkButton("Pick a date") { calendarOpen = true }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
            )
        }
    }
}

private fun scheduleCapsuleAlarm(context: Context, chatId: String, messageId: String, atMillis: Long) {
    val intent = Intent(context, CapsuleAlarm::class.java).putExtra("chatId", chatId)
    val pending = PendingIntent.getBroadcast(
        context, messageId.hashCode(), intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    context.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
}

class CapsuleAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!AppSettings.notifications(context)) return
        val chatId = intent.getStringExtra("chatId") ?: return
        val open = PendingIntent.getActivity(
            context, chatId.hashCode(), Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val note = Notification.Builder(context, "ambra_messages")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Ambra")
            .setContentText("A time capsule is ready to open.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setColor(0xFFFFD60A.toInt())
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify("capsule_$chatId", 3, note) }
    }
}

/* ---------- Waiting on you ---------- */

class WaitingItem(
    val id: String, val chatId: String, val messageId: String, val from: String,
    val pending: List<String>, val text: String, val atMillis: Long, val nudged: Boolean
)

private fun waitingDoc(chatId: String, messageId: String) =
    db().collection("waiting").document("${chatId}_$messageId")

suspend fun markNeedsReply(chatId: String, messageId: String, me: String, members: List<String>, snippet: String) {
    val everyone = (members + me).distinct()
    val keys = withMyKey(me, publicKeysFor(everyone))
    check(everyone.all { it in keys }) { "Someone hasn't set up encryption yet." }
    val sealed = withContext(Dispatchers.Default) { Crypto.encrypt(snippet.take(120).toByteArray(Charsets.UTF_8), keys) }
    withTimeout(20_000) {
        waitingDoc(chatId, messageId).set(
            mapOf(
                "chatId" to chatId, "messageId" to messageId, "from" to me,
                "members" to everyone, "pending" to everyone - me,
                "iv" to sealed.iv, "body" to Base64.encodeToString(sealed.body, Base64.NO_WRAP), "keys" to sealed.keys,
                "at" to System.currentTimeMillis(), "nudged" to false
            )
        ).await()
    }
}

/** Takes me off the list. The entry goes away once nobody is left. */
fun clearWaiting(chatId: String, messageId: String, me: String) {
    val ref = waitingDoc(chatId, messageId)
    db().runTransaction { tx ->
        val doc = tx.get(ref)
        val pending = (doc.get("pending") as? List<*>)?.filterIsInstance<String>()
        if (pending != null && me in pending) {
            if (pending.size == 1) tx.delete(ref) else tx.update(ref, "pending", FieldValue.arrayRemove(me))
        }
        true
    }
}

@Composable
fun rememberWaiting(uid: String): List<WaitingItem> {
    var items by remember(uid) { mutableStateOf(listOf<WaitingItem>()) }
    DisposableEffect(uid) {
        val sub = db().collection("waiting").whereArrayContains("members", uid).addSnapshotListener { snap, _ ->
            if (snap != null) items = snap.documents.map { d ->
                val wrapped = (d.get("keys") as? Map<*, *>)?.get(uid) as? String
                val plain = wrapped?.let {
                    runCatching { Crypto.decrypt(uid, d.getString("iv").orEmpty(), Base64.decode(d.getString("body").orEmpty(), Base64.NO_WRAP), it) }.getOrNull()
                }
                WaitingItem(
                    d.id, d.getString("chatId").orEmpty(), d.getString("messageId").orEmpty(), d.getString("from").orEmpty(),
                    (d.get("pending") as? List<*>)?.filterIsInstance<String>().orEmpty(),
                    plain?.let { String(it, Charsets.UTF_8) } ?: "Message", d.getLong("at") ?: 0L,
                    d.getBoolean("nudged") == true
                )
            }.sortedBy { it.atMillis }
        }
        onDispose { sub.remove() }
    }
    return items
}

/** The home screen card. It is hidden when there is nothing to wait for. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaitingCard(
    me: String,
    chats: List<Convo>,
    onOpen: (Convo, String) -> Unit,
    onNudge: suspend (Convo, String) -> Boolean
) {
    val items = rememberWaiting(me)
    val onMe = items.filter { me in it.pending }
    val onThem = items.filter { it.from == me && it.pending.isNotEmpty() }
    var open by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (onMe.isEmpty() && onThem.isEmpty()) return

    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(shape).background(Card)
            .border(1.dp, Yellow.copy(alpha = 0.45f), shape).tap { open = true }.padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("\u23F3 Waiting on you: ${onMe.size}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("On them: ${onThem.size}  \u203A", color = Grey, fontSize = 13.sp)
    }

    if (open) ModalBottomSheet(onDismissRequest = { open = false }, containerColor = Color(0xFF08080A)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
            listOf("WAITING ON YOU" to onMe, "WAITING ON THEM" to onThem).forEach { (title, list) ->
                Text(title, color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                if (list.isEmpty()) Text("Nothing here.", color = Grey, fontSize = 13.sp)
                list.forEach { item ->
                    val chat = chats.firstOrNull { it.id == item.chatId }
                    val mine = title == "WAITING ON THEM"
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(shape).background(Card).border(1.dp, Hairline, shape).padding(14.dp)) {
                        Text(chat?.title(me) ?: "Chat", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(item.text, color = Grey, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            if (chat != null) LinkButton("Open") { open = false; onOpen(chat, item.messageId) }
                            if (!mine) LinkButton("Done") { clearWaiting(item.chatId, item.messageId, me) }
                            else {
                                if (chat != null && !item.nudged) LinkButton("Nudge") {
                                    scope.launch {
                                        val sent = runCatching { onNudge(chat, "\uD83D\uDC4B Still waiting on this: ${item.text}") }.getOrDefault(false)
                                        if (sent) db().collection("waiting").document(item.id).update("nudged", true)
                                    }
                                }
                                LinkButton("Remove", Red) { db().collection("waiting").document(item.id).delete() }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}
