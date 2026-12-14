package com.therealjidenna.ambra

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Base64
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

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

/* ---------- Secure storage of the account on this phone ---------- */

private fun hash(secret: String, salt: ByteArray): String {
    val spec = PBEKeySpec(secret.toCharArray(), salt, 120_000, 256)
    val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    return Base64.encodeToString(bytes, Base64.NO_WRAP)
}

private fun saveAccount(prefs: SharedPreferences, method: Method, name: String, id: String, secret: String) {
    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
    prefs.edit()
        .putString("method", method.name)
        .putString("name", name)
        .putString("id", id)
        .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
        .putString("hash", hash(secret, salt))
        .apply()
}

private fun checkSecret(prefs: SharedPreferences, secret: String): Boolean {
    val salt = Base64.decode(prefs.getString("salt", "") ?: "", Base64.NO_WRAP)
    val saved = prefs.getString("hash", "") ?: ""
    return MessageDigest.isEqual(hash(secret, salt).toByteArray(), saved.toByteArray())
}

/* ---------- Screens ---------- */

@Composable
fun AmbraApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("account", Context.MODE_PRIVATE) }
    var hasAccount by remember { mutableStateOf(prefs.contains("hash")) }
    var unlocked by rememberSaveable { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Black)
            .safeDrawingPadding()
    ) {
        when {
            !hasAccount -> SignUpScreen(prefs) {
                hasAccount = true
                unlocked = true
            }
            !unlocked -> UnlockScreen(prefs) { unlocked = true }
            else -> ChatsScreen(
                name = prefs.getString("name", "") ?: "",
                id = prefs.getString("id", "") ?: "",
                onLock = { unlocked = false },
                onDelete = {
                    prefs.edit().clear().apply()
                    unlocked = false
                    hasAccount = false
                }
            )
        }
    }
}

@Composable
private fun SignUpScreen(prefs: SharedPreferences, onDone: () -> Unit) {
    var method by rememberSaveable { mutableStateOf(Method.PHONE) }
    var name by rememberSaveable { mutableStateOf("") }
    var id by rememberSaveable { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val usesPassword = method == Method.EMAIL

    fun problem(): String {
        val value = id.trim()
        return when {
            name.isBlank() -> "Enter your name."
            method == Method.PHONE && !value.matches(Regex("\\+?[0-9]{10,15}")) ->
                "Enter a valid phone number, digits only."
            method == Method.EMAIL && !Patterns.EMAIL_ADDRESS.matcher(value).matches() ->
                "Enter a valid email address."
            method == Method.PIN && !value.matches(Regex("[A-Za-z0-9_]{3,20}")) ->
                "Username: 3 to 20 letters, numbers or _."
            usesPassword && secret.length < 8 -> "Password needs at least 8 characters."
            !usesPassword && !secret.matches(Regex("[0-9]{6}")) -> "PIN must be 6 digits."
            secret != confirm -> if (usesPassword) "Passwords don't match." else "PINs don't match."
            else -> ""
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(40.dp))
        Title("Create Account")
        Subtitle("Choose how you want to join Ambra.")
        Spacer(Modifier.height(24.dp))

        SegmentedControl(method) {
            if (!busy) {
                method = it
                id = ""
                secret = ""
                confirm = ""
                error = ""
            }
        }
        Spacer(Modifier.height(20.dp))

        Group {
            Field(name, { name = it }, "Your name")
            Divider()
            when (method) {
                Method.PHONE -> Field(id, { id = it }, "Phone number (+234...)", KeyboardType.Phone)
                Method.EMAIL -> Field(id, { id = it }, "Email address", KeyboardType.Email)
                Method.PIN -> Field(id, { id = it }, "Pick a username")
            }
        }
        Spacer(Modifier.height(16.dp))

        val keyboard = if (usesPassword) KeyboardType.Password else KeyboardType.NumberPassword
        Group {
            Field(secret, { secret = it }, if (usesPassword) "Password" else "6-digit PIN", keyboard, true)
            Divider()
            Field(confirm, { confirm = it }, if (usesPassword) "Confirm password" else "Confirm PIN", keyboard, true)
        }

        ErrorText(error)
        Spacer(Modifier.height(20.dp))

        PrimaryButton(if (busy) "Creating..." else "Continue", !busy) {
            error = problem()
            if (error.isEmpty()) {
                busy = true
                scope.launch {
                    withContext(Dispatchers.Default) {
                        saveAccount(prefs, method, name.trim(), id.trim(), secret)
                    }
                    onDone()
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun UnlockScreen(prefs: SharedPreferences, onUnlock: () -> Unit) {
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val usesPassword = prefs.getString("method", "") == Method.EMAIL.name
    val label = if (usesPassword) "Password" else "PIN"

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(80.dp))
        Title("Welcome back")
        Subtitle(prefs.getString("id", "") ?: "")
        Spacer(Modifier.height(24.dp))
        Group {
            Field(
                secret, { secret = it }, label,
                if (usesPassword) KeyboardType.Password else KeyboardType.NumberPassword, true
            )
        }
        ErrorText(error)
        Spacer(Modifier.height(20.dp))
        PrimaryButton(if (busy) "Checking..." else "Unlock", !busy) {
            busy = true
            scope.launch {
                val ok = withContext(Dispatchers.Default) { checkSecret(prefs, secret) }
                busy = false
                if (ok) onUnlock() else error = "Wrong $label. Try again."
            }
        }
    }
}

@Composable
private fun ChatsScreen(name: String, id: String, onLock: () -> Unit, onDelete: () -> Unit) {
    var confirmDelete by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        TextButton("Lock", Yellow, onLock)
        Title("Chats")
        Subtitle("$name  •  $id")
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            Text("No chats yet.\nMessaging comes next.", color = Grey, fontSize = 17.sp, textAlign = TextAlign.Center)
        }
        TextButton(if (confirmDelete) "Tap again to delete" else "Delete account", Red) {
            if (confirmDelete) onDelete() else confirmDelete = true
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
