package com.therealjidenna.ambra

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ThemePreset(
    val title: String,
    val accent: Color,
    val card: Color,
    val segment: Color
) {
    AMBRA_GOLD("Ambra Gold", Color(0xFFF5C400), Color(0xFF0E0F12), Color(0xFF1B1C22)),
    EMERALD("Emerald", Color(0xFF30D158), Color(0xFF14211A), Color(0xFF1E3328)),
    COBALT("Cobalt", Color(0xFF0A84FF), Color(0xFF141C26), Color(0xFF1E2B3A)),
    CRIMSON("Crimson", Color(0xFFFF453A), Color(0xFF241618), Color(0xFF362023)),
    VIOLET("Violet", Color(0xFFBF5AF2), Color(0xFF1F1626), Color(0xFF2E2038)),
    BLUSH("Blush", Color(0xFFFF8FB8), Color(0xFF261A20), Color(0xFF3A2830)),
    SUNSET("Sunset", Color(0xFFFF9F0A), Color(0xFF261C10), Color(0xFF3A2B18)),
    OCEAN("Ocean", Color(0xFF40C8E0), Color(0xFF121F24), Color(0xFF1D3039)),
    MINT("Mint", Color(0xFF66D4CF), Color(0xFF132220), Color(0xFF1E3532)),
    INDIGO("Indigo", Color(0xFF7D7AFF), Color(0xFF171726), Color(0xFF23233A)),
    LIME("Lime", Color(0xFFA6E22E), Color(0xFF1B2210), Color(0xFF2A3418)),
    SILVER("Silver", Color(0xFFE5E5EA), Color(0xFF1C1C1E), Color(0xFF2C2C2E))
}

val Black = Color(0xFF000000)
val Grey = Color(0xFF8E8E93)
val Red = Color(0xFFFF453A)
val Hairline = Color(0x1EFFFFFF)

var Card by mutableStateOf(ThemePreset.AMBRA_GOLD.card)
var Segment by mutableStateOf(ThemePreset.AMBRA_GOLD.segment)
var Yellow by mutableStateOf(ThemePreset.AMBRA_GOLD.accent)

object ThemeStore {
    private const val PREFS = "ambra_theme_prefs"
    private const val KEY = "active_theme"

    var current by mutableStateOf(ThemePreset.AMBRA_GOLD)
        private set

    fun load(context: Context): ThemePreset {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        val preset = ThemePreset.entries.firstOrNull { it.name == raw } ?: ThemePreset.AMBRA_GOLD
        applyPreset(preset)
        return preset
    }

    fun select(context: Context, preset: ThemePreset) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, preset.name).apply()
        applyPreset(preset)
    }

    private fun applyPreset(preset: ThemePreset) {
        current = preset
        Yellow = preset.accent
        Card = preset.card
        Segment = preset.segment
    }
}

fun Modifier.tap(onClick: () -> Unit): Modifier = clickable(
    interactionSource = null,
    indication = null,
    onClick = onClick
)

@Composable
fun Title(text: String) {
    Text(
        text = text,
        color = Color.White,
        fontSize = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp
    )
}

@Composable
fun Subtitle(text: String) {
    if (text.isNotEmpty()) {
        Text(
            text = text,
            color = Grey,
            fontSize = 15.sp,
            lineHeight = 20.sp
        )
    }
}

@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Card)
            .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        content = content
    )
}

@Composable
fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    secret: Boolean = false
) {
    var shown by remember { mutableStateOf(false) }
    TextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, color = Grey) },
        singleLine = true,
        trailingIcon = if (secret) {
            { EyeIcon(open = shown) { shown = !shown } }
        } else {
            null
        },
        visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        colors = TextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            cursorColor = Yellow,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

/** Slim Ambra command search bar: one line, pill shape, magnifier on the left. */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search",
    focusRequester: FocusRequester? = null
) {
    val borderColor = if (value.isNotEmpty()) Yellow.copy(alpha = 0.45f) else Hairline
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(21.dp))
            .background(Card)
            .border(BorderStroke(1.dp, borderColor), RoundedCornerShape(21.dp))
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(18.dp)) {
            val stroke = 2.dp.toPx()
            val r = size.width * 0.32f
            drawCircle(
                color = if (value.isNotEmpty()) Yellow else Grey,
                radius = r,
                center = Offset(size.width * 0.42f, size.height * 0.42f),
                style = Stroke(width = stroke)
            )
            drawLine(
                color = if (value.isNotEmpty()) Yellow else Grey,
                start = Offset(size.width * 0.66f, size.height * 0.66f),
                end = Offset(size.width * 0.94f, size.height * 0.94f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
        Spacer(Modifier.width(10.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
            cursorBrush = SolidColor(Yellow),
            modifier = Modifier
                .weight(1f)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = Grey,
                            fontSize = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    inner()
                }
            }
        )
    }
}

/** One row in the floating button's menu. */
class FabAction(val icon: String, val label: String, val onClick: () -> Unit)

/**
 * Floating action button at the bottom-right. Tap it and it turns into an X, the background
 * dims, and the actions slide up above it. Tap an action, the X, the dim area or Back to close.
 * Put it on top of a screen inside a Box and give it Modifier.fillMaxSize().
 */
@Composable
fun FabMenu(
    actions: List<FabAction>,
    modifier: Modifier = Modifier,
    bottomOffset: Dp = 16.dp,
    endOffset: Dp = 20.dp,
    centered: Boolean = false
) {
    var open by remember { mutableStateOf(false) }
    BackHandler(enabled = open) { open = false }
    val turn by animateFloatAsState(if (open) 45f else 0f, tween(220), label = "fabTurn")
    val grow by animateFloatAsState(if (open) 1.08f else 1f, spring(dampingRatio = 0.55f), label = "fabGrow")

    Box(modifier) {
        AnimatedVisibility(visible = open, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Black.copy(alpha = 0.68f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { open = false }
            )
        }

        Column(
            Modifier
                .align(if (centered) Alignment.BottomCenter else Alignment.BottomEnd)
                .padding(end = if (centered) 0.dp else endOffset + 8.dp, bottom = bottomOffset + 56.dp + 14.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            actions.forEachIndexed { index, action ->
                val delay = (actions.size - 1 - index) * 20
                AnimatedVisibility(
                    visible = open,
                    enter = fadeIn(tween(160, delay)) +
                        slideInVertically(tween(220, delay)) { it / 2 } +
                        scaleIn(tween(220, delay), initialScale = 0.85f, transformOrigin = TransformOrigin(1f, 1f)),
                    exit = fadeOut(tween(100)) + scaleOut(tween(120), targetScale = 0.9f, transformOrigin = TransformOrigin(1f, 1f))
                ) {
                    Row(
                        Modifier.tap { open = false; action.onClick() },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .height(40.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Card)
                                .border(BorderStroke(1.dp, Hairline), RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(action.label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                        Spacer(Modifier.width(10.dp))
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Segment)
                                .border(BorderStroke(1.dp, Yellow.copy(alpha = 0.35f)), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(action.icon, color = Yellow, fontSize = 18.sp)
                        }
                    }
                }
            }
        }

        Box(
            Modifier
                .align(if (centered) Alignment.BottomCenter else Alignment.BottomEnd)
                .padding(end = if (centered) 0.dp else endOffset, bottom = bottomOffset)
                .size(56.dp)
                .graphicsLayer { scaleX = grow; scaleY = grow }
                .clip(CircleShape)
                .background(if (centered) Black else Yellow)
                .border(2.dp, if (open) Color.White else Yellow, CircleShape)
                .tap { open = !open },
            contentAlignment = Alignment.Center
        ) {
            val plus = if (centered) Yellow else Black
            Canvas(Modifier.size(24.dp).graphicsLayer { rotationZ = turn }) {
                val edge = 2.dp.toPx()
                val stroke = 2.8.dp.toPx()
                drawLine(plus, Offset(size.width / 2f, edge), Offset(size.width / 2f, size.height - edge), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(plus, Offset(edge, size.height / 2f), Offset(size.width - edge, size.height / 2f), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
    }
}

/** The show / hide eye at the end of password fields. A slash means the text is hidden. */
@Composable
private fun EyeIcon(open: Boolean, onClick: () -> Unit) {
    Canvas(
        Modifier
            .size(48.dp)
            .tap(onClick)
            .padding(12.dp)
    ) {
        val w = size.width
        val h = size.height
        val lid = Path().apply {
            moveTo(0f, h / 2f)
            quadraticBezierTo(w / 2f, -h * 0.3f, w, h / 2f)
            quadraticBezierTo(w / 2f, h * 1.3f, 0f, h / 2f)
            close()
        }
        drawPath(lid, Grey)
        drawCircle(Black, radius = h * 0.30f, center = Offset(w / 2f, h / 2f))
        drawCircle(Grey, radius = h * 0.16f, center = Offset(w / 2f, h / 2f))
        if (!open) {
            val from = Offset(w * 0.05f, h * 1.0f)
            val to = Offset(w * 0.95f, 0f)
            drawLine(Black, from, to, strokeWidth = 7.dp.toPx())
            drawLine(Grey, from, to, strokeWidth = 3.dp.toPx())
        }
    }
}

@Composable
fun ErrorText(text: String) {
    if (text.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(text = text, color = Red, fontSize = 14.sp)
    }
}

@Composable
fun PrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(if (enabled) Yellow else Segment)
            .border(
                BorderStroke(1.dp, if (enabled) Yellow.copy(alpha = 0.8f) else Hairline),
                RoundedCornerShape(26.dp)
            )
            .then(if (enabled) Modifier.tap(onClick) else Modifier)
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (enabled) Black else Grey,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun LinkButton(text: String, color: Color = Yellow, onClick: () -> Unit) {
    Text(
        text = text,
        color = color,
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .tap(onClick)
            .padding(vertical = 6.dp)
    )
}

@Composable
fun Line() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color(0x14FFFFFF))
    )
}
