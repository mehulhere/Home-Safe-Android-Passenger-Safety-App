package com.routeguard.app.ui

import com.routeguard.app.BuildConfig
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.routeguard.app.R

@Composable
internal fun ModeChooser(onSafety: () -> Unit, onRecord: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(painterResource(R.drawable.ic_home_mark), null, Modifier.size(34.dp), tint = colors.primary)
                    Text("HomeSafe", fontFamily = SignalFont, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(12.dp))
                Text("Choose a mode", fontFamily = SignalFont, style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold)
                ModeCard("Passenger safety", Icons.Outlined.Shield,
                    if (BuildConfig.LOCAL_ALERTS_ONLY) "Plan a Delhi NCR trip and get an on-device alarm if you go off route. SMS is unavailable."
                    else "Choose your route and get a local alarm if the vehicle leaves it.",
                    "Plan a trip", primary = true, onClick = onSafety)
                ModeCard("Drive recorder", Icons.Outlined.Route,
                    "Save GPS and optional motion data on this phone. No alarms or contact alerts.",
                    "Record a drive", primary = false, onClick = onRecord)
            }
        }
    }
}

@Composable
private fun ModeCard(title: String, icon: ImageVector, detail: String, action: String,
                     primary: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (primary) Color.White else colors.primary
    val background = if (primary) listOf(Color(0xFF103893), SignalBlue) else listOf(colors.surface, colors.surface)
    Surface(onClick = onClick, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth(),
        contentColor = if (primary) Color.White else colors.onSurface, tonalElevation = 1.dp) {
        Column(Modifier.background(Brush.linearGradient(background)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(icon, null, Modifier.size(28.dp), tint = tint)
                Text(title, style = MaterialTheme.typography.titleLarge, fontFamily = SignalFont, fontWeight = FontWeight.Bold)
            }
            Text(detail, style = MaterialTheme.typography.bodyLarge, fontFamily = SignalFont)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Text(action, Modifier.weight(1f), fontFamily = SignalFont, fontWeight = FontWeight.SemiBold, color = tint)
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = tint)
            }
        }
    }
}
