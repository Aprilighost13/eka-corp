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

    // ---- Notifikasi "Menunggu persetujuan" (v0.5) ----
    // Channel terpisah dengan IMPORTANCE_HIGH: permintaan
    // persetujuan bersifat menunggu keputusan user, jadi harus
    // lebih menonjol daripada notif balasan selesai. ID notif
    // 2000 + nomor slot (pisah dari reply-done 1000+), satu per
    // akun; dibatalkan begitu UI persetujuannya hilang dari sesi.
    private const val APPROVAL_CHANNEL_ID = "muse_approval"
    private const val APPROVAL_CHANNEL_NAME = "Menunggu persetujuan"

    fun ensureApprovalChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(APPROVAL_CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                APPROVAL_CHANNEL_ID,
                APPROVAL_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Tampil saat Muse menunggu persetujuan di salah satu akun"
            },
        )
    }

    fun notifyApproval(
        context: Context,
        accountName: String,
        slotIndex: Int,
        snippet: String,
        activityClass: Class<out MuseActivity>,
    ) {
        ensureApprovalChannel(context)
        val intent = Intent(context, activityClass).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        // Request code 2000+ supaya PendingIntent-nya tidak
        // bertabrakan dengan milik reply-done (yang memakai
        // slotIndex polos untuk activity yang sama).
        val pending = PendingIntent.getActivity(
            context,
            2000 + slotIndex,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = snippet.ifEmpty { "Muse menunggu persetujuanmu" }
        val notif = Notification.Builder(context, APPROVAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Menunggu persetujuan — $accountName")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(2000 + slotIndex, notif)
    }

    /** Batalkan notif persetujuan satu akun (dipanggil saat UI
     * persetujuannya sudah tidak tampil di sesi). */
    fun cancelApproval(context: Context, slotIndex: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(2000 + slotIndex)
    }
}
