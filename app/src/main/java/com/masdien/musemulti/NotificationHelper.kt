package com.masdien.musemulti

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Notifikasi "Muse selesai menjawab" (v0.14).
 *
 * Satu notifikasi per akun (ID = 1000 + nomor slot), jadi notif
 * tiap akun tidak saling menimpa. Judulnya nama akun, isinya
 * cuplikan baris pertama jawaban Muse (atau "Muse selesai
 * menjawab" kalau cuplikannya tidak ketemu). Ketuk notif untuk
 * membuka sesi akun itu.
 *
 * Channel dibuat sekali; kalau pengguna mematikan channel ini di
 * Pengaturan HP, notif tidak tampil sampai dihidupkan lagi.
 * Pakai API framework langsung (tanpa androidx.core) supaya tidak
 * menambah dependensi.
 */
object NotificationHelper {
    private const val CHANNEL_ID = "muse_reply_done"
    private const val CHANNEL_NAME = "Muse selesai menjawab"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Tampil saat Muse selesai menjawab di salah satu akun"
            },
        )
    }

    fun notifyReplyDone(
        context: Context,
        accountName: String,
        slotIndex: Int,
        snippet: String,
        activityClass: Class<out MuseActivity>,
    ) {
        ensureChannel(context)
        val intent = Intent(context, activityClass).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        val pending = PendingIntent.getActivity(
            context,
            slotIndex,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = snippet.ifEmpty { "Muse selesai menjawab" }
        val notif = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(accountName)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setGroup(BadgeHelper.GROUP_KEY)
            .setAutoCancel(true)
            .build()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(1000 + slotIndex, notif)
    }
}
