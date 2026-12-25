package com.therealjidenna.ambra

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.ContextThemeWrapper
import android.webkit.MimeTypeMap
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import androidx.emoji2.emojipicker.EmojiPickerView
import kotlinx.coroutines.launch
import java.io.File

/** What can be done with the selected message. A null action is not shown. */
class MenuActions(
    val react: ((String) -> Unit)? = null,
    val reply: (() -> Unit)? = null,
    val thread: (() -> Unit)? = null,
    val forward: (() -> Unit)? = null,
    val quoteToChat: (() -> Unit)? = null,
    val toggleSave: (() -> Unit)? = null,
    val quote: (() -> Unit)? = null,
    val copy: (() -> Unit)? = null,
    val edit: (() -> Unit)? = null,
    val download: (() -> Unit)? = null,
    val share: (() -> Unit)? = null,
    val info: (() -> Unit)? = null,
    val needsReply: (() -> Unit)? = null,
    val deleteForMe: () -> Unit,
    val unsend: (() -> Unit)? = null
)

private enum class Glyph { REPLY, THREAD, FORWARD, SAVE, QUOTE, COPY, EDIT, DOWNLOAD, SHARE, INFO, TRASH, UNSEND, PLUS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageMenu(
    sender: String,
    preview: String,
    mine: Boolean,
    saved: Boolean,
    myReaction: String?,
    quickReactions: List<String>,
    actions: MenuActions,
    onDismiss: () -> Unit
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var pickingEmoji by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }

    // Slides the menu away first, then does the action.
    fun finish(action: () -> Unit) {
        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss(); action() }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = Color(0xFF08080A),
        scrimColor = Color.Black.copy(alpha = 0.66f),
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        dragHandle = {
            Box(Modifier.padding(vertical = 8.dp).size(width = 38.dp, height = 4.dp).clip(CircleShape).background(Yellow.copy(alpha = 0.55f)))
        }
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            // The selected message
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                Column(
                    Modifier.widthIn(max = 290.dp).clip(RoundedCornerShape(18.dp)).background(Card)
                        .border(1.dp, Yellow.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(sender, color = Yellow, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text(preview, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            actions.react?.let { react ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp)).background(Segment)
                        .border(1.dp, Hairline, RoundedCornerShape(32.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    quickReactions.forEach { emoji -> ReactionButton(emoji, emoji == myReaction) { finish { react(emoji) } } }
                    val custom = myReaction?.takeIf { it !in quickReactions }
                    ReactionButton(custom, custom != null) { pickingEmoji = true }
                }
            }

            val primary = listOfNotNull(
                actions.reply?.let { Row4(Glyph.REPLY, "Reply", "Answer this message", it) },
                actions.thread?.let { Row4(Glyph.THREAD, "Thread", "Continue it as a discussion", it) },
                actions.forward?.let { Row4(Glyph.FORWARD, "Forward", "Send it to another chat", it) },
                actions.quoteToChat?.let { Row4(Glyph.QUOTE, "Quote into another chat", "Stage this quote in another chat", it) },
                actions.needsReply?.let { Row4(Glyph.INFO, "Needs reply", "Put it on their waiting list", it) },
                actions.toggleSave?.let { Row4(Glyph.SAVE, if (saved) "Remove from saved" else "Save message", if (saved) "Take off your bookmarks" else "Bookmark for later", it) }
            )
            if (primary.isNotEmpty()) Panel {
                primary.forEachIndexed { i, row ->
                    if (i > 0) Divider()
                    ActionRow(row.glyph, row.title, row.note, Yellow) { finish(row.action) }
                }
            }

            val compact = listOfNotNull(
                actions.copy?.let { Triple(Glyph.COPY, "Copy", it) },
                actions.edit?.let { Triple(Glyph.EDIT, "Edit", it) },
                actions.quote?.let { Triple(Glyph.QUOTE, "Quote", it) },
                actions.download?.let { Triple(Glyph.DOWNLOAD, "Download", it) },
                actions.share?.let { Triple(Glyph.SHARE, "Share", it) },
                actions.info?.let { Triple(Glyph.INFO, "Info", it) }
            )
            compact.chunked(4).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    group.forEach { (glyph, title, action) ->
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Card)
                                .border(1.dp, Hairline, RoundedCornerShape(16.dp))
                                .clickable { finish(action) }.heightIn(min = 52.dp).padding(horizontal = 2.dp, vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            GlyphIcon(glyph, Yellow)
                            Spacer(Modifier.height(3.dp))
                            Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                DangerButton(Glyph.TRASH, "Delete for me", Modifier.weight(1f)) { confirm = "delete" }
                if (actions.unsend != null) DangerButton(Glyph.UNSEND, "Unsend", Modifier.weight(1f)) { confirm = "unsend" }
            }
        }
    }

    if (pickingEmoji) Dialog(onDismissRequest = { pickingEmoji = false }) {
        Box(Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xFF111114)).border(1.dp, Yellow.copy(alpha = 0.35f), RoundedCornerShape(24.dp))) {
            AndroidView(
                modifier = Modifier.fillMaxSize().padding(8.dp),
                factory = { context ->
                    EmojiPickerView(ContextThemeWrapper(context, android.R.style.Theme_Material_NoActionBar)).apply {
                        setOnEmojiPickedListener { item ->
                            pickingEmoji = false
                            val react = actions.react
                            if (react != null) finish { react(item.emoji) }
                        }
                    }
                }
            )
        }
    }

    if (confirm.isNotEmpty()) {
        val unsending = confirm == "unsend"
        AlertDialog(
            onDismissRequest = { confirm = "" },
            containerColor = Color(0xFF17171A),
            title = { Text(if (unsending) "Unsend message?" else "Delete for you?", color = Color.White) },
            text = { Text(if (unsending) "It will be removed for everyone in this chat." else "Others in this chat will still see it.", color = Grey) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = ""
                    val action = if (unsending) actions.unsend else actions.deleteForMe
                    if (action != null) finish(action)
                }) { Text(if (unsending) "Unsend" else "Delete", color = Red, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { confirm = "" }) { Text("Cancel", color = Yellow) } }
        )
    }
}

private class Row4(val glyph: Glyph, val title: String, val note: String, val action: () -> Unit)

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Card).border(1.dp, Hairline, RoundedCornerShape(22.dp)),
        content = content
    )
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().padding(start = 56.dp).height(1.dp).background(Hairline))
}

@Composable
private fun ActionRow(glyph: Glyph, title: String, note: String, accent: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            GlyphIcon(glyph, accent)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = Color.White, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
            Text(note, color = Grey, fontSize = 11.sp, lineHeight = 14.sp)
        }
    }
}

@Composable
private fun DangerButton(glyph: Glyph, title: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.clip(RoundedCornerShape(16.dp)).background(Red.copy(alpha = 0.10f))
            .border(1.dp, Red.copy(alpha = 0.30f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlyphIcon(glyph, Red)
        Spacer(Modifier.width(8.dp))
        Text(title, color = Red, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** An emoji button that springs when pressed. With no emoji it shows a plus. */
@Composable
private fun ReactionButton(emoji: String?, selected: Boolean, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 1.35f else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "reaction"
    )
    Box(
        Modifier.size(44.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape)
            .background(if (selected) Yellow.copy(alpha = 0.25f) else Color.Transparent)
            .border(1.dp, if (selected) Yellow else Color.Transparent, CircleShape)
            .clickable(interactionSource = touch, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (emoji == null) GlyphIcon(Glyph.PLUS, Yellow) else Text(emoji, fontSize = 24.sp)
    }
}

@Composable
private fun GlyphIcon(glyph: Glyph, color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val u = size.width / 20f
        val pen = Stroke(width = 1.7f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun path(vararg points: Float) {
            val p = Path()
            p.moveTo(points[0] * u, points[1] * u)
            var i = 2
            while (i < points.size) { p.lineTo(points[i] * u, points[i + 1] * u); i += 2 }
            drawPath(p, color, style = pen)
        }
        fun box(x: Float, y: Float, w: Float, h: Float) =
            drawRoundRect(color, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(3f * u), style = pen)
        when (glyph) {
            Glyph.REPLY -> { path(8f, 4f, 3f, 9f, 8f, 14f); path(3f, 9f, 12f, 9f, 16f, 11f, 17f, 16f) }
            Glyph.FORWARD -> { path(12f, 4f, 17f, 9f, 12f, 14f); path(17f, 9f, 8f, 9f, 4f, 11f, 3f, 16f) }
            Glyph.THREAD -> { box(2f, 3f, 12f, 9f); path(17f, 8f, 18f, 8f, 18f, 15f, 16f, 15f, 16f, 18f, 13f, 15f, 8f, 15f) }
            Glyph.SAVE -> path(5f, 3f, 15f, 3f, 15f, 17f, 10f, 13f, 5f, 17f, 5f, 3f)
            Glyph.QUOTE -> { path(4f, 5f, 4f, 15f); path(8f, 6f, 17f, 6f); path(8f, 10f, 17f, 10f); path(8f, 14f, 13f, 14f) }
            Glyph.COPY -> { box(7f, 7f, 10f, 10f); path(4f, 12f, 3f, 12f, 3f, 3f, 12f, 3f, 12f, 4f) }
            Glyph.EDIT -> path(4f, 16f, 5f, 12f, 14f, 3f, 17f, 6f, 8f, 15f, 4f, 16f)
            Glyph.DOWNLOAD -> { path(10f, 3f, 10f, 13f); path(6f, 9f, 10f, 13f, 14f, 9f); path(4f, 17f, 16f, 17f) }
            Glyph.SHARE -> { path(10f, 13f, 10f, 3f); path(6f, 7f, 10f, 3f, 14f, 7f); path(6f, 10f, 4f, 10f, 4f, 17f, 16f, 17f, 16f, 10f, 14f, 10f) }
            Glyph.INFO -> { drawCircle(color, 7.5f * u, style = pen); path(10f, 9f, 10f, 14f); path(10f, 6f, 10f, 6.2f) }
            Glyph.TRASH -> { path(3f, 5f, 17f, 5f); path(7f, 5f, 8f, 3f, 12f, 3f, 13f, 5f); path(5f, 5f, 6f, 17f, 14f, 17f, 15f, 5f) }
            Glyph.UNSEND -> { path(7f, 3f, 3f, 7f, 7f, 11f); path(3f, 7f, 13f, 7f, 17f, 10f, 17f, 14f, 13f, 17f, 7f, 17f) }
            Glyph.PLUS -> { path(10f, 4f, 10f, 16f); path(4f, 10f, 16f, 10f) }
        }
    }
}

/* ---------- Files from messages ---------- */

private fun safeName(name: String) = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "file" }

private fun mimeOf(name: String) =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

/** Saves to Downloads/Ambra and returns a message for the screen. */
fun saveToDownloads(context: Context, name: String, bytes: ByteArray): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "Downloading needs Android 10 or newer."
    return try {
        val values = ContentValues()
        values.put(MediaStore.Downloads.DISPLAY_NAME, safeName(name))
        values.put(MediaStore.Downloads.MIME_TYPE, mimeOf(name))
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Ambra")
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return "Could not save the file."
        val stream = resolver.openOutputStream(uri) ?: return "Could not save the file."
        stream.use { it.write(bytes) }
        "Saved to Downloads/Ambra."
    } catch (_: Exception) {
        "Could not save the file."
    }
}

/** Opens the share screen for one file. Returns false if it could not. */
fun shareFile(context: Context, name: String, bytes: ByteArray): Boolean = try {
    val dir = File(context.cacheDir, "docs").apply { mkdirs() }
    val file = File(dir, safeName(name))
    file.writeBytes(bytes)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).setType(mimeOf(name)).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    AppLock.expectReturn()
    context.startActivity(Intent.createChooser(send, "Share"))
    true
} catch (_: Exception) {
    false
}

/* ---------- Message info ---------- */

@Composable
fun MessageInfoDialog(sentAt: String, people: List<Pair<String, String>>, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF17171A),
        title = { Text("Message info", color = Color.White) },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sent: $sentAt", color = Yellow, fontSize = 15.sp)
                people.forEach { (name, state) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(name, color = Color.White, fontSize = 15.sp)
                        Text(state, color = Grey, fontSize = 15.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done", color = Yellow) } }
    )
}
