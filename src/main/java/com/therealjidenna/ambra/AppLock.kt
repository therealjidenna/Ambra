package com.therealjidenna.ambra

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * App lock: asks for your fingerprint, face or screen lock when you open Ambra.
 * The setting lives on this phone only.
 */
object AppLock {
    private const val FILE = "ambra_lock"
    private val CHOICES = longArrayOf(0L, 60_000L, 1_800_000L)
    private const val AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    /** True while the lock screen should cover the app. */
    var locked by mutableStateOf(false)

    private var leftAt = 0L
    private var skipNextStart = false

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean("enabled", false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("enabled", on).apply()
        if (!on) locked = false
    }

    fun timeout(context: Context): Long = prefs(context).getLong("timeout", 0L)

    /** Moves to the next choice: immediately, 1 minute, 30 minutes. Returns the new value. */
    fun nextTimeout(context: Context): Long {
        val index = CHOICES.indexOf(timeout(context)).coerceAtLeast(0)
        val next = CHOICES[(index + 1) % CHOICES.size]
        prefs(context).edit().putLong("timeout", next).apply()
        return next
    }

    fun timeoutLabel(millis: Long): String = when (millis) {
        0L -> "Immediately"
        60_000L -> "1 minute"
        else -> "30 minutes"
    }

    /** Whether this phone has a fingerprint, face or screen lock set up. */
    fun canAuthenticate(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    /** Call just before opening the camera, gallery or share sheet, so coming back does not lock the app. */
    fun expectReturn() {
        skipNextStart = true
    }

    fun onAppStart(context: Context) {
        if (!isEnabled(context)) return
        if (skipNextStart) {
            skipNextStart = false
            return
        }
        val away = System.currentTimeMillis() - leftAt
        if (leftAt == 0L || away >= timeout(context)) locked = true
    }

    fun onAppStop() {
        leftAt = System.currentTimeMillis()
    }

    /** Shows the system unlock prompt. Calls onFail with a short message if it did not work. */
    fun prompt(activity: FragmentActivity, title: String, onSuccess: () -> Unit, onFail: (String) -> Unit) {
        try {
            val executor = ContextCompat.getMainExecutor(activity)
            val callback = object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onFail(errString.toString())
                }
            }
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setAllowedAuthenticators(AUTHENTICATORS)
                .build()
            BiometricPrompt(activity, executor, callback).authenticate(info)
        } catch (_: Exception) {
            onFail("Could not open the unlock screen.")
        }
    }
}

/** Full-screen cover shown while the app is locked. */
@Composable
fun LockOverlay(activity: FragmentActivity) {
    var message by remember { mutableStateOf("") }

    fun ask() {
        message = ""
        AppLock.prompt(
            activity,
            "Unlock Ambra",
            onSuccess = { AppLock.locked = false },
            onFail = { message = it }
        )
    }

    BackHandler { activity.moveTaskToBack(true) }
    LaunchedEffect(Unit) { ask() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Black)
            .tap { },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Card)
                .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(24.dp))
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Segment)
                    .border(BorderStroke(1.dp, Yellow.copy(alpha = 0.45f)), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("\uD83D\uDD12", fontSize = 22.sp)
            }
            Spacer(Modifier.height(16.dp))
            Text("Ambra is locked", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(
                "Unlock with your fingerprint, face or screen lock.",
                color = Grey,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
            if (message.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(message, color = Yellow, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(24.dp))
            PrimaryButton("Unlock", true) { ask() }
        }
    }
}
