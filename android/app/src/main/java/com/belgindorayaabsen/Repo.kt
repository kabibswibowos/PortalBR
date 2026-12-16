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


    suspend fun submitAbsencePermission(emp: Employee, from: String, until: String, reason: String) {
        val data = mapOf("uid" to emp.uid, "name" to emp.name, "position" to emp.position,
            "fromDate" to from, "untilDate" to until, "reason" to reason,
            "status" to "pending", "createdAt" to FieldValue.serverTimestamp())
        db.collection("absence_permissions").add(data).await()
    }

    suspend fun submitLatePermission(emp: Employee, expectedTime: String, reason: String, photoPath: String) {
        val date = LocalDate.now(Config.ZONE).toString()
        val data = mapOf("uid" to emp.uid, "name" to emp.name, "position" to emp.position,
            "date" to date, "expectedTime" to expectedTime,
            "expectedMinute" to (expectedTime.substringBefore(":").toInt() * 60 + expectedTime.substringAfter(":").toInt()),
            "reason" to reason, "photo" to photoPath, "status" to "pending", "createdAt" to FieldValue.serverTimestamp())
        db.collection("late_permissions").document("${emp.uid}_${date.replace("-", "")}").set(data).await()
    }

    suspend fun latePermission(uid: String, date: String = LocalDate.now(Config.ZONE).toString()): DocumentSnapshot? =
        db.collection("late_permissions").document("${uid}_${date.replace("-", "")}").get().await().takeIf { it.exists() }

    suspend fun permissionHistory(uid: String): List<Map<String, Any?>> {
        val abs = db.collection("absence_permissions").whereEqualTo("uid", uid).get().await().documents.map { it.data.orEmpty() + mapOf("kind" to "Izin tidak masuk") }
        val late = db.collection("late_permissions").whereEqualTo("uid", uid).get().await().documents.map { it.data.orEmpty() + mapOf("kind" to "Izin terlambat") }
        return (abs + late).sortedByDescending { (it["createdAt"] as? Timestamp)?.seconds ?: 0L }.take(20)
    }

    suspend fun logAttempt(uid: String, data: Map<String, Any?>) {
        try {
            withTimeout(15_000) {
                db.collection("attempts").add(data + mapOf("uid" to uid, "ts" to FieldValue.serverTimestamp())).await()
            }
        } catch (_: Exception) { }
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
