package com.belgindo.portal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun PasswordSettings() {
    var lama by remember { mutableStateOf("") }
    var baru by remember { mutableStateOf("") }
    var ulang by remember { mutableStateOf("") }
    var pesan by remember { mutableStateOf("") }
    var proses by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val mask = PasswordVisualTransformation()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Buat / ganti password", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(Repo.user?.email.orEmpty(), {}, readOnly = true, label = { Text("Email Gmail") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(lama, { lama = it }, label = { Text("Password lama (kosongkan jika belum ada)") }, visualTransformation = mask, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(baru, { baru = it }, label = { Text("Password baru (min. 8 karakter)") }, visualTransformation = mask, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(ulang, { ulang = it }, label = { Text("Ulangi password baru") }, visualTransformation = mask, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(enabled = !proses && baru.length >= 8 && baru == ulang, onClick = {
            proses = true
            scope.launch {
                try {
                    Api.account.updatePassword(baru, lama.ifBlank { null })
                    lama = ""; baru = ""; ulang = ""
                    pesan = "Password tersimpan."
                } catch (e: Exception) {
                    pesan = "Gagal: " + (e.message ?: "coba lagi")
                }
                proses = false
            }
        }) { Text("Simpan password") }
        if (pesan.isNotEmpty()) Text(pesan)
    }
}
