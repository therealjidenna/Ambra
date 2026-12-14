package com.therealjidenna.ambra

import android.os.Bundle
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.*
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val Black = Color(0xFF000000)
private val Card = Color(0xFF1C1C1E)
private val Segment = Color(0xFF2C2C2E)
private val Yellow = Color(0xFFFFD60A)
private val Grey = Color(0xFF8E8E93)
private val Red = Color(0xFFFF453A)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent { AmbraApp() }
    }
}

enum class Method(val title: String) { PHONE("Phone"), EMAIL("Email"), PIN("PIN") }

/* ---------- Accounts (Firebase) ---------- */

// Firebase signs people in with an email, so phone and username accounts get an internal one.
private const val PHONE_DOMAIN = "@phone.ambra-fdbd0.firebaseapp.com"
private const val PIN_DOMAIN = "@pin.ambra-fdbd0.firebaseapp.com"

private fun loginEmail(method: Method, id: String): String = when (method) {
    Method.EMAIL -> id.trim()
    Method.PHONE -> id.replace(" ", "") + PHONE_DOMAIN
    Method.PIN -> id.trim().lowercase() + PIN_DOMAIN
}

private fun methodOf(user: FirebaseUser): Method {
    val email = user.email.orEmpty()
    return when {
        email.endsWith(PHONE_DOMAIN) -> Method.PHONE
        email.endsWith(PIN_DOMAIN) -> Method.PIN
        else -> Method.EMAIL
    }
}

private fun shownId(user: FirebaseUser): String =
    user.email.orEmpty().removeSuffix(PHONE_DOMAIN).removeSuffix(PIN_DOMAIN)

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        if (task.isSuccessful) cont.resume(task.result)
        else cont.resumeWithException(task.exception ?: Exception("Cancelled"))
    }
}

private fun friendly(e: Exception): String = when {
    e is FirebaseNetworkException -> "No internet connection."
    e is FirebaseTooManyRequestsException -> "Too many attempts. Wait a while and try again."
    e is FirebaseAuthUserCollisionException -> "That account already exists. Log in instead."
    e is FirebaseAuthWeakPasswordException -> "Choose a stronger password or PIN."
    e is FirebaseAuthInvalidUserException || e is FirebaseAuthInvalidCredentialsException ->
        "Wrong details. Check them and try again."
    e is FirebaseAuthException && e.errorCode == "ERROR_OPERATION_NOT_ALLOWED" ->
        "Email/Password sign-in is not turned on in Firebase."
    else -> e.localizedMessage ?: "Something went wrong."
}

/* ---------- Screens ---------- */

@Composable
fun AmbraApp() {
    val auth = remember { FirebaseAuth.getInstance() }
    var user by remember { mutableStateOf(auth.currentUser) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Black)
            .safeDrawingPadding()
    ) {
        val current = user
        if (current == null) {
            AuthScreen(auth) { user = auth.currentUser }
        } else {
            ChatsScreen(
                auth = auth,
                user = current,
                onSignedOut = { user = null }
            )
        }
    }
}

@Composable
private fun AuthScreen(auth: FirebaseAuth, onDone: () -> Unit) {
    var creating by rememberSaveable { mutableStateOf(true) }
    var method by rememberSaveable { mutableStateOf(Method.PHONE) }
    var name by rememberSaveable { mutableStateOf("") }
    var id by rememberSaveable { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val usesPassword = method == Method.EMAIL

    fun reset() {
        secret = ""
        confirm = ""
        error = ""
    }

    fun problem(): String {
        val value = id.trim()
        return when {
            creating && name.isBlank() -> "Enter your name."
            method == Method.PHONE && !value.replace(" ", "").matches(Regex("\\+[0-9]{10,15}")) ->
                "Start with your country code, e.g. +234."
            method == Method.EMAIL && !Patterns.EMAIL_ADDRESS.matcher(value).matches() ->
                "Enter a valid email address."
            method == Method.PIN && !value.matches(Regex("[A-Za-z0-9_]{3,20}")) ->
                "Username: 3 to 20 letters, numbers or _."
            usesPassword && creating && secret.length < 8 -> "Password needs at least 8 characters."
            usesPassword && secret.isEmpty() -> "Enter your password."
            !usesPassword && !secret.matches(Regex("[0-9]{6}")) -> "PIN must be 6 digits."
            creating && secret != confirm ->
                if (usesPassword) "Passwords don't match." else "PINs don't match."
            else -> ""
        }
    }

    fun submit() {
        error = problem()
        if (error.isNotEmpty()) return
        busy = true
        scope.launch {
            try {
                val email = loginEmail(method, id)
                if (creating) {
                    val result = auth.createUserWithEmailAndPassword(email, secret).await()
                    val profile = UserProfileChangeRequest.Builder().setDisplayName(name.trim()).build()
                    result.user?.updateProfile(profile)?.await()
                } else {
                    auth.signInWithEmailAndPassword(email, secret).await()
                }
                onDone()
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
        Spacer(Modifier.height(40.dp))
        Title(if (creating) "Create Account" else "Log In")
        Subtitle(if (creating) "Choose how you want to join Ambra." else "Welcome back to Ambra.")
        Spacer(Modifier.height(24.dp))

        SegmentedControl(method) {
            if (!busy) {
                method = it
                id = ""
                reset()
            }
        }
        Spacer(Modifier.height(20.dp))

        Group {
            if (creating) {
                Field(name, { name = it }, "Your name")
                Divider()
            }
            when (method) {
                Method.PHONE -> Field(id, { id = it }, "Phone number (+234...)", KeyboardType.Phone)
                Method.EMAIL -> Field(id, { id = it }, "Email address", KeyboardType.Email)
                Method.PIN -> Field(id, { id = it }, if (creating) "Pick a username" else "Username")
            }
        }
        Spacer(Modifier.height(16.dp))

        val keyboard = if (usesPassword) KeyboardType.Password else KeyboardType.NumberPassword
        Group {
            Field(secret, { secret = it }, if (usesPassword) "Password" else "6-digit PIN", keyboard, true)
            if (creating) {
                Divider()
                Field(confirm, { confirm = it }, if (usesPassword) "Confirm password" else "Confirm PIN", keyboard, true)
            }
        }

        ErrorText(error)
        Spacer(Modifier.height(20.dp))

        PrimaryButton(if (busy) "Please wait..." else "Continue", !busy) { submit() }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(
                if (creating) "Already have an account? Log in" else "New here? Create account",
                Yellow
            ) {
                if (!busy) {
                    creating = !creating
                    reset()
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ChatsScreen(auth: FirebaseAuth, user: FirebaseUser, onSignedOut: () -> Unit) {
    var deleting by remember { mutableStateOf(false) }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sync by remember { mutableStateOf("Connecting...") }
    val scope = rememberCoroutineScope()
    val method = methodOf(user)
    val name = user.displayName.orEmpty()
    val profile = remember(user.uid) {
        FirebaseFirestore.getInstance().collection("users").document(user.uid)
    }

    LaunchedEffect(user.uid) {
        sync = try {
            val data = mapOf("name" to name, "id" to shownId(user), "method" to method.name)
            val saved = withTimeoutOrNull(15_000) {
                profile.set(data, SetOptions.merge()).await()
                true
            }
            if (saved == true) "Profile saved online" else "Waiting for connection"
        } catch (e: Exception) {
            "Database error: ${e.localizedMessage}"
        }
    }

    fun delete() {
        if (secret.isEmpty()) {
            error = "Enter your ${if (method == Method.EMAIL) "password" else "PIN"}."
            return
        }
        busy = true
        scope.launch {
            try {
                val credential = EmailAuthProvider.getCredential(user.email.orEmpty(), secret)
                user.reauthenticate(credential).await()
                val removed = withTimeoutOrNull(15_000) {
                    profile.delete().await()
                    true
                }
                if (removed != true) throw Exception("Could not reach the database. Try again.")
                user.delete().await()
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
        TextButton("Log out", Yellow) {
            auth.signOut()
            onSignedOut()
        }
        Title("Chats")
        Subtitle("$name  •  ${shownId(user)}")
        Text(sync, color = Grey, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(120.dp))
        Text(
            "No chats yet.\nMessaging comes next.",
            color = Grey,
            fontSize = 17.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(120.dp))

        if (deleting) {
            Group {
                Field(
                    secret, { secret = it },
                    if (method == Method.EMAIL) "Password" else "6-digit PIN",
                    if (method == Method.EMAIL) KeyboardType.Password else KeyboardType.NumberPassword,
                    true
                )
            }
            ErrorText(error)
            TextButton(if (busy) "Deleting..." else "Permanently delete my account", Red) {
                if (!busy) delete()
            }
            TextButton("Cancel", Yellow) {
                if (!busy) {
                    deleting = false
                    secret = ""
                    error = ""
                }
            }
        } else {
            TextButton("Delete account", Red) { deleting = true }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/* ---------- iOS-style parts ---------- */

@Composable
private fun Modifier.tap(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        enabled = enabled,
        onClick = onClick
    )

@Composable
private fun Title(text: String) {
    Text(text, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun Subtitle(text: String) {
    Text(text, color = Grey, fontSize = 17.sp)
}

@Composable
private fun SegmentedControl(selected: Method, onSelect: (Method) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Card)
            .padding(3.dp)
    ) {
        Method.values().forEach { m ->
            val on = m == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) Yellow else Card)
                    .tap { onSelect(m) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(m.title, color = if (on) Black else Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Card),
        content = content
    )
}

@Composable
private fun Divider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .height(1.dp)
            .background(Segment)
    )
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    keyboard: KeyboardType = KeyboardType.Text,
    hidden: Boolean = false
) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = TextStyle(color = Color.White, fontSize = 17.sp),
        cursorBrush = SolidColor(Yellow),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { input ->
            Box(Modifier.padding(16.dp)) {
                if (value.isEmpty()) Text(placeholder, color = Grey, fontSize = 17.sp)
                input()
            }
        }
    )
}

@Composable
private fun ErrorText(text: String) {
    if (text.isNotEmpty()) {
        Text(text, color = Red, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp, top = 10.dp))
    }
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Yellow)
            .tap(enabled, onClick)
            .padding(vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = Black, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TextButton(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text,
        color = color,
        fontSize = 17.sp,
        modifier = Modifier
            .tap(onClick = onClick)
            .padding(vertical = 10.dp)
    )
}
