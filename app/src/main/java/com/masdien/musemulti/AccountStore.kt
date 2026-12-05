package com.masdien.musemulti

import android.content.Context

/**
 * Daftar akun yang aktif, disimpan di SharedPreferences.
 * Format: "slotId:nama;slotId:nama" — nama dibersihkan dari
 * pemisah supaya parsing tidak rusak.
 *
 * v0.9: TIDAK ADA lagi akun bawaan — install baru mulai dari menu
 * utama yang benar-benar kosong; semua akun ditambah manual dari
 * tombol "Tambah akun". Slot kosong pertama dipakai akun baru.
 */
object AccountStore {

    private const val PREFS = "muse_accounts"
    private const val KEY_LIST = "account_list"
    /** Ditulis sekali saat migrasi v0.9 jalan — supaya tidak jalan dua kali. */
    private const val KEY_SEED_CLEARED = "seed_cleared_v09"

    /** Seed bawaan lama (v0.1–v0.8): 3 akun Dhy/Elio/Myon. */
    private val PRISTINE_SEED = setOf(
        "acc_dhy" to "Dhy",
        "acc_elio" to "Elio",
        "acc_myon" to "Myon",
    )

    /** Daftar (slotId, nama tampilan), sesuai urutan penambahan. */
    fun load(context: Context): List<Pair<String, String>> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // v0.9: tidak ada lagi akun bawaan — install baru mulai dari
        // menu utama yang benar-benar kosong.
        if (!prefs.contains(KEY_LIST)) return emptyList()
        val raw = prefs.getString(KEY_LIST, "") ?: ""
        if (raw.isBlank()) return emptyList()
        val list = raw.split(";").mapNotNull { part ->
            val i = part.indexOf(":")
            if (i <= 0) null else part.substring(0, i) to part.substring(i + 1)
        }.filter { (id, _) -> AccountRegistry.slotById(id) != null }
        // Migrasi satu kali (v0.9): kalau daftar yang tersimpan masih
        // persis seed bawaan yang belum pernah diubah, hapus semuanya
        // (daftar + sesi loginnya) supaya menu utama benar-benar kosong.
        // Akun yang sempat di-rename atau ditambah manual tidak kena.
        if (!prefs.getBoolean(KEY_SEED_CLEARED, false) &&
            list.toSet() == PRISTINE_SEED
        ) {
            prefs.edit().putBoolean(KEY_SEED_CLEARED, true).apply()
            save(context, emptyList())
            list.forEach { (slotId, _) -> deleteAccountData(context, slotId) }
            return emptyList()
        }
        return list
    }

    fun save(context: Context, accounts: List<Pair<String, String>>) {
        val raw = accounts.joinToString(";") { (id, name) -> "$id:${sanitize(name)}" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LIST, raw).apply()
    }

    /**
     * Hapus data WebView satu akun (cookie, cache, localStorage) supaya
     * sesinya benar-benar logout. Best effort: kalau proses akun masih
     * hidup, sisa file ikut bersih saat prosesnya mati — dan activity
     * akun itu menutup sendiri lewat guard di MuseActivity.onResume.
     */
    fun deleteAccountData(context: Context, slotId: String) {
        try {
            val dir = java.io.File(context.applicationContext.dataDir, "app_webview_$slotId")
            if (dir.exists()) dir.deleteRecursively()
        } catch (_: Exception) {
            // Abaikan — daftar akun sudah terhapus, sesi ikut bersih
            // paling lambat saat proses akun dimatikan Android.
        }
    }

    /**
     * Ubah nama tampilan akun (rename manual via long-press kartu akun
     * di menu utama). Nama kosong ditolak — nama lama dipertahankan.
     * Nama ini murni label pilihan pengguna; aplikasi tidak menebak
     * nama dari sesi Muse.
     */
    fun renameAccount(context: Context, slotId: String, newName: String) {
        val clean = sanitize(newName)
        val current = load(context).map { (id, name) ->
            if (id == slotId) id to clean.ifBlank { name } else id to name
        }
        save(context, current)
    }

    /**
     * Hapus akun dari daftar. Slot-nya jadi kosong dan bisa dipakai
     * akun baru lagi.
     */
    fun removeAccount(context: Context, slotId: String) {
        val current = load(context).filter { it.first != slotId }
        save(context, current)
    }

    /**
     * Tambah akun baru di slot kosong pertama.
     * @return slotId yang dipakai, atau null kalau semua slot penuh.
     */
    fun addAccount(context: Context, name: String): String? {
        val current = load(context).toMutableList()
        val used = current.map { it.first }.toSet()
        val free = AccountRegistry.slots.firstOrNull { it.id !in used } ?: return null
        val displayName = sanitize(name).ifBlank { free.defaultName }
        current.add(free.id to displayName)
        save(context, current)
        return free.id
    }

    /**
     * Pulihkan satu akun dari file cadangan (v0.7): tulis entri
     * slotId yang DITENTUKAN (bukan slot kosong pertama seperti
     * addAccount) ke store yang sama yang ditulis alur tambah
     * akun. Slot tidak dikenal / daftar sudah memuatnya -> untuk
     * yang sudah ada, namanya diperbarui; slot asing diabaikan.
     */
    fun restoreAccount(context: Context, slotId: String, name: String) {
        if (AccountRegistry.slotById(slotId) == null) return
        val current = load(context).toMutableList()
        val idx = current.indexOfFirst { it.first == slotId }
        val displayName = sanitize(name)
        if (idx >= 0) {
            if (displayName.isNotBlank()) current[idx] = slotId to displayName
        } else {
            if (current.size >= AccountRegistry.slots.size) return
            current.add(slotId to displayName.ifBlank {
                AccountRegistry.slotById(slotId)!!.defaultName
            })
        }
        save(context, current)
    }

    private fun sanitize(name: String): String =
        name.trim().replace(";", "").replace(":", "").replace("\n", " ").take(30)
}
