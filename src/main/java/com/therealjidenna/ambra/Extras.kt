package com.therealjidenna.ambra

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/* ---------- Settings kept on this phone ---------- */

object AppSettings {
    private fun prefs(context: Context) =
        context.getSharedPreferences("ambra_settings", Context.MODE_PRIVATE)

    fun notifications(context: Context): Boolean = prefs(context).getBoolean("notifications", true)
    fun setNotifications(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("notifications", on).apply()
    }

    fun previews(context: Context): Boolean = prefs(context).getBoolean("previews", true)
    fun setPreviews(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("previews", on).apply()
    }

    fun readReceipts(context: Context): Boolean = prefs(context).getBoolean("readReceipts", true)
    fun setReadReceipts(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("readReceipts", on).apply()
    }

    fun presence(context: Context): Boolean = prefs(context).getBoolean("presence", true)
    fun setPresence(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("presence", on).apply()
    }

    fun blockScreenshots(context: Context): Boolean = prefs(context).getBoolean("blockScreenshots", true)
    fun setBlockScreenshots(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("blockScreenshots", on).apply()
    }

    /** Blocks or allows screenshots, screen recording and the recent apps preview. */
    fun applyScreenshotBlock(context: Context, window: Window, chatLocked: Boolean = false) {
        if (chatLocked || blockScreenshots(context)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

/* ---------- Pin, mute and archive, kept on this phone ---------- */

object ChatPrefs {
    private fun prefs(context: Context, uid: String) =
        context.getSharedPreferences("ambra_chatprefs_$uid", Context.MODE_PRIVATE)

    private fun read(context: Context, uid: String, key: String): Set<String> =
        HashSet(prefs(context, uid).getStringSet(key, emptySet()) ?: emptySet())

    private fun change(context: Context, uid: String, key: String, chatId: String, on: Boolean) {
        val next = read(context, uid, key).toMutableSet()
        if (on) next.add(chatId) else next.remove(chatId)
        prefs(context, uid).edit().putStringSet(key, next).apply()
    }

    fun pinned(context: Context, uid: String): Set<String> = read(context, uid, "pinned")
    fun setPinned(context: Context, uid: String, chatId: String, on: Boolean) =
        change(context, uid, "pinned", chatId, on)

    fun archived(context: Context, uid: String): Set<String> = read(context, uid, "archived")
    fun setArchived(context: Context, uid: String, chatId: String, on: Boolean) =
        change(context, uid, "archived", chatId, on)

    fun favorites(context: Context, uid: String): Set<String> = read(context, uid, "favorites")
    fun setFavorite(context: Context, uid: String, chatId: String, on: Boolean) =
        change(context, uid, "favorites", chatId, on)

    /** Chat wallpaper choice, 0 = default black. Kept on this phone. */
    fun wallpaper(context: Context, uid: String, chatId: String): Int =
        prefs(context, uid).getInt("wallpaper_$chatId", 0)

    fun setWallpaper(context: Context, uid: String, chatId: String, index: Int) {
        prefs(context, uid).edit().putInt("wallpaper_$chatId", index).apply()
    }

    fun isMuted(context: Context, uid: String, chatId: String): Boolean {
        val until = prefs(context, uid).getLong("mute_$chatId", 0L)
        return until == Long.MAX_VALUE || until > System.currentTimeMillis()
    }

    fun mute(context: Context, uid: String, chatId: String, millis: Long) {
        val until = if (millis == Long.MAX_VALUE) Long.MAX_VALUE else System.currentTimeMillis() + millis
        prefs(context, uid).edit().putLong("mute_$chatId", until).apply()
    }

    fun unmute(context: Context, uid: String, chatId: String) {
        prefs(context, uid).edit().remove("mute_$chatId").apply()
    }
}

/* ---------- Starred messages, kept on this phone and sealed with your own key ---------- */

class StarItem(
    val chatId: String,
    val chatTitle: String,
    val msgId: String,
    val fromName: String,
    val kind: String,
    val text: String,
    val starredAt: Long
)

object Stars {
    private fun prefs(context: Context, uid: String) =
        context.getSharedPreferences("ambra_stars_$uid", Context.MODE_PRIVATE)

    /** Just the ids, quick to read. Used to draw the star on messages. */
    fun ids(context: Context, uid: String): Set<String> =
        HashSet(prefs(context, uid).getStringSet("ids", emptySet()) ?: emptySet())

    fun all(context: Context, uid: String): List<StarItem> {
        val raw = prefs(context, uid).getString("items", "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            val out = mutableListOf<StarItem>()
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                var text = ""
                val iv = o.optString("iv")
                if (iv.isNotEmpty()) {
                    val plain = Crypto.decrypt(
                        uid, iv, Base64.decode(o.optString("body"), Base64.NO_WRAP), o.optString("key")
                    )
                    text = if (plain == null) "" else String(plain, Charsets.UTF_8)
                }
                out.add(
                    StarItem(
                        o.getString("chatId"), o.optString("chatTitle"), o.getString("msgId"),
                        o.optString("fromName"), o.optString("kind", "text"), text, o.optLong("at")
                    )
                )
            }
            out.sortedByDescending { it.starredAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun write(context: Context, uid: String, items: List<StarItem>) {
        val array = JSONArray()
        for (item in items) {
            val o = JSONObject()
            o.put("chatId", item.chatId)
            o.put("chatTitle", item.chatTitle)
            o.put("msgId", item.msgId)
            o.put("fromName", item.fromName)
            o.put("kind", item.kind)
            o.put("at", item.starredAt)
            if (item.text.isNotEmpty()) {
                val sealed = Crypto.encrypt(
                    item.text.toByteArray(Charsets.UTF_8),
                    mapOf(uid to Crypto.publicKey(uid))
                )
                val wrapped = sealed.keys[uid]
                if (wrapped != null) {
                    o.put("iv", sealed.iv)
                    o.put("key", wrapped)
                    o.put("body", Base64.encodeToString(sealed.body, Base64.NO_WRAP))
                }
            }
            array.put(o)
        }
        prefs(context, uid).edit()
            .putString("items", array.toString())
            .putStringSet("ids", items.map { it.msgId }.toSet())
            .apply()
    }

    fun add(context: Context, uid: String, item: StarItem) {
        write(context, uid, all(context, uid).filter { it.msgId != item.msgId } + item)
    }

    fun remove(context: Context, uid: String, msgId: String) {
        write(context, uid, all(context, uid).filter { it.msgId != msgId })
    }
}

/* ---------- Online and last seen ---------- */

object Presence {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /** Call when Ambra is on screen. Tells the database you are online, once a minute. */
    fun foreground(context: Context) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val app = context.applicationContext
        job?.cancel()
        job = scope.launch {
            while (isActive) {
                push(app, uid, true)
                delay(60_000L)
            }
        }
    }

    fun background(context: Context) {
        job?.cancel()
        job = null
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        push(context.applicationContext, uid, false)
    }

    private fun push(context: Context, uid: String, online: Boolean) {
        val show = AppSettings.presence(context)
        val data = HashMap<String, Any>()
        data["showPresence"] = show
        data["online"] = show && online
        data["lastSeen"] = if (show) FieldValue.serverTimestamp() else FieldValue.delete()
        runCatching { db().collection("users").document(uid).set(data, SetOptions.merge()) }
    }
}

private fun lastSeenLabel(millis: Long): String {
    if (millis <= 0L) return ""
    val clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
    val calendar = Calendar.getInstance()
    calendar.set(Calendar.HOUR_OF_DAY, 0)
    calendar.set(Calendar.MINUTE, 0)
    calendar.set(Calendar.SECOND, 0)
    calendar.set(Calendar.MILLISECOND, 0)
    val today = calendar.timeInMillis
    return when {
        millis >= today -> "last seen today at $clock"
        millis >= today - 86_400_000L -> "last seen yesterday at $clock"
        else -> "last seen " + SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(millis))
    }
}

/** Text for the chat header. Empty if either person has hidden their status. */
fun presenceText(iShow: Boolean, theyShow: Boolean, online: Boolean, lastSeen: Long, now: Long): String {
    if (!iShow || !theyShow) return ""
    if (online && lastSeen > 0L && now - lastSeen < 150_000L) return "online"
    return lastSeenLabel(lastSeen)
}

/* ---------- Save a photo to the gallery ---------- */

fun savePhotoToGallery(context: Context, bytes: ByteArray): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "Saving needs Android 10 or newer."
    return try {
        val values = ContentValues()
        values.put(MediaStore.Images.Media.DISPLAY_NAME, "Ambra_${System.currentTimeMillis()}.jpg")
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Ambra")
        values.put(MediaStore.Images.Media.IS_PENDING, 1)
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return "Could not save the photo."
        val stream = resolver.openOutputStream(uri) ?: return "Could not save the photo."
        stream.use { it.write(bytes) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        "Saved to your gallery (Pictures/Ambra)."
    } catch (_: Exception) {
        "Could not save the photo."
    }
}

/* ---------- Settings screen ---------- */

@Composable
private fun ExtrasBackButton(onBack: () -> Unit) {
    Box(
        Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(Card)
            .border(BorderStroke(1.dp, Hairline), CircleShape)
            .tap(onBack),
        contentAlignment = Alignment.Center
    ) {
        Text("\u2039", color = Color.White, fontSize = 22.sp)
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = Grey, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = on,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Black,
                checkedTrackColor = Yellow,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Segment,
                uncheckedBorderColor = Hairline
            )
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Spacer(Modifier.height(22.dp))
    Text(
        text,
        color = Grey,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 2.sp
    )
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun ActionRowCard(
    label: String,
    accent: Color = Yellow,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Card)
            .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(18.dp))
            .tap(onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Text("\u203A", color = Grey, fontSize = 18.sp)
    }
}

@Composable
fun SettingsScreen(
    me: Me,
    isAdmin: Boolean,
    onBack: () -> Unit,
    onAccount: () -> Unit,
    onStarred: () -> Unit,
    onAdmin: () -> Unit
) {
    val context = LocalContext.current
    var presence by remember { mutableStateOf(AppSettings.presence(context)) }
    var notifications by remember { mutableStateOf(AppSettings.notifications(context)) }
    var previews by remember { mutableStateOf(AppSettings.previews(context)) }
    var receipts by remember { mutableStateOf(AppSettings.readReceipts(context)) }
    var lockOn by remember { mutableStateOf(AppLock.isEnabled(context)) }
    var lockTimeout by remember { mutableStateOf(AppLock.timeout(context)) }
    var blockShots by remember { mutableStateOf(AppSettings.blockScreenshots(context)) }
    var note by remember { mutableStateOf("") }
    var helpOpen by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .background(Black)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ExtrasBackButton(onBack)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("PREFERENCES", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                Text("Settings", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("@${me.username}", color = Yellow, fontSize = 13.sp, modifier = Modifier.padding(start = 52.dp))

        SectionLabel("PRIVACY")
        Group {
            ToggleRow(
                "Online status and last seen",
                "If you turn this off, you can't see other people's either.",
                presence
            ) { on ->
                presence = on
                AppSettings.setPresence(context, on)
                Presence.foreground(context)
            }
            Line()
            ToggleRow(
                "Read receipts",
                "If you turn this off, people won't see the blue ticks when you read their messages, and you won't see theirs.",
                receipts
            ) { on ->
                receipts = on
                AppSettings.setReadReceipts(context, on)
            }
        }

        SectionLabel("NOTIFICATIONS")
        Group {
            ToggleRow("Message notifications", "Turn off to stop all message alerts.", notifications) { on ->
                notifications = on
                AppSettings.setNotifications(context, on)
            }
            Line()
            ToggleRow("Show message text", "If off, alerts only say \"New message\".", previews) { on ->
                previews = on
                AppSettings.setPreviews(context, on)
            }
        }
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionRowCard("Send a test notification") {
                MessageWatcher.test(context)
                Toast.makeText(
                    context,
                    "Sent. If you see nothing, allow notifications for Ambra in phone settings.",
                    Toast.LENGTH_LONG
                ).show()
            }
            ActionRowCard("Keep alerts working when Ambra is closed") {
                runCatching {
                    val power = context.getSystemService(PowerManager::class.java)
                    if (power.isIgnoringBatteryOptimizations(context.packageName)) {
                        Toast.makeText(context, "Already allowed.", Toast.LENGTH_SHORT).show()
                    } else {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            }
        }
        Text(
            "To silence one chat, press and hold it in your chat list and tap Mute.",
            color = Grey,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp)
        )

        SectionLabel("SECURITY")
        Group {
            ToggleRow("App lock", "Ask for your fingerprint, face or screen lock.", lockOn) { want ->
                note = ""
                val activity = context as? FragmentActivity
                if (activity == null) {
                    note = "Could not open the unlock screen."
                } else if (!want) {
                    AppLock.prompt(
                        activity, "Turn off app lock",
                        onSuccess = {
                            AppLock.setEnabled(context, false)
                            lockOn = false
                        },
                        onFail = { note = it }
                    )
                } else if (!AppLock.canAuthenticate(context)) {
                    note = "Set up a screen lock or fingerprint in your phone's Settings first."
                } else {
                    AppLock.prompt(
                        activity, "Turn on app lock",
                        onSuccess = {
                            AppLock.setEnabled(context, true)
                            lockOn = true
                        },
                        onFail = { note = it }
                    )
                }
            }
            Line()
            ToggleRow("Block screenshots", "Stops screenshots and screen recording of Ambra on this phone.", blockShots) { on ->
                blockShots = on
                AppSettings.setBlockScreenshots(context, on)
                (context as? FragmentActivity)?.window?.let { AppSettings.applyScreenshotBlock(context, it) }
            }
        }
        if (lockOn) {
            Spacer(Modifier.height(8.dp))
            ActionRowCard("Lock after: ${AppLock.timeoutLabel(lockTimeout)} (tap to change)") {
                lockTimeout = AppLock.nextTimeout(context)
            }
        }
        if (note.isNotEmpty()) {
            Text(note, color = Yellow, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }

        SectionLabel("ACCESSIBILITY AND LANGUAGE")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionRowCard("Accessibility (text size, display and more)") {
                runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
            ActionRowCard("App language") {
                runCatching {
                    if (Build.VERSION.SDK_INT >= 33) {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_LOCALE_SETTINGS)
                                .setData(android.net.Uri.fromParts("package", context.packageName, null))
                        )
                    } else {
                        context.startActivity(Intent(Settings.ACTION_LOCALE_SETTINGS))
                    }
                }.onFailure {
                    Toast.makeText(context, "Open your phone's Settings and look for Language.", Toast.LENGTH_LONG).show()
                }
            }
        }

        SectionLabel("MORE")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionRowCard("Starred messages", onClick = onStarred)
            ActionRowCard("Account, profile and storage", onClick = onAccount)
            ActionRowCard("Invite a friend") {
                val invite = "Join me on Ambra. Add me with my username @${me.username}" +
                    (if (me.pin.isNotEmpty()) " or my PIN ${formatPin(me.pin)}." else ".")
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, invite)
                }
                runCatching { context.startActivity(Intent.createChooser(send, "Invite a friend")) }
            }
            ActionRowCard(if (helpOpen) "Hide help" else "Help") { helpOpen = !helpOpen }
        }
        if (helpOpen) {
            Spacer(Modifier.height(8.dp))
            Group {
                Text(
                    "Add a friend: search their username or PIN on the Chats screen.\n\n" +
                        "Pin, mute, archive or favorite a chat: press and hold it.\n\n" +
                        "Reply, react, forward, star, edit or unsend: press and hold a message.\n\n" +
                        "Send a document, poll, contact or sticker: tap the + next to the message box.\n\n" +
                        "No internet: use the Bluetooth tab to chat with people nearby.",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
        if (isAdmin) {
            Spacer(Modifier.height(8.dp))
            ActionRowCard("Admin panel", onClick = onAdmin)
        }
        Spacer(Modifier.height(28.dp))
    }
}

/* ---------- Starred messages screen ---------- */

@Composable
fun StarredScreen(me: Me, onBack: () -> Unit, onOpenChat: (Convo) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(Stars.all(context, me.uid)) }
    var note by remember { mutableStateOf("") }

    fun open(item: StarItem) {
        note = ""
        scope.launch {
            try {
                val doc = withTimeout(20_000) {
                    db().collection("chats").document(item.chatId).get().await()
                }
                if (doc.exists()) onOpenChat(convoFrom(doc)) else note = "That chat no longer exists."
            } catch (_: Exception) {
                note = "Could not open the chat. Check your connection."
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Black)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ExtrasBackButton(onBack)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("SAVED", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                Text("Starred", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("Only you can see these.", color = Grey, fontSize = 13.sp, modifier = Modifier.padding(start = 52.dp))
        Spacer(Modifier.height(18.dp))
        if (note.isNotEmpty()) {
            Text(note, color = Yellow, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
        }
        if (items.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "No starred messages yet. Press and hold a message in a chat, then tap Star.",
                    color = Grey,
                    fontSize = 14.sp
                )
            }
        }
        items.forEach { item ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Card)
                    .border(BorderStroke(1.dp, Yellow.copy(alpha = 0.25f)), RoundedCornerShape(20.dp))
                    .padding(14.dp)
            ) {
                Text(
                    item.chatTitle.ifBlank { "Chat" },
                    color = Yellow,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(item.fromName, color = Grey, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    item.text.ifBlank {
                        when (item.kind) {
                            "photo" -> "Photo"
                            "audio" -> "Voice note"
                            "location" -> "Location"
                            else -> "Message"
                        }
                    },
                    color = Color.White,
                    fontSize = 15.sp
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    LinkButton("Open chat", Yellow) { open(item) }
                    LinkButton("Unstar", Red) {
                        Stars.remove(context, me.uid, item.msgId)
                        items = Stars.all(context, me.uid)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        Spacer(Modifier.height(28.dp))
    }
}
