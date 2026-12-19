package com.therealjidenna.ambra

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Base64
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Tells the service whether Ambra is on screen, so it does not notify you about chats you can see. */
object AppState {
    @Volatile
    var foreground = false

    /** The chat that is open on screen right now, or empty. */
    @Volatile
    var openChat = ""
}

/**
 * Keeps a quiet connection to your chats while Ambra is closed and shows a notification
 * for each new message. Messages are decrypted on this phone, so the preview is readable.
 */
class MessageWatcher : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var chatsSub: ListenerRegistration? = null
    private var blockSub: ListenerRegistration? = null
    private var authListener: FirebaseAuth.AuthStateListener? = null
    private var watchingUid = ""

    @Volatile
    private var blocked: Set<String> = emptySet()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        makeChannels()
        val note = Notification.Builder(this, WATCH_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Ambra")
            .setContentText("Listening for new messages")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(WATCH_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        } else {
            startForeground(WATCH_ID, note)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (authListener == null) {
            val listener = FirebaseAuth.AuthStateListener { auth ->
                val user = auth.currentUser
                if (user == null) {
                    stopWatching()
                    getSystemService(NotificationManager::class.java).cancelAll()
                    stopSelf()
                } else if (user.uid != watchingUid) {
                    startWatching(user.uid)
                }
            }
            authListener = listener
            FirebaseAuth.getInstance().addAuthStateListener(listener)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        authListener?.let { FirebaseAuth.getInstance().removeAuthStateListener(it) }
        authListener = null
        stopWatching()
        scope.cancel()
        super.onDestroy()
    }

    private fun makeChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(MESSAGE_CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH)
        )
        manager.createNotificationChannel(
            NotificationChannel(WATCH_CHANNEL, "Background connection", NotificationManager.IMPORTANCE_MIN)
        )
    }

    private fun stopWatching() {
        chatsSub?.remove()
        blockSub?.remove()
        chatsSub = null
        blockSub = null
        watchingUid = ""
        blocked = emptySet()
    }

    private fun startWatching(uid: String) {
        stopWatching()
        watchingUid = uid
        val prefs = getSharedPreferences("ambra_notify_$uid", Context.MODE_PRIVATE)
        // The very first time, only remember what is already there so old chats do not all ping at once.
        var baseline = !prefs.getBoolean("started", false)

        blockSub = db().collection("users").document(uid).collection("blocked")
            .addSnapshotListener { snap, _ ->
                if (snap != null) blocked = snap.documents.map { it.id }.toSet()
            }

        chatsSub = db().collection("chats").whereArrayContains("members", uid)
            .addSnapshotListener { snap, problem ->
                if (problem != null || snap == null) return@addSnapshotListener
                val chats = snap.documents.map { convoFrom(it) }
                val silent = baseline
                baseline = false
                scope.launch { handle(uid, prefs, chats, silent) }
            }
    }

    private fun handle(uid: String, prefs: SharedPreferences, chats: List<Convo>, silent: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        val editor = prefs.edit()
        for (chat in chats) {
            val updated = chat.updatedAtMillis
            if (updated <= 0L) continue

            // Tell the sender this phone has the message (the grey double tick).
            if (chat.lastSender.isNotEmpty() && chat.lastSender != uid &&
                (chat.deliveredMillis[uid] ?: 0L) < updated &&
                (chat.lastReadMillis[uid] ?: 0L) < updated
            ) {
                db().collection("chats").document(chat.id)
                    .set(mapOf("delivered" to mapOf(uid to updated)), SetOptions.merge())
            }

            val read = chat.lastReadMillis[uid] ?: 0L
            if (chat.lastSender == uid || read >= updated) {
                manager.cancel(chat.id, 1)
                continue
            }

            val lastNotified = prefs.getLong("n_${chat.id}", 0L)
            if (updated <= lastNotified) continue
            editor.putLong("n_${chat.id}", updated)

            if (silent || (AppState.foreground && AppState.openChat == chat.id)) continue
            if (!AppSettings.notifications(this) || ChatPrefs.isMuted(this, uid, chat.id)) continue
            if (chat.lastBody.isEmpty() || chat.lastIv.isEmpty()) continue
            if (chat.lastSender in blocked) continue
            if (!chat.group && chat.other(uid) in blocked) continue

            show(uid, chat, updated)
        }
        if (silent) editor.putBoolean("started", true)
        editor.apply()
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
            "document" -> "Document"
            "poll" -> "Poll"
            else -> String(plain, Charsets.UTF_8).replace('\n', ' ')
        }
        if (!chat.group) return text
        val sender = chat.names[chat.lastSender].orEmpty()
        return if (sender.isEmpty()) text else "$sender: $text"
    }

    private fun show(uid: String, chat: Convo, updated: Long) {
        val text = if (AppSettings.previews(this)) preview(uid, chat) else "New message"
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val note = Notification.Builder(this, MESSAGE_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(chat.title(uid))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setWhen(updated)
            .setShowWhen(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setColor(0xFFFFD60A.toInt())
            .build()
        getSystemService(NotificationManager::class.java).notify(chat.id, 1, note)
    }

    companion object {
        private const val MESSAGE_CHANNEL = "ambra_messages"
        private const val WATCH_CHANNEL = "ambra_watch"
        private const val WATCH_ID = 7001

        /** Shows a sample notification so you can check alerts work on this phone. */
        fun test(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(MESSAGE_CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH)
            )
            val note = Notification.Builder(context, MESSAGE_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("Ambra")
                .setContentText("Notifications are working on this phone.")
                .setAutoCancel(true)
                .setColor(0xFFFFD60A.toInt())
                .build()
            manager.notify("test", 2, note)
        }

        /** Starts the watcher. Call this while Ambra is on screen and someone is signed in. */
        fun start(context: Context) {
            if (FirebaseAuth.getInstance().currentUser == null) return
            runCatching {
                context.startForegroundService(Intent(context, MessageWatcher::class.java))
            }
        }
    }
}
