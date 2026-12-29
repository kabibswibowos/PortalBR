package com.belgindo.sc

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun BarisRiwayat(judul: String, ringkas: String, isi: @Composable () -> Unit) {
    var buka by remember(judul, ringkas) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { buka = true }, colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White), border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(judul, color = Navy, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ringkas, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (buka) AlertDialog(
        onDismissRequest = { buka = false },
        confirmButton = { TextButton(onClick = { buka = false }) { Text("Tutup") } },
        text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { isi() } }
    )
}
