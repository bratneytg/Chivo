package com.bratney.chivo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

const val MODE_CAMERA = "camera"
const val MODE_AUDIO = "audio"

/** Selector Cámara | Audio que aparece arriba en los dos modos. */
@Composable
fun ModeSwitch(mode: String, onMode: (String) -> Unit, compact: Boolean = false) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.6f))
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Segment(Icons.Filled.PhotoCamera, "Cámara", mode == MODE_CAMERA, compact) { onMode(MODE_CAMERA) }
        Segment(Icons.Filled.Mic, "Audio", mode == MODE_AUDIO, compact) { onMode(MODE_AUDIO) }
    }
}

@Composable
private fun Segment(icon: ImageVector, label: String, selected: Boolean, compact: Boolean, onClick: () -> Unit) {
    val fg = if (selected) Color(0xFF0F1115) else Color.White
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) ChivoGreen else Color.Transparent)
            .clickable(enabled = !selected, onClick = onClick)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, label, tint = fg, modifier = Modifier.size(18.dp))
        if (!compact || selected) {
            Spacer(Modifier.width(6.dp))
            Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}
