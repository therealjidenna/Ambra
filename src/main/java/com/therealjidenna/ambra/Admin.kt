package com.therealjidenna.ambra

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Admin tools.
 *
 * You become an admin by creating a document in the Firestore collection "admins" whose
 * document ID is your user ID. Nobody can create that document from the app.
 * A ban is a document in the collection "banned" whose ID is the banned user's ID.
 * The database rules lock banned users out of everything, even if the app is modified.
 */

/** True if this account has a document in the "admins" collection. */
suspend fun isAdmin(uid: String): Boolean = try {
    withTimeout(15_000) { db().collection("admins").document(uid).get().await().exists() }
} catch (_: Exception) {
    false
}

private data class ReportRow(
    val id: String,
    val reported: String,
    val username: String,
    val reason: String,
    val at: Long,
    val postId: String = "",
    val commentPath: String = ""
)

private data class BannedRow(val uid: String, val username: String, val reason: String)

private fun timeLabel(millis: Long): String =
    if (millis <= 0L) "just now" else SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(millis))

/** Shown instead of the app when this account is banned. */
@Composable
fun SuspendedScreen(auth: FirebaseAuth, onSignedOut: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Black)
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Card)
                .border(BorderStroke(1.dp, Red.copy(alpha = 0.45f)), RoundedCornerShape(24.dp))
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Account suspended", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "This account broke Ambra's rules and can no longer be used.",
                    color = Grey,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(24.dp))
                PrimaryButton("Log out", true) {
                    auth.signOut()
                    onSignedOut()
                }
            }
        }
    }
}

/** Watches for a ban on this account and swaps the app for the suspended screen. */
@Composable
fun BanGate(
    auth: FirebaseAuth,
    user: FirebaseUser,
    onSignedOut: () -> Unit,
    content: @Composable () -> Unit
) {
    var banned by remember { mutableStateOf(false) }
    DisposableEffect(user.uid) {
        val sub = db().collection("banned").document(user.uid)
            .addSnapshotListener { snap, _ ->
                if (snap != null) banned = snap.exists()
            }
        onDispose { sub.remove() }
    }
    if (banned) SuspendedScreen(auth, onSignedOut) else content()
}

@Composable
private fun AdminTabPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Yellow.copy(alpha = 0.16f) else Card)
            .border(
                BorderStroke(1.dp, if (selected) Yellow.copy(alpha = 0.55f) else Hairline),
                RoundedCornerShape(16.dp)
            )
            .tap(onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            label,
            color = if (selected) Yellow else Grey,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

@Composable
fun AdminScreen(me: Me, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var reports by remember { mutableStateOf(listOf<ReportRow>()) }
    var banned by remember { mutableStateOf(listOf<BannedRow>()) }
    var loading by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf("") }
    var confirmId by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<Person?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val bannedIds = banned.map { it.uid }.toSet()

    LaunchedEffect(refresh) {
        loading = true
        try {
            val reportDocs = withTimeout(20_000) {
                db().collection("reports")
                    .orderBy("createdAt", Query.Direction.DESCENDING)
                    .limit(50)
                    .get().await()
            }
            reports = reportDocs.documents.map { d ->
                ReportRow(
                    d.id,
                    d.getString("reported").orEmpty(),
                    d.getString("reportedUsername").orEmpty(),
                    d.getString("reason").orEmpty(),
                    d.getTimestamp("createdAt")?.toDate()?.time ?: 0L,
                    d.getString("chatId").orEmpty().let { if (it.startsWith("post:")) it.removePrefix("post:") else "" },
                    d.getString("chatId").orEmpty().let { if (it.startsWith("comment:")) it.removePrefix("comment:") else "" }
                )
            }
            val bannedDocs = withTimeout(20_000) { db().collection("banned").get().await() }
            banned = bannedDocs.documents.map { d ->
                BannedRow(d.id, d.getString("username").orEmpty(), d.getString("reason").orEmpty())
            }
        } catch (e: Exception) {
            note = "Could not load. ${e.localizedMessage}"
        }
        loading = false
    }

    fun ban(uid: String, username: String, reason: String) {
        if (uid.isEmpty()) {
            note = "This report has no user to ban."
            return
        }
        if (uid == me.uid) {
            note = "You can't ban yourself."
            return
        }
        scope.launch {
            try {
                withTimeout(20_000) {
                    db().collection("banned").document(uid).set(
                        mapOf(
                            "username" to username,
                            "reason" to reason,
                            "by" to me.uid,
                            "at" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                confirmId = ""
                note = "Banned @$username."
                refresh++
            } catch (e: Exception) {
                note = "Could not ban. ${e.localizedMessage}"
            }
        }
    }

    fun unban(uid: String, username: String) {
        scope.launch {
            try {
                withTimeout(20_000) { db().collection("banned").document(uid).delete().await() }
                note = "Unbanned @$username."
                refresh++
            } catch (e: Exception) {
                note = "Could not unban. ${e.localizedMessage}"
            }
        }
    }

    fun dismiss(reportId: String) {
        scope.launch {
            try {
                withTimeout(20_000) { db().collection("reports").document(reportId).delete().await() }
                refresh++
            } catch (e: Exception) {
                note = "Could not dismiss. ${e.localizedMessage}"
            }
        }
    }

    var postPreview by remember { mutableStateOf(mapOf<String, String>()) }

    var photoPosts by remember { mutableStateOf(setOf<String>()) }
    var viewingPhotos by remember { mutableStateOf("") }
    if (viewingPhotos.isNotEmpty()) PostPhotosDialog(viewingPhotos) { viewingPhotos = "" }

    fun viewPost(postId: String) {
        scope.launch {
            try {
                val doc = withTimeout(20_000) { db().collection("posts").document(postId).get().await() }
                val line = if (!doc.exists()) "This post was already removed."
                else doc.getString("text").orEmpty().ifBlank { "(photo only)" } +
                    if (doc.getString("photo").isNullOrEmpty()) "" else "\nPhotos: ${doc.getLong("count") ?: 1}"
                if (!doc.getString("photo").isNullOrEmpty()) photoPosts = photoPosts + postId
                postPreview = postPreview + (postId to line)
            } catch (e: Exception) {
                note = "Could not open the post. ${e.localizedMessage}"
            }
        }
    }

    fun removePost(postId: String, reportId: String) {
        scope.launch {
            try {
                withTimeout(30_000) {
                    deletePost(postId)
                }
                dismiss(reportId)
            } catch (e: Exception) {
                note = "Could not remove the post. ${e.localizedMessage}"
            }
        }
    }

    fun removeComment(path: String, reportId: String) {
        scope.launch {
            try {
                val (postId, commentId) = path.split('/', limit = 2)
                withTimeout(20_000) {
                    db().collection("posts").document(postId).collection("comments").document(commentId).delete().await()
                }
                dismiss(reportId)
            } catch (e: Exception) {
                note = "Could not remove the comment. ${e.localizedMessage}"
            }
        }
    }

    fun find() {
        found = null
        note = ""
        scope.launch {
            try {
                val person = findPerson(search)
                if (person == null) note = "No one has that PIN or username." else found = person
            } catch (e: Exception) {
                note = "Could not search. ${e.localizedMessage}"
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
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Card)
                    .border(BorderStroke(1.dp, Hairline), CircleShape)
                    .tap(onBack),
                contentAlignment = Alignment.Center
            ) { Text("\u2039", color = Color.White, fontSize = 22.sp) }
            Spacer(Modifier.width(14.dp))
            Column {
                Text("ADMINISTRATION", color = Grey, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                Text("Admin", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("Only admin accounts can open this.", color = Grey, fontSize = 13.sp, modifier = Modifier.padding(start = 52.dp))
        Spacer(Modifier.height(16.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AdminTabPill("Reports (${reports.size})", tab == 0) { tab = 0; confirmId = "" }
            AdminTabPill("Find user", tab == 1) { tab = 1; confirmId = "" }
            AdminTabPill("Banned (${banned.size})", tab == 2) { tab = 2; confirmId = "" }
        }
        if (note.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(note, color = Yellow, fontSize = 13.sp)
        }
        Spacer(Modifier.height(14.dp))

        when (tab) {
            0 -> {
                if (loading) {
                    Text("Loading...", color = Grey, fontSize = 14.sp)
                } else if (reports.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Card)
                            .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) { Text("No reports.", color = Grey, fontSize = 14.sp) }
                }
                reports.forEach { r ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Card)
                            .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
                            .padding(14.dp)
                    ) {
                        Text(
                            "@${r.username.ifBlank { "unknown" }}",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text("${r.reason}  •  ${timeLabel(r.at)}", color = Grey, fontSize = 13.sp)
                        if (r.postId.isNotEmpty()) {
                            postPreview[r.postId]?.let { Text(it, color = Color.White, fontSize = 14.sp) }
                            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                LinkButton("View post", Yellow) { viewPost(r.postId) }
                                if (r.postId in photoPosts) LinkButton("View photos", Yellow) { viewingPhotos = r.postId }
                                LinkButton("Remove post", Red) { removePost(r.postId, r.id) }
                            }
                        }
                        if (r.commentPath.isNotEmpty()) LinkButton("Remove comment", Red) { removeComment(r.commentPath, r.id) }
                        Spacer(Modifier.height(10.dp))
                        if (confirmId == r.id) {
                            Text("Ban @${r.username}?", color = Color.White, fontSize = 15.sp)
                            Spacer(Modifier.height(4.dp))
                            Row {
                                LinkButton("Ban", Red) { ban(r.reported, r.username, r.reason) }
                                Spacer(Modifier.width(20.dp))
                                LinkButton("Cancel", Grey) { confirmId = "" }
                            }
                        } else {
                            Row {
                                if (r.reported in bannedIds) {
                                    Text("Already banned", color = Grey, fontSize = 14.sp)
                                } else {
                                    LinkButton("Ban", Red) { confirmId = r.id }
                                }
                                Spacer(Modifier.width(20.dp))
                                LinkButton("Dismiss", Yellow) { dismiss(r.id) }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }

            1 -> {
                Group { Field(search, { search = it }, "PIN or username") }
                Spacer(Modifier.height(12.dp))
                PrimaryButton("Find", search.isNotBlank()) { find() }
                val person = found
                if (person != null) {
                    Spacer(Modifier.height(16.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Card)
                            .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
                            .padding(14.dp)
                    ) {
                        Text(
                            person.name,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text("@${person.username}", color = Grey, fontSize = 13.sp)
                        Spacer(Modifier.height(10.dp))
                        if (person.uid == me.uid) {
                            Text("This is you.", color = Grey, fontSize = 14.sp)
                        } else if (person.uid in bannedIds) {
                            Text("Banned", color = Red, fontSize = 14.sp)
                            Spacer(Modifier.height(4.dp))
                            LinkButton("Unban", Yellow) { unban(person.uid, person.username) }
                        } else if (confirmId == person.uid) {
                            Text("Ban @${person.username}?", color = Color.White, fontSize = 15.sp)
                            Spacer(Modifier.height(4.dp))
                            Row {
                                LinkButton("Ban", Red) {
                                    ban(person.uid, person.username, "Banned by admin")
                                }
                                Spacer(Modifier.width(20.dp))
                                LinkButton("Cancel", Grey) { confirmId = "" }
                            }
                        } else {
                            LinkButton("Ban", Red) { confirmId = person.uid }
                        }
                    }
                }
            }

            else -> {
                if (loading) {
                    Text("Loading...", color = Grey, fontSize = 14.sp)
                } else if (banned.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Card)
                            .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) { Text("No banned accounts.", color = Grey, fontSize = 14.sp) }
                }
                banned.forEach { b ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Card)
                            .border(BorderStroke(1.dp, Red.copy(alpha = 0.3f)), RoundedCornerShape(20.dp))
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "@${b.username.ifBlank { "unknown" }}",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (b.reason.isNotBlank()) {
                                Text(b.reason, color = Grey, fontSize = 13.sp)
                            }
                        }
                        LinkButton("Unban", Yellow) { unban(b.uid, b.username) }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}
