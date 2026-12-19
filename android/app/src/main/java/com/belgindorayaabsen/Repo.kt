package com.belgindorayaabsen

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import android.util.Base64
import java.util.Date
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

object Repo {
    private val db get() = FirebaseFirestore.getInstance()
    val user get() = FirebaseAuth.getInstance().currentUser

    suspend fun office(): OfficeConfig = try {
        OfficeConfig.from(db.collection("config").document("office").get().await())
    } catch (e: Exception) { OfficeConfig() }

    suspend fun employee(uid: String): Employee? {
        val ref = db.collection("employees").document(uid)
        return try {
            // Prefer fresh server data. If the server cannot be reached, use the
            // already-cached employee document instead of treating the session as invalid.
            val serverDoc = ref.get(Source.SERVER).await()
            if (serverDoc.exists()) Employee.from(serverDoc) else null
        } catch (serverError: Exception) {
            val cachedDoc = try { ref.get(Source.CACHE).await() } catch (_: Exception) { null }
            if (cachedDoc != null && cachedDoc.exists()) Employee.from(cachedDoc)
            else throw serverError
        }
    }

    /** Rejection marker intentionally contains only status and retention timestamps. */
    suspend fun registrationRejection(uid: String): RegistrationRejection? {
        val d = db.collection("registration_rejections").document(uid).get(Source.SERVER).await()
        return if (d.exists()) RegistrationRejection.from(d) else null
    }

    suspend fun respondToInterview(response: String) {
        require(response == "attending" || response == "cannot_attend")
        FirebaseFunctions.getInstance("asia-southeast1").getHttpsCallable("respondToInterview")
            .call(mapOf("response" to response)).await()
    }

    suspend fun createEmployee(uid: String, data: Map<String, Any?>) {
        withTimeout(30_000) { db.collection("employees").document(uid).set(data).await() }
    }

    /** HR's two-hour gate is enforced again by Firestore Rules when this update is committed. */
    suspend fun registerFace(uid: String, embedding: List<Float>, masterPhoto: String, spoofScore: Double) {
        require(embedding.size == Employee.DIM * 3) { "Templat wajah tidak lengkap." }
        withTimeout(30_000) {
            db.collection("employees").document(uid).update(mapOf(
                "status" to "face_ready",
                "faceEmbedding" to embedding,
                "masterPhoto" to masterPhoto,
                "faceConsentAt" to FieldValue.serverTimestamp(),
                "faceConsentVersion" to Consent.VERSION,
                "faceRegisteredAt" to FieldValue.serverTimestamp(),
                "spoofScoreAtRegister" to spoofScore
            )).await()
        }
    }

    suspend fun cleanupUnreferencedPhoto(path: String) {
        withTimeout(35_000) {
            FirebaseFunctions.getInstance("asia-southeast1")
                .getHttpsCallable("cleanupUnreferencedPhoto")
                .call(mapOf("path" to path)).await()
        }
    }

    fun todayId(uid: String) = "${uid}_${LocalDate.now(Config.ZONE).toString().replace("-", "")}"

    suspend fun today(uid: String): DocumentSnapshot =
        db.collection("attendance").document(todayId(uid)).get().await()

    /** Membaca catatan hari ini langsung dari server saat respons absensi ambigu. */
    suspend fun todayServer(uid: String): DocumentSnapshot =
        db.collection("attendance").document(todayId(uid)).get(Source.SERVER).await()


    suspend fun registerManagerToken(token: String) {
        FirebaseFunctions.getInstance("asia-southeast1").getHttpsCallable("registerManagerDeviceToken")
            .call(mapOf("token" to token)).await()
    }

    suspend fun unregisterManagerToken(token: String) {
        FirebaseFunctions.getInstance("asia-southeast1").getHttpsCallable("unregisterManagerDeviceToken")
            .call(mapOf("token" to token)).await()
    }

    suspend fun managerTeam(): List<TeamMember> {
        val result = FirebaseFunctions.getInstance("asia-southeast1").getHttpsCallable("getManagerTeam")
            .call().await()
        val data = result.getData() as? Map<*, *> ?: return emptyList()
        val rows = data["members"] as? List<*> ?: return emptyList()
        return rows.mapNotNull { raw ->
            val m = raw as? Map<*, *> ?: return@mapNotNull null
            TeamMember(
                uid = m["uid"] as? String ?: return@mapNotNull null,
                name = m["name"] as? String ?: "", position = m["position"] as? String ?: "",
                employeeId = m["employeeId"] as? String ?: "",
                checkInAt = (m["checkInAt"] as? Number)?.toLong(),
                checkOutAt = (m["checkOutAt"] as? Number)?.toLong(),
                approvedLeave = m["approvedLeave"] as? Boolean ?: false,
                leaveCategory = m["leaveCategory"] as? String ?: "",
                pendingAbsenceStatus = m["pendingAbsenceStatus"] as? String ?: "",
                pendingAbsenceCategory = m["pendingAbsenceCategory"] as? String ?: "",
                lateRequestStatus = m["lateRequestStatus"] as? String ?: "",
                verificationStatus = m["verificationStatus"] as? String ?: "unverified",
                verificationNote = m["verificationNote"] as? String ?: "",
                overtimeId = m["overtimeId"] as? String ?: "",
                overtimeStatus = m["overtimeStatus"] as? String ?: "",
                overtimeManagerConfirmed = m["overtimeManagerConfirmed"] as? Boolean ?: false
            )
        }
    }

    suspend fun verifyTeamPresence(employeeUid: String, status: String, note: String = "") {
        FirebaseFunctions.getInstance("asia-southeast1").getHttpsCallable("verifyTeamPresence")
            .call(mapOf("employeeUid" to employeeUid, "status" to status, "note" to note)).await()
    }

    suspend fun confirmTeamOvertime(overtimeId: String) {
        FirebaseFunctions.getInstance("asia-southeast1").getHttpsCallable("confirmTeamOvertime")
            .call(mapOf("overtimeId" to overtimeId)).await()
    }

    /**
     * Pengiriman absensi melalui callable Cloud Function. Android tidak lagi menulis
     * attendance langsung atau mengunggah foto attendance memakai kunci publik.
     */
    suspend fun submitAttendance(
        type: String,
        emp: Employee,
        lat: Double,
        lng: Double,
        accuracy: Double,
        locationAgeMs: Long,
        locationTimeMillis: Long,
        faceScore: Double,
        spoofScore: Double,
        startSimilarity: Double,
        deviceId: String,
        photoJpeg: ByteArray
    ): Timestamp {
        require(type == "checkIn" || type == "checkOut") { "Jenis absensi tidak valid." }
        require(photoJpeg.isNotEmpty() && photoJpeg.size <= 2 * 1024 * 1024) { "Ukuran foto absensi tidak valid atau terlalu besar." }
        val payload = hashMapOf<String, Any>(
            "type" to type,
            "lat" to lat,
            "lng" to lng,
            "accuracy" to accuracy,
            "locationAgeMs" to locationAgeMs,
            "locationTimeMillis" to locationTimeMillis,
            "requestId" to UUID.nameUUIDFromBytes("${emp.uid}|${type}|${LocalDate.now(Config.ZONE)}".toByteArray()).toString(),
            "faceScore" to faceScore,
            "spoofScore" to spoofScore,
            "startSimilarity" to startSimilarity,
            "deviceId" to deviceId,
            "clientTime" to System.currentTimeMillis(),
            "photoBase64" to Base64.encodeToString(photoJpeg, Base64.NO_WRAP)
        )
        val result = withTimeout(130_000) {
            FirebaseFunctions.getInstance("asia-southeast1")
                .getHttpsCallable("submitAttendance")
                .withTimeout(120, TimeUnit.SECONDS)
                .call(payload).await()
        }
        val data = result.getData() as? Map<*, *> ?: error("Respons server tidak valid.")
        val millis = (data["timestampMillis"] as? Number)?.toLong()
            ?: error("Server tidak mengembalikan waktu absensi.")
        return Timestamp(Date(millis))
    }

    suspend fun submitAbsence(uid: String, emp: Employee, startDate: String, endDate: String, reason: String, category: String, photoPath: String?) {
        require(reason.trim().isNotEmpty()) { "Alasan tidak masuk wajib diisi." }
        require(startDate <= endDate) { "Tanggal sampai tidak boleh sebelum tanggal mulai." }
        val payload = hashMapOf<String, Any?>(
            "type" to "absence", "date" to startDate, "endDate" to endDate,
            "reason" to reason.trim(), "category" to category, "certificate" to photoPath
        )
        withTimeout(30_000) {
            FirebaseFunctions.getInstance("asia-southeast1")
                .getHttpsCallable("submitPermissionRequest").call(payload).await()
        }
    }

    suspend fun submitLatePermission(uid: String, emp: Employee, date: String, reason: String, requestedTime: String, photoPath: String? = null) {
        require(reason.trim().isNotEmpty()) { "Alasan izin terlambat wajib diisi." }
        LocalTime.parse(requestedTime)
        val payload = hashMapOf<String, Any?>(
            "type" to "late", "date" to date, "reason" to reason.trim(),
            "requestedTime" to requestedTime, "photo" to photoPath
        )
        withTimeout(30_000) {
            FirebaseFunctions.getInstance("asia-southeast1")
                .getHttpsCallable("submitPermissionRequest").call(payload).await()
        }
    }

    suspend fun approvedLatePermission(uid: String, date: String): DocumentSnapshot? {
        val docs = db.collection("late_permissions").whereEqualTo("uid", uid)
            .whereEqualTo("date", date).whereEqualTo("status", "approved").get().await()
        return docs.documents.firstOrNull()
    }

    private fun overtimeId(uid: String): String = "${uid}_${LocalDate.now(Config.ZONE).toString().replace("-", "")}"

    suspend fun activeOvertime(uid: String): DocumentSnapshot? {
        val d = db.collection("overtimes").document(overtimeId(uid)).get().await()
        return if (d.exists()) d else null
    }

    suspend fun startOvertime(emp: Employee, reason: String) {
        require(reason.trim().isNotEmpty()) { "Alasan lembur wajib diisi." }
        val id = overtimeId(emp.uid)
        val ref = db.collection("overtimes").document(id)
        withTimeout(30_000) {
            db.runTransaction { tx ->
                val old = tx.get(ref)
                check(!old.exists() || old.getString("status") != "active") { "Lembur hari ini sudah dimulai." }
                tx.set(ref, mapOf(
                    "uid" to emp.uid, "name" to emp.name, "position" to emp.position,
                    "date" to LocalDate.now(Config.ZONE).toString(), "reason" to reason.trim(),
                    "startAt" to FieldValue.serverTimestamp(), "endAt" to null,
                    "status" to "active", "durationMinutes" to 0,
                    "createdAt" to FieldValue.serverTimestamp()
                ))
            }.await()
        }
    }

    suspend fun finishOvertime(uid: String) {
        val ref = db.collection("overtimes").document(overtimeId(uid))
        withTimeout(30_000) {
            db.runTransaction { tx ->
                val d = tx.get(ref)
                check(d.exists() && d.getString("status") == "active") { "Tidak ada sesi lembur aktif." }
                tx.update(ref, mapOf("endAt" to FieldValue.serverTimestamp(), "status" to "completed"))
            }.await()
        }
    }

    suspend fun overtimeHistory(uid: String): List<OvertimeRecord> {
        return db.collection("overtimes").whereEqualTo("uid", uid).get().await().documents
            .map { d ->
                val start = d.getTimestamp("startAt")
                val end = d.getTimestamp("endAt")
                val minutes = if (start != null && end != null) ((end.toDate().time - start.toDate().time) / 60_000L).toInt().coerceAtLeast(0) else 0
                OvertimeRecord(d.id, d.getString("date") ?: "", start?.let { fmt(it) }, end?.let { fmt(it) },
                    d.getString("reason") ?: "", d.getString("status") ?: "active", minutes)
            }.sortedByDescending { it.date }.take(31)
    }

    suspend fun absenceHistory(uid: String): List<AbsenceRecord> {
        return db.collection("absences").whereEqualTo("uid", uid).get().await().documents
            .map { d -> AbsenceRecord(d.getString("startDate") ?: d.getString("date") ?: "", d.getString("reason") ?: "", d.getString("status") ?: "pending", d.getString("endDate") ?: d.getString("date") ?: "") }
            .sortedByDescending { it.date }.take(31)
    }

    suspend fun permissionHistory(uid: String): List<PermissionRecord> {
        val absences = db.collection("absences").whereEqualTo("uid", uid).get().await().documents.map { d ->
            PermissionRecord(d.getString("startDate") ?: d.getString("date") ?: "",
                d.getString("endDate") ?: d.getString("date") ?: "",
                d.getString("category") ?: "Tidak Masuk", d.getString("reason") ?: "",
                d.getString("status") ?: "pending", null)
        }
        val late = db.collection("late_permissions").whereEqualTo("uid", uid).get().await().documents.map { d ->
            PermissionRecord(d.getString("date") ?: "", d.getString("date") ?: "",
                "Datang Terlambat", d.getString("reason") ?: "",
                d.getString("status") ?: "pending", d.getString("requestedTime"))
        }
        return (absences + late).sortedByDescending { it.date }.take(50)
    }

    suspend fun history(uid: String, emp: Employee): List<DayRecord> {
        val docs = db.collection("attendance").whereEqualTo("uid", uid).get().await().documents
        return docs.sortedByDescending { it.getString("date") }.take(31).map { d ->
            val inTs = d.getTimestamp("checkIn.ts")
            val outTs = d.getTimestamp("checkOut.ts")
            DayRecord(
                d.getString("date") ?: "", inTs?.let { fmt(it) }, outTs?.let { fmt(it) },
                inTs?.let { lateMinutes(it, emp.workStart) } ?: 0
            )
        }
    }

    private val tf = DateTimeFormatter.ofPattern("HH:mm")
    fun fmt(t: Timestamp): String = t.toDate().toInstant().atZone(Config.ZONE).toLocalTime().format(tf)

    /** Terlambat bila menit masuk lebih besar dari jam mulai (08:00 pas = tepat waktu). */
    fun lateMinutes(t: Timestamp, workStart: String): Int {
        val start = LocalTime.parse(workStart)
        val at = t.toDate().toInstant().atZone(Config.ZONE).toLocalTime().withSecond(0).withNano(0)
        val diff = java.time.Duration.between(start, at).toMinutes().toInt()
        return if (diff > 0) diff else 0
    }
}
