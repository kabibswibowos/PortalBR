package com.belgindorayaabsen

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.Timestamp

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
    val status: String,          // pending | invited | face_ready | active | inactive
    val workStart: String,       // "08:00"
    val workEnd: String,         // "16:00"
    val deviceId: String,
    val employeeId: String,
    val isCoordinator: Boolean,
    val managerUid: String,
    val masterPhoto: String,
    val interviewAt: Timestamp?,
    val interviewNote: String,
    val interviewResponse: String,
    val faceEnrollmentUntil: Timestamp?,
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
                name = NameFmt.title(d.getString("name") ?: ""),
                email = d.getString("email") ?: "",
                phone = d.getString("phone") ?: "",
                position = d.getString("position") ?: "",
                status = d.getString("status") ?: "pending",
                workStart = d.getString("workStart") ?: "08:00",
                workEnd = d.getString("workEnd") ?: "16:00",
                deviceId = d.getString("deviceId") ?: "",
                employeeId = d.getString("employeeId") ?: "",
                isCoordinator = d.getBoolean("isCoordinator") ?: false,
                managerUid = d.getString("managerUid") ?: "",
                masterPhoto = d.getString("masterPhoto") ?: "",
                interviewAt = d.getTimestamp("interviewAt"),
                interviewNote = d.getString("interviewNote") ?: "",
                interviewResponse = d.getString("interviewResponse") ?: "pending",
                faceEnrollmentUntil = d.getTimestamp("faceEnrollmentUntil"),
                face = templates
            )
        }
    }
}

data class DayRecord(val date: String, val inTime: String?, val outTime: String?, val lateMinutes: Int)


data class AbsenceRecord(val date: String, val reason: String, val status: String, val endDate: String = "")

data class PermissionRecord(val date: String, val endDate: String, val category: String, val reason: String, val status: String, val requestedTime: String?)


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


data class TeamMember(
    val uid: String, val name: String, val position: String, val employeeId: String,
    val checkInAt: Long?, val checkOutAt: Long?, val approvedLeave: Boolean,
    val leaveCategory: String, val pendingAbsenceStatus: String, val pendingAbsenceCategory: String,
    val lateRequestStatus: String, val verificationStatus: String, val verificationNote: String,
    val overtimeId: String, val overtimeStatus: String, val overtimeManagerConfirmed: Boolean
)
