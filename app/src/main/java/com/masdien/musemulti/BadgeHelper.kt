package com.masdien.musemulti

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Badge angka di ikon launcher (v0.21).
 *
 * Jalur standar Android (API 26+, dan ini yang dipakai One UI
 * Samsung di Android 8+): launcher menampilkan badge dari
 * notifikasi aktif aplikasi. Karena itu badge dijaga lewat satu
 * notifikasi ringkasan (ID 999) yang membawa setNumber(total
 * belum dibaca) — launcher One UI menampilkan angka itu di ikon.
 * Notifikasi ringkasan tampil di shade dengan prioritas LOW
 * (tanpa bunyi/getar), tidak bisa di-swipe (ongoing) supaya badge
 * tetap sinkron sampai semua dibaca; ketuk untuk membuka dashboard.
 * Notifikasi per akun digabung dalam satu grup ("muse_replies")
 * dengan ringkasan ini sebagai group summary, supaya angka
 * ringkasan yang jadi patokan badge, bukan jumlah notifikasi.
 *
 * Yang TIDAK dipakai: legacy Samsung BadgeProvider
 * (com.sec.android.provider.badge) — mekanisme pra-Android 8,
 * butuh izin tambahan, dan diabaikan One UI di API 28+ (minSdk
 * aplikasi ini 28). Jalur standar di atas sudah cukup.
 *
 * Hitungan = total unread dari akun yang TIDAK dibisukan.
 * Akun yang dibisukan tetap menghitung statistik dashboard, tapi
 * tidak menyalakan badge (bisukan = "jangan beri tahu saya").
 */
object BadgeHelper {
    private const val CHANNEL_ID = "muse_badge"
    private const val CHANNEL_NAME = "Belum dibaca"
    private const val SUMMARY_NOTIFICATION_ID = 999
    const val GROUP_KEY = "muse_replies"

    /** Akun tidak dibisukan yang punya balasan belum dibaca. */
    private fun unreadAccounts(context: Context): List<Pair<String, Int>> =
        AccountStore.load(context).mapNotNull { (slotId, name) ->
            val s = DashboardStore.getStats(context, slotId)
            if (s.muted || s.unread <= 0) null else name to s.unread
        }.sortedWith(
            compareByDescending<Pair<String, Int>> { it.second }
                .thenBy { it.first.lowercase() },
        )

    /** Total belum dibaca dari akun yang tidak dibisukan. */
    fun totalUnreadUnmuted(context: Context): Int =
        unreadAccounts(context).sumOf { it.second }

    /**
     * Sinkronkan badge dengan total saat ini. Total 0 = cabut
     * notifikasi ringkasan (badge hilang). Dipanggil dari:
     * - MuseActivity.NotifyBridge.onReplyFinished (setelah recordReply)
     * - MuseActivity.onResume (setelah markOpened)
     * - MainActivity.refresh() (dashboard dibuka, bisukan diubah,
     *   akun dihapus — semua lewat refresh())
     */
    fun syncBadge(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val unreadAccounts = unreadAccounts(context)
        val total = unreadAccounts.sumOf { it.second }
        if (total <= 0) {
            nm.cancel(SUMMARY_NOTIFICATION_ID)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "Menjaga badge jumlah belum dibaca di ikon aplikasi"
                        setShowBadge(true)
                    },
                )
            }
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // Ringkasan menyebut SIAPA yang belum dibaca (v0.18),
        // bukan hanya totalnya — user tidak perlu menebak akun
        // mana yang harus dibuka dari angka "2 belum dibaca".
        val namesText = unreadAccounts.joinToString(" • ") { (name, count) ->
            "$name $count"
        }
        val title = if (unreadAccounts.size == 1) {
            "${unreadAccounts[0].first} — ${unreadAccounts[0].second} belum dibaca"
        } else {
            "$total balasan belum dibaca"
        }
        val inbox = Notification.InboxStyle()
            .setBigContentTitle("Eka Corp — belum dibaca")
            .setSummaryText("$total balasan belum dibaca")
        unreadAccounts.take(6).forEach { (name, count) ->
            inbox.addLine("● $name — $count balasan belum dibaca")
        }
        if (unreadAccounts.size > 6) {
            inbox.addLine("+${unreadAccounts.size - 6} akun lain")
        }
        val notif = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(namesText)
            .setStyle(inbox)
            .setNumber(total)
            .setBadgeIconType(Notification.BADGE_ICON_SMALL)
            .setGroup(GROUP_KEY)
            .setGroupSummary(true)
            .setContentIntent(pending)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
        nm.notify(SUMMARY_NOTIFICATION_ID, notif)
    }
}
