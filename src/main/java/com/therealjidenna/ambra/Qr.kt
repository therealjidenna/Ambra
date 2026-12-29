package com.therealjidenna.ambra

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

private const val QR_PREFIX = "ambra:pin:"

private fun qrBitmap(text: String, size: Int = 640): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { i ->
        if (matrix.get(i % size, i / size)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

/** Your own code, for a friend to scan. */
@Composable
fun MyQrDialog(name: String, pin: String, onClose: () -> Unit) {
    val code = remember(pin) { qrBitmap(QR_PREFIX + pin) }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.width(300.dp).clip(RoundedCornerShape(24.dp)).background(Card)
                .border(1.dp, Yellow, RoundedCornerShape(24.dp)).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text("Scan to add me on Ambra", color = Grey, fontSize = 13.sp)
            Spacer(Modifier.height(16.dp))
            Image(
                code.asImageBitmap(), "My QR code", filterQuality = FilterQuality.None,
                modifier = Modifier.size(240.dp).clip(RoundedCornerShape(16.dp)).border(6.dp, Yellow, RoundedCornerShape(16.dp))
            )
            Spacer(Modifier.height(12.dp))
            Text("PIN ${formatPin(pin)}", color = Yellow, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            LinkButton("Close", Grey) { onClose() }
        }
    }
}

/** Opens Google's scanner and hands back the PIN inside an Ambra code. */
fun scanAmbraQr(context: Context, onPin: (String) -> Unit) {
    AppLock.expectReturn()
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { code ->
            val text = code.rawValue.orEmpty()
            if (text.startsWith(QR_PREFIX)) onPin(text.removePrefix(QR_PREFIX))
            else Toast.makeText(context, "That is not an Ambra code.", Toast.LENGTH_SHORT).show()
        }
        .addOnFailureListener {
            Toast.makeText(context, "The scanner is not ready. Check your internet and try again.", Toast.LENGTH_LONG).show()
        }
}
