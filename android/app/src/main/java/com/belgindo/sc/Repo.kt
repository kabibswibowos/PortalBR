package com.belgindo.sc

import android.util.Base64
import android.content.Context
import java.util.UUID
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
        OAuth.google(activity)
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

    // ---- Pusat Bantuan (dipertahankan) ----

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

    // ---- Profil & onboarding akun sendiri ----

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

    suspend fun employee(uid: String): Employee? {
        val p = Api.call("saya").optJSONObject("profil") ?: return null
        return Employee.from(Doc(uid, jsonMap(p)))
    }

    /** Membatalkan pendaftaran berstatus menunggu; data diri dan foto KTP dihapus di server. */
    suspend fun cancelRegistration() {
        Api.call("batal_daftar")
    }

    /** Konfirmasi kehadiran undangan interview dari HR. */
    suspend fun respondInterview(attending: Boolean, reason: String = "") {
        val body = JSONObject().put("jawaban", if (attending) "attending" else "cannot_attend")
        if (!attending) body.put("alasan", reason.trim())
        Api.call("konfirmasi", body)
    }

    /** Mengirim pendaftaran karyawan baru (status pending, menunggu persetujuan HR). */
    suspend fun createEmployee(uid: String, data: Map<String, Any?>) {
        val payload = JSONObject(data).put("portal", "sc")
        Api.call("daftar", payload)
    }

    /** Foto master diunggah dahulu, lalu embedding disimpan oleh Function Appwrite. */
    suspend fun registerFace(uid: String, embedding: List<Float>, masterPhoto: String, spoofScore: Double) {
        require(embedding.size == Employee.DIM * 3) { "Templat wajah tidak lengkap." }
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

    // ---- Absensi Security sendiri (online, wajah + GPS) ----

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

    // ---- Izin & cuti milik Security sendiri ----

    suspend fun submitAbsence(uid: String, emp: Employee, startDate: String, endDate: String, reason: String, category: String, photoPath: String?, timeRange: String? = null, leaveType: String = "", attachments: List<String> = emptyList()) {
        val body = JSONObject().put("startDate", startDate).put("endDate", endDate)
            .put("reason", reason).put("category", category).put("attachment", photoPath ?: attachments.firstOrNull() ?: "")
        if (attachments.isNotEmpty()) body.put("attachments", JSONArray(attachments))
        if (leaveType.isNotBlank()) body.put("leaveType", leaveType)
        timeRange?.split("-")?.takeIf { it.size == 2 }?.let { body.put("fromTime", it[0]).put("toTime", it[1]) }
        Api.call("ajukan_izin", body)
    }

    suspend fun submitLatePermission(uid: String, emp: Employee, date: String, reason: String, requestedTime: String, photoPath: String?, attachments: List<String> = emptyList()) {
        val body = JSONObject().put("date", date).put("reason", reason)
            .put("requestedTime", requestedTime).put("attachment", photoPath ?: attachments.firstOrNull() ?: "")
        if (attachments.isNotEmpty()) body.put("attachments", JSONArray(attachments))
        Api.call("ajukan_terlambat", body)
    }

    suspend fun cancelPermission(requestId: String, reason: String = "") {
        Api.call("batalkan_izin", JSONObject().put("requestId", requestId).put("reason", reason))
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
        }.sortedByDescending { it.date }
    }

    // ================= Portal SC: absensi manual & pemantauan online =================

    /** Daftar karyawan akun absen online hari ini (hanya melihat). */
    suspend fun scOnlineList(): List<ScOnlinePerson> {
        val arr = Api.call("sc_online_list").optJSONArray("rows") ?: return emptyList()
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            ScOnlinePerson(
                uid = o.optString("uid"),
                name = o.optString("name"),
                divisi = o.optString("divisi"),
                hadir = o.optBoolean("hadir"),
                masuk = o.optString("masuk"),
                pulang = o.optString("pulang")
            )
        }
    }

    /** Daftar karyawan absensi manual + batas lembur (menit setelah jam pulang) dari desktop. */
    suspend fun scManualList(): Pair<List<ScPerson>, Int> {
        val o = Api.call("sc_manual_list")
        val arr = o.optJSONArray("rows") ?: JSONArray()
        val rows = (0 until arr.length()).map {
            val r = arr.getJSONObject(it)
            fun baca(key: String): ScMark? = r.optJSONObject(key)?.let { m ->
                ScMark(m.optString("waktu"), m.optString("oleh"), m.optString("lembur"))
            }
            ScPerson(
                uid = r.optString("uid"),
                name = r.optString("name"),
                divisi = r.optString("divisi"),
                position = r.optString("position"),
                scheduleStart = r.optString("scheduleStart", "08:00").ifBlank { "08:00" },
                scheduleEnd = r.optString("scheduleEnd", "16:00").ifBlank { "16:00" },
                workDay = r.optBoolean("workDay", true),
                shiftLabel = r.optString("shiftLabel", "normal").ifBlank { "normal" },
                masuk = baca("masuk"),
                pulang = baca("pulang"),
                izinTerlambat = r.optBoolean("izinTerlambat"),
                izinStatus = r.optString("izinStatus", "none")
            )
        }
        return rows to o.optInt("batasLemburMenit", 30)
    }

    /** Hasil pencatatan toggle manual. */
    sealed interface ScCatatResult {
        data class Ok(val waktu: String, val lembur: String) : ScCatatResult
        data class PerluKonfirmasi(val pesan: String) : ScCatatResult
        data object TanyaLembur : ScCatatResult
    }

    /**
     * Security menyalakan toggle Masuk/Pulang karyawan manual.
     * Server memvalidasi ulang jendela waktu, menyimpan atomik (satu kali pakai),
     * dan meminta konfirmasi/lembur bila diperlukan.
     */
    suspend fun scManualCatat(uid: String, jenis: String, lembur: String = "", konfirmasi: Boolean = false): ScCatatResult {
        val body = JSONObject().put("uid", uid).put("jenis", jenis)
        if (lembur.isNotBlank()) body.put("lembur", lembur)
        if (konfirmasi) body.put("konfirmasi", true)
        val res = Api.call("sc_manual_catat", body)
        if (res.optBoolean("tanyaLembur")) return ScCatatResult.TanyaLembur
        if (res.optBoolean("butuhKonfirmasi")) return ScCatatResult.PerluKonfirmasi(res.optString("pesan"))
        return ScCatatResult.Ok(res.optString("waktu"), res.optString("lembur"))
    }

    /** Security mengajukan izin untuk karyawan manual (tanpa HP) disertai foto bila perlu. */
    suspend fun buatkanIzinSc(uid: String, category: String, startDate: String, endDate: String, reason: String, requestedTime: String, attachments: List<String> = emptyList()) {
        val body = JSONObject().put("uid", uid).put("category", category).put("startDate", startDate)
            .put("endDate", endDate.ifBlank { startDate }).put("reason", reason)
        if (requestedTime.isNotBlank()) body.put("requestedTime", requestedTime)
        if (attachments.isNotEmpty()) body.put("attachments", JSONArray(attachments))
        Api.call("buatkan_izin_sc", body)
    }

    /** Daftarkan karyawan manual baru lewat pindai KTP; masuk ke daftar tunggu HR. */
    suspend fun daftarKaryawanManual(data: Map<String, Any?>): String {
        val res = Api.call("daftar_karyawan_manual", JSONObject(data))
        return res.optString("uid")
    }

    // ---- Format & hitungan ----

    private val tf = DateTimeFormatter.ofPattern("HH:mm")
    fun fmt(t: Timestamp): String = t.toDate().toInstant().atZone(Config.ZONE).toLocalTime().format(tf)

    fun lateMinutes(t: Timestamp, workStart: String): Int {
        val start = LocalTime.parse(workStart)
        val at = t.toDate().toInstant().atZone(Config.ZONE).toLocalTime().withSecond(0).withNano(0)
        val diff = java.time.Duration.between(start, at).toMinutes().toInt()
        return if (diff > 0) diff else 0
    }
}
