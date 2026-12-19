package com.belgindorayaabsen

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class HrMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        com.google.firebase.functions.FirebaseFunctions.getInstance("asia-southeast1")
            .getHttpsCallable("registerManagerDeviceToken").call(mapOf("token" to token))
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val channelId = "hr_attendance"
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channelId, "Notifikasi HR", NotificationManager.IMPORTANCE_HIGH))
        }
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        val pending = intent?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        val title = message.notification?.title ?: message.data["title"] ?: "HR Portal BR"
        val body = message.notification?.body ?: message.data["body"] ?: "Ada informasi kehadiran anak buah."
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(com.belgindorayaabsen.R.mipmap.ic_launcher)
            .setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setContentIntent(pending).build()
        manager.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notification)
    }
}
