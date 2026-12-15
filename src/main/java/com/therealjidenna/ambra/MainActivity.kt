package com.therealjidenna.ambra

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.*
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { AmbraApp() }
    }

    override fun onStart() {
        super.onStart()
        AppState.foreground = true
    }

    override fun onStop() {
        AppState.foreground = false
        super.onStop()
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

fun methodOf(user: FirebaseUser): Method {
    val email = user.email.orEmpty()
    return when {
        email.endsWith(PHONE_DOMAIN) -> Method.PHONE
        email.endsWith(PIN_DOMAIN) -> Method.PIN
        else -> Method.EMAIL
    }
}

fun shownId(user: FirebaseUser): String =
    user.email.orEmpty().removeSuffix(PHONE_DOMAIN).removeSuffix(PIN_DOMAIN)

fun friendly(e: Exception): String = when {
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
    val context = LocalContext.current

    LaunchedEffect(user?.uid) {
        if (user != null) MessageWatcher.start(context)
    }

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
            key(current.uid) {
                HomeScreen(auth, current) { user = null }
            }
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
                Line()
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
                Line()
                Field(confirm, { confirm = it }, if (usesPassword) "Confirm password" else "Confirm PIN", keyboard, true)
            }
        }

        ErrorText(error)
        Spacer(Modifier.height(20.dp))

        PrimaryButton(if (busy) "Please wait..." else "Continue", !busy) { submit() }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            LinkButton(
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
