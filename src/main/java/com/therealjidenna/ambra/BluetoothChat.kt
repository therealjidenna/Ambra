package com.therealjidenna.ambra

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID

private val AMBRA_BT_UUID: UUID = UUID.fromString("8e9f2c10-4b7a-4d3e-9a12-6c8f10293847")
private const val AMBRA_BT_SERVICE = "AmbraOfflineChat"
private const val MAX_BT_PHOTO_BYTES = 600_000
private const val MAX_BT_AUDIO_BYTES = 750_000
private val BT_REACTIONS = listOf("👍", "❤️", "😂", "😮", "🔥")

data class BtPeerDevice(
    val name: String,
    val address: String,
    val paired: Boolean
)

data class BtMessage(
    val id: String,
    val fromUid: String,
    val fromName: String,
    val kind: String = "text",
    val text: String = "",
    val mediaBytes: ByteArray? = null,
    val photo: Bitmap? = null,
    val reactions: Map<String, String> = emptyMap(),
    val atMillis: Long = 0L
)

private fun btDecodePhoto(bytes: ByteArray, sample: Int = 2): Bitmap? {
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private fun btShrinkPhoto(bytes: ByteArray): ByteArray? {
    var sample = 1
    while (sample <= 16) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth / sample <= 1024 && bounds.outHeight / sample <= 1024) break
        sample *= 2
    }
    val raw = btDecodePhoto(bytes, sample) ?: return null
    val longest = maxOf(raw.width, raw.height)
    val scaled = if (longest > 1024) {
        val ratio = 1024f / longest
        Bitmap.createScaledBitmap(
            raw,
            (raw.width * ratio).toInt().coerceAtLeast(1),
            (raw.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    } else {
        raw
    }
    var quality = 80
    val out = ByteArrayOutputStream()
    while (quality >= 35) {
        out.reset()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (out.size() <= MAX_BT_PHOTO_BYTES) break
        quality -= 10
    }
    if (scaled !== raw) raw.recycle()
    if (out.size() > MAX_BT_PHOTO_BYTES) return null
    return out.toByteArray()
}

private const val MAX_BT_GUESTS = 4

/** One phone connected to this phone. The remote phone is the room host when [remoteIsHost] is true. */
private class BtPeer(
    val socket: BluetoothSocket,
    val deviceName: String,
    val remoteIsHost: Boolean
) {
    @Volatile var uid: String = ""
    @Volatile var name: String = ""
    @Volatile var username: String = ""
    val lock = Any()
}

object BluetoothMesh {
    private var serverSocket: BluetoothServerSocket? = null
    private var serverJob: Job? = null
    private val peers = java.util.concurrent.CopyOnWriteArrayList<BtPeer>()
    private val readerJobs = java.util.concurrent.CopyOnWriteArrayList<Job>()

    @Volatile
    private var hostingWanted = false

    @Volatile
    private var roomId = ""

    private val _connected = mutableStateOf(false)
    var connected: Boolean
        get() = _connected.value
        private set(value) { _connected.value = value }

    private val _peerName = mutableStateOf("")
    var peerName: String
        get() = _peerName.value
        private set(value) { _peerName.value = value }

    private val _peerUid = mutableStateOf("")
    var peerUid: String
        get() = _peerUid.value
        private set(value) { _peerUid.value = value }

    private val _peerUsername = mutableStateOf("")
    var peerUsername: String
        get() = _peerUsername.value
        private set(value) { _peerUsername.value = value }

    private val _statusText = mutableStateOf("Not connected")
    var statusText: String
        get() = _statusText.value
        private set(value) { _statusText.value = value }

    private val _liveMessages = mutableStateOf(listOf<BtMessage>())
    var liveMessages: List<BtMessage>
        get() = _liveMessages.value
        private set(value) { _liveMessages.value = value }

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }

    fun hasPermissions(context: Context): Boolean =
        requiredPermissions().all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    fun adapter(context: Context): BluetoothAdapter? {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter
    }

    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<BtPeerDevice> {
        val bt = adapter(context) ?: return emptyList()
        if (!hasPermissions(context)) return emptyList()
        return bt.bondedDevices.orEmpty().map { dev ->
            BtPeerDevice(
                name = dev.name ?: "Unknown device",
                address = dev.address,
                paired = true
            )
        }
    }

    private fun roomFor(uid: String) = "bt_room_$uid"

    private fun chatIdFor(me: Me): String =
        roomId.ifBlank { offlineChatId(me.uid, peerUid) }

    /** Recomputes what the screen shows from the phones that are connected right now. */
    private suspend fun refresh() {
        withContext(Dispatchers.Main) {
            val list = peers.toList()
            connected = list.isNotEmpty()
            if (list.isEmpty()) {
                peerName = ""
                peerUid = ""
                peerUsername = ""
            } else if (hostingWanted && list.size > 1) {
                peerName = "Room of ${list.size + 1} people"
                peerUid = ""
                peerUsername = ""
                statusText = list.joinToString(", ") { it.name.ifBlank { it.deviceName.ifBlank { "Friend" } } }
            } else {
                val first = list[0]
                peerName = first.name.ifBlank { first.deviceName.ifBlank { "Nearby Friend" } }
                peerUid = first.uid
                peerUsername = first.username
                statusText = "Connected via Bluetooth"
            }
        }
    }

    private fun writePacket(peer: BtPeer, json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        synchronized(peer.lock) {
            val out = DataOutputStream(peer.socket.outputStream)
            out.writeInt(bytes.size)
            out.write(bytes)
            out.flush()
        }
    }

    private fun dropPeer(peer: BtPeer): Boolean {
        val removed = peers.remove(peer)
        runCatching { peer.socket.close() }
        return removed
    }

    private fun relayToOthers(from: BtPeer, json: JSONObject) {
        if (!hostingWanted) return
        for (other in peers) {
            if (other !== from) runCatching { writePacket(other, json) }
        }
    }

    /** Opens a room: up to [MAX_BT_GUESTS] phones can connect, and this phone passes messages between them. */
    @SuppressLint("MissingPermission")
    fun startHosting(context: Context, me: Me, scope: CoroutineScope) {
        val bt = adapter(context)
        if (bt == null) {
            statusText = "Bluetooth is not supported on this phone."
            return
        }
        if (!bt.isEnabled) {
            statusText = "Turn on Bluetooth first."
            return
        }
        stopServerOnly()
        hostingWanted = true
        roomId = roomFor(me.uid)
        if (peers.isEmpty()) statusText = "Waiting for nearby friends to connect..."
        serverJob = scope.launch(Dispatchers.IO) {
            var opened: BluetoothServerSocket? = null
            try {
                val srv = bt.listenUsingRfcommWithServiceRecord(AMBRA_BT_SERVICE, AMBRA_BT_UUID)
                opened = srv
                serverSocket = srv
                while (peers.size < MAX_BT_GUESTS) {
                    val client = srv.accept()
                    runCatching { attachSocket(context, me, client, scope, remoteIsHost = false) }
                }
            } catch (_: Exception) {
                if (peers.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (!connected) statusText = "Stopped listening."
                    }
                }
            } finally {
                runCatching { opened?.close() }
                if (serverSocket === opened) serverSocket = null
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun connectTo(context: Context, me: Me, address: String, scope: CoroutineScope) {
        val bt = adapter(context)
        if (bt == null || !bt.isEnabled) {
            statusText = "Turn on Bluetooth first."
            return
        }
        disconnect()
        statusText = "Connecting..."
        scope.launch(Dispatchers.IO) {
            try {
                bt.cancelDiscovery()
                val device: BluetoothDevice = bt.getRemoteDevice(address)
                val sock = device.createRfcommSocketToServiceRecord(AMBRA_BT_UUID)
                sock.connect()
                attachSocket(context, me, sock, scope, remoteIsHost = true)
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    connected = false
                    statusText = "Could not connect. Make sure friend tapped 'Host / Listen'."
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun attachSocket(
        context: Context,
        me: Me,
        socket: BluetoothSocket,
        scope: CoroutineScope,
        remoteIsHost: Boolean
    ) {
        val deviceName = runCatching { socket.remoteDevice?.name }.getOrNull().orEmpty()
        val peer = BtPeer(socket, deviceName, remoteIsHost)
        peers.add(peer)
        refresh()

        val input = DataInputStream(socket.inputStream)
        try {
            writePacket(
                peer,
                JSONObject().apply {
                    put("type", "hello")
                    put("uid", me.uid)
                    put("username", me.username)
                    put("name", me.name)
                    put("host", hostingWanted)
                }
            )
        } catch (_: Exception) {
            dropPeer(peer)
            refresh()
            return
        }

        val job = scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val len = input.readInt()
                    if (len <= 0 || len > 2_500_000) break
                    val buf = ByteArray(len)
                    input.readFully(buf)
                    val obj = JSONObject(String(buf, Charsets.UTF_8))
                    when (obj.optString("type")) {
                        "hello" -> {
                            val rUid = obj.optString("uid")
                            val rUser = obj.optString("username")
                            val rName = obj.optString("name").ifBlank { rUser.ifBlank { deviceName } }
                            peer.uid = rUid
                            peer.username = rUser
                            peer.name = rName
                            if (remoteIsHost) roomId = roomFor(rUid)
                            val ids = listOf(roomId, offlineChatId(me.uid, rUid)).filter { it.isNotBlank() }.distinct()
                            val saved = ids.flatMap { id ->
                                LocalStore.load(context, me.uid, id).map { st ->
                                    val sender = if (st.from == me.uid) me.name else if (st.from == rUid) rName else "Friend"
                                    when (st.kind) {
                                        "photo" -> BtMessage(
                                            id = st.id,
                                            fromUid = st.from,
                                            fromName = sender,
                                            kind = "photo",
                                            mediaBytes = st.data,
                                            photo = btDecodePhoto(st.data, 2),
                                            atMillis = st.atMillis
                                        )
                                        "audio" -> BtMessage(
                                            id = st.id,
                                            fromUid = st.from,
                                            fromName = sender,
                                            kind = "audio",
                                            text = "Voice note",
                                            mediaBytes = st.data,
                                            atMillis = st.atMillis
                                        )
                                        else -> BtMessage(
                                            id = st.id,
                                            fromUid = st.from,
                                            fromName = sender,
                                            kind = "text",
                                            text = String(st.data, Charsets.UTF_8),
                                            atMillis = st.atMillis
                                        )
                                    }
                                }
                            }.distinctBy { it.id }.sortedBy { it.atMillis }
                            withContext(Dispatchers.Main) {
                                if (liveMessages.isEmpty()) liveMessages = saved
                            }
                            refresh()
                        }
                        "msg" -> {
                            val msgId = obj.optString("id", UUID.randomUUID().toString())
                            val fromUid = obj.optString("fromUid")
                            val fromName = obj.optString("fromName", peer.name)
                            val kind = obj.optString("kind", "text")
                            val text = obj.optString("text")
                            val mediaB64 = obj.optString("media")
                            val atMillis = obj.optLong("at", System.currentTimeMillis())
                            val chatId = roomId.ifBlank { offlineChatId(me.uid, fromUid.ifBlank { peer.uid }) }
                            val duplicate = withContext(Dispatchers.Main) { liveMessages.any { it.id == msgId } }
                            if (!duplicate) {
                                val mediaBytes = if (mediaB64.isNotEmpty()) {
                                    runCatching { Base64.decode(mediaB64, Base64.NO_WRAP) }.getOrNull()
                                } else {
                                    null
                                }
                                val storeBytes = mediaBytes ?: text.toByteArray(Charsets.UTF_8)
                                LocalStore.save(
                                    context,
                                    me.uid,
                                    chatId,
                                    StoredMessage(msgId, fromUid, atMillis, kind, storeBytes)
                                )
                                val bmp = if (kind == "photo" && mediaBytes != null) btDecodePhoto(mediaBytes, 2) else null
                                val incoming = BtMessage(
                                    id = msgId,
                                    fromUid = fromUid,
                                    fromName = fromName,
                                    kind = kind,
                                    text = if (kind == "audio") "Voice note" else text,
                                    mediaBytes = mediaBytes,
                                    photo = bmp,
                                    atMillis = atMillis
                                )
                                withContext(Dispatchers.Main) {
                                    if (liveMessages.none { it.id == msgId }) {
                                        liveMessages = liveMessages + incoming
                                    }
                                }
                                relayToOthers(peer, obj)
                            }
                        }
                        "react" -> {
                            val msgId = obj.optString("msgId")
                            val fromUid = obj.optString("fromUid")
                            val emoji = obj.optString("emoji")
                            withContext(Dispatchers.Main) {
                                liveMessages = liveMessages.map { m ->
                                    if (m.id != msgId) m
                                    else {
                                        val next = if (emoji.isEmpty()) m.reactions - fromUid
                                        else m.reactions + (fromUid to emoji)
                                        m.copy(reactions = next)
                                    }
                                }
                            }
                            relayToOthers(peer, obj)
                        }
                    }
                }
            } catch (_: Exception) {
                // Connection closed
            } finally {
                withContext(NonCancellable) {
                    val removed = dropPeer(peer)
                    if (removed) {
                        refresh()
                        withContext(Dispatchers.Main) {
                            if (peers.isEmpty()) {
                                statusText = if (hostingWanted) "Waiting for nearby friends to connect..." else "Disconnected"
                            }
                        }
                        if (hostingWanted && serverSocket == null && peers.size < MAX_BT_GUESTS) {
                            startHosting(context, me, scope)
                        }
                    }
                }
            }
        }
        readerJobs.add(job)
    }

    fun sendText(context: Context, me: Me, text: String, scope: CoroutineScope) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        sendPacket(context, me, "text", clean, null, scope)
    }

    fun sendMedia(context: Context, me: Me, kind: String, bytes: ByteArray, scope: CoroutineScope) {
        sendPacket(context, me, kind, if (kind == "audio") "Voice note" else "", bytes, scope)
    }

    private fun sendPacket(
        context: Context,
        me: Me,
        kind: String,
        text: String,
        mediaBytes: ByteArray?,
        scope: CoroutineScope
    ) {
        val targets = peers.toList()
        if (targets.isEmpty()) return
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val chatId = chatIdFor(me)
        val storeBytes = mediaBytes ?: text.toByteArray(Charsets.UTF_8)

        LocalStore.save(
            context,
            me.uid,
            chatId,
            StoredMessage(msgId, me.uid, now, kind, storeBytes)
        )
        val bmp = if (kind == "photo" && mediaBytes != null) btDecodePhoto(mediaBytes, 2) else null
        val outgoing = BtMessage(
            id = msgId,
            fromUid = me.uid,
            fromName = me.name,
            kind = kind,
            text = text,
            mediaBytes = mediaBytes,
            photo = bmp,
            atMillis = now
        )
        liveMessages = liveMessages + outgoing

        scope.launch(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("type", "msg")
                put("id", msgId)
                put("fromUid", me.uid)
                put("fromName", me.name)
                put("kind", kind)
                put("text", text)
                if (mediaBytes != null) {
                    put("media", Base64.encodeToString(mediaBytes, Base64.NO_WRAP))
                }
                put("at", now)
            }
            var failed = false
            for (target in targets) {
                try {
                    writePacket(target, payload)
                } catch (_: Exception) {
                    failed = true
                    dropPeer(target)
                }
            }
            if (failed) {
                refresh()
                withContext(Dispatchers.Main) {
                    if (peers.isEmpty()) statusText = "Send failed — connection lost."
                }
            }
        }
    }

    fun toggleReaction(me: Me, msgId: String, emoji: String, scope: CoroutineScope) {
        val target = liveMessages.firstOrNull { it.id == msgId } ?: return
        val current = target.reactions[me.uid]
        val nextEmoji = if (current == emoji) "" else emoji
        liveMessages = liveMessages.map { m ->
            if (m.id != msgId) m
            else {
                val updated = if (nextEmoji.isEmpty()) m.reactions - me.uid else m.reactions + (me.uid to nextEmoji)
                m.copy(reactions = updated)
            }
        }
        val targets = peers.toList()
        if (targets.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val packet = JSONObject().apply {
                put("type", "react")
                put("msgId", msgId)
                put("fromUid", me.uid)
                put("emoji", nextEmoji)
            }
            for (t in targets) runCatching { writePacket(t, packet) }
        }
    }

    fun deleteLocalMessage(context: Context, me: Me, msgId: String) {
        LocalStore.remove(context, me.uid, chatIdFor(me), msgId)
        liveMessages = liveMessages.filterNot { it.id == msgId }
    }

    private fun offlineChatId(myUid: String, otherUid: String): String {
        if (otherUid.isBlank()) return "bt_offline_general"
        return listOf(myUid, otherUid).sorted().joinToString("_")
    }

    private fun stopServerOnly() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        serverJob?.cancel()
        serverJob = null
    }

    fun disconnect() {
        hostingWanted = false
        stopServerOnly()
        readerJobs.forEach { it.cancel() }
        readerJobs.clear()
        val old = peers.toList()
        peers.clear()
        old.forEach { runCatching { it.socket.close() } }
        roomId = ""
        connected = false
        peerName = ""
        peerUid = ""
        peerUsername = ""
        liveMessages = emptyList()
        statusText = "Not connected"
    }
}

@Composable
private fun RadarPulseBadge(active: Boolean) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Segment)
            .border(BorderStroke(1.dp, if (active) Yellow else Hairline), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(26.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val strokeColor = if (active) Yellow else Grey
            drawCircle(strokeColor.copy(alpha = 0.35f), radius = size.minDimension * 0.46f, center = center, style = Stroke(width = 1.4.dp.toPx()))
            drawCircle(strokeColor.copy(alpha = 0.65f), radius = size.minDimension * 0.28f, center = center, style = Stroke(width = 1.4.dp.toPx()))
            drawCircle(strokeColor, radius = size.minDimension * 0.12f, center = center)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@SuppressLint("MissingPermission")
@Composable
fun BluetoothScreen(me: Me, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var hasPerms by remember { mutableStateOf(BluetoothMesh.hasPermissions(context)) }
    var devices by remember { mutableStateOf(listOf<BtPeerDevice>()) }
    var scanning by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var selectedMsg by remember { mutableStateOf<BtMessage?>(null) }
    var viewingPhoto by remember { mutableStateOf<ByteArray?>(null) }

    var recording by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordFile by remember { mutableStateOf<File?>(null) }
    var playingMsgId by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    val listState = rememberLazyListState()

    fun stopPlayback() {
        runCatching {
            player?.stop()
            player?.release()
        }
        player = null
        playingMsgId = null
    }

    fun playAudio(msg: BtMessage) {
        val bytes = msg.mediaBytes ?: return
        if (playingMsgId == msg.id) {
            stopPlayback()
            return
        }
        stopPlayback()
        try {
            val temp = File.createTempFile("ambra_bt_play_", ".m4a", context.cacheDir)
            temp.writeBytes(bytes)
            val mp = MediaPlayer().apply {
                setDataSource(temp.absolutePath)
                prepare()
                start()
                setOnCompletionListener {
                    runCatching { release() }
                    runCatching { temp.delete() }
                    player = null
                    playingMsgId = null
                }
            }
            player = mp
            playingMsgId = msg.id
        } catch (_: Exception) {
            note = "Could not play voice note."
            playingMsgId = null
        }
    }

    fun startRecording() {
        if (recording) return
        note = ""
        try {
            val outFile = File.createTempFile("ambra_bt_voice_", ".m4a", context.cacheDir)
            @Suppress("DEPRECATION")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            recorder = mr
            recordFile = outFile
            recording = true
        } catch (_: Exception) {
            note = "Could not start recording."
            recording = false
        }
    }

    fun stopAndSendRecording() {
        if (!recording) return
        recording = false
        val mr = recorder
        val file = recordFile
        recorder = null
        recordFile = null
        runCatching {
            mr?.stop()
            mr?.release()
        }
        if (file == null || !file.exists()) return
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { file.readBytes() }
            file.delete()
            if (bytes.isEmpty() || bytes.size > MAX_BT_AUDIO_BYTES) {
                note = "Voice note too long or empty."
            } else {
                BluetoothMesh.sendMedia(context, me, "audio", bytes, scope)
            }
        }
    }

    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording() else note = "Microphone permission needed."
    }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        note = ""
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            val jpeg = withContext(Dispatchers.Default) { raw?.let { btShrinkPhoto(it) } }
            if (jpeg == null) {
                note = "Photo too large for Bluetooth."
            } else {
                BluetoothMesh.sendMedia(context, me, "photo", jpeg, scope)
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasPerms = BluetoothMesh.hasPermissions(context)
        if (hasPerms) {
            devices = BluetoothMesh.pairedDevices(context)
        }
    }

    val discoverableLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        BluetoothMesh.startHosting(context, me, scope)
    }

    LaunchedEffect(hasPerms) {
        if (hasPerms) {
            devices = BluetoothMesh.pairedDevices(context)
        }
    }

    DisposableEffect(hasPerms) {
        if (!hasPerms) return@DisposableEffect onDispose {}
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        val dev: BluetoothDevice? =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                            } else {
                                @Suppress("DEPRECATION")
                                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                            }
                        if (dev != null && !dev.address.isNullOrBlank()) {
                            val item = BtPeerDevice(
                                name = dev.name ?: "Nearby device",
                                address = dev.address,
                                paired = dev.bondState == BluetoothDevice.BOND_BONDED
                            )
                            if (devices.none { it.address == item.address }) {
                                devices = devices + item
                            }
                        }
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        scanning = false
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        context.registerReceiver(receiver, filter)
        onDispose {
            stopPlayback()
            runCatching {
                recorder?.stop()
                recorder?.release()
            }
            recordFile?.delete()
            runCatching { context.unregisterReceiver(receiver) }
            runCatching { BluetoothMesh.adapter(context)?.cancelDiscovery() }
        }
    }

    LaunchedEffect(BluetoothMesh.liveMessages.size) {
        if (BluetoothMesh.liveMessages.isNotEmpty()) {
            listState.animateScrollToItem(BluetoothMesh.liveMessages.size - 1)
        }
    }

    fun startScan() {
        val bt = BluetoothMesh.adapter(context) ?: return
        if (!bt.isEnabled) return
        devices = BluetoothMesh.pairedDevices(context)
        scanning = true
        bt.cancelDiscovery()
        bt.startDiscovery()
    }

    Column(Modifier.fillMaxSize().background(Black)) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Card)
                .border(BorderStroke(1.dp, Hairline))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Segment)
                    .border(BorderStroke(1.dp, Hairline), CircleShape)
                    .tap {
                        stopPlayback()
                        BluetoothMesh.disconnect()
                        onBack()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("\u2039", color = Color.White, fontSize = 22.sp)
            }
            Spacer(Modifier.width(12.dp))
            RadarPulseBadge(active = BluetoothMesh.connected || scanning)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (BluetoothMesh.connected) BluetoothMesh.peerName.ifBlank { "Offline Peer" }
                    else "BLUETOOTH BEAM",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = if (BluetoothMesh.connected) 0.sp else 2.sp
                )
                Text(
                    if (BluetoothMesh.connected && BluetoothMesh.peerUsername.isNotEmpty())
                        "@${BluetoothMesh.peerUsername}  •  RFCOMM Mesh"
                    else
                        BluetoothMesh.statusText,
                    color = if (BluetoothMesh.connected) Yellow else Grey,
                    fontSize = 12.sp
                )
            }
            if (BluetoothMesh.connected) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Segment)
                        .border(BorderStroke(1.dp, Red.copy(alpha = 0.45f)), RoundedCornerShape(16.dp))
                        .tap {
                            stopPlayback()
                            BluetoothMesh.disconnect()
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("End", color = Red, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (!hasPerms) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                RadarPulseBadge(active = false)
                Spacer(Modifier.height(16.dp))
                Title("Bluetooth Access")
                Subtitle("Allow nearby Bluetooth access so you can beam messages, photos & voice notes with zero internet.")
                Spacer(Modifier.height(24.dp))
                PrimaryButton("Enable Bluetooth Access", true) {
                    permLauncher.launch(BluetoothMesh.requiredPermissions())
                }
            }
            return
        }

        if (!BluetoothMesh.connected) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp)
            ) {
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Card)
                        .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(22.dp))
                        .padding(16.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "OFFLINE PEER ROOM • UP TO $MAX_BT_GUESTS GUESTS",
                            color = Yellow,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.5.sp
                        )
                        Text(
                            "Relay texts, shrunk photos, and AAC voice notes phone-to-phone. Host a room or tap a paired phone below to join.",
                            color = Grey,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        PrimaryButton("Host / Listen", true) {
                            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
                            }
                            discoverableLauncher.launch(intent)
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (scanning) "Radar scanning..." else "${devices.size} devices in range",
                                color = Grey,
                                fontSize = 12.sp
                            )
                            LinkButton(if (scanning) "Scanning..." else "Scan nearby", Yellow) {
                                if (!scanning) startScan()
                            }
                        }
                    }
                }

                Spacer(Modifier.height(18.dp))
                Text("AVAILABLE & PAIRED PHONES", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 2.sp)
                Spacer(Modifier.height(10.dp))

                if (devices.isEmpty()) {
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
                            "No Bluetooth devices found yet. Turn on Bluetooth on both phones and tap Scan.",
                            color = Grey,
                            fontSize = 14.sp
                        )
                    }
                } else {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(devices, key = { it.address }) { dev ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Card)
                                    .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(18.dp))
                                    .tap { BluetoothMesh.connectTo(context, me, dev.address, scope) }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(if (dev.paired) Yellow else Grey))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(dev.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        if (dev.paired) "Paired  •  ${dev.address}" else dev.address,
                                        color = Grey,
                                        fontSize = 12.sp
                                    )
                                }
                                Text("Beam", color = Yellow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        } else {
            viewingPhoto?.let { bytes ->
                PhotoViewer(bytes) { viewingPhoto = null }
            }

            val activeAction = selectedMsg
            if (activeAction != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Card)
                        .border(BorderStroke(1.dp, Yellow.copy(alpha = 0.35f)))
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BT_REACTIONS.forEach { emoji ->
                            Text(
                                emoji,
                                fontSize = 22.sp,
                                modifier = Modifier.tap {
                                    BluetoothMesh.toggleReaction(me, activeAction.id, emoji, scope)
                                    selectedMsg = null
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (activeAction.text.isNotEmpty() && activeAction.kind == "text") {
                            LinkButton("Copy", Yellow) {
                                clipboard.setText(AnnotatedString(activeAction.text))
                                selectedMsg = null
                            }
                            Spacer(Modifier.width(16.dp))
                        }
                        LinkButton("Delete", Red) {
                            if (playingMsgId == activeAction.id) stopPlayback()
                            BluetoothMesh.deleteLocalMessage(context, me, activeAction.id)
                            selectedMsg = null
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
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(BluetoothMesh.liveMessages, key = { it.id }) { msg ->
                    val mine = msg.fromUid == me.uid
                    val bubbleShape = RoundedCornerShape(
                        topStart = 20.dp,
                        topEnd = 20.dp,
                        bottomStart = if (mine) 20.dp else 6.dp,
                        bottomEnd = if (mine) 6.dp else 20.dp
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (mine) Alignment.End else Alignment.Start
                    ) {
                        if (!mine && msg.fromName.isNotBlank()) {
                            Text(
                                msg.fromName,
                                color = Grey,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .widthIn(max = 290.dp)
                                .clip(bubbleShape)
                                .background(if (mine) Yellow else Card)
                                .border(
                                    BorderStroke(1.dp, if (mine) Yellow else Hairline),
                                    bubbleShape
                                )
                                .combinedClickable(
                                    onClick = {
                                        val bytes = msg.mediaBytes
                                        if (msg.kind == "audio") playAudio(msg)
                                        else if (msg.kind == "photo" && bytes != null) viewingPhoto = bytes
                                    },
                                    onLongClick = { selectedMsg = msg }
                                )
                                .padding(if (msg.photo != null) 8.dp else 13.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val bmp = msg.photo
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Bluetooth Photo",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 260.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                    )
                                    Text(
                                        "BEAMED PHOTO • PHONE ONLY",
                                        color = if (mine) Black.copy(alpha = 0.72f) else Grey,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 1.sp
                                    )
                                }
                                if (msg.kind == "audio") {
                                    val isPlaying = playingMsgId == msg.id
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box(
                                            Modifier
                                                .size(26.dp)
                                                .clip(CircleShape)
                                                .background(if (mine) Black else Segment),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                if (isPlaying) "■" else "▶",
                                                color = if (mine) Yellow else Color.White,
                                                fontSize = 11.sp
                                            )
                                        }
                                        Text(
                                            if (isPlaying) "Stop voice note" else "Play voice note",
                                            color = if (mine) Black else Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                } else if (msg.text.isNotEmpty()) {
                                    Text(
                                        msg.text,
                                        color = if (mine) Black else Color.White,
                                        fontSize = 15.sp,
                                        lineHeight = 20.sp
                                    )
                                }
                            }
                        }
                        if (msg.reactions.isNotEmpty()) {
                            val grouped = msg.reactions.values.groupingBy { it }.eachCount()
                            Row(
                                modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                grouped.forEach { (emoji, count) ->
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Segment)
                                            .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(10.dp))
                                            .tap { BluetoothMesh.toggleReaction(me, msg.id, emoji, scope) }
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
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

            if (note.isNotEmpty()) {
                Text(
                    note,
                    color = Red,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }

            if (recording) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Segment)
                        .border(BorderStroke(1.dp, Red.copy(alpha = 0.5f)), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Red))
                    Text("Recording AAC voice beam...", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Segment)
                        .border(BorderStroke(1.dp, Hairline), CircleShape)
                        .tap { pickPhoto.launch("image/*") },
                    contentAlignment = Alignment.Center
                ) {
                    Text("+", color = Yellow, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(19.dp))
                        .background(Segment)
                        .border(BorderStroke(1.dp, if (recording) Red else Hairline), RoundedCornerShape(19.dp))
                        .tap {
                            if (recording) stopAndSendRecording()
                            else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                startRecording()
                            } else {
                                audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    Text(if (recording) "Stop" else "Mic", color = if (recording) Red else Yellow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                    cursorBrush = SolidColor(Yellow),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Segment)
                        .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    decorationBox = { input ->
                        if (draft.isEmpty()) Text("Beam offline note", color = Grey, fontSize = 15.sp)
                        input()
                    }
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (draft.isNotBlank()) Yellow else Segment)
                        .tap {
                            if (draft.isNotBlank()) {
                                BluetoothMesh.sendText(context, me, draft, scope)
                                draft = ""
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text("Send", color = if (draft.isNotBlank()) Black else Grey, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
