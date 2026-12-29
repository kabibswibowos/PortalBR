package com.belgindo.portal

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/** Terapkan pola (# = digit) ke deretan digit: "08022020" + "##/##/####" -> "08/02/2020". Pemisah muncul saat digit berikutnya diketik. */
internal fun applyMask(digits: String, mask: String): String {
    val sb = StringBuilder()
    var di = 0
    for (m in mask) {
        if (di >= digits.length) break
        if (m == '#') { sb.append(digits[di]); di++ } else sb.append(m)
    }
    return sb.toString()
}

/** Posisi kursor tepat setelah digit ke-n pada teks terformat. */
internal fun cursorFor(formatted: String, digitsBefore: Int): Int {
    if (digitsBefore <= 0) return 0
    var seen = 0
    for (i in formatted.indices) {
        if (formatted[i].isDigit()) { seen++; if (seen == digitsBefore) return i + 1 }
    }
    return formatted.length
}

/**
 * Kolom angka dengan pemisah otomatis (mis. tanggal ##/##/####, jam ##:##).
 * Kursor dijaga: posisi dihitung dari jumlah digit di kiri kursor, jadi tidak melompat saat mengetik/menghapus di tengah.
 */
@Composable
internal fun MaskedField(
    value: String, onValueChange: (String) -> Unit, mask: String, label: String, placeholder: String = "",
    modifier: Modifier = Modifier, trailingIcon: (@Composable () -> Unit)? = null, isError: Boolean = false
) {
    val maxDigits = mask.count { it == '#' }
    var tfv by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    // sinkron bila nilai diubah dari luar (mis. dipilih lewat kalender)
    LaunchedEffect(value) { if (tfv.text != value) tfv = TextFieldValue(value, TextRange(value.length)) }
    OutlinedTextField(
        value = tfv,
        onValueChange = { nv ->
            val cursor = nv.selection.end.coerceIn(0, nv.text.length)
            val digitsBefore = nv.text.take(cursor).count { it.isDigit() }
            val digits = nv.text.filter { it.isDigit() }.take(maxDigits)
            val formatted = applyMask(digits, mask)
            tfv = TextFieldValue(formatted, TextRange(cursorFor(formatted, minOf(digitsBefore, digits.length))))
            if (formatted != value) onValueChange(formatted)
        },
        label = { Text(label) }, placeholder = { if (placeholder.isNotEmpty()) Text(placeholder) },
        modifier = modifier, singleLine = true, trailingIcon = trailingIcon, isError = isError,
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = androidx.compose.ui.graphics.Color(0xFFF1F5F9),
            focusedContainerColor = androidx.compose.ui.graphics.Color.White
        ),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(12.dp)
    )
}
