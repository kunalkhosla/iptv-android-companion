package com.khouch.phone.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CertBadge(cert: String, modifier: Modifier = Modifier) {
    // A blank cert ("" / "null" from the server) would draw an empty pill.
    if (cert.isBlank() || cert.trim() == "null") return
    val bg = when (cert) {
        "G", "TV-G", "TV-Y" -> Color(0xFF2E7D32)
        "PG", "TV-PG", "TV-Y7" -> Color(0xFF1565C0)
        "PG-13", "TV-14" -> Color(0xFFF57F17)
        "R", "NC-17", "TV-MA" -> Color(0xFFC62828)
        else -> Color(0xFF424242)
    }
    Text(
        cert,
        style = MaterialTheme.typography.labelSmall,
        color = Color.White,
        fontSize = 12.sp,
        modifier = modifier
            .background(bg, RoundedCornerShape(3.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

// Detail meta-line pill for surround titles ("5.1" / "7.1" / "Atmos"; the
// header Row beside the poster is narrow, so no codec text and never wraps).
@Composable
fun SurroundPill(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = Color(0xFFF08245),
        fontSize = 12.sp,
        maxLines = 1,
        softWrap = false,
        modifier = modifier
            .border(1.dp, Color(0xFFF08245), RoundedCornerShape(3.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

fun formatPos(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(java.util.Locale.US, "%d:%02d", m, s)
}
