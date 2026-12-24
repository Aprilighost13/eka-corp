package com.masdien.musemulti

import android.content.Context
import java.io.File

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

object AccountEmailStore {
    private const val PREFS = "account_emails"

    /** Email asli akun (dari pusat akun Meta, v0.7); "" kalau
     * belum pernah diambil. */
    fun get(context: Context, slotId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(slotId, "")
            ?.trim()
            .orEmpty()

    /** Simpan email hasil "Ambil email"; kosong = abaikan. */
    fun set(context: Context, slotId: String, email: String) {
        val clean = email.trim()
        if (clean.isEmpty()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(slotId, clean)
            .apply()
    }

    /** Hapus email (dipanggil saat akun dihapus). */
    fun clear(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(slotId)
            .apply()
    }
}

/**
 * File foto akun (v0.19): foto diam selalu <slot>.jpg (dipakai
 * widget/pill sebagai poster), sedangkan avatar bergerak disimpan
 * terpisah sebagai <slot>.anim.gif/.webp/.mp4/.webm dan diputar
 * di dashboard. Satu akun hanya punya satu file bergerak.
 */
object AccountPhotoFiles {
    val ANIMATED_EXTENSIONS = listOf("gif", "webp", "mp4", "webm")

    fun dir(context: Context): File = File(context.filesDir, "account_photos")

    fun staticFile(context: Context, slotId: String): File =
        File(dir(context), "$slotId.jpg")

    fun animatedFileFor(context: Context, slotId: String, ext: String): File =
        File(dir(context), "$slotId.anim.$ext")

    fun animatedFile(context: Context, slotId: String): File? =
        ANIMATED_EXTENSIONS
            .map { animatedFileFor(context, slotId, it) }
            .firstOrNull { it.isFile && it.length() > 0 }

    fun deleteAnimated(context: Context, slotId: String, exceptExt: String? = null) {
        for (ext in ANIMATED_EXTENSIONS) {
            if (ext == exceptExt) continue
            try {
                animatedFileFor(context, slotId, ext).delete()
            } catch (_: Exception) {
            }
        }
    }

    fun deleteAll(context: Context, slotId: String) {
        try {
            staticFile(context, slotId).delete()
        } catch (_: Exception) {
        }
        deleteAnimated(context, slotId)
    }
}

/**
 * Sumber foto akun (v0.18). Foto lama yang belum punya metadata
 * boleh diganti sinkronisasi otomatis dari avatar Muse di sesi.
 * Foto yang dipilih manual SETELAH v0.18 dikunci sebagai pilihan
 * user, jadi sinkronisasi otomatis tidak menimpanya sampai user
 * memilih "Ambil foto Muse otomatis" di menu akun.
 */
object AccountPhotoStore {
    private const val PREFS = "account_photo_meta"

    private fun sourceKey(slotId: String) = "$slotId|source"
    private fun autoKey(slotId: String) = "$slotId|auto_key"
    private fun hashKey(slotId: String) = "$slotId|hash"

    fun isManualLocked(context: Context, slotId: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(sourceKey(slotId), "") == "manual"

    fun markManual(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(sourceKey(slotId), "manual")
            .remove(autoKey(slotId))
            .remove(hashKey(slotId))
            .apply()
    }

    fun autoSourceKey(context: Context, slotId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(autoKey(slotId), "")
            .orEmpty()

    fun autoHash(context: Context, slotId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(hashKey(slotId), "")
            .orEmpty()

    fun markAuto(
        context: Context,
        slotId: String,
        sourceKey: String,
        hash: String,
    ) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(sourceKey(slotId), "auto")
            .putString(autoKey(slotId), sourceKey)
            .putString(hashKey(slotId), hash)
            .apply()
    }

    /** Izinkan sinkronisasi otomatis lagi dan paksa ambil ulang. */
    fun allowAutoSync(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(sourceKey(slotId))
            .remove(autoKey(slotId))
            .remove(hashKey(slotId))
            .apply()
    }

    fun clear(context: Context, slotId: String) = allowAutoSync(context, slotId)
}

/**
 * Cookie mentah per akun per domain (v0.7, SharedPreferences
 * "account_cookies", key = "<slotId>|<domain>"). Ditulis oleh
 * proses sesi akun itu sendiri (pemilik CookieManager-nya) tiap
 * halaman selesai dimuat, dipakai dashboard untuk ekspor sesi.
 * Ini cookie sesi login — perlakukan seperti kata sandi.
 */
object CookieStore {
    private const val PREFS = "account_cookies"

    /** Domain yang cookie-nya ditangkap untuk ekspor/impor. */
    val DOMAINS = listOf("muse.ai", "www.meta.com", "accountscenter.meta.com")

    private fun key(slotId: String, domain: String) = "$slotId|$domain"

    /** Simpan cookie satu domain — hanya menulis bila berubah,
     * supaya tidak menulis disk tiap halaman dimuat. */
    fun set(context: Context, slotId: String, domain: String, cookie: String) {
        if (cookie.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val k = key(slotId, domain)
        if (prefs.getString(k, null) == cookie) return
        prefs.edit().putString(k, cookie).apply()
    }

    /** Semua cookie tersimpan satu akun: domain -> string cookie. */
    fun allForSlot(context: Context, slotId: String): Map<String, String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefix = "$slotId|"
        return prefs.all.entries
            .filter { it.key.startsWith(prefix) && it.value is String }
            .associate { it.key.removePrefix(prefix) to (it.value as String) }
            .filterValues { it.isNotBlank() }
    }

    /** Hapus semua cookie tersimpan akun (saat akun dihapus). */
    fun clear(context: Context, slotId: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefix = "$slotId|"
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.apply()
    }
}

/**
 * Cookie hasil impor yang MENUNGGU diterapkan (v0.7,
 * SharedPreferences "account_cookie_import", key = slotId,
 * value = JSON {domain: cookieString}). Ditulis dashboard (dari
 * file cadangan atau tempel manual); diterapkan & dihapus oleh
 * proses sesi akun itu sendiri di MuseActivity.onCreate,
 * sebelum WebView memuat muse.ai.
 */
object CookieImportStore {
    private const val PREFS = "account_cookie_import"

    fun set(context: Context, slotId: String, cookiesJson: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(slotId, cookiesJson)
            .apply()
    }

    fun get(context: Context, slotId: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(slotId, null)
            ?.takeIf { it.isNotBlank() }

    fun remove(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(slotId)
            .apply()
    }

    /** Hapus antrean impor (dipanggil saat akun dihapus). */
    fun clear(context: Context, slotId: String) = remove(context, slotId)
}

/**
 * Pengaturan aplikasi global (v0.7, SharedPreferences
 * "app_settings"). Semua proses membaca segar lewat
 * getSharedPreferences() tiap kali — penting untuk
 * isAutoApproveEnabled() yang dipanggil dari proses sesi.
 */
object AppSettings {
    private const val PREFS = "app_settings"
    private const val KEY_AUTO_APPROVE = "auto_approve_safe"
    private const val KEY_TAB_VIEW = "tab_view"

    /** Saklar "Setujui otomatis yang aman" (v0.7). Default MATI. */
    fun isAutoApproveEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_APPROVE, false)

    fun setAutoApproveEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_APPROVE, enabled)
            .apply()
    }

    /** Saklar "Tampilan Tab" (v0.17). Default MATI (tampilan
     * mobile seperti biasa). Nyala: dashboard 2 kolom, bilah
     * foto+nama akun di bawah sesi (di tengah), dan Enter di
     * sesi = kirim (Shift+Enter = baris baru) ala desktop. */
    fun isTabViewEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_TAB_VIEW, false)

    fun setTabViewEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TAB_VIEW, enabled)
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

    // ---- Catatan auto approve terakhir (v0.7) ----
    // Key turunan di prefs yang sama: "<slotId>|auto_at" (waktu)
    // dan "<slotId>|auto_snippet" (cuplikan panel yang disetujui
    // otomatis). Dashboard menampilkannya di Detail akun.

    private fun autoAtKey(slotId: String) = "$slotId|auto_at"
    private fun autoSnippetKey(slotId: String) = "$slotId|auto_snippet"

    fun setLastAutoApproved(context: Context, slotId: String, snippet: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(autoAtKey(slotId), System.currentTimeMillis())
            .putString(autoSnippetKey(slotId), snippet.trim().take(140))
            .apply()
    }

    /** Cuplikan persetujuan otomatis terakhir; "" kalau belum pernah. */
    fun lastAutoApprovedSnippet(context: Context, slotId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(autoSnippetKey(slotId), "")
            ?.trim()
            .orEmpty()

    /** Hapus flag (dipanggil saat akun dihapus). */
    fun clear(context: Context, slotId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(slotId)
            .remove(autoAtKey(slotId))
            .remove(autoSnippetKey(slotId))
            .apply()
    }
}
