package com.belgindorayaabsen

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

object Repo {
    private val db get() = FirebaseFirestore.getInstance()
    val user get() = FirebaseAuth.getInstance().currentUser

    suspend fun office(): OfficeConfig = try {
        OfficeConfig.from(db.collection("config").document("office").get().await())
    } catch (e: Exception) { OfficeConfig() }

    suspend fun employee(uid: String): Employee? {
        val d = db.collection("employees").document(uid).get(Source.SERVER).await()
        return if (d.exists()) Employee.from(d) else null
    }

    /** Rejection marker intentionally contains only status and retention timestamps. */
    suspend fun registrationRejection(uid: String): RegistrationRejection? {
        val d = db.collection("registration_rejections").document(uid).get(Source.SERVER).await()
        return if (d.exists()) RegistrationRejection.from(d) else null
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

    suspend fun bindDevice(uid: String, deviceId: String) {
        withTimeout(20_000) { db.collection("employees").document(uid).update("deviceId", deviceId).await() }
    }

    fun todayId(uid: String) = "${uid}_${LocalDate.now(Config.ZONE).toString().replace("-", "")}"

    suspend fun today(uid: String): DocumentSnapshot =
        db.collection("attendance").document(todayId(uid)).get().await()

    /** Simpan absen. Waktu resmi = waktu server Firestore. Mengembalikan timestamp server. */
    suspend fun submit(type: String, emp: Employee, entry: Map<String, Any?>): Timestamp {
        val date = LocalDate.now(Config.ZONE).toString()
        val ref = db.collection("attendance").document(todayId(emp.uid))
        val e = entry + mapOf("ts" to FieldValue.serverTimestamp(), "clientTime" to System.currentTimeMillis())
        withTimeout(30_000) {
            if (type == "checkIn") ref.set(mapOf("uid" to emp.uid, "name" to emp.name, "date" to date, "checkIn" to e)).await()
            else ref.update("checkOut", e).await()
        }
        val snap = ref.get(Source.SERVER).await()
        return snap.getTimestamp("$type.ts") ?: Timestamp.now()
    }

    suspend fun logAttempt(uid: String, data: Map<String, Any?>) {
        try {
            withTimeout(15_000) {
                db.collection("attempts").add(data + mapOf("uid" to uid, "ts" to FieldValue.serverTimestamp())).await()
            }
        } catch (_: Exception) { }
    }

    suspend fun submitAbsence(uid: String, emp: Employee, startDate: String, endDate: String, reason: String, category: String, photoPath: String?) {
        require(reason.trim().isNotEmpty()) { "Alasan tidak masuk wajib diisi." }
        require(startDate <= endDate) { "Tanggal sampai tidak boleh sebelum tanggal mulai." }
        val id = "${uid}_${startDate.replace("-", "")}_${System.currentTimeMillis()}"
        withTimeout(30_000) {
            val data = mutableMapOf<String, Any?>(
                "uid" to uid, "name" to emp.name, "date" to startDate,
                "startDate" to startDate, "endDate" to endDate,
                "reason" to reason.trim(), "category" to category, "status" to "pending",
                "ts" to FieldValue.serverTimestamp()
            )
            if (!photoPath.isNullOrBlank()) data["certificate"] = photoPath
            db.collection("absences").document(id).set(data).await()
        }
    }

    suspend fun submitLatePermission(uid: String, emp: Employee, date: String, reason: String, requestedTime: String, photoPath: String? = null) {
        require(reason.trim().isNotEmpty()) { "Alasan izin terlambat wajib diisi." }
        LocalTime.parse(requestedTime)
        val id = "${uid}_${date.replace("-", "")}_${System.currentTimeMillis()}"
        withTimeout(30_000) {
            db.collection("late_permissions").document(id).set(mapOf(
                "uid" to uid, "name" to emp.name, "position" to emp.position,
                "date" to date, "reason" to reason.trim(), "requestedTime" to requestedTime,
                "allowedTime" to null, "status" to "pending",
                "photo" to photoPath,
                "ts" to FieldValue.serverTimestamp()
            )).await()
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
