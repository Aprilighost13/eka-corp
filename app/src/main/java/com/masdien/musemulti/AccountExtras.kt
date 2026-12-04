package com.masdien.musemulti

import android.content.Context

/**
 * Penyimpanan tambahan per akun (v0.4), SENGAJA terpisah dari
 * AccountStore & DashboardStore supaya format data lama tidak
 * berubah sama sekali:
 *
 * - [AccountRoleStore]: jabatan / divisi yang diisi manual user
 *   per akun (SharedPreferences "account_roles", key = slotId).
 * - [CallStore]: ketersediaan tombol telepon Muse per akun
 *   (SharedPreferences "account_call", key = slotId), dideteksi
 *   dari halaman sesi oleh TOKEN_JS di MuseActivity.
 * - [ApprovalStore]: status "Muse sedang menunggu persetujuan"
 *   per akun (SharedPreferences "account_approval", key = slotId),
 *   dideteksi dari halaman sesi oleh TOKEN_JS di MuseActivity
 *   (v0.5).
 *
 * Semua akses lewat getSharedPreferences() tiap kali (bukan cache),
 * mengikuti pola DashboardStore — tiap akun jalan di proses
 * sendiri, jadi nilai harus selalu dibaca segar dari disk.
 */
object AccountRoleStore {
    private const val PREFS = "account_roles"

    /** Jabatan/divisi satu akun; "" kalau belum pernah diatur. */
    fun get(context: Context, slotId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(slotId, "")
            ?.trim()
            .orEmpty()

    /** Simpan jabatan; string kosong = hapus jabatan akun itu. */
    fun set(context: Context, slotId: String, role: String) {
        val clean = role.trim()
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (clean.isEmpty()) editor.remove(slotId) else editor.putString(slotId, clean)
        editor.apply()
    }

    /** Hapus jabatan (dipanggil saat akun dihapus). */
    fun clear(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(slotId)
            .apply()
    }
}

object CallStore {
    private const val PREFS = "account_call"

    /** True bila sesi akun ini terdeteksi punya tombol telepon
     * Muse. Default false: tombol telepon di kartu dashboard
     * hanya muncul setelah deteksi positif dari sesi. */
    fun isAvailable(context: Context, slotId: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(slotId, false)

    /** Tulis hasil deteksi — HANYA saat berubah, supaya tidak
     * menulis ke disk tiap halaman sesi dimuat. */
    fun setAvailable(context: Context, slotId: String, available: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(slotId, false) == available) return
        prefs.edit().putBoolean(slotId, available).apply()
    }

    /** Hapus flag (dipanggil saat akun dihapus). */
    fun clear(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(slotId)
            .apply()
    }
}

object ApprovalStore {
    private const val PREFS = "account_approval"

    /** True bila sesi akun ini terdeteksi sedang menampilkan
     * permintaan persetujuan dari Muse (v0.5). Default false. */
    fun isPending(context: Context, slotId: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(slotId, false)

    /** Tulis status persetujuan — HANYA saat berubah (pola sama
     * seperti CallStore), supaya tidak menulis ke disk tiap
     * halaman sesi berubah. */
    fun setPending(context: Context, slotId: String, pending: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(slotId, false) == pending) return
        prefs.edit().putBoolean(slotId, pending).apply()
    }

    /** Hapus flag (dipanggil saat akun dihapus). */
    fun clear(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(slotId)
            .apply()
    }
}
