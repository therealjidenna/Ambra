package com.therealjidenna.ambra

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/* ---------- Shared data ---------- */

const val MAX_GROUP = 20

data class Me(val uid: String, val username: String, val name: String)

data class Person(val uid: String, val username: String, val name: String)

/** A one-to-one chat or a group. */
data class Convo(
    val id: String,
    val group: Boolean,
    val groupName: String,
    val admin: String,
    val members: List<String>,
    val names: Map<String, String>,
    val usernames: Map<String, String>
) {
    fun other(myUid: String): String = members.firstOrNull { it != myUid }.orEmpty()

    fun title(myUid: String): String =
        if (group) groupName else names[other(myUid)] ?: "Chat"
}

private class UsernameTaken : Exception("That username is taken. Try another.")

private val usernameRule = Regex("[a-z0-9_]{3,20}")

fun db() = FirebaseFirestore.getInstance()

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        if (task.isSuccessful) cont.resume(task.result)
        else cont.resumeWithException(task.exception ?: Exception("Cancelled"))
    }
}

private fun textMap(value: Any?): Map<String, String> =
    (value as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value.toString() }

fun convoFrom(doc: DocumentSnapshot) = Convo(
    id = doc.id,
    group = doc.getBoolean("isGroup") == true,
    groupName = doc.getString("groupName").orEmpty(),
    admin = doc.getString("admin").orEmpty(),
    members = (doc.get("members") as? List<*>).orEmpty().map { it.toString() },
    names = textMap(doc.get("names")),
    usernames = textMap(doc.get("usernames"))
)

/** Finds someone by exact username. Returns null if nobody has it. */
suspend fun findPerson(text: String): Person? {
    val wanted = text.trim().removePrefix("@").lowercase()
    if (!wanted.matches(usernameRule)) return null
    val found = withTimeout(20_000) {
        db().collection("usernames").document(wanted).get().await()
    }
    val uid = found.getString("uid") ?: return null
    return Person(uid, wanted, found.getString("name") ?: wanted)
}

fun leaveGroup(chat: Convo, myUid: String): Task<Void> {
    val changes = mutableMapOf<String, Any>("members" to FieldValue.arrayRemove(myUid))
    val remaining = chat.members - myUid
    if (chat.admin == myUid && remaining.isNotEmpty()) changes["admin"] = remaining.first()
    return db().collection("chats").document(chat.id).update(changes)
}

/* ---------- Username ---------- */

/** Reserves the username for this account and publishes its public key. */
private suspend fun claim(user: FirebaseUser, username: String): Me {
    val name = user.displayName.orEmpty().ifBlank { username }
    val publicKey = withContext(Dispatchers.Default) { Crypto.publicKey(user.uid) }
    val entry = db().collection("usernames").document(username)
    val profile = db().collection("users").document(user.uid)
    val claimed = withTimeout(20_000) {
        db().runTransaction { transaction ->
            val owner = transaction.get(entry).getString("uid")
            if (owner != null && owner != user.uid) {
                false
            } else {
                transaction.set(entry, mapOf("uid" to user.uid, "name" to name, "publicKey" to publicKey))
                transaction.set(profile, mapOf("name" to name, "username" to username), SetOptions.merge())
                true
            }
        }.await()
    }
    if (!claimed) throw UsernameTaken()
    return Me(user.uid, username, name)
}

@Composable
private fun UsernameScreen(
    auth: FirebaseAuth,
    user: FirebaseUser,
    onSignedOut: () -> Unit,
    onClaimed: (Me) -> Unit
) {
    var username by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun submit() {
        val wanted = username.trim().removePrefix("@").lowercase()
        if (!wanted.matches(usernameRule)) {
            error = "Username: 3 to 20 lowercase letters, numbers or _."
            return
        }
        error = ""
        busy = true
        scope.launch {
            try {
                val claimed = claim(user, wanted)
                onClaimed(claimed)
            } catch (e: UsernameTaken) {
                error = e.message ?: "That username is taken."
                busy = false
            } catch (e: Exception) {
                error = "Could not save username. ${e.localizedMessage}"
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(40.dp))
        Title("Choose a Username")
        Subtitle("Pick a unique username so friends can find you.")
        Spacer(Modifier.height(24.dp))
        Group { Field(username, { username = it }, "Username") }
        ErrorText(error)
        Spacer(Modifier.height(20.dp))
        PrimaryButton(if (busy) "Please wait..." else "Continue", !busy) { submit() }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            LinkButton("Log out") {
                auth.signOut()
                onSignedOut()
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun HomeScreen(auth: FirebaseAuth, user: FirebaseUser, onSignedOut: () -> Unit) {
    var me by remember { mutableStateOf<Me?>(null) }
    var needsName by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var attempt by remember { mutableStateOf(0) }
    var open by remember { mutableStateOf<Convo?>(null) }
    var newGroup by remember { mutableStateOf(false) }
    var showAccount by remember { mutableStateOf(false) }

    LaunchedEffect(user.uid, attempt) {
        error = ""
        try {
            val profile = withTimeout(20_000) {
                db().collection("users").document(user.uid).get().await()
            }
            val saved = profile.getString("username")
            val wanted = saved ?: if (methodOf(user) == Method.PIN) {
                user.email.orEmpty().substringBefore("@")
            } else {
                null
            }
            if (wanted != null) {
                me = claim(user, wanted)
            } else {
                needsName = true
            }
        } catch (e: UsernameTaken) {
            needsName = true
        } catch (e: Exception) {
            error = "Could not connect. ${e.localizedMessage}"
        }
    }

    val current = me
    val openChat = open
    when {
        current == null && needsName -> UsernameScreen(auth, user, onSignedOut) { me = it }
        current == null -> Column(
            Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (error.isEmpty()) {
                Text("Connecting...", color = Grey, fontSize = 17.sp)
            } else {
                ErrorText(error)
                LinkButton("Try again") { attempt++ }
                LinkButton("Log out") {
                    auth.signOut()
                    onSignedOut()
                }
            }
        }
        openChat != null -> key(openChat.id) {
            BackHandler { open = null }
            ChatScreen(current, openChat) { open = null }
        }
        newGroup -> {
            BackHandler { newGroup = false }
            NewGroupScreen(current, onBack = { newGroup = false }) {
                newGroup = false
                open = it
            }
        }
        showAccount -> {
            BackHandler { showAccount = false }
            AccountScreen(auth, user, current, onBack = { showAccount = false }, onSignedOut = onSignedOut)
        }
        else -> ChatListScreen(
            current,
            onAccount = { showAccount = true },
            onNewGroup = { newGroup = true },
            onOpen = { open = it }
        )
    }
}

/* ---------- Chat list ---------- */

@Composable
private fun ChatListScreen(
    me: Me,
    onAccount: () -> Unit,
    onNewGroup: () -> Unit,
    onOpen: (Convo) -> Unit
) {
    var search by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var chats by remember { mutableStateOf(listOf<Convo>()) }
    val scope = rememberCoroutineScope()

    DisposableEffect(me.uid) {
        val listener = db().collection("chats")
            .whereArrayContains("members", me.uid)
            .addSnapshotListener { snapshot, problem ->
                if (problem != null) {
                    error = "Could not load chats. Check your database rules."
                } else if (snapshot != null) {
                    chats = snapshot.documents
                        .sortedByDescending { it.getTimestamp("updatedAt")?.seconds ?: Long.MAX_VALUE }
                        .map { convoFrom(it) }
                }
            }
        onDispose { listener.remove() }
    }

    fun find() {
        error = ""
        busy = true
        scope.launch {
            try {
                val person = findPerson(search)
                if (person == null) {
                    error = "No one has that username."
                } else if (person.uid == me.uid) {
                    error = "That's your own username."
                } else {
                    val members = listOf(me.uid, person.uid).sorted()
                    onOpen(
                        Convo(
                            id = members.joinToString("_"),
                            group = false,
                            groupName = "",
                            admin = "",
                            members = members,
                            names = mapOf(me.uid to me.name, person.uid to person.name),
                            usernames = mapOf(me.uid to me.username, person.uid to person.username)
                        )
                    )
                }
            } catch (e: Exception) {
                error = "Could not search. Check your connection."
            }
            busy = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            LinkButton("Account", onClick = onAccount)
            LinkButton("New group", onClick = onNewGroup)
        }
        Title("Chats")
        Subtitle("@${me.username}")
        Spacer(Modifier.height(16.dp))
        Group { Field(search, { search = it }, "Friend's username") }
        LinkButton(if (busy) "Searching..." else "Start chat") { if (!busy) find() }
        ErrorText(error)
        Spacer(Modifier.height(12.dp))

        if (chats.isEmpty()) {
            Text(
                "No chats yet.",
                color = Grey,
                fontSize = 17.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 60.dp)
            )
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(chats, key = { it.id }) { chat ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .tap { onOpen(chat) }
                            .padding(vertical = 12.dp)
                    ) {
                        Text(chat.title(me.uid), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (chat.group) "Group  •  ${chat.members.size} members"
                            else "@${chat.usernames[chat.other(me.uid)].orEmpty()}",
                            color = Grey,
                            fontSize = 15.sp
                        )
                    }
                    Line()
                }
            }
        }
    }
}

/* ---------- New group ---------- */

@Composable
private fun NewGroupScreen(me: Me, onBack: () -> Unit, onCreated: (Convo) -> Unit) {
    var groupName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var people by remember { mutableStateOf(listOf<Person>()) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun add() {
        error = ""
        busy = true
        scope.launch {
            try {
                val person = findPerson(username)
                if (person == null) {
                    error = "No one has that username."
                } else if (person.uid == me.uid || people.any { it.uid == person.uid }) {
                    error = "Already in the group."
                } else if (people.size + 1 >= MAX_GROUP) {
                    error = "A group can have up to $MAX_GROUP people."
                } else {
                    people = people + person
                    username = ""
                }
            } catch (e: Exception) {
                error = "Could not search. Check your connection."
            }
            busy = false
        }
    }

    fun create() {
        if (groupName.isBlank()) {
            error = "Name your group."
            return
        }
        if (people.isEmpty()) {
            error = "Add at least one person."
            return
        }
        error = ""
        busy = true
        scope.launch {
            try {
                val document = db().collection("chats").document()
                val chat = Convo(
                    id = document.id,
                    group = true,
                    groupName = groupName.trim(),
                    admin = me.uid,
                    members = listOf(me.uid) + people.map { it.uid },
                    names = mapOf(me.uid to me.name) + people.associate { it.uid to it.name },
                    usernames = mapOf(me.uid to me.username) + people.associate { it.uid to it.username }
                )
                val data = mapOf(
                    "isGroup" to true,
                    "groupName" to chat.groupName,
                    "admin" to chat.admin,
                    "members" to chat.members,
                    "names" to chat.names,
                    "usernames" to chat.usernames,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                withTimeout(20_000) { document.set(data).await() }
                onCreated(chat)
            } catch (e: Exception) {
                error = "Could not create the group. ${e.localizedMessage}"
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        LinkButton("Back", onClick = onBack)
        Title("New Group")
        Spacer(Modifier.height(16.dp))
        Group { Field(groupName, { if (it.length <= 40) groupName = it }, "Group name") }
        Spacer(Modifier.height(16.dp))
        Group { Field(username, { username = it }, "Friend's username") }
        LinkButton("Add person") { if (!busy) add() }
        people.forEach { person ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${person.name}  @${person.username}", color = Color.White, fontSize = 16.sp)
                LinkButton("Remove", Red) { people = people - person }
            }
        }
        ErrorText(error)
        Spacer(Modifier.height(20.dp))
        PrimaryButton(if (busy) "Please wait..." else "Create group", !busy) { create() }
        Spacer(Modifier.height(24.dp))
    }
}

/* ---------- Account ---------- */

@Composable
private fun AccountScreen(
    auth: FirebaseAuth,
    user: FirebaseUser,
    me: Me,
    onBack: () -> Unit,
    onSignedOut: () -> Unit
) {
    val context = LocalContext.current
    var storageMode by remember { mutableStateOf(LocalStore.mode(context, me.uid)) }
    var clearedNote by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val usesPassword = methodOf(user) == Method.EMAIL
    val label = if (usesPassword) "Password" else "PIN"

    fun delete() {
        if (secret.isEmpty()) {
            error = "Enter your $label."
            return
        }
        busy = true
        scope.launch {
            try {
                val credential = EmailAuthProvider.getCredential(user.email.orEmpty(), secret)
                user.reauthenticate(credential).await()
                withTimeout(30_000) {
                    val mine = db().collection("chats").whereArrayContains("members", me.uid).get().await()
                    mine.documents.map { convoFrom(it) }.filter { it.group }.forEach {
                        leaveGroup(it, me.uid).await()
                    }
                    db().collection("usernames").document(me.username).delete().await()
                    db().collection("users").document(me.uid).delete().await()
                }
                user.delete().await()
                Crypto.deleteKey(me.uid)
                onSignedOut()
            } catch (e: Exception) {
                error = friendly(e)
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        LinkButton("Back", onClick = onBack)
        Title("Account")
        Subtitle("${me.name}  •  @${me.username}")
        Subtitle(shownId(user))

        Spacer(Modifier.height(24.dp))
        Text("Message Storage", color = Grey, fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Card)
                .padding(3.dp)
        ) {
            StorageMode.values().forEach { mode ->
                val on = mode == storageMode
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (on) Yellow else Card)
                        .tap {
                            storageMode = mode
                            LocalStore.setMode(context, me.uid, mode)
                            clearedNote = ""
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(mode.title, color = if (on) Black else Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (storageMode == StorageMode.CLOUD)
                "Cloud: encrypted messages stay saved on the server."
            else
                "Phone: messages are saved on this device and removed from the server once delivered.",
            color = Grey,
            fontSize = 13.sp
        )
        if (storageMode == StorageMode.PHONE) {
            LinkButton("Clear phone messages", Red) {
                LocalStore.clearAll(context, me.uid)
                clearedNote = "Phone messages cleared."
            }
            if (clearedNote.isNotEmpty()) {
                Text(clearedNote, color = Yellow, fontSize = 13.sp)
            }
        }

        Spacer(Modifier.height(28.dp))
        LinkButton("Log out") {
            auth.signOut()
            onSignedOut()
        }
        if (deleting) {
            Group {
                Field(
                    secret, { secret = it }, label,
                    if (usesPassword) KeyboardType.Password else KeyboardType.NumberPassword,
                    true
                )
            }
            ErrorText(error)
            LinkButton(if (busy) "Deleting..." else "Permanently delete my account", Red) {
                if (!busy) delete()
            }
            LinkButton("Cancel") {
                if (!busy) {
                    deleting = false
                    secret = ""
                    error = ""
                }
            }
        } else {
            LinkButton("Delete account", Red) { deleting = true }
        }
        Spacer(Modifier.height(24.dp))
    }
}
