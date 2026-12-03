package com.masdien.musemulti

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cek update otomatis (v0.21).
 *
 * Membandingkan versi terpasang (BuildConfig.VERSION_NAME) dengan
 * release terbaru di GitHub lewat API publik (tanpa auth).
 * Tanpa dependensi baru: HttpURLConnection + org.json (bawaan
 * Android). Dijalankan di thread background — tidak pernah
 * memblokir start aplikasi.
 *
 * Cache: hasil cek terakhir disimpan (tag + URL APK + waktu cek).
 * Cek otomatis jalan maksimal 1x/hari; cek manual selalu memaksa
 * ke jaringan. Offline / error API = gagal diam-diam (tanpa
 * banner, tanpa toast, tanpa crash).
 */
object UpdateChecker {
    private const val PREFS = "muse_update_check"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_LATEST_TAG = "latest_tag"
    private const val KEY_LATEST_APK_URL = "latest_apk_url"
    // USERNAME wajib diganti username GitHub Pak Bos sebelum rilis
    // (repo Eka Corp: https://github.com/USERNAME/eka-corp).
    private const val API_URL =
        "https://api.github.com/repos/Aprilighost13/eka-corp/releases/latest"
    private const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 8000

    data class UpdateInfo(val tag: String, val apkUrl: String)

    sealed interface CheckResult {
        /** Ada versi lebih baru. */
        data class UpdateAvailable(val info: UpdateInfo) : CheckResult
        /** Sudah versi terbaru. */
        object UpToDate : CheckResult
        /** Gagal (offline / error API / timeout). */
        object Failed : CheckResult
        /** Belum waktunya cek otomatis (cache masih segar). */
        object NotDue : CheckResult
    }

    /** Info update terakhir yang tersimpan (atau null kalau belum pernah cek). */
    fun cachedUpdate(context: Context): UpdateInfo? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tag = prefs.getString(KEY_LATEST_TAG, null) ?: return null
        val url = prefs.getString(KEY_LATEST_APK_URL, null) ?: return null
        return UpdateInfo(tag, url)
    }

    /** true kalau tag terbaru lebih baru dari versi terpasang. */
    fun isNewer(latestTag: String, currentVersion: String): Boolean =
        compareVersions(normalize(latestTag), normalize(currentVersion)) > 0

    /** "v0.21" -> "0.21"; buang suffix "-debug" dkk. */
    private fun normalize(v: String): String =
        v.trim().removePrefix("v").substringBefore("-")

    /** Bandingkan versi per segmen angka ("0.9" < "0.10"). */
    private fun compareVersions(a: String, b: String): Int {
        val pa = a.split(".")
        val pb = b.split(".")
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val x = pa.getOrNull(i)?.toIntOrNull() ?: 0
            val y = pb.getOrNull(i)?.toIntOrNull() ?: 0
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /**
     * Cek ke GitHub. BLOCKING — panggil dari thread background.
     * force=true (cek manual) selalu ke jaringan; force=false (cek
     * otomatis) cuma jalan kalau cek terakhir sudah >24 jam lalu.
     */
    fun checkNow(context: Context, force: Boolean): CheckResult {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force) {
            val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
            if (now - last < CHECK_INTERVAL_MS) return CheckResult.NotDue
        }
        val info = try {
            fetchLatest()
        } catch (_: Exception) {
            null
        } ?: return CheckResult.Failed
        prefs.edit()
            .putLong(KEY_LAST_CHECK_MS, now)
            .putString(KEY_LATEST_TAG, info.tag)
            .putString(KEY_LATEST_APK_URL, info.apkUrl)
            .apply()
        val current = try {
            BuildConfig.VERSION_NAME
        } catch (_: Exception) {
            ""
        }
        return if (isNewer(info.tag, current)) CheckResult.UpdateAvailable(info)
        else CheckResult.UpToDate
    }

    /** Ambil release terbaru dari GitHub API. Lempar Exception kalau gagal. */
    private fun fetchLatest(): UpdateInfo {
        val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "EkaCorp")
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                throw java.io.IOException("GitHub API HTTP ${conn.responseCode}")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "")
            if (tag.isEmpty()) throw java.io.IOException("tag_name kosong")
            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name", "").endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url", "")
                        break
                    }
                }
            }
            if (apkUrl.isEmpty()) apkUrl = json.optString("html_url", "")
            return UpdateInfo(tag, apkUrl)
        } finally {
            conn.disconnect()
        }
    }
}
