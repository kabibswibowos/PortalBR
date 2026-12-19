package com.belgindorayaabsen

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class HrMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        // Jika token diperbarui saat Mandor sedang login, simpan ulang. Jika belum login,
        // HomeScreen akan mendaftarkan token setelah autentikasi berikutnya.
        if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser != null) {
            com.google.firebase.functions.FirebaseFunctions.getInstance("asia-southeast1")
                .getHttpsCallable("registerManagerDeviceToken")
                .call(mapOf("token" to token))
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val context: Context = applicationContext
        val channelId = "hr_attendance"

        val manager = context.getSystemService(
            Context.NOTIFICATION_SERVICE
        ) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Notifikasi HR",
                NotificationManager.IMPORTANCE_HIGH
            )
            manager.createNotificationChannel(channel)
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)

        val pendingIntent: PendingIntent? = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE
            )
        }

        val title: String = message.notification?.title
            ?: message.data["title"]
            ?: "HR Portal BR"

        val body: String = message.notification?.body
            ?: message.data["body"]
            ?: "Ada informasi kehadiran anak buah."

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(com.belgindorayaabsen.R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        manager.notify(
            (System.currentTimeMillis() % Int.MAX_VALUE).toInt(),
            notification
        )
    }
}
