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
        val d = db.collection("employees").document(uid).get().await()
        return if (d.exists()) Employee.from(d) else null
    }

    suspend fun createEmployee(uid: String, data: Map<String, Any?>) {
        withTimeout(30_000) { db.collection("employees").document(uid).set(data).await() }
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

    suspend fun history(uid: String, emp: Employee): List<DayRecord> {
        val attDocs = db.collection("attendance").whereEqualTo("uid", uid).get().await().documents
        val leaveDocs = try {
            db.collection("leaves").whereEqualTo("uid", uid).get().await().documents
        } catch (_: Exception) { emptyList() }

        val byDate = linkedMapOf<String, DayRecord>()
        for (d in attDocs) {
            val date = d.getString("date") ?: continue
            val inTs = d.getTimestamp("checkIn.ts")
            val outTs = d.getTimestamp("checkOut.ts")
            byDate[date] = DayRecord(
                date = date,
                inTime = inTs?.let { fmt(it) },
                outTime = outTs?.let { fmt(it) },
                lateMinutes = inTs?.let { lateMinutes(it, emp.workStart) } ?: 0,
                status = if (inTs != null) "hadir" else "kosong"
            )
        }
        for (d in leaveDocs) {
            val date = d.getString("date") ?: continue
            val st = d.getString("status") ?: "pending"
            val reason = d.getString("reason") ?: "izin"
            val note = d.getString("note") ?: ""
            val existing = byDate[date]
            if (existing == null || existing.inTime == null) {
                byDate[date] = DayRecord(
                    date = date,
                    inTime = null,
                    outTime = null,
                    lateMinutes = 0,
                    status = if (st == "approved") reason else "izin-pending",
                    leaveReason = note.ifBlank { reason }
                )
            }
        }
        return byDate.values.sortedByDescending { it.date }.take(45)
    }

    /** Catat percobaan gagal ke Firestore SAJA — tanpa unggah foto ke Supabase (hemat storage). */
    suspend fun logAttemptNoPhoto(uid: String, data: Map<String, Any?>) {
        try {
            withTimeout(12_000) {
                db.collection("attempts").add(
                    data + mapOf(
                        "uid" to uid,
                        "ts" to FieldValue.serverTimestamp(),
                        "photo" to null,
                        "photoSkipped" to true
                    )
                ).await()
            }
        } catch (_: Exception) { }
    }

    suspend fun submitLeave(
        emp: Employee,
        date: String,
        reason: String,
        note: String,
        photoPath: String?
    ): String {
        val ref = db.collection("leaves").document()
        val payload = mapOf(
            "uid" to emp.uid,
            "name" to emp.name,
            "email" to emp.email,
            "position" to emp.position,
            "phone" to emp.phone,
            "date" to date,
            "reason" to reason,
            "note" to note,
            "photo" to photoPath,
            "status" to "pending",
            "createdAt" to FieldValue.serverTimestamp(),
            "clientTime" to System.currentTimeMillis()
        )
        withTimeout(30_000) { ref.set(payload).await() }
        return ref.id
    }

    suspend fun myLeaves(uid: String): List<LeaveRecord> {
        val docs = try {
            db.collection("leaves").whereEqualTo("uid", uid).get().await().documents
        } catch (_: Exception) { return emptyList() }
        return docs.map { d ->
            LeaveRecord(
                id = d.id,
                uid = d.getString("uid") ?: uid,
                name = d.getString("name") ?: "",
                date = d.getString("date") ?: "",
                reason = d.getString("reason") ?: "",
                note = d.getString("note") ?: "",
                photo = d.getString("photo"),
                status = d.getString("status") ?: "pending",
                createdAtMs = d.getTimestamp("createdAt")?.toDate()?.time ?: 0L
            )
        }.sortedByDescending { it.date }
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


    suspend fun submitOvertime(
        emp: Employee,
        date: String,
        startTime: String,
        endTime: String,
        hours: Double,
        reason: String
    ): String {
        val ref = db.collection("overtime").document()
        val payload = mapOf(
            "uid" to emp.uid,
            "name" to emp.name,
            "email" to emp.email,
            "position" to emp.position,
            "phone" to emp.phone,
            "date" to date,
            "startTime" to startTime,
            "endTime" to endTime,
            "hours" to hours,
            "reason" to reason,
            "status" to "pending",
            "createdAt" to FieldValue.serverTimestamp(),
            "clientTime" to System.currentTimeMillis()
        )
        withTimeout(30_000) { ref.set(payload).await() }
        return ref.id
    }

    suspend fun myOvertimes(uid: String): List<OvertimeRecord> {
        val docs = try {
            db.collection("overtime").whereEqualTo("uid", uid).get().await().documents
        } catch (_: Exception) { return emptyList() }
        return docs.map { d ->
            OvertimeRecord(
                id = d.id,
                uid = d.getString("uid") ?: uid,
                name = d.getString("name") ?: "",
                date = d.getString("date") ?: "",
                startTime = d.getString("startTime") ?: "",
                endTime = d.getString("endTime") ?: "",
                hours = (d.getDouble("hours") ?: (d.getLong("hours")?.toDouble()) ?: 0.0),
                reason = d.getString("reason") ?: "",
                status = d.getString("status") ?: "pending",
                createdAtMs = d.getTimestamp("createdAt")?.toDate()?.time ?: 0L
            )
        }.sortedByDescending { it.date }
    }

}
