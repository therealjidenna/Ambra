package com.therealjidenna.ambra

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Black = Color(0xFF000000)
val Card = Color(0xFF1C1C1E)
val Segment = Color(0xFF2C2C2E)
val Yellow = Color(0xFFFFD60A)
val Grey = Color(0xFF8E8E93)
val Red = Color(0xFFFF453A)

@Composable
fun Modifier.tap(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        enabled = enabled,
        onClick = onClick
    )

@Composable
fun Title(text: String) {
    Text(text, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun Subtitle(text: String) {
    Text(text, color = Grey, fontSize = 17.sp)
}

@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Card),
        content = content
    )
}

@Composable
fun Line() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .height(1.dp)
            .background(Segment)
    )
}

@Composable
fun Field(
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
fun ErrorText(text: String) {
    if (text.isNotEmpty()) {
        Text(text, color = Red, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp, top = 10.dp))
    }
}

@Composable
fun PrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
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
fun LinkButton(text: String, color: Color = Yellow, onClick: () -> Unit) {
    Text(
        text,
        color = color,
        fontSize = 17.sp,
        modifier = Modifier
            .tap(onClick = onClick)
            .padding(vertical = 10.dp)
    )
}
