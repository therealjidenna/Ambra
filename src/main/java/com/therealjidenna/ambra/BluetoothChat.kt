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
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

private val AMBRA_BT_UUID: UUID = UUID.fromString("8e9f2c10-4b7a-4d3e-9a12-6c8f10293847")
private const val AMBRA_BT_SERVICE = "AmbraOfflineChat"

data class BtPeerDevice(
    val name: String,
    val address: String,
    val paired: Boolean
)

data class BtMessage(
    val id: String,
    val fromUid: String,
    val fromName: String,
    val text: String,
    val atMillis: Long
)

object BluetoothMesh {
    private var serverSocket: BluetoothServerSocket? = null
    private var activeSocket: BluetoothSocket? = null
    private var readerJob: Job? = null
    private var serverJob: Job? = null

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
        statusText = "Waiting for nearby friend to connect..."
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                val srv = bt.listenUsingRfcommWithServiceRecord(AMBRA_BT_SERVICE, AMBRA_BT_UUID)
                serverSocket = srv
                val client = srv.accept()
                srv.close()
                serverSocket = null
                attachSocket(context, me, client, scope)
            } catch (_: Exception) {
                if (!connected) {
                    withContext(Dispatchers.Main) {
                        statusText = "Stopped listening."
                    }
                }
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
                attachSocket(context, me, sock, scope)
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
        scope: CoroutineScope
    ) {
        activeSocket = socket
        val remoteDeviceName = runCatching { socket.remoteDevice?.name }.getOrNull().orEmpty()
        withContext(Dispatchers.Main) {
            connected = true
            peerName = remoteDeviceName.ifBlank { "Nearby Friend" }
            statusText = "Connected via Bluetooth"
        }

        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)

        val hello = JSONObject().apply {
            put("type", "hello")
            put("uid", me.uid)
            put("username", me.username)
            put("name", me.name)
        }.toString().toByteArray(Charsets.UTF_8)
        synchronized(output) {
            output.writeInt(hello.size)
            output.write(hello)
            output.flush()
        }

        readerJob = scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val len = input.readInt()
                    if (len <= 0 || len > 1_000_000) break
                    val buf = ByteArray(len)
                    input.readFully(buf)
                    val obj = JSONObject(String(buf, Charsets.UTF_8))
                    when (obj.optString("type")) {
                        "hello" -> {
                            val rUid = obj.optString("uid")
                            val rUser = obj.optString("username")
                            val rName = obj.optString("name").ifBlank { rUser.ifBlank { remoteDeviceName } }
                            val chatId = offlineChatId(me.uid, rUid)
                            val saved = LocalStore.load(context, me.uid, chatId).map { s ->
                                BtMessage(
                                    id = s.id,
                                    fromUid = s.from,
                                    fromName = if (s.from == me.uid) me.name else rName,
                                    text = String(s.data, Charsets.UTF_8),
                                    atMillis = s.atMillis
                                )
                            }
                            withContext(Dispatchers.Main) {
                                peerUid = rUid
                                peerUsername = rUser
                                if (rName.isNotBlank()) peerName = rName
                                liveMessages = saved
                            }
                        }
                        "msg" -> {
                            val msgId = obj.optString("id", UUID.randomUUID().toString())
                            val fromUid = obj.optString("fromUid")
                            val fromName = obj.optString("fromName", peerName)
                            val text = obj.optString("text")
                            val atMillis = obj.optLong("at", System.currentTimeMillis())
                            val chatId = offlineChatId(me.uid, fromUid.ifBlank { peerUid })
                            LocalStore.save(
                                context,
                                me.uid,
                                chatId,
                                StoredMessage(msgId, fromUid, atMillis, "text", text.toByteArray(Charsets.UTF_8))
                            )
                            val incoming = BtMessage(msgId, fromUid, fromName, text, atMillis)
                            withContext(Dispatchers.Main) {
                                if (liveMessages.none { it.id == msgId }) {
                                    liveMessages = liveMessages + incoming
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Connection closed
            } finally {
                withContext(Dispatchers.Main) {
                    connected = false
                    statusText = "Disconnected"
                }
            }
        }
    }

    fun sendMessage(context: Context, me: Me, text: String, scope: CoroutineScope) {
        val sock = activeSocket ?: return
        val clean = text.trim()
        if (clean.isEmpty()) return
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val chatId = offlineChatId(me.uid, peerUid)

        LocalStore.save(
            context,
            me.uid,
            chatId,
            StoredMessage(msgId, me.uid, now, "text", clean.toByteArray(Charsets.UTF_8))
        )
        val outgoing = BtMessage(msgId, me.uid, me.name, clean, now)
        liveMessages = liveMessages + outgoing

        scope.launch(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("type", "msg")
                    put("id", msgId)
                    put("fromUid", me.uid)
                    put("fromName", me.name)
                    put("text", clean)
                    put("at", now)
                }.toString().toByteArray(Charsets.UTF_8)
                val out = DataOutputStream(sock.outputStream)
                synchronized(out) {
                    out.writeInt(payload.size)
                    out.write(payload)
                    out.flush()
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    connected = false
                    statusText = "Send failed — connection lost."
                }
            }
        }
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
        stopServerOnly()
        readerJob?.cancel()
        readerJob = null
        runCatching { activeSocket?.close() }
        activeSocket = null
        connected = false
        peerName = ""
        peerUid = ""
        peerUsername = ""
        liveMessages = emptyList()
        statusText = "Not connected"
    }
}

@SuppressLint("MissingPermission")
@Composable
fun BluetoothScreen(me: Me, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasPerms by remember { mutableStateOf(BluetoothMesh.hasPermissions(context)) }
    var devices by remember { mutableStateOf(listOf<BtPeerDevice>()) }
    var scanning by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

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

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Card)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LinkButton("Back") {
                BluetoothMesh.disconnect()
                onBack()
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (BluetoothMesh.connected) BluetoothMesh.peerName.ifBlank { "Offline Peer" }
                    else "Bluetooth Offline Chat",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (BluetoothMesh.connected && BluetoothMesh.peerUsername.isNotEmpty())
                        "@${BluetoothMesh.peerUsername}  •  Offline"
                    else
                        BluetoothMesh.statusText,
                    color = if (BluetoothMesh.connected) Yellow else Grey,
                    fontSize = 13.sp
                )
            }
            if (BluetoothMesh.connected) {
                LinkButton("Disconnect", Red) { BluetoothMesh.disconnect() }
            }
        }

        if (!hasPerms) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(20.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Title("Bluetooth Access")
                Subtitle("Allow nearby Bluetooth access so you can chat with friends without internet.")
                Spacer(Modifier.height(20.dp))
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
                Text(
                    "Chat directly phone-to-phone over Bluetooth with no internet required. One person taps Host, and the other taps a device below.",
                    color = Grey,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(Modifier.weight(1f)) {
                        PrimaryButton("Host / Listen", true) {
                            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
                            }
                            discoverableLauncher.launch(intent)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                LinkButton(if (scanning) "Scanning nearby..." else "Scan for nearby phones", Yellow) {
                    if (!scanning) startScan()
                }
                Spacer(Modifier.height(12.dp))
                Text("Available & Paired Phones", color = Grey, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))

                if (devices.isEmpty()) {
                    Text(
                        "No Bluetooth devices found yet. Turn on Bluetooth on both phones and tap Scan.",
                        color = Grey,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(top = 24.dp)
                    )
                } else {
                    LazyColumn(Modifier.weight(1f)) {
                        items(devices, key = { it.address }) { dev ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .tap { BluetoothMesh.connectTo(context, me, dev.address, scope) }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(dev.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        if (dev.paired) "Paired  •  ${dev.address}" else dev.address,
                                        color = Grey,
                                        fontSize = 13.sp
                                    )
                                }
                                Text("Connect", color = Yellow, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Line()
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(BluetoothMesh.liveMessages, key = { it.id }) { msg ->
                    val mine = msg.fromUid == me.uid
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (mine) Alignment.End else Alignment.Start
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 280.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (mine) Yellow else Card)
                                .padding(12.dp)
                        ) {
                            Text(
                                msg.text,
                                color = if (mine) Black else Color.White,
                                fontSize = 16.sp
                            )
                        }
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Card)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                    cursorBrush = SolidColor(Yellow),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Segment)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    decorationBox = { input ->
                        if (draft.isEmpty()) Text("Offline message", color = Grey, fontSize = 16.sp)
                        input()
                    }
                )
                Spacer(Modifier.width(8.dp))
                LinkButton("Send") {
                    if (draft.isNotBlank()) {
                        BluetoothMesh.sendMessage(context, me, draft, scope)
                        draft = ""
                    }
                }
            }
        }
    }
}
