package com.masdien.musemulti

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Status dashboard per akun (v0.20), disimpan di SharedPreferences.
 *
 * Satu file prefs "muse_dashboard", satu key per slot:
 *   stat_<slotId> = "unread|repliesToday|date|lastOpenedAt|muted|loggedIn|colorIndex"
 *
 * CATATAN PROSES: state ini ditulis dari DUA arah — proses utama
 * (MainActivity: buka akun = tandai dibaca, bisukan, ubah warna)
 * dan proses akun :acc_* (MuseActivity/NotifyBridge: balasan
 * selesai, sesi dibuka, halaman login terdeteksi). Semua akses
 * lewat getSharedPreferences() tiap kali — Android memuat ulang
 * file dari disk kalau isinya berubah sejak proses ini terakhir
 * baca (startReloadIfChangedUnexpectedly), jadi tulis dari proses
 * lain tetap kebaca. Read-modify-write (mis. unread+1) tidak
 * atomik antar proses, tapi kejadiannya cuma di satu proses per
 * field dan selisih satu hitungan bukan masalah di sini.
 *
 * Status login bersifat TERAKHIR DIKETAHUI, bukan cek live: tidak
 * ada WebView yang dibangunkan di background (boros baterai).
 * Flag diperbarui tiap kali sesi akun dibuka dan halamannya
 * selesai dimuat (lihat MuseActivity.onPageFinished).
 */
object DashboardStore {

    private const val PREFS = "muse_dashboard"

    data class Stats(
        val unread: Int = 0,
        val repliesToday: Int = 0,
        /** Tanggal (yyyy-MM-dd) saat repliesToday dihitung. */
        val date: String = "",
        /** Terakhir akun dibuka (epoch ms, 0 = belum pernah). */
        val lastOpenedAt: Long = 0L,
        val muted: Boolean = false,
        /** Sesi terakhir diketahui masih login (default true: akun
         * yang sudah dipakai sehari-hari umumnya masih hidup;
         * dikoreksi saat sesi dibuka lagi). */
        val loggedIn: Boolean = true,
        /** Indeks warna akun (0..4), -1 = otomatis dari slot. */
        val colorIndex: Int = -1,
        /** Berapa kali akun pernah dibuka (v0.8): dasar urutan
         * dashboard & widget "paling sering dibuka". Field ke-8
         * di string simpanan — data lama tanpa field ini terbaca
         * sebagai 0. */
        val openCount: Int = 0,
    )

    private fun todayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun getStats(context: Context, slotId: String): Stats {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("stat_$slotId", null) ?: return Stats()
        val parts = raw.split("|")
        if (parts.size < 7) return Stats()
        val today = todayString()
        val date = parts[2]
        val repliesToday = if (date == today) parts[1].toIntOrNull() ?: 0 else 0
        val stats = Stats(
            unread = parts[0].toIntOrNull() ?: 0,
            repliesToday = repliesToday,
            date = date,
            lastOpenedAt = parts[3].toLongOrNull() ?: 0L,
            muted = parts[4] == "1",
            loggedIn = parts[5] != "0",
            colorIndex = parts[6].toIntOrNull() ?: -1,
            openCount = parts.getOrNull(7)?.toIntOrNull() ?: 0,
        )
        // Rollover tanggal: balasan kemarin tidak lagi dihitung hari ini.
        if (date != today) saveStats(context, slotId, stats.copy(date = today))
        return stats
    }

    fun saveStats(context: Context, slotId: String, s: Stats) {
        val raw = listOf(
            s.unread.toString(),
            s.repliesToday.toString(),
            s.date.ifEmpty { todayString() },
            s.lastOpenedAt.toString(),
            if (s.muted) "1" else "0",
            if (s.loggedIn) "1" else "0",
            s.colorIndex.toString(),
            s.openCount.toString(),
        ).joinToString("|")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("stat_$slotId", raw).apply()
    }

    /**
     * Satu balasan Muse selesai di akun ini. repliesToday selalu
     * naik; unread cuma naik kalau user tidak sedang melihat sesi
     * itu (markUnread = false untuk balasan di sesi foreground).
     */
    fun recordReply(context: Context, slotId: String, markUnread: Boolean) {
        val s = getStats(context, slotId)
        saveStats(
            context, slotId,
            s.copy(
                unread = if (markUnread) s.unread + 1 else s.unread,
                repliesToday = s.repliesToday + 1,
                date = todayString(),
            ),
        )
    }

    /** Akun dibuka: tandai sudah dibaca + catat waktu dibuka +
     * naikkan hitungan buka (v0.8, dasar urutan sering dibuka). */
    fun markOpened(context: Context, slotId: String) {
        val s = getStats(context, slotId)
        saveStats(
            context, slotId,
            s.copy(
                unread = 0,
                lastOpenedAt = System.currentTimeMillis(),
                openCount = s.openCount + 1,
            ),
        )
    }

    fun setLoggedIn(context: Context, slotId: String, loggedIn: Boolean) {
        val s = getStats(context, slotId)
        if (s.loggedIn != loggedIn) saveStats(context, slotId, s.copy(loggedIn = loggedIn))
    }

    fun setMuted(context: Context, slotId: String, muted: Boolean) {
        val s = getStats(context, slotId)
        if (s.muted != muted) saveStats(context, slotId, s.copy(muted = muted))
    }

    fun setColorIndex(context: Context, slotId: String, index: Int) {
        val s = getStats(context, slotId)
        if (s.colorIndex != index) saveStats(context, slotId, s.copy(colorIndex = index))
    }

    /** Sisa token Muse per akun (v0.23), disimpan terpisah dari Stats
     * supaya format 7 kolom Stats lama tetap kebaca tanpa migrasi.
     * Key "token_<slotId>" = "remainingPct|resetText|extraText|checkedAt".
     * remainingPct -1 = belum pernah terbaca (jangan tampilkan angka
     * palsu). resetText mis. "Reset Kamis 09:47", extraText mis.
     * "Token tambahan: 4 M". checkedAt = epoch ms pembacaan terakhir.
     *
     * BEST-EFFORT: angka ini dibaca dari layar Usage muse.ai di dalam
     * WebView akun itu (lihat TOKEN_JS di MuseActivity) — tidak ada
     * API publik. Kalau Muse mengubah tampilan Usage, pembacaan gagal
     * dan nilainya tetap "belum terbaca". */
    data class TokenInfo(
        val remainingPct: Int = -1,
        val resetText: String = "",
        val extraText: String = "",
        val checkedAt: Long = 0L,
    )

    fun getToken(context: Context, slotId: String): TokenInfo {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("token_$slotId", null) ?: return TokenInfo()
        val parts = raw.split("|")
        if (parts.size != 4) return TokenInfo()
        return TokenInfo(
            remainingPct = parts[0].toIntOrNull() ?: -1,
            resetText = parts[1],
            extraText = parts[2],
            checkedAt = parts[3].toLongOrNull() ?: 0L,
        )
    }

    fun saveToken(context: Context, slotId: String, t: TokenInfo) {
        val clean = { s: String -> s.replace("|", " ").replace("\n", " ").trim().take(80) }
        val raw = listOf(
            t.remainingPct.coerceIn(-1, 100).toString(),
            clean(t.resetText),
            clean(t.extraText),
            t.checkedAt.toString(),
        ).joinToString("|")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("token_$slotId", raw).apply()
    }

    // ---- Chat terakhir + status menjawab (v0.13, untuk widget
    // fokus 1 akun) ----
    // "lastreply_<slotId>" = "atMs|snippet" — cuplikan balasan
    // terakhir yang selesai, dari onReplyFinished. Sebelumnya
    // cuplikan ini hanya hidup di notifikasi lalu hilang; kini
    // disimpan supaya widget bisa menampilkannya.
    // "gen_<slotId>" = "startedAtMs" selama Muse terdeteksi
    // sedang menjawab (dari onReplyStarted), dihapus saat
    // selesai. Pembaca wajib memeriksa kesegarannya: proses
    // sesi bisa mati di tengah menjawab dan status ini basi.

    fun saveLastReply(context: Context, slotId: String, snippet: String) {
        val clean = snippet.replace("|", " ").replace("\n", " ").trim().take(140)
        val raw = "${System.currentTimeMillis()}|$clean"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("lastreply_$slotId", raw).apply()
    }

    /** (waktu selesai, cuplikan) balasan terakhir; null bila belum ada. */
    fun getLastReply(context: Context, slotId: String): Pair<Long, String>? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("lastreply_$slotId", null) ?: return null
        val sep = raw.indexOf('|')
        if (sep < 0) return null
        val at = raw.substring(0, sep).toLongOrNull() ?: return null
        return at to raw.substring(sep + 1)
    }

    fun setGenerating(context: Context, slotId: String, generating: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (generating) {
            prefs.edit()
                .putString("gen_$slotId", System.currentTimeMillis().toString())
                .apply()
        } else {
            prefs.edit().remove("gen_$slotId").apply()
        }
    }

    /** Waktu mulai menjawab yang tercatat; 0 bila tidak sedang menjawab. */
    fun getGeneratingSince(context: Context, slotId: String): Long {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("gen_$slotId", null) ?: return 0L
        return raw.toLongOrNull() ?: 0L
    }

    fun clearSlot(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove("stat_$slotId").remove("token_$slotId")
            .remove("acct_$slotId").apply()
    }

    /**
     * Info akun yang terdeteksi dari sesi loginnya (v0.28), disimpan
     * terpisah dari Stats supaya format lama tetap kebaca.
     * Key "acct_<slotId>" =
     * "detectedName|vmState|vmName|expired|updatedAt".
     *
     * - detectedName: nama akun dari judul tab "Chat — <nama>"
     *   (lihat TOKEN_JS di MuseActivity). HANYA subtitle di kartu
     *   dashboard — nama manual user TIDAK pernah diganti ini.
     * - vmState/vmName: status sesi dari /api/session (intersepsi
     *   fetch di TOKEN_JS). expired = HTTP 401 dari /api/session.
     *   Last-known seperti status login: kalau /api/session tidak
     *   terpanggil saat sesi dibuka, nilai lama tetap dipakai.
     */
    data class AccountInfo(
        val detectedName: String = "",
        val vmState: String = "",
        val vmName: String = "",
        val sessionExpired: Boolean = false,
        val updatedAt: Long = 0L,
    )

    fun getAccountInfo(context: Context, slotId: String): AccountInfo {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("acct_$slotId", null) ?: return AccountInfo()
        val parts = raw.split("|")
        if (parts.size != 5) return AccountInfo()
        return AccountInfo(
            detectedName = parts[0],
            vmState = parts[1],
            vmName = parts[2],
            sessionExpired = parts[3] == "1",
            updatedAt = parts[4].toLongOrNull() ?: 0L,
        )
    }

    fun saveAccountInfo(context: Context, slotId: String, info: AccountInfo) {
        val clean = { s: String ->
            s.replace("|", " ").replace("\n", " ").trim().take(60)
        }
        val raw = listOf(
            clean(info.detectedName),
            clean(info.vmState).take(40),
            clean(info.vmName).take(40),
            if (info.sessionExpired) "1" else "0",
            info.updatedAt.toString(),
        ).joinToString("|")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("acct_$slotId", raw).apply()
    }

    /** Nama terdeteksi berubah → simpan; sama seperti sebelumnya
     * atau kosong → tidak ditulis (dedupe, hemat tulis disk). */
    fun setDetectedName(context: Context, slotId: String, name: String) {
        val clean = name.replace("|", " ").replace("\n", " ").trim().take(60)
        if (clean.isEmpty()) return
        val cur = getAccountInfo(context, slotId)
        if (cur.detectedName == clean) return
        saveAccountInfo(
            context,
            slotId,
            cur.copy(detectedName = clean, updatedAt = System.currentTimeMillis()),
        )
    }

    /** Status sesi berubah → simpan; tidak berubah → tidak ditulis. */
    fun setSessionStatus(
        context: Context,
        slotId: String,
        vmState: String,
        vmName: String,
        expired: Boolean,
    ) {
        val cur = getAccountInfo(context, slotId)
        val cleanState = vmState.replace("|", " ").replace("\n", " ").trim().take(40)
        val cleanName = vmName.replace("|", " ").replace("\n", " ").trim().take(40)
        if (cur.vmState == cleanState && cur.vmName == cleanName &&
            cur.sessionExpired == expired
        ) return
        saveAccountInfo(
            context,
            slotId,
            cur.copy(
                vmState = cleanState,
                vmName = cleanName,
                sessionExpired = expired,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }
}
