package com.belgindorayaabsen

import com.google.firebase.firestore.DocumentSnapshot

/** Pengaturan kantor, diubah HRD dari aplikasi desktop (koleksi config/office). */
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
    val status: String,          // pending | active | inactive
    val workStart: String,       // "08:00"
    val workEnd: String,         // "16:00"
    val deviceId: String,
    val face: List<FloatArray>   // beberapa template wajah (192 dimensi)
) {
    val active get() = status == "active" && position.isNotBlank()

    companion object {
        const val DIM = 192
        fun from(d: DocumentSnapshot): Employee {
            val flat = (d.get("faceEmbedding") as? List<*>)?.map { (it as Number).toFloat() } ?: emptyList()
            val templates = flat.chunked(DIM).filter { it.size == DIM }.map { it.toFloatArray() }
            return Employee(
                uid = d.id,
                name = d.getString("name") ?: "",
                email = d.getString("email") ?: "",
                phone = d.getString("phone") ?: "",
                position = d.getString("position") ?: "",
                status = d.getString("status") ?: "pending",
                workStart = d.getString("workStart") ?: "08:00",
                workEnd = d.getString("workEnd") ?: "16:00",
                deviceId = d.getString("deviceId") ?: "",
                face = templates
            )
        }
    }
}

data class DayRecord(
    val date: String,
    val inTime: String?,
    val outTime: String?,
    val lateMinutes: Int,
    /** hadir | cuti | sakit | izin | alpha | kosong */
    val status: String = if (inTime != null) "hadir" else "kosong",
    val leaveReason: String? = null
)

/** Pengajuan tidak masuk (sakit/izin/cuti) dari karyawan. */
data class LeaveRecord(
    val id: String,
    val uid: String,
    val name: String,
    val date: String,
    val reason: String,
    val note: String,
    val photo: String?,
    val status: String, // pending | approved | rejected
    val createdAtMs: Long = 0L
)

/** Pengajuan lembur dari karyawan. */
data class OvertimeRecord(
    val id: String,
    val uid: String,
    val name: String,
    val date: String,
    val startTime: String,  // "17:00"
    val endTime: String,    // "20:00"
    val hours: Double,
    val reason: String,
    val status: String,     // pending | approved | rejected
    val createdAtMs: Long = 0L
)
