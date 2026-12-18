package com.belgindorayaabsen

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Satu kata hasil OCR dengan kotaknya (koordinat piksel gambar). */
data class OcrWord(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val cx: Float get() = (left + right) / 2f
    val cy: Float get() = (top + bottom) / 2f
    val h: Int get() = bottom - top
}

/** Data hasil baca KTP. birthDate berformat dd-MM-yyyy (seperti tercetak di KTP). */
data class KtpData(
    val nik: String = "", val name: String = "", val birthPlace: String = "", val birthDate: String = "",
    val gender: String = "", val address: String = "", val rtrw: String = "",
    val kelDesa: String = "", val kecamatan: String = "", val kabupaten: String = "", val province: String = "",
    val religion: String = "", val warnings: List<String> = emptyList()
) {
    /** Jumlah kolom inti yang berhasil terbaca (untuk memilih hasil pindai terbaik). */
    val filled: Int
        get() = listOf(nik, name, birthPlace, birthDate, gender, address, rtrw, kelDesa, kecamatan, religion).count { it.isNotBlank() }

    /** Satu kolom alamat 5 baris: alamat / RT-RW / kel-desa / kecamatan / kabupaten + provinsi. */
    fun addressBlock(): String {
        val lines = listOf(
            address,
            if (rtrw.isNotBlank()) "RT/RW $rtrw" else "",
            if (kelDesa.isNotBlank()) "KEL/DESA $kelDesa" else "",
            if (kecamatan.isNotBlank()) "KEC. $kecamatan" else "",
            listOf(kabupaten, province).filter { it.isNotBlank() }.joinToString(", ")
        )
        return if (lines.all { it.isBlank() }) "" else lines.joinToString("\n")
    }
}

object KtpParser {
    private val IC = RegexOption.IGNORE_CASE

    private class Label(val key: String, val rx: Regex)

    /** Kunci kawin/kerja/warga/berlaku hanya untuk mengenali baris (agar tidak menempel ke alamat), nilainya tidak dipakai. */
    private val labels = listOf(
        Label("nik", Regex("""\bn[i1l|!]k\b""", IC)),
        Label("nama", Regex("""\bna[mn]+[ae]\b""", IC)),
        Label("ttl", Regex("""(?:tempat|tmp\.?)\s*/?\s*(?:tgl|tanggal)?\.?\s*lahir|(?:tgl|tanggal)\.?\s*lahir|\blahir\b""", IC)),
        Label("jk", Regex("""jenis\s*kelamin|\bkelamin\b""", IC)),
        Label("alamat", Regex("""\balamat\b""", IC)),
        Label("rtrw", Regex("""\brt\s*[/\\|]?\s*rw\b""", IC)),
        Label("desa", Regex("""\b(?:kel|ke)\s*\.?\s*[/\\|]?\s*(?:desa|lurah)\b|\b(?:desa|kelurahan)\b""", IC)),
        Label("kec", Regex("""\bkecamat\w*|\bkecamt\w*|\bkec\b\.?""", IC)),
        Label("agama", Regex("""\bagam\w*""", IC)),
        Label("kawin", Regex("""status\s*perkawin\w*|\bperkawin\w*""", IC)),
        Label("kerja", Regex("""\bpekerj\w*""", IC)),
        Label("warga", Regex("""\bkewarga\w*|\bwarga\s*negara\w*""", IC)),
        Label("berlaku", Regex("""\bberlaku\b(?:\s*hingga)?""", IC))
    )

    private val religions = listOf("ISLAM", "KRISTEN", "KATOLIK", "HINDU", "BUDDHA", "KONGHUCU")

    private class P(val w: OcrWord, val x: Float, val y: Float)

    fun parse(allWords: List<OcrWord>, imgW: Int, imgH: Int): KtpData {
        val words = allWords.filter { it.text.isNotBlank() }
        if (words.isEmpty()) return KtpData(warnings = listOf("Tulisan pada gambar tidak terbaca. Foto ulang KTP dengan cahaya cukup."))
        val rows = groupRows(words)

        // --- baris tajuk (provinsi / kabupaten-kota) di atas baris NIK
        val nikIdx = rows.indexOfFirst { r -> labelOf(rowText(r))?.first == "nik" }
        val headerRows = if (nikIdx > 0) rows.subList(0, nikIdx) else rows.filter { it.first().cy < imgH * 0.22 }
        var province = ""
        var kabupaten = ""
        for (r in headerRows) {
            val t = rowText(r)
            Regex("""provin\w*\s*(.*)""", IC).find(t)?.let { province = clean(it.groupValues[1]) }
            Regex("""((kabupaten|kota|kab\.?|administrasi)\s*.*)""", IC).find(t)?.let { kabupaten = clean(it.groupValues[1]).uppercase() }
        }

        // --- baris isi: buang kolom foto/tanggal terbit di kanan (>68% lebar)
        val cutoff = imgW * 0.68
        val body = rows.drop(if (nikIdx >= 0) nikIdx else 0)
            .map { r -> r.filter { it.left < cutoff } }.filter { it.isNotEmpty() }

        val fields = mutableMapOf<String, String>()
        var lastKey: String? = null
        for (r in body) {
            val text = rowText(r)
            val found = labelOf(text)
            if (found == null) {
                if (lastKey == "alamat") fields["alamat"] = (fields["alamat"].orEmpty() + " " + clean(text)).trim()
                continue
            }
            val (key, endIdx) = found
            if (key in fields) continue
            fields[key] = text.substring(endIdx)
            lastKey = key
        }

        val warnings = mutableListOf<String>()

        // --- tempat / tanggal lahir
        var birthPlace = ""
        var birthDate = ""
        fields["ttl"]?.let { raw ->
            val m = Regex("""([0-9OoIlSsBZ]{1,2})\s*[-/.]\s*([0-9OoIlSsBZ]{1,2})\s*[-/.]\s*([0-9OoIlSsBZ]{4})""").find(raw)
            if (m != null) {
                birthPlace = clean(raw.substring(0, m.range.first)).trimEnd(',', ' ')
                val d = digitsOf(m.groupValues[1]).padStart(2, '0')
                val mo = digitsOf(m.groupValues[2]).padStart(2, '0')
                val y = digitsOf(m.groupValues[3])
                if (d.toIntOrNull() in 1..31 && mo.toIntOrNull() in 1..12 && y.length == 4) birthDate = "$d-$mo-$y"
                else warnings += "Tanggal lahir terbaca tidak wajar ($d-$mo-$y). Periksa."
            } else birthPlace = clean(raw)
        }
        if (birthDate.isBlank() && "ttl" in fields) warnings += "Tanggal lahir tidak terbaca. Isi manual."

        // --- NIK (16 digit); tanggal lahir dipakai untuk memilih jendela digit yang benar bila terbaca lebih panjang
        val nik = pickNik(fields["nik"].orEmpty(), birthDate)
        if (nik.length != 16) warnings += "NIK terbaca ${nik.length} digit (harus 16). Periksa atau isi manual."
        else if (birthDate.isNotBlank() && !nikMatchesBirth(nik, birthDate)) warnings += "Tanggal lahir pada NIK tidak cocok dengan tanggal lahir di KTP. Periksa kembali."

        // --- jenis kelamin
        val jkText = fields["jk"].orEmpty().uppercase()
        val gender = when {
            jkText.contains("PEREMP") || jkText.contains("WANITA") -> "PEREMPUAN"
            jkText.contains("LAKI") || jkText.contains("PRIA") -> "LAKI-LAKI"
            else -> ""
        }

        // --- RT/RW
        var rtrw = ""
        fields["rtrw"]?.let { raw ->
            Regex("""(\d+)\s*[/\\|]\s*(\d+)""").find(raw)?.let { m ->
                rtrw = m.groupValues[1].takeLast(3) + "/" + m.groupValues[2].takeLast(3)
            }
        }

        val result = KtpData(
            nik = nik, name = clean(fields["nama"].orEmpty()).uppercase(), birthPlace = birthPlace.uppercase(), birthDate = birthDate,
            gender = gender, address = clean(fields["alamat"].orEmpty()).uppercase(), rtrw = rtrw,
            kelDesa = clean(fields["desa"].orEmpty()).uppercase(), kecamatan = clean(fields["kec"].orEmpty()).uppercase(),
            kabupaten = kabupaten, province = province.uppercase(), religion = nearest(fields["agama"].orEmpty(), religions)
        )
        val extra = mutableListOf<String>().apply { addAll(warnings) }
        if (result.name.isBlank()) extra += "Nama tidak terbaca. Isi manual."
        if (result.filled < 5) extra += "KTP kurang jelas terbaca. Foto ulang: cahaya cukup, tanpa silau, KTP rata dan memenuhi bingkai."
        return result.copy(warnings = extra)
    }

    // ------------------------------------------------------------------ baris & kemiringan

    /** Label yang cocok paling awal di baris (toleran noise di depan, maks. 8 karakter). Mengembalikan (kunci, indeks akhir label). */
    private fun labelOf(text: String): Pair<String, Int>? {
        var best: Triple<String, Int, Int>? = null
        for (l in labels) {
            val m = l.rx.find(text) ?: continue
            if (m.range.first > 8) continue
            if (best == null || m.range.first < best.second) best = Triple(l.key, m.range.first, m.range.last + 1)
        }
        return best?.let { it.first to it.third }
    }

    /** Estimasi kemiringan foto (derajat) dengan profil proyeksi: sudut yang membuat baris teks paling "tajam". */
    fun estimateSkew(words: List<OcrWord>): Double {
        if (words.size < 8) return 0.0
        val medH = words.map { it.h }.sorted()[words.size / 2].coerceAtLeast(8)
        val bin = medH * 0.5
        var bestDeg = 0.0
        var bestScore = -1.0
        var deg = -10.0
        while (deg <= 10.0) {
            val a = deg * PI / 180.0
            val counts = HashMap<Int, Int>()
            for (w in words) {
                val y = w.cy * cos(a) - w.cx * sin(a)
                val k = Math.floor(y / bin).toInt()
                counts[k] = (counts[k] ?: 0) + 1
            }
            val score = counts.values.sumOf { it.toDouble() * it }
            if (score > bestScore + 1e-9 || (abs(score - bestScore) < 1e-9 && abs(deg) < abs(bestDeg))) { bestScore = score; bestDeg = deg }
            deg += 0.5
        }
        return bestDeg
    }

    private fun groupRows(words: List<OcrWord>): List<List<OcrWord>> {
        val a = estimateSkew(words) * PI / 180.0
        val ps = words.map { P(it, (it.cx * cos(a) + it.cy * sin(a)).toFloat(), (it.cy * cos(a) - it.cx * sin(a)).toFloat()) }.sortedBy { it.y }
        val medH = ps.map { it.w.h }.sorted()[ps.size / 2].coerceAtLeast(8)
        val groups = mutableListOf<MutableList<P>>()
        for (p in ps) {
            val g = groups.lastOrNull()
            if (g != null && abs(p.y - g.map { it.y }.average()) <= medH * 0.6) g += p else groups += mutableListOf(p)
        }
        return groups.map { g -> g.sortedBy { it.x }.map { it.w } }
    }

    private fun rowText(r: List<OcrWord>) = r.joinToString(" ") { it.text }

    // ------------------------------------------------------------------ util

    /** Bersihkan sisa tanda baca / noise di awal-akhir nilai. */
    private fun clean(s: String): String {
        var t = s.replace(Regex("""\s+"""), " ").trim()
        t = t.replace(Regex("""^[\s:;.,\-_=|~'"`“”]+"""), "")
        t = t.replace(Regex("""[\s:;,.\-_=|~'"`“”—–»«]+$"""), "")
        val toks = t.split(" ").toMutableList()
        while (toks.size > 1 && toks.last().length <= 2 && !toks.last().all { it.isDigit() }) toks.removeAt(toks.size - 1)
        return toks.joinToString(" ").trim()
    }

    private fun digitsOf(s: String): String = s.map { confusable(it) }.filter { it.isDigit() }.joinToString("")

    private fun confusable(c: Char): Char = when (c) {
        'O', 'o', 'D', 'Q' -> '0'
        'I', 'l', '|', 'i', '!' -> '1'
        'Z', 'z' -> '2'
        'A' -> '4'
        'S', 's' -> '5'
        'G' -> '6'
        'T' -> '7'
        'B' -> '8'
        'g', 'q' -> '9'
        else -> c
    }

    private fun pickNik(raw: String, birthDate: String): String {
        val digits = raw.map { confusable(it) }.filter { it.isDigit() }.joinToString("")
        if (digits.length <= 16) return digits
        if (birthDate.isNotBlank()) {
            for (start in 0..digits.length - 16) {
                val cand = digits.substring(start, start + 16)
                if (nikMatchesBirth(cand, birthDate)) return cand
            }
        }
        return digits.take(16)
    }

    /** NIK: digit 7-12 = DDMMYY lahir (perempuan: hari + 40). */
    fun nikMatchesBirth(nik: String, birthDate: String): Boolean {
        if (nik.length != 16) return false
        val parts = birthDate.split("-")
        if (parts.size != 3) return false
        val d = parts[0].toIntOrNull() ?: return false
        val m = parts[1].toIntOrNull() ?: return false
        val y = parts[2].toIntOrNull() ?: return false
        val nd = nik.substring(6, 8).toIntOrNull() ?: return false
        val nm = nik.substring(8, 10).toIntOrNull() ?: return false
        val ny = nik.substring(10, 12).toIntOrNull() ?: return false
        return (nd == d || nd == d + 40) && nm == m && ny == y % 100
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    private fun nearest(raw: String, options: List<String>): String {
        val t = raw.uppercase().filter { it.isLetter() }
        if (t.length < 3) return ""
        val best = options.minByOrNull { levenshtein(t, it) } ?: return ""
        return if (levenshtein(t, best) <= max(2, best.length / 3)) best else ""
    }
}
