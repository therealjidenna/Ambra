package com.therealjidenna.ambra

import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File

/** "once" is a photo, "once_audio" is a voice note. */
fun isViewOnce(kind: String): Boolean = kind == "once" || kind == "once_audio"

/** The line shown in the chat in place of a view once message. */
fun viewOnceLabel(kind: String, mine: Boolean, opened: Boolean): String {
    val voice = kind == "once_audio"
    return when {
        opened -> "\u2460  Opened"
        mine -> if (voice) "\u2460  View once voice note" else "\u2460  View once photo"
        else -> if (voice) "\u2460  Voice note \u2022 Tap to play once" else "\u2460  Photo \u2022 Tap to view once"
    }
}

/**
 * Marks the photo as opened on the server first, then hands back the photo or sound.
 * Returns null if it was already opened or this phone cannot read it.
 * Throws if there is no internet, so the one chance is not lost.
 */
suspend fun openViewOnce(chatId: String, messageId: String, myUid: String): ByteArray? {
    val ref = db().collection("chats").document(chatId).collection("messages").document(messageId)
    val doc = withTimeout(20_000) { ref.get(Source.SERVER).await() }
    val opened = (doc.get("openedBy") as? List<*>).orEmpty()
    if (myUid in opened) return null
    val keys = textMap(doc.get("keys"))
    val myKey = keys[myUid] ?: return null
    val plain = withContext(Dispatchers.Default) {
        Crypto.decrypt(myUid, doc.getString("iv").orEmpty(), Base64.decode(doc.getString("body").orEmpty(), Base64.NO_WRAP), myKey)
    } ?: return null

    val changes = mutableMapOf<String, Any>(
        "openedBy" to FieldValue.arrayUnion(myUid),
        "keys.$myUid" to FieldValue.delete()
    )
    // Once everyone has opened it, the photo itself is wiped from the server.
    val sender = doc.getString("from").orEmpty()
    if ((keys.keys - myUid - sender).isEmpty()) changes["body"] = ""
    withTimeout(20_000) { ref.update(changes).await() }
    return plain
}

/** Full screen, no Save button, and screenshots are always blocked here. */
@Composable
fun ViewOnceViewer(bytes: ByteArray, onClose: () -> Unit) {
    val bitmap = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        Box(Modifier.fillMaxSize().background(Black)) {
            if (bitmap != null) {
                Image(bitmap.asImageBitmap(), "Photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            Box(
                Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp)
                    .clip(RoundedCornerShape(18.dp)).background(Card)
                    .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(18.dp))
                    .tap(onClose).padding(horizontal = 14.dp, vertical = 8.dp)
            ) { Text("Close", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            Text("View once", color = Yellow, fontSize = 13.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp))
        }
    }
}

/** Plays the voice note one time. No pause or replay, and it closes when it ends. */
@Composable
fun ViewOnceVoicePlayer(bytes: ByteArray, onClose: () -> Unit) {
    val context = LocalContext.current
    val finish by rememberUpdatedState(onClose)

    DisposableEffect(bytes) {
        val file = File.createTempFile("ambra_once_", ".m4a", context.cacheDir)
        val player = MediaPlayer()
        val started = runCatching {
            file.writeBytes(bytes)
            val sound = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            // Stops screen recorders from capturing the sound.
            if (Build.VERSION.SDK_INT >= 29) sound.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            player.setAudioAttributes(sound.build())
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { finish() }
            player.prepare()
            player.start()
        }
        if (started.isFailure) {
            Toast.makeText(context, "Could not play the voice note.", Toast.LENGTH_SHORT).show()
            finish()
        }
        onDispose {
            runCatching { player.release() }
            file.delete()
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        Column(
            Modifier.width(280.dp).clip(RoundedCornerShape(24.dp)).background(Card)
                .border(BorderStroke(1.dp, Yellow), RoundedCornerShape(24.dp)).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("\u2460", color = Yellow, fontSize = 40.sp)
            Text("Playing once\u2026", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text("Closing this ends it for good.", color = Grey, fontSize = 13.sp)
            Spacer(Modifier.height(16.dp))
            LinkButton("Close", Grey) { onClose() }
        }
    }
}
