package com.masdien.musemulti

import android.app.Application
import android.os.Build
import android.webkit.WebView

/**
 * Dipanggil di SETIAP proses (utama + tiap :acc_*).
 *
 * Kunci pemisah cookie: WebView.setDataDirectorySuffix() HARUS dipanggil
 * sebelum WebView pertama dibuat di proses itu, dan cuma bisa sekali
 * per proses. Karena tiap akun jalan di proses sendiri, tiap proses
 * dapat suffix sendiri -> cookie, cache, localStorage dan IndexedDB
 * kepisah di folder app_webview_<suffix>/ masing-masing.
 *
 * Proses utama (launcher) tidak punya suffix -> tidak set apa-apa dan
 * tidak pernah membuat WebView.
 */
class MuseApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val suffix = suffixForProcess(Application.getProcessName())
            if (suffix != null) {
                WebView.setDataDirectorySuffix(suffix)
            }
        }
    }

    /**
     * Suffix = bagian nama proses setelah ":" — tapi hanya untuk proses
     * akun (":acc_*"). Proses utama tidak punya ":" jadi null: jangan
     * set suffix dan jangan buat WebView di sana.
     *
     * Generik supaya slot baru (acc_04..acc_10, dst.) langsung jalan
     * tanpa ubah fungsi ini — cukup tambah slot di AccountRegistry.
     */
    private fun suffixForProcess(processName: String?): String? {
        if (processName == null) return null
        val suffix = processName.substringAfter(":", "")
        return if (suffix.startsWith("acc_")) suffix else null
    }
}
