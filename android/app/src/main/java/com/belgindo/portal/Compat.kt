package com.belgindo.portal

import android.app.DatePickerDialog
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject

/** Pengganti ringan Timestamp/DocumentSnapshot database lama agar UI lama tetap dipakai. */
class Ts(val millis: Long) { fun toDate() = java.util.Date(millis) }
typealias Timestamp = Ts

class Doc(val id: String, private val m: Map<String, Any?> = emptyMap()) {
    fun exists() = m.isNotEmpty()
    fun get(path: String): Any? {
        var c: Any? = m
        for (k in path.split('.')) c = (c as? Map<*, *>)?.get(k) ?: return null
        return c
    }
    fun getString(p: String) = get(p) as? String
    fun getDouble(p: String) = (get(p) as? Number)?.toDouble()
    fun getLong(p: String) = (get(p) as? Number)?.toLong()
    fun getBoolean(p: String) = get(p) as? Boolean
    fun getTimestamp(p: String): Ts? = when (val v = get(p)) {
        is Number -> Ts(v.toLong())
        is String -> runCatching { Ts(java.time.OffsetDateTime.parse(v).toInstant().toEpochMilli()) }.getOrNull()
        else -> null
    }
}
typealias DocumentSnapshot = Doc

fun jsonToAny(v: Any?): Any? = when (v) {
    null, JSONObject.NULL -> null
    is JSONObject -> v.keys().asSequence().associateWith { jsonToAny(v.get(it)) }
    is JSONArray -> (0 until v.length()).map { jsonToAny(v.get(it)) }
    else -> v
}

/** Dialog kalender tema bawaan tampil kecil; tampilkan diperlebar mengikuti lebar layar. */
fun DatePickerDialog.showWide() {
    show()
    window?.setLayout(
        (context.resources.displayMetrics.widthPixels * 0.92f).toInt(),
        WindowManager.LayoutParams.WRAP_CONTENT
    )
}
