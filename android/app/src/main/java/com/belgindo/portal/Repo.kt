package com.belgindo.portal

import android.util.Base64
import android.content.Context
import java.util.UUID
import io.appwrite.enums.OAuthProvider
import io.appwrite.exceptions.AppwriteException
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

object Repo {
    class AppUser(val uid: String, val email: String?, val displayName: String?)
    @Volatile var user: AppUser? = null
        private set

    suspend fun loadUser(): AppUser? = try {
        val u = Api.account.get()
        AppUser(u.id, u.email, u.name).also { user = it }
    } catch (e: AppwriteException) {
        if (e.code == 401) user = null
        user
    }

    suspend fun googleSignIn(activity: androidx.activity.ComponentActivity) {
        Api.account.createOAuth2Session(activity, OAuthProvider.GOOGLE)
        loadUser()
    }

    suspend fun signOut() { try { Api.account.deleteSession("current") } finally { user = null } }

    private fun fcmInstallationId(context: Context): String {
        val prefs = context.getSharedPreferences("belgindo_push", Context.MODE_PRIVATE)
        val existing = prefs.getString("installation_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("installation_id", created).apply()
        return created
    }

    suspend fun registerFcmToken(context: Context, token: String) {
        val installationId = fcmInstallationId(context)
        Api.call("register_fcm_token", JSONObject().put("installationId", installationId)
            .put("token", token).put("platform", "android").put("appVersion", BuildConfig.VERSION_NAME))
        context.getSharedPreferences("belgindo_push", Context.MODE_PRIVATE).edit()
            .putString("registered_token", token).apply()
    }

    suspend fun unregisterFcmToken(context: Context) {
        val installationId = fcmInstallationId(context)
        Api.call("unregister_fcm_token", JSONObject().put("installationId", installationId))
        context.getSharedPreferences("belgindo_push", Context.MODE_PRIVATE).edit()
            .remove("registered_token").apply()
    }

    private fun parseTs(v: Any?): Timestamp? = when (v) {
        is Number -> Timestamp(v.toLong())
        is String -> runCatching { Timestamp(OffsetDateTime.parse(v).toInstant().toEpochMilli()) }.getOrNull()
        else -> null
    }

    private fun jsonMap(o: JSONObject): Map<String, Any?> = jsonToAny(o) as? Map<String, Any?> ?: emptyMap()
    suspend fun holidays(year: Int): List<Map<String, Any?>> {
        val arr = Api.call("libur", JSONObject()).optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val date = o.optString("tanggal")
            if (!date.startsWith("%04d-".format(year))) null else mapOf(
                "date" to date, "name" to o.optString("name"),
                "type" to if (o.optString("jenis") in listOf("nasional", "national")) "national" else "joint_leave"
            )
        }
    }

    suspend fun notifications(): List<Map<String, Any?>> {
        val arr = Api.call("pemberitahuan").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map { jsonMap(arr.getJSONObject(it)) }
    }

    suspend fun markNotificationRead(notificationId: String) {
        Api.call("tandai_notifikasi_dibaca", JSONObject().put("notificationId", notificationId))
    }

    suspend fun requestAttendanceCorrection(date: String, type: String, requestedTime: String, reason: String): JSONObject =
        Api.call("ajukan_koreksi_absen", JSONObject().put("date", date).put("type", type)
            .put("requestedTime", requestedTime).put("reason", reason))

    suspend fun attendanceCorrections(): List<Map<String, Any?>> {
        val arr = Api.call("riwayat_koreksi_absen").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map { jsonMap(arr.getJSONObject(it)) }
    }

    /** Riwayat perubahan status kepegawaian milik akun yang sedang login. */
    suspend fun employmentHistory(): List<Map<String, Any?>> {
        val arr = Api.call("riwayat_kepegawaian").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map { jsonMap(arr.getJSONObject(it)) }
    }

    /** Hak, pemakaian, saldo, dan riwayat cuti milik akun yang sedang login. */
    suspend fun leaveSummary(year: Int): Map<String, Any?> {
        val o = Api.call("saldo_cuti_saya", JSONObject().put("year", year))
        return jsonMap(o)
    }

    suspend fun helpCreate(category: String, subject: String, message: String, requestDate: String): Map<String, Any?> {
        val o = Api.call("help_create", JSONObject().put("category", category).put("subject", subject).put("message", message).put("requestDate", requestDate))
        return o.optJSONObject("conversation")?.let { jsonMap(it) } ?: emptyMap()
    }

    suspend fun helpConversations(): List<Map<String, Any?>> {
        val a = Api.call("help_my_conversations").optJSONArray("rows") ?: return emptyList()
        return (0 until a.length()).map { jsonMap(a.getJSONObject(it)) }
    }

    suspend fun helpMessages(conversationId: String): List<Map<String, Any?>> {
        val a = Api.call("help_my_messages", JSONObject().put("conversationId", conversationId)).optJSONArray("rows") ?: return emptyList()
        return (0 until a.length()).map { jsonMap(a.getJSONObject(it)) }
    }

    suspend fun helpReply(conversationId: String, message: String) {
        Api.call("help_my_reply", JSONObject().put("conversationId", conversationId).put("message", message))
    }

    suspend fun warningLetters(): List<Map<String, Any?>> {
        val arr = Api.call("surat_peringatan_saya").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map { jsonMap(arr.getJSONObject(it)) }
    }

    suspend fun bootstrap(uid: String): Triple<Employee?, OfficeConfig, RegistrationRejection?> {
        val payload = Api.call("saya")
        val profile = payload.optJSONObject("profil")?.let { Employee.from(Doc(uid, jsonMap(it))) }
        val officePayload = payload.optJSONObject("kantor")
            ?: throw ApiError("Konfigurasi kantor tidak diterima dari server.")
        val rejectPayload = payload.optJSONObject("penolakan")
        val rejection = rejectPayload?.let {
            RegistrationRejection("rejected", parseTs(it.optString("rejectedAt")), parseTs(it.optString("expiresAt")))
        }
        return Triple(profile, OfficeConfig.fromJson(officePayload), rejection)
    }

    suspend fun office(): OfficeConfig {
        val payload = Api.call("saya").optJSONObject("kantor")
            ?: throw ApiError("Konfigurasi kantor tidak diterima dari server.")
        return OfficeConfig.fromJson(payload)
    }

    suspend fun employee(uid: String): Employee? {
        val p = Api.call("saya").optJSONObject("profil") ?: return null
        return Employee.from(Doc(uid, jsonMap(p)))
    }


    /** Membatalkan pendaftaran berstatus menunggu; data diri dan foto KTP dihapus di server. */
    suspend fun cancelRegistration() {
        Api.call("batal_daftar")
    }

    suspend fun respondToInterview(response: String, reason: String = "") {
        require(response == "attending" || response == "cannot_attend")
        Api.call("konfirmasi", JSONObject().put("jawaban", response).put("alasan", reason))
    }

    suspend fun createEmployee(uid: String, data: Map<String, Any?>) {
        val payload = JSONObject(data)
        Api.call("daftar", payload)
    }

    /** Foto master diunggah dahulu, lalu embedding disimpan oleh Function Appwrite. */
    suspend fun registerFace(uid: String, embedding: List<Float>, masterPhoto: String, spoofScore: Double) {
        require(embedding.size == Employee.DIM * 3) { "Templat wajah tidak lengkap." }
        // Endpoint `wajah` memang menerima storage path, lalu server menghitung
        // fileId deterministik dari path tersebut (lihat main.py: fid(path)).
        val masterStoragePath = "master/${uid}_${UUID.randomUUID()}.jpg"
        val uploaded = Api.call("unggah", JSONObject().put("path", masterStoragePath).put("fileBase64", masterPhoto))
        val fileId = uploaded.optString("fileId")
        try {
            Api.call("wajah", JSONObject()
                .put("path", masterStoragePath)
                .put("embedding", JSONArray(embedding.map { (it * 100000f).toInt() / 100000f }))
                .put("spoofScore", spoofScore)
                .put("consentVersion", Consent.VERSION))
        } catch (e: Exception) {
            if (fileId.isNotBlank()) runCatching { cleanupUnreferencedPhoto(fileId) }
            throw e
        }
    }

    suspend fun myMasterPhotoUrl(): String? = Api.call("fotoSaya").optString("url").takeIf { it.startsWith("data:image/") }
    suspend fun cleanupUnreferencedPhoto(fileId: String) {
        if (fileId.isNotBlank()) Api.call("bersihkan", JSONObject().put("fileId", fileId))
    }

    fun todayId(uid: String) = "${uid}_${LocalDate.now(Config.ZONE).toString().replace("-", "") }"
    @Volatile var lastLateLevel: String = "normal"
        private set

    private fun dayDoc(id: String, o: JSONObject?): Doc = if (o == null) Doc(id) else Doc(id, jsonMap(o))

    suspend fun today(uid: String): DocumentSnapshot = dayDoc(todayId(uid), Api.call("hariIni").optJSONObject("doc"))
    suspend fun todayServer(uid: String): DocumentSnapshot = today(uid)

    suspend fun submitAttendance(
        type: String, emp: Employee, lat: Double, lng: Double, accuracy: Double, locationAgeMs: Long,
        locationTimeMillis: Long, faceScore: Double, spoofScore: Double, startSimilarity: Double,
        deviceId: String, photoJpeg: ByteArray, faceCrop: String
    ): Timestamp {
        require(type == "checkIn" || type == "checkOut") { "Jenis absensi tidak valid." }
        require(photoJpeg.isNotEmpty() && photoJpeg.size <= 2 * 1024 * 1024) { "Ukuran foto absensi tidak valid atau terlalu besar." }
        val body = JSONObject().put("type", type).put("lat", lat).put("lng", lng).put("accuracy", accuracy)
            .put("locationAgeMs", locationAgeMs).put("locationTimeMillis", locationTimeMillis)
            .put("requestId", UUID.nameUUIDFromBytes("${emp.uid}|${type}|${LocalDate.now(Config.ZONE)}".toByteArray()).toString())
            .put("faceScore", faceScore).put("spoofScore", spoofScore).put("startSimilarity", startSimilarity)
            .put("deviceId", deviceId).put("clientTime", System.currentTimeMillis())
            .put("photoBase64", Base64.encodeToString(photoJpeg, Base64.NO_WRAP))
            .put("faceCropBase64", faceCrop)
        val res = Api.call("absen", body)
        val ts = parseTs(res.optLong("timestampMillis").takeIf { it > 0 })
            ?: throw ApiError("Server tidak mengembalikan waktu absensi yang valid.")
        lastLateLevel = res.optString("lateLevel", "normal")
        return ts
    }

    suspend fun submitAbsence(uid: String, emp: Employee, startDate: String, endDate: String, reason: String, category: String, photoPath: String?, timeRange: String? = null, leaveType: String = "", attachments: List<String> = emptyList()) {
        val body = JSONObject().put("startDate", startDate).put("endDate", endDate)
            .put("reason", reason).put("category", category).put("attachment", photoPath ?: attachments.firstOrNull() ?: "")
        if (attachments.isNotEmpty()) body.put("attachments", JSONArray(attachments))
        // Jenis cuti (menikah / keluarga meninggal / opname / bencana alam / lainnya) hanya untuk kategori Cuti.
        if (leaveType.isNotBlank()) body.put("leaveType", leaveType)
        // Hanya Izin Keluar Sementara yang membawa rentang jam "HH:mm-HH:mm".
        timeRange?.split("-")?.takeIf { it.size == 2 }?.let { body.put("fromTime", it[0]).put("toTime", it[1]) }
        Api.call("ajukan_izin", body)
    }

    suspend fun submitLatePermission(uid: String, emp: Employee, date: String, reason: String, requestedTime: String, photoPath: String?, attachments: List<String> = emptyList()) {
        val body = JSONObject().put("date", date).put("reason", reason)
            .put("requestedTime", requestedTime).put("attachment", photoPath ?: attachments.firstOrNull() ?: "")
        if (attachments.isNotEmpty()) body.put("attachments", JSONArray(attachments))
        Api.call("ajukan_terlambat", body)
    }

    /** Batalkan pengajuan izin/cuti yang masih pending. Prioritas fitur. */
    suspend fun cancelPermission(requestId: String, reason: String = "") {
        Api.call("batalkan_izin", JSONObject().put("requestId", requestId).put("reason", reason))
    }

    /** Ajukan perubahan telepon/alamat — menunggu persetujuan HR. Tidak menambah kolom permanen di tabel karyawan. */
    suspend fun requestProfileChange(field: String, newValue: String) {
        Api.call("ajukan_ubah_profil", JSONObject().put("field", field).put("newValue", newValue))
    }

    /** Simpan kontak darurat (array maks. 3) ke 1 kolom JSON `emergencyContacts`. */
    suspend fun saveEmergencyContacts(contacts: List<EmergencyContact>) {
        val arr = JSONArray()
        contacts.take(3).forEach { c ->
            arr.put(JSONObject().put("name", c.name.trim()).put("phone", c.phone.trim()).put("relation", c.relation.trim()).put("address", c.address.trim()))
        }
        Api.call("simpan_kontak_darurat", JSONObject().put("emergencyContacts", arr))
    }

    /** Ketersediaan tim (siapa cuti/izin) pada rentang tanggal. Koleksi terpisah — tanpa kolom karyawan baru. */
    suspend fun teamAvailability(startDate: String, endDate: String): List<Map<String, Any?>> {
        val arr = Api.call("ketersediaan_tim", JSONObject().put("startDate", startDate).put("endDate", endDate)).optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map { jsonMap(arr.getJSONObject(it)) }
    }

    /** Preview potongan saldo cuti (hari kerja) untuk rentang tanggal. Server boleh mengembalikan workDays; fallback hitung lokal. */
    suspend fun leaveDeductionPreview(startDate: String, endDate: String, leaveType: String = ""): Map<String, Any?> {
        return try {
            jsonMap(Api.call("preview_potongan_cuti", JSONObject().put("startDate", startDate).put("endDate", endDate).put("leaveType", leaveType)))
        } catch (_: Exception) {
            emptyMap()
        }
    }

    suspend fun approvedLatePermission(uid: String, date: String): DocumentSnapshot? {
        val o = Api.call("cek_izin_terlambat", JSONObject().put("date", date))
        return if (o.optBoolean("approved")) Doc(date, jsonMap(o)) else null
    }

    suspend fun activeOvertime(uid: String): DocumentSnapshot? {
        val o = Api.call("lembur_aktif").optJSONObject("lembur") ?: return null
        val m = jsonMap(o).toMutableMap()
        m["endTime"] = o.optString("end")
        m["reason"] = o.optString("note")
        m["status"] = when (o.optString("status")) {
            "pending_coord" -> "pending"
            "confirmed" -> "approved"
            else -> o.optString("status")
        }
        return Doc(o.optString("$" + "id"), m)
    }

    suspend fun startOvertime(emp: Employee, reason: String, endTime: String): String {
        val start = LocalTime.now(Config.ZONE).format(DateTimeFormatter.ofPattern("HH:mm"))
        val o = Api.call("ajukan_lembur", JSONObject().put("start", start).put("end", endTime).put("note", reason))
        return if (o.optBoolean("isMandiri")) "hr_pending" else "coord_pending"
    }


    suspend fun mandorOvertimes(): List<Map<String, Any?>> {
        val arr = Api.call("list_lembur_koordinator").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            jsonMap(o).toMutableMap().apply {
                put("_id", o.optString("$" + "id"))
                put("endTime", o.optString("end"))
                put("reason", o.optString("note"))
                put("date", o.optString("tanggal"))
            }
        }
    }

    suspend fun reviewMandorOvertime(id: String, decision: String) {
        require(decision in setOf("confirm", "reject", "approved", "rejected"))
        val action = when (decision) { "approved" -> "confirm"; "rejected" -> "reject"; else -> decision }
        Api.call("konfirmasi_lembur", JSONObject().put("lemburId", id).put("keputusan", action))
    }

    suspend fun overtimeHistory(uid: String): List<OvertimeRecord> {
        val arr = Api.call("riwayat_lembur").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val start = o.optString("start").ifBlank { null }
            val end = o.optString("end").ifBlank { null }
            val duration = runCatching { java.time.Duration.between(LocalTime.parse(start ?: "00:00"), LocalTime.parse(end ?: "00:00")).toMinutes().toInt().let { if (it < 0) it + 1440 else it } }.getOrDefault(0)
            OvertimeRecord(o.optString("$" + "id"), o.optString("tanggal"), start, end, o.optString("note"), o.optString("status"), duration)
        }
    }

    suspend fun absenceHistory(uid: String): List<AbsenceRecord> {
        val arr = Api.call("riwayat_izin").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map { i -> arr.getJSONObject(i) }.filter { it.optString("action") == "ajukan_izin" }
            .map { o -> AbsenceRecord(o.optString("startDate"), o.optString("reason"), o.optString("status", "pending"), o.optString("endDate")) }
    }

    suspend fun permissionHistory(uid: String): List<PermissionRecord> {
        val arr = Api.call("riwayat_izin").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val requested = o.optString("requestedTime").ifBlank {
                if (o.optString("fromTime").isBlank()) null else "${o.optString("fromTime")}-${o.optString("toTime")}"
            }
            PermissionRecord(
                id = o.optString("$" + "id").ifBlank { o.optString("id") },
                date = o.optString("startDate"),
                endDate = o.optString("endDate"),
                category = o.optString("category"),
                reason = o.optString("reason"),
                status = o.optString("status", "pending"),
                requestedTime = requested,
                leaveType = o.optString("leaveType")
            )
        }
    }

    suspend fun history(uid: String, emp: Employee): List<DayRecord> {
        val arr = Api.call("riwayat").optJSONArray("riwayat") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val date = o.optString("date")
            val inTs = parseTs(o.optJSONObject("checkIn")?.opt("ts"))
            val outTs = parseTs(o.optJSONObject("checkOut")?.opt("ts"))
            DayRecord(date, inTs?.let { fmt(it) }, outTs?.let { fmt(it) },
                inTs?.let { lateMinutes(it, o.optJSONObject("schedule")?.optString("startTime")?.takeIf(String::isNotBlank) ?: emp.workStart) } ?: 0, o.optString("keterangan"))
        }
    }

    /** Riwayat absensi lengkap untuk satu tahun kalender. */
    suspend fun historyForYear(uid: String, emp: Employee, year: Int): List<DayRecord> {
        val arr = Api.call("riwayat", JSONObject().put("year", year)).optJSONArray("riwayat") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val date = o.optString("date")
            val inTs = parseTs(o.optJSONObject("checkIn")?.opt("ts"))
            val outTs = parseTs(o.optJSONObject("checkOut")?.opt("ts"))
            DayRecord(date, inTs?.let { fmt(it) }, outTs?.let { fmt(it) },
                inTs?.let { lateMinutes(it, o.optJSONObject("schedule")?.optString("startTime")?.takeIf(String::isNotBlank) ?: emp.workStart) } ?: 0, o.optString("keterangan"))
        }.sortedByDescending { it.date }
    }

    private val tf = DateTimeFormatter.ofPattern("HH:mm")
    fun fmt(t: Timestamp): String = t.toDate().toInstant().atZone(Config.ZONE).toLocalTime().format(tf)

    fun lateMinutes(t: Timestamp, workStart: String): Int {
        val start = LocalTime.parse(workStart)
        val at = t.toDate().toInstant().atZone(Config.ZONE).toLocalTime().withSecond(0).withNano(0)
        val diff = java.time.Duration.between(start, at).toMinutes().toInt()
        return if (diff > 0) diff else 0
    }
}
