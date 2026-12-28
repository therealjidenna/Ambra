package com.therealjidenna.ambra

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Patterns
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.*
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppSettings.applyScreenshotBlock(this, window)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (AppLock.isEnabled(this)) AppLock.locked = true
        setContent { AmbraApp() }
    }

    override fun onStart() {
        super.onStart()
        AppState.foreground = true
        AppLock.onAppStart(this)
        Presence.foreground(this)
    }

    override fun onStop() {
        AppState.foreground = false
        AppLock.onAppStop()
        Presence.background(this)
        super.onStop()
    }
}

enum class Method(val title: String) { PHONE("Phone"), EMAIL("Email"), PIN("PIN") }

/* ---------- Accounts (Firebase) ---------- */

// Firebase signs people in with an email, so phone and username accounts get an internal one.
private const val PHONE_DOMAIN = "@phone.ambra-fdbd0.firebaseapp.com"
private const val PIN_DOMAIN = "@pin.ambra-fdbd0.firebaseapp.com"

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

/* ---------- Design Tokens (Ambra Shell) ---------- */

private object AmbraAuthTokens {
    val GraphiteSurface = Color(0xFF0E0F12)
    val CharcoalPill = Color(0xFF17181D)
    val HairlineBorder = Color(0x1FFFFFFF)
    val ActiveYellowBorder = Color(0x66F5C400)
    val SilverMuted = Color(0xFF9A9FA8)
    val NoticeBg = Color(0x1AF5C400)
}

/* ---------- Screens ---------- */

@Composable
fun AmbraApp() {
    val auth = remember { FirebaseAuth.getInstance() }
    var user by remember { mutableStateOf(auth.currentUser) }
    val context = LocalContext.current

    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            user = firebaseAuth.currentUser
        }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }

    LaunchedEffect(user?.uid) {
        if (user != null) {
            MessageWatcher.start(context)
            Presence.foreground(context)
        }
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
                BanGate(auth, current, onSignedOut = { user = null }) {
                    HomeScreen(auth, current) { user = null }
                }
            }
            val activity = context as? FragmentActivity
            if (AppLock.locked && activity != null) LockOverlay(activity)
        }
    }
}

@Composable
private fun AmbraMarkHeader(creating: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(AmbraAuthTokens.CharcoalPill)
                    .border(BorderStroke(1.dp, AmbraAuthTokens.ActiveYellowBorder), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(18.dp)) {
                    drawCircle(
                        color = Yellow,
                        radius = size.minDimension * 0.42f,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawLine(
                        color = Yellow,
                        start = Offset(size.width * 0.5f, size.height * 0.16f),
                        end = Offset(size.width * 0.5f, size.height * 0.84f),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
            Text(
                text = "AMBRA",
                color = Yellow,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 3.sp
            )
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(AmbraAuthTokens.CharcoalPill)
                    .border(BorderStroke(1.dp, AmbraAuthTokens.HairlineBorder), RoundedCornerShape(999.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "E2E • LOCAL READY",
                    color = AmbraAuthTokens.SilverMuted,
                    fontSize = 10.sp,
                    letterSpacing = 1.sp
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Title(if (creating) "Create Account" else "Log In")
            Subtitle(
                if (creating) "Encrypted identity for cloud or phone storage."
                else "Welcome back to your Ambra field."
            )
        }
    }
}

@Composable
private fun AuthModeSwitch(
    creating: Boolean,
    enabled: Boolean,
    onSelect: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AmbraAuthTokens.GraphiteSurface)
            .border(BorderStroke(1.dp, AmbraAuthTokens.HairlineBorder), RoundedCornerShape(16.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        listOf(true to "New Account", false to "Sign In").forEach { (isCreate, label) ->
            val selected = creating == isCreate
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) Yellow else Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(isCreate) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (selected) Black else AmbraAuthTokens.SilverMuted,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun AuthScreen(auth: FirebaseAuth, onDone: () -> Unit) {
    var creating by rememberSaveable { mutableStateOf(true) }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun reset() {
        secret = ""
        confirm = ""
        error = ""
        notice = ""
    }

    fun forgotPassword() {
        notice = ""
        error = ""
        if (!Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()) {
            error = "Type your email address above first."
            return
        }
        busy = true
        scope.launch {
            try {
                auth.sendPasswordResetEmail(email.trim()).await()
                // Same message whether or not the email has an account, so nobody can probe for accounts.
                notice = "If that email has an Ambra account, a reset link is on its way. Check spam too."
            } catch (_: FirebaseAuthInvalidUserException) {
                notice = "If that email has an Ambra account, a reset link is on its way. Check spam too."
            } catch (e: Exception) {
                error = friendly(e)
            }
            busy = false
        }
    }

    fun problem(): String = when {
        creating && name.isBlank() -> "Enter your name."
        !Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches() -> "Enter a valid email address."
        creating && secret.length < 8 -> "Password needs at least 8 characters."
        secret.isEmpty() -> "Enter your password."
        creating && secret != confirm -> "Passwords don't match."
        else -> ""
    }

    fun submit() {
        error = problem()
        if (error.isNotEmpty()) return
        busy = true
        scope.launch {
            try {
                val address = email.trim()
                if (creating) {
                    val result = auth.createUserWithEmailAndPassword(address, secret).await()
                    val profile = UserProfileChangeRequest.Builder().setDisplayName(name.trim()).build()
                    result.user?.updateProfile(profile)?.await()
                    // Sends a "confirm your email" message. Failing to send must not block sign-up.
                    runCatching { result.user?.sendEmailVerification()?.await() }
                } else {
                    auth.signInWithEmailAndPassword(address, secret).await()
                }
                onDone()
            } catch (e: Exception) {
                error = friendly(e)
                busy = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0x26F5C400), Color.Transparent),
                    center = Offset(320f, 90f),
                    radius = 780f
                )
            )
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(32.dp))
            AmbraMarkHeader(creating = creating)
            Spacer(Modifier.height(22.dp))

            AuthModeSwitch(creating = creating, enabled = !busy) { target ->
                if (creating != target) {
                    creating = target
                    reset()
                }
            }
            Spacer(Modifier.height(18.dp))

            Group {
                if (creating) {
                    Field(name, { name = it }, "Your name")
                    Line()
                }
                Field(email, { email = it }, "Email address", KeyboardType.Email)
            }
            Spacer(Modifier.height(14.dp))

            Group {
                Field(secret, { secret = it }, "Password", KeyboardType.Password, true)
                if (creating) {
                    Line()
                    Field(confirm, { confirm = it }, "Confirm password", KeyboardType.Password, true)
                }
            }

            ErrorText(error)

            AnimatedVisibility(
                visible = notice.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(AmbraAuthTokens.NoticeBg)
                        .border(BorderStroke(1.dp, AmbraAuthTokens.ActiveYellowBorder), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Text(notice, color = Yellow, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }

            if (!creating) {
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    LinkButton("Forgot password?", Yellow) {
                        if (!busy) forgotPassword()
                    }
                }
            }

            Spacer(Modifier.height(22.dp))

            PrimaryButton(if (busy) "Please wait..." else "Continue", !busy) { submit() }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                LinkButton(
                    if (creating) "Already have an account? Log in" else "New here? Create account",
                    AmbraAuthTokens.SilverMuted
                ) {
                    if (!busy) {
                        creating = !creating
                        reset()
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}
