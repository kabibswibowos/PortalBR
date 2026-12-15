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
