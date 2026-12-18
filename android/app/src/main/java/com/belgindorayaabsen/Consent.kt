package com.belgindorayaabsen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal object Consent {
    const val VERSION = "1.0-2026-12"
    const val COMPANY = "PT Belgindo Raya"
    const val APP = "Belgindo Attend"

    /** Pasal-pasal persetujuan: (judul, butir-butir). */
    val articles: List<Pair<String, List<String>>> = listOf(
        "Pasal 1 — Definisi" to listOf(
            "1.1 \"Data Biometrik Wajah\" adalah foto wajah, gambar wajah, serta templat/pola wajah (representasi numerik) yang dibuat dari foto wajah Karyawan.",
            "1.2 \"Data Identitas\" adalah data pada Kartu Tanda Penduduk (KTP) Karyawan, termasuk foto KTP, Nomor Induk Kependudukan (NIK), nama, tempat dan tanggal lahir, jenis kelamin, alamat, dan agama, beserta nomor telepon/WhatsApp dan alamat surel yang didaftarkan.",
            "1.3 \"Data Absensi\" adalah catatan waktu, lokasi, dan foto verifikasi pada saat Karyawan melakukan absen."
        ),
        "Pasal 2 — Tujuan dan Dasar Pemrosesan" to listOf(
            "2.1 Karyawan memberikan persetujuan secara tegas, sukarela, dan tanpa paksaan kepada Perusahaan untuk mengumpulkan, menyimpan, dan menggunakan Data Biometrik Wajah dan Data Identitas semata-mata untuk: (a) pendataan dan administrasi kepegawaian; dan (b) verifikasi identitas serta pencatatan kehadiran (absensi) Karyawan.",
            "2.2 Pemrosesan dilakukan sesuai Undang-Undang Nomor 27 Tahun 2022 tentang Pelindungan Data Pribadi dan peraturan perundang-undangan terkait."
        ),
        "Pasal 3 — Larangan Penyalahgunaan" to listOf(
            "3.1 Perusahaan tidak akan menggunakan Data Biometrik Wajah dan Data Identitas untuk tujuan lain di luar Pasal 2, serta tidak akan menjual, menyewakan, atau mengungkapkannya kepada pihak ketiga, kecuali diwajibkan oleh peraturan perundang-undangan atau perintah pihak berwenang yang sah.",
            "3.2 Akses terhadap data dibatasi hanya kepada personel yang berwenang (HRD/Administrator) yang wajib menjaga kerahasiaannya.",
            "3.3 Karyawan wajib menggunakan aplikasi secara jujur, yaitu tidak memalsukan wajah, lokasi, atau data absensi, dan tidak menggunakan identitas orang lain."
        ),
        "Pasal 4 — Penyimpanan dan Keamanan" to listOf(
            "4.1 Perusahaan menerapkan langkah pengamanan yang wajar untuk melindungi data dari akses, perubahan, atau pengungkapan yang tidak sah.",
            "4.2 Foto verifikasi absensi harian dihapus secara berkala. Templat wajah dan foto pendaftaran disimpan selama diperlukan untuk tujuan sebagaimana dimaksud dalam Pasal 2."
        ),
        "Pasal 5 — Penghapusan Data" to listOf(
            "5.1 Perusahaan akan menghapus Data Biometrik Wajah dan Data Identitas Karyawan apabila: (a) pendaftaran Karyawan ditolak; atau (b) Karyawan tidak lagi bekerja di Perusahaan.",
            "5.2 Penghapusan dilakukan dalam jangka waktu yang wajar setelah peristiwa tersebut terjadi, kecuali data tertentu yang wajib disimpan berdasarkan peraturan perundang-undangan. Catatan kehadiran (tanpa data biometrik) dapat disimpan sebagai arsip kepegawaian."
        ),
        "Pasal 6 — Hak Karyawan" to listOf(
            "6.1 Karyawan berhak mengakses, memperbaiki, dan meminta salinan datanya, mengajukan keberatan, serta menarik persetujuan ini dengan menghubungi HRD.",
            "6.2 Penarikan persetujuan dapat mengakibatkan Karyawan tidak dapat menggunakan absensi berbasis wajah."
        ),
        "Pasal 7 — Pernyataan Karyawan" to listOf(
            "7.1 Karyawan menyatakan bahwa data yang diberikan adalah benar dan akurat.",
            "7.2 Karyawan menyatakan telah membaca dan memahami seluruh isi persetujuan ini, dan memberikannya secara sukarela."
        )
    )
}

/** Layar persetujuan (gaya perjanjian lisensi) sebelum pendaftaran wajah. */
@Composable
internal fun AgreementScreen(hrContact: String, onAccept: () -> Unit, onBack: () -> Unit) {
    var agreed by remember { mutableStateOf(false) }
    PageShell {
        BrandHeader()
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Persetujuan Penggunaan Data", color = Navy, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Mohon baca sebelum melanjutkan ke pendaftaran wajah.", color = Muted)
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, Line), modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("PERSETUJUAN PEMROSESAN DATA PRIBADI DAN DATA BIOMETRIK WAJAH", color = Navy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Text("Aplikasi ${Consent.APP} · Versi ${Consent.VERSION}", color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(
                    "Dengan menekan tombol \"Saya Setuju\", Anda (\"Karyawan\") menyatakan telah membaca, memahami, dan menyetujui seluruh ketentuan berikut dengan ${Consent.COMPANY} (\"Perusahaan\").",
                    color = Ink, style = MaterialTheme.typography.bodySmall
                )
                Consent.articles.forEach { (title, items) ->
                    Text(title, color = Teal, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                    items.forEach { Text(it, color = Ink, style = MaterialTheme.typography.bodySmall) }
                }
                Text("Pertanyaan atau permintaan terkait data pribadi dapat disampaikan kepada HRD: $hrContact", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.Top) {
            Checkbox(agreed, { agreed = it }, colors = CheckboxDefaults.colors(checkedColor = Teal))
            Text(
                "Saya telah membaca dan menyetujui seluruh ketentuan di atas.",
                Modifier.padding(top = 12.dp), color = Ink, style = MaterialTheme.typography.bodyMedium
            )
        }
        Button(
            onAccept, enabled = agreed, modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Teal), shape = RoundedCornerShape(12.dp)
        ) { Text("Saya Setuju dan Lanjutkan", fontWeight = FontWeight.Bold) }
        OutlinedButton(onBack, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Text("Kembali") }
    }
}
