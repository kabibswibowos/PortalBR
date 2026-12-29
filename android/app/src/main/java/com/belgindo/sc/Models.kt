package com.belgindo.sc


/** Konfigurasi kantor yang dikirim oleh Appwrite Function kepada aplikasi karyawan. */
data class OfficeConfig(
    val lat: Double = -7.050674,
    val lng: Double = 110.632633,
    val radiusM: Double = 100.0,
    val maxAccuracyM: Double = 50.0,
    val faceThreshold: Double = 0.65,   // cosine similarity minimum
    val spoofThreshold: Double = 1.00,  // skor anti-spoof di atas ini = dicurigai foto/layar (kalibrasi dulu; 1.0 = praktis nonaktif)
    val hrContact: String = "kabib.belgindo@gmail.com"
) {
    companion object {
        fun fromJson(d: org.json.JSONObject): OfficeConfig {
            val def = OfficeConfig()
            return OfficeConfig(
                lat = d.optDouble("lat", def.lat),
                lng = d.optDouble("lng", def.lng),
                radiusM = d.optDouble("radiusM", def.radiusM).takeIf { it > 0 } ?: def.radiusM,
                maxAccuracyM = d.optDouble("maxAccuracyM", def.maxAccuracyM).takeIf { it > 0 } ?: def.maxAccuracyM,
                faceThreshold = d.optDouble("faceThreshold", def.faceThreshold),
                spoofThreshold = d.optDouble("spoofThreshold", def.spoofThreshold),
                hrContact = d.optString("hrContact", def.hrContact)
            )
        }

        fun from(d: DocumentSnapshot): OfficeConfig {
            if (!d.exists()) return OfficeConfig()
            val def = OfficeConfig()
            return OfficeConfig(
                d.getDouble("lat") ?: def.lat, d.getDouble("lng") ?: def.lng,
                d.getDouble("radiusM") ?: def.radiusM,
                d.getDouble("maxAccuracyM") ?: def.maxAccuracyM,
                d.getDouble("faceThreshold") ?: def.faceThreshold,
                d.getDouble("spoofThreshold") ?: def.spoofThreshold,
                d.getString("hrContact") ?: def.hrContact
            )
        }
    }
}

data class Employee(
    val uid: String,
    val name: String,
    val email: String,
    val phone: String,
    val position: String,
    val status: String,          // pending | invited | face_ready | active | inactive
    val workStart: String,       // "08:00"
    val workEnd: String,         // "16:00"
    val workDays: List<Int> = emptyList(), // ISO weekday: Senin=1 ... Minggu=7
    val shiftLabel: String = "normal", // normal | shift1 | shift2; ditetapkan Mandor/HR
    val deviceId: String,
    val employeeId: String,
    val masterPhoto: String,
    val interviewAt: Timestamp?,
    val interviewNote: String,
    val interviewResponse: String,
    val faceEnrollmentUntil: Timestamp?,
    val face: List<FloatArray>,  // beberapa template wajah (192 dimensi)
    val birthDate: String = "",
    val isCoordinator: Boolean = false,
    val address: String = "",
    val nik: String = "",
    val birthPlace: String = "",
    val gender: String = "",
    val education: Map<String, Any?> = emptyMap(),
    val previousWorkHistory: List<Map<String, Any?>> = emptyList(),
    val workArea: String = "",
    val joinDate: String = "",
    val registeredAt: String = "",
    val isSecurity: Boolean = false,
    val lifecycleReason: String = "",
    val lifecycleEffectiveDate: String = "",
    /** Maks. 3 kontak; 1 kolom JSON di database. */
    val emergencyContacts: List<EmergencyContact> = emptyList()
) {
    val active get() = status == "active" && position.isNotBlank()

    companion object {
        const val DIM = 192
        fun from(d: DocumentSnapshot): Employee {
            val rawFace = d.get("faceEmbedding")
            val faceValues: List<*> = when (rawFace) {
                is List<*> -> rawFace
                is String -> runCatching {
                    val a = org.json.JSONArray(rawFace)
                    (0 until a.length()).map { a.get(it) }
                }.getOrDefault(emptyList<Any>())
                else -> emptyList<Any>()
            }
            val flat = faceValues.mapNotNull { (it as? Number)?.toFloat() }
            val templates = flat.chunked(DIM).filter { it.size == DIM }.map { it.toFloatArray() }
            return Employee(
                uid = d.id,
                name = NameFmt.title(d.getString("name") ?: ""),
                email = d.getString("email") ?: "",
                phone = d.getString("phone") ?: "",
                position = d.getString("position") ?: "",
                status = d.getString("status") ?: "pending",
                workStart = d.getString("workStart") ?: "08:00",
                workEnd = d.getString("workEnd") ?: "16:00",
                workDays = ((d.get("workDays") ?: d.get("workingDays")) as? List<*>)?.mapNotNull { (it as? Number)?.toInt()?.takeIf { n -> n in 1..7 } }?.distinct()?.sorted() ?: emptyList(),
                shiftLabel = WorkSchedule.normalizeLabel(d.getString("shiftLabel") ?: d.getString("jadwal") ?: d.getString("shift") ?: d.getString("scheduleType")),
                deviceId = d.getString("deviceId") ?: "",
                employeeId = d.get("employeeId")?.toString().orEmpty(),
                masterPhoto = d.getString("masterPhoto") ?: "",
                interviewAt = d.getTimestamp("interviewAt"),
                interviewNote = d.getString("interviewNote") ?: "",
                interviewResponse = d.getString("interviewResponse") ?: "pending",
                faceEnrollmentUntil = d.getTimestamp("faceEnrollmentUntil"),
                face = templates,
                birthDate = d.getString("birthDate") ?: "",
                isCoordinator = d.getBoolean("isCoordinator") == true,
                address = d.getString("address") ?: "",
                nik = d.getString("nik") ?: "",
                birthPlace = d.getString("birthPlace") ?: "",
                gender = d.getString("gender") ?: "",
                education = (d.get("education") as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap(),
                previousWorkHistory = (d.get("workHistory") as? List<*>)?.mapNotNull { item ->
                    (item as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
                } ?: emptyList(),
                workArea = d.getString("workArea") ?: d.getString("jobSection") ?: d.getString("section") ?: d.getString("department") ?: "",
                joinDate = d.getString("joinDate") ?: d.getString("startDate") ?: d.getString("hireDate") ?: d.getString("employmentStartDate") ?: "",
                registeredAt = d.getString("registeredAt") ?: "",
                isSecurity = d.getBoolean("isSecurity") == true ||
                    (d.getString("position") ?: "").contains("security", ignoreCase = true),
                lifecycleReason = d.getString("lifecycleReason") ?: "",
                lifecycleEffectiveDate = d.getString("lifecycleEffectiveDate") ?: "",
                emergencyContacts = parseEmergencyContacts(d.get("emergencyContacts"))
            )
        }

        private fun parseEmergencyContacts(raw: Any?): List<EmergencyContact> {
            val list: List<*> = when (raw) {
                is List<*> -> raw
                is String -> runCatching {
                    val a = org.json.JSONArray(raw)
                    (0 until a.length()).map { a.get(it) }
                }.getOrDefault(emptyList<Any>())
                else -> emptyList<Any>()
            }
            return list.mapNotNull { item ->
                val m = when (item) {
                    is Map<*, *> -> item.entries.associate { it.key.toString() to it.value }
                    is org.json.JSONObject -> item.keys().asSequence().associateWith { k -> item.get(k) }
                    else -> return@mapNotNull null
                }
                val name = m["name"]?.toString().orEmpty()
                val phone = m["phone"]?.toString().orEmpty()
                val relation = m["relation"]?.toString().orEmpty()
                if (name.isBlank() && phone.isBlank()) null
                else EmergencyContact(name = name, phone = phone, relation = relation, address = m["address"]?.toString().orEmpty())
            }.take(3)
        }
    }
}


/** Kontak darurat karyawan. Disimpan sebagai 1 field JSON `emergencyContacts` (array, maks. 3) agar hemat kolom. */
data class EmergencyContact(
    val name: String = "",
    val phone: String = "",
    val relation: String = "",  // Orang Tua / Pasangan / Saudara / Teman / Lainnya
    val address: String = ""
)

data class DayRecord(val date: String, val inTime: String?, val outTime: String?, val lateMinutes: Int, val keterangan: String = "")

/** Penanda absensi manual yang dicatat Security (waktu toggle, bukan jam resmi Amano). */
data class ScMark(val waktu: String, val oleh: String, val lembur: String)

/** Karyawan absensi manual untuk rekap Security pada satu tanggal kerja. */
data class ScPerson(
    val uid: String,
    val name: String,
    val divisi: String,
    val position: String,
    val scheduleStart: String,
    val scheduleEnd: String,
    val workDay: Boolean,
    val shiftLabel: String,
    val masuk: ScMark?,
    val pulang: ScMark?,
    val izinTerlambat: Boolean,
    val izinStatus: String
) {
    /** Status tampilan: Hadir / Sudah pulang / Belum absen / Izin terlambat (tanpa keterangan Amano). */
    val statusLabel: String
        get() = when {
            pulang != null -> "Sudah pulang"
            masuk != null -> "Hadir"
            izinTerlambat -> "Izin terlambat"
            else -> "Belum absen"
        }
    val belumDirekap: Boolean get() = masuk == null || pulang == null
}

/** Karyawan akun absen online untuk pemantauan Security (hanya melihat). */
data class ScOnlinePerson(
    val uid: String,
    val name: String,
    val divisi: String,
    val hadir: Boolean,
    val masuk: String,
    val pulang: String
)


data class AbsenceRecord(val date: String, val reason: String, val status: String, val endDate: String = "")

data class PermissionRecord(val id: String = "", val date: String, val endDate: String, val category: String, val reason: String, val status: String, val requestedTime: String?, val leaveType: String = "")


data class OvertimeRecord(
    val id: String, val date: String, val startTime: String?, val endTime: String?,
    val reason: String, val status: String, val durationMinutes: Int
)

/** Tombstone minimal untuk pendaftaran yang ditolak; tidak memuat data pribadi. */
data class RegistrationRejection(
    val status: String,
    val rejectedAt: Timestamp?,
    val expiresAt: Timestamp?
) {
    companion object {
        fun from(d: DocumentSnapshot) = RegistrationRejection(
            status = d.getString("status") ?: "rejected",
            rejectedAt = d.getTimestamp("rejectedAt"),
            expiresAt = d.getTimestamp("expiresAt")
        )
    }
}

/** Format nama: huruf pertama tiap kata kapital, sisanya kecil (Kabib Wibowo). */
object NameFmt {
    fun title(s: String): String {
        val sb = StringBuilder(s.length)
        var cap = true
        for (c in s) {
            if (c.isLetter()) { sb.append(if (cap) c.uppercaseChar() else c.lowercaseChar()); cap = false }
            else { sb.append(c); cap = (c == ' ' || c == '-' || c == '.' || c == '\'') }
        }
        return sb.toString()
    }
}
