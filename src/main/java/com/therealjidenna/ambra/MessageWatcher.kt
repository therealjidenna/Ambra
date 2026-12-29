package com.therealjidenna.ambra

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Cloudflare Worker base URL, with no trailing slash. */
private const val WORKER_URL = "https://ambra-push.tonyexclusivelybranded.workers.dev"

private const val MESSAGE_CHANNEL = "ambra_messages"
private const val OLD_WATCH_CHANNEL = "ambra_watch"

private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Tells Ambra what is on screen, so it does not notify you about chats you can see. */
object AppState {
    @Volatile
    var foreground = false

    /** The chat that is open on screen right now, or empty. */
    @Volatile
    var openChat = ""
}

/** Sends a signed-in request to the Worker. Returns true if it worked. Never call on the main thread. */
private fun callWorker(path: String, body: JSONObject): Boolean {
    return runCatching {
        val user = FirebaseAuth.getInstance().currentUser ?: return false
        val idToken = Tasks.await(user.getIdToken(false), 15, TimeUnit.SECONDS).token ?: return false
        val connection = URL(WORKER_URL + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $idToken")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            connection.responseCode == 200
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(false)
}

private fun registerToken(token: String) {
    if (token.isBlank()) return
    pushScope.launch { callWorker("/register", JSONObject().put("token", token)) }
}

private fun makeChannels(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(
        NotificationChannel(MESSAGE_CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH)
    )
    // Removes the old "Listening for new messages" category.
    runCatching { manager.deleteNotificationChannel(OLD_WATCH_CHANNEL) }
}

private fun prefsFor(context: Context, uid: String): SharedPreferences =
    context.getSharedPreferences("ambra_notify_$uid", Context.MODE_PRIVATE)

/** Tells the sender this phone has the message (the grey double tick). */
private fun markDelivered(uid: String, chat: Convo) {
    val updated = chat.updatedAtMillis
    if (updated <= 0L || chat.lastSender.isEmpty() || chat.lastSender == uid) return
    if ((chat.deliveredMillis[uid] ?: 0L) >= updated || (chat.lastReadMillis[uid] ?: 0L) >= updated) return
    runCatching {
        db().collection("chats").document(chat.id)
            .set(mapOf("delivered" to mapOf(uid to updated)), SetOptions.merge())
    }
}

/**
 * No background service any more. While Ambra is running this marks messages delivered
 * and tells the Worker about messages you send. When Ambra is closed, push wakes it.
 */
object MessageWatcher {
    private var chatsSub: ListenerRegistration? = null
    private var watchingUid = ""
    private var authListening = false
    private val sending: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Call this while Ambra is on screen and someone is signed in. */
    fun start(context: Context) {
        val app = context.applicationContext
        val auth = FirebaseAuth.getInstance()
        val user = auth.currentUser ?: return
        makeChannels(app)
        FirebaseMessaging.getInstance().token.addOnSuccessListener { registerToken(it) }

        if (!authListening) {
            authListening = true
            auth.addAuthStateListener { state ->
                if (state.currentUser == null) {
                    stop()
                    runCatching { app.getSystemService(NotificationManager::class.java)?.cancelAll() }
                }
            }
        }
        if (watchingUid != user.uid) watch(app, user.uid)
    }

    private fun stop() {
        chatsSub?.remove()
        chatsSub = null
        watchingUid = ""
        sending.clear()
    }

    private fun watch(context: Context, uid: String) {
        stop()
        watchingUid = uid
        val prefs = prefsFor(context, uid)
        var baseline = !prefs.getBoolean("push_started", false)

        chatsSub = db().collection("chats").whereArrayContains("members", uid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snap, problem ->
                if (problem != null || snap == null) return@addSnapshotListener
                for (doc in snap.documents) {
                    // Wait until the message has really reached the server.
                    if (doc.metadata.hasPendingWrites()) continue
                    val chat = convoFrom(doc)
                    val updated = chat.updatedAtMillis
                    if (updated <= 0L) continue

                    if (chat.lastSender != uid) {
                        markDelivered(uid, chat)
                        if (chat.lastReadMillis[uid] ?: 0L >= updated) {
                            runCatching {
                                context.getSystemService(NotificationManager::class.java)?.cancel(chat.id, 1)
                            }
                        }
                        continue
                    }

                    val key = "p_${chat.id}"
                    if (updated <= prefs.getLong(key, 0L)) continue
                    if (baseline || chat.lastBody.isEmpty()) {
                        prefs.edit().putLong(key, updated).apply()
                        continue
                    }
                    val job = "${chat.id}:$updated"
                    if (!sending.add(job)) continue
                    pushScope.launch {
                        try {
                            if (callWorker("/notify", JSONObject().put("chatId", chat.id))) {
                                prefs.edit().putLong(key, updated).apply()
                            }
                        } finally {
                            sending.remove(job)
                        }
                    }
                }
                if (baseline && !snap.metadata.isFromCache) {
                    baseline = false
                    prefs.edit().putBoolean("push_started", true).apply()
                }
            }
    }

    /** Shows a sample notification so you can check alerts work on this phone. */
    fun test(context: Context) {
        makeChannels(context)
        val note = Notification.Builder(context, MESSAGE_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Ambra")
            .setContentText("Notifications are working on this phone.")
            .setAutoCancel(true)
            .setColor(0xFFFFD60A.toInt())
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify("test", 2, note) }
    }
}

/** Google wakes this when a message arrives. The text is decrypted here, on your phone. */
class PushService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        registerToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        // Ignore alerts meant for an account that has signed out of this phone.
        if (message.data["to"] != uid) return
        val chatId = message.data["chatId"] ?: return
        makeChannels(this)

        val chat = runCatching {
            convoFrom(Tasks.await(db().collection("chats").document(chatId).get(), 15, TimeUnit.SECONDS))
        }.getOrNull()
        if (chat == null) {
            if (AppSettings.notifications(this) && !ChatPrefs.isMuted(this, uid, chatId)) {
                show(chatId, "Ambra", "New message", System.currentTimeMillis())
            }
            return
        }
        markDelivered(uid, chat)

        val updated = chat.updatedAtMillis
        if (updated <= 0L || chat.lastSender == uid) return
        if ((chat.lastReadMillis[uid] ?: 0L) >= updated) return
        val prefs = prefsFor(this, uid)
        if (updated <= prefs.getLong("n_$chatId", 0L)) return
        prefs.edit().putLong("n_$chatId", updated).apply()

        if (AppState.foreground && AppState.openChat == chatId) return
        if (!AppSettings.notifications(this) || ChatPrefs.isMuted(this, uid, chatId)) return
        if (chat.lastBody.isEmpty() || chat.lastIv.isEmpty()) return

        val blocked = runCatching {
            Tasks.await(
                db().collection("users").document(uid).collection("blocked").get(), 10, TimeUnit.SECONDS
            ).documents.map { it.id }.toSet()
        }.getOrDefault(emptySet())
        if (chat.lastSender in blocked) return
        if (!chat.group && chat.other(uid) in blocked) return

        val text = if (AppSettings.previews(this)) preview(uid, chat) else "New message"
        show(chatId, chat.title(uid), text, updated)
    }

    private fun preview(uid: String, chat: Convo): String {
        val wrapped = chat.lastKeys[uid] ?: return "New message"
        val plain = runCatching {
            val body = Base64.decode(chat.lastBody, Base64.NO_WRAP)
            Crypto.decrypt(uid, chat.lastIv, body, wrapped)
        }.getOrNull() ?: return "New message"
        val text = when (chat.lastKind) {
            "photo" -> "Photo"
            "audio" -> "Voice note"
            "location" -> "Check-in location"
            "capsule" -> "Time capsule"
            "document" -> "Document"
            "poll" -> "Poll"
            "once" -> "View once photo"
            "once_audio" -> "View once voice note"
            else -> String(plain, Charsets.UTF_8).replace('\n', ' ')
        }
        if (!chat.group) return text
        val sender = chat.names[chat.lastSender].orEmpty()
        return if (sender.isEmpty()) text else "$sender: $text"
    }

    private fun show(chatId: String, title: String, text: String, at: Long) {
        val open = PendingIntent.getActivity(
            this,
            chatId.hashCode(),
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val note = Notification.Builder(this, MESSAGE_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setWhen(at)
            .setShowWhen(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setColor(0xFFFFD60A.toInt())
            .addAction(replyAction(this, chatId))
            .build()
        runCatching { getSystemService(NotificationManager::class.java)?.notify(chatId, 1, note) }
    }
}

private const val REPLY_TEXT = "reply_text"
private const val REPLY_CHAT = "chat_id"

/** The "Reply" box under a message notification. */
private fun replyAction(context: Context, chatId: String): Notification.Action {
    val intent = Intent(context, ReplyReceiver::class.java).putExtra(REPLY_CHAT, chatId)
    // Android has to be able to add the typed words, so this one must be changeable.
    val changeable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    val pending = PendingIntent.getBroadcast(
        context, chatId.hashCode(), intent, changeable or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val builder = Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(context, android.R.drawable.ic_menu_send),
        "Reply",
        pending
    ).addRemoteInput(RemoteInput.Builder(REPLY_TEXT).setLabel("Message").build())
    // A locked phone must be unlocked before it can send.
    if (Build.VERSION.SDK_INT >= 31) builder.setAuthenticationRequired(true)
    return builder.build()
}

/** Sends what you typed in the notification, encrypted like any other message. */
class ReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val chatId = intent.getStringExtra(REPLY_CHAT) ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        val app = context.applicationContext
        val pending = goAsync()
        pushScope.launch {
            try {
                val sent = withTimeoutOrNull(9_000) { send(app, chatId, text) } == true
                showResult(app, chatId, if (sent) "You: $text" else "Couldn't confirm your reply was sent. Open Ambra to check.")
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun send(context: Context, chatId: String, text: String): Boolean {
        return runCatching {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
            val me = LocalStore.loadMe(context, uid) ?: return false
            val chat = convoFrom(Tasks.await(db().collection("chats").document(chatId).get(), 5, TimeUnit.SECONDS))
            if (uid !in chat.members) return false
            if (!sendTextTo(context, me, chat, text)) return false
            callWorker("/notify", JSONObject().put("chatId", chatId))
            true
        }.getOrDefault(false)
    }

    private fun showResult(context: Context, chatId: String, line: String) {
        makeChannels(context)
        val open = PendingIntent.getActivity(
            context,
            chatId.hashCode(),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val shown = if (AppSettings.previews(context) || !line.startsWith("You: ")) line else "Reply sent"
        val note = Notification.Builder(context, MESSAGE_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Ambra")
            .setContentText(shown)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setColor(0xFFFFD60A.toInt())
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(chatId, 1, note) }
    }
}
