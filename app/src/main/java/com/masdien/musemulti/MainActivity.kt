package com.masdien.musemulti

import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.ViewOutlineProvider
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Menu utama: daftar akun (dinamis, dari AccountStore) + tombol
 * tambah akun. Jalan di proses utama — TIDAK membuat WebView.
 *
 * Switch akun = bawa Activity akun itu ke depan
 * (FLAG_ACTIVITY_REORDER_TO_FRONT) supaya prosesnya tetap hidup dan
 * session-nya kesimpen, tanpa login ulang.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var listLayout: LinearLayout

    /** Slot yang sedang menunggu hasil pemilih foto (Eka Corp). */
    private var pendingPhotoSlotId: String? = null

    /** Slot kartu yang sedang diperluas tombol "Detail" (v0.3).
     * Hanya disimpan di memori — refresh() menggambar ulang kartu
     * dari set ini, jadi kartu yang terbuka tetap terbuka setelah
     * daftar digambar ulang (mis. habis bisukan / ganti warna). */
    private val expandedSlots = mutableSetOf<String>()

    /**
     * Pemilih foto per akun (Eka Corp): hasil Uri disalin ke internal
     * storage lewat saveAccountPhoto(), jadi tidak tergantung izin
     * akses Uri dari aplikasi galeri sesudahnya.
     */
    private val photoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            val slotId = pendingPhotoSlotId
            pendingPhotoSlotId = null
            if (uri != null && slotId != null) {
                if (saveAccountPhoto(slotId, uri)) {
                    Toast.makeText(this, "Foto akun diperbarui", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Gagal menyimpan foto", Toast.LENGTH_SHORT).show()
                }
                refresh()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Izin notifikasi (Android 13+): tanpa ini, notif "Muse
        // selesai menjawab" tidak tampil. Diminta sekali di awal;
        // kalau ditolak, aplikasi tetap jalan normal, cuma tidak
        // ada notif. Izin bisa dihidupkan lagi dari Pengaturan HP.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission()
        }
        listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.app_background))
            addView(
                listLayout,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        setContentView(scroll)
        // Cek update otomatis (v0.21): maksimal 1x/hari, di thread
        // background, gagal diam-diam. Kalau ada update, banner
        // tampil lewat refresh() di onResume.
        Thread {
            val result = UpdateChecker.checkNow(this, force = false)
            if (result is UpdateChecker.CheckResult.UpdateAvailable) {
                runOnUiThread { refresh() }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ---- Izin notifikasi (v0.5) ----
    // Status "beres": Android 13+ wajib POST_NOTIFICATIONS granted
    // DAN notifikasi level aplikasi hidup; Android < 13 cukup yang
    // kedua (belum ada izin runtime untuk notifikasi).

    private fun notificationsReady(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return true
    }

    /** Minta izin notifikasi + catat bahwa dialog sudah pernah
     * ditampilkan (flag ini yang membedakan "belum pernah diminta"
     * dari "ditolak permanen" saat baris status diketuk). */
    private fun requestNotificationPermission() {
        getSharedPreferences(PREFS_NOTIF, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NOTIF_ASKED, true)
            .apply()
        ActivityCompat.requestPermissions(
            this,
            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_POST_NOTIFICATIONS,
        )
    }

    /** Ketukan baris status saat notifikasi belum beres:
     * - izin runtime belum granted dan dialog masih bisa tampil
     *   (belum pernah diminta, atau ditolak tapi belum permanen)
     *   -> tampilkan dialog izin lagi;
     * - izin sudah ditolak permanen, atau izin granted tapi
     *   notifikasi dimatikan di level aplikasi -> satu-satunya
     *   jalan adalah Pengaturan notifikasi aplikasi. */
    private fun onNotificationStatusTapped() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                val askedBefore = getSharedPreferences(PREFS_NOTIF, MODE_PRIVATE)
                    .getBoolean(KEY_NOTIF_ASKED, false)
                val rationale = ActivityCompat.shouldShowRequestPermissionRationale(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                )
                if (!askedBefore || rationale) {
                    requestNotificationPermission()
                    return
                }
            }
        }
        openNotificationSettings()
    }

    private fun openNotificationSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                },
            )
        } catch (_: Exception) {
            // Cadangan: halaman detail aplikasi.
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName"),
                    ),
                )
            } catch (_: Exception) {
                Toast.makeText(
                    this,
                    "Buka Pengaturan HP > Aplikasi > Eka Corp > Notifikasi",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    // ---- Modal Pengaturan (v0.6) ----
    // Dibuka dari tombol roda gigi di header. Menampung:
    // 1) toggle Notifikasi — gabungan izin sistem (v0.5) dan
    //    saklar internal NotificationHelper (notifications_muted);
    // 2) tombol "Periksa update" manual (dipindah dari dashboard,
    //    logika persis tombol v0.21 yang lama);
    // 3) info aplikasi.
    // Switch selalu digambar dari status NYATA setiap modal
    // dibuka, jadi perubahan izin dari Pengaturan HP langsung
    // tercermin saat modal dibuka lagi.

    private fun showSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
        }

        // -- Baris Notifikasi + Switch --
        val notifRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val notifLabel = TextView(this).apply {
            text = "Notifikasi"
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }
        val notifSwitch = Switch(this)
        notifRow.addView(notifLabel)
        notifRow.addView(notifSwitch)
        container.addView(notifRow)
        val notifHint = TextView(this).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
        }
        container.addView(notifHint)

        // Penjaga supaya menggambar ulang posisi switch secara
        // programatis tidak ikut memicu listener-nya.
        var bindingSwitch = false
        fun bindNotifSwitch() {
            val muted = NotificationHelper.notificationsMuted(this)
            val systemOk = notificationsReady()
            bindingSwitch = true
            notifSwitch.isChecked = !muted && systemOk
            bindingSwitch = false
            notifHint.text = when {
                muted -> "Nonaktif dari aplikasi"
                !systemOk -> "Belum diizinkan sistem"
                else -> "Aktif"
            }
        }
        bindNotifSwitch()
        notifSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (bindingSwitch) return@setOnCheckedChangeListener
            if (isChecked) {
                NotificationHelper.setNotificationsMuted(this, false)
                if (notificationsReady()) {
                    bindNotifSwitch()
                } else {
                    // Izin sistem belum ada: jalankan alur
                    // pengaktifan v0.5 (dialog izin bila masih
                    // bisa, kalau tidak Pengaturan sistem).
                    // Switch dibiarkan ON secara visual selama
                    // alur itu berjalan; status sebenarnya
                    // digambar ulang saat modal dibuka lagi.
                    notifHint.text = "Belum diizinkan sistem"
                    onNotificationStatusTapped()
                }
            } else {
                NotificationHelper.setNotificationsMuted(this, true)
                bindNotifSwitch()
            }
        }

        // -- Tombol Periksa update (logika sama persis dengan
        // tombol dashboard v0.21 yang dipindah ke sini) --
        val checkUpdateButton = Button(this).apply {
            text = "Periksa update"
            isAllCaps = false
            textSize = 14f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            background = ContextCompat.getDrawable(context, R.drawable.bg_action_secondary)
            setPadding(0, dp(12), 0, dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
            setOnClickListener { v ->
                val btn = v as Button
                btn.text = "Memeriksa update…"
                btn.isEnabled = false
                Thread {
                    val result = UpdateChecker.checkNow(this@MainActivity, force = true)
                    runOnUiThread {
                        btn.text = "Periksa update"
                        btn.isEnabled = true
                        when (result) {
                            is UpdateChecker.CheckResult.UpdateAvailable -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    "Update tersedia ${result.info.tag}",
                                    Toast.LENGTH_LONG,
                                ).show()
                                refresh()
                            }
                            UpdateChecker.CheckResult.UpToDate -> Toast.makeText(
                                this@MainActivity,
                                "Sudah versi terbaru",
                                Toast.LENGTH_SHORT,
                            ).show()
                            else -> { /* Gagal (offline / error API): diam. */ }
                        }
                    }
                }.start()
            }
        }
        container.addView(checkUpdateButton)

        // -- Info aplikasi --
        val appInfo = TextView(this).apply {
            text = "Eka Corp v${BuildConfig.VERSION_NAME}\nCreated by telemetry.id"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(18), 0, dp(6))
        }
        container.addView(appInfo)

        AlertDialog.Builder(this)
            .setTitle("Pengaturan")
            .setView(container)
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun refresh() {
        listLayout.removeAllViews()
        val pad = dp(20)
        listLayout.setPadding(pad, dp(32), pad, pad)

        // Header (v0.23): logo + judul saja, tanpa paragraf deskripsi
        // panjang — dashboard langsung ke isi. Subtitle memuat versi
        // aplikasi supaya gampang disebut saat lapor bug.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // Logo header (v0.4): gambar ikon Eka Corp (bukan lagi
        // huruf "M"), dipotong dengan sudut tegas 6dp senada
        // tema RPG — clipToOutline + outline provider manual,
        // tanpa dependensi CardView.
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.logo_ekacorp)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Eka Corp"
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(6).toFloat())
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        val title = TextView(this).apply {
            text = "Eka Corp"
            textSize = 24f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        val subtitle = TextView(this).apply {
            text = "Grup Kantor · v${BuildConfig.VERSION_NAME}"
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        }
        titles.addView(title)
        titles.addView(subtitle)
        header.addView(logo)
        header.addView(titles)
        // Tombol Pengaturan (v0.6): roda gigi di ujung kanan
        // header, sejajar nama aplikasi. Spacer berbobot menekan
        // tombol ke kanan selebar sisa baris header. Isi modalnya
        // (toggle notifikasi + Periksa update + info aplikasi)
        // menampung dua kontrol yang sebelumnya berserak di
        // dashboard — lihat showSettingsDialog().
        val headerSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
        }
        header.addView(headerSpacer)
        val settingsButton = Button(this).apply {
            text = "⚙"
            textSize = 20f
            contentDescription = "Pengaturan"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            background = ContextCompat.getDrawable(context, R.drawable.bg_action_secondary)
            minimumWidth = 0
            minWidth = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnClickListener { showSettingsDialog() }
        }
        header.addView(settingsButton)
        listLayout.addView(header)

        // (Baris status izin notifikasi v0.5 yang dulu tampil di
        // sini sudah DIPINDAH ke modal Pengaturan sejak v0.6 —
        // lihat showSettingsDialog(). Statusnya kini berupa
        // toggle + teks status di dalam modal.)

        val accounts = AccountStore.load(this)

        // Ringkasan dashboard (v0.23): 4 tile statistik berjajar —
        // angka besar tebal + label kecil. Menggantikan 1 baris teks
        // panjang v0.20 yang susah dibaca sekilas.
        val statsBySlot = accounts.associate { (slotId, _) ->
            slotId to DashboardStore.getStats(this, slotId)
        }
        val onlineCount = statsBySlot.values.count { it.loggedIn }
        val repliesTodayTotal = statsBySlot.values.sumOf { it.repliesToday }
        val unreadTotal = statsBySlot.values.sumOf { it.unread }
        val summaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val tileValues = listOf(
            Triple(
                accounts.size.toString(),
                "Akun",
                ContextCompat.getColor(this, R.color.text_primary),
            ),
            Triple(
                onlineCount.toString(),
                "Online",
                ContextCompat.getColor(this, R.color.badge_online),
            ),
            Triple(
                repliesTodayTotal.toString(),
                "Balasan",
                ContextCompat.getColor(this, R.color.text_primary),
            ),
            Triple(
                unreadTotal.toString(),
                "Belum dibaca",
                if (unreadTotal > 0) ContextCompat.getColor(this, R.color.accent)
                else ContextCompat.getColor(this, R.color.text_primary),
            ),
        )
        tileValues.forEachIndexed { index, (value, label, valueColor) ->
            val tileParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1f,
            ).apply {
                if (index > 0) marginStart = dp(4)
                if (index < tileValues.size - 1) marginEnd = dp(4)
            }
            summaryRow.addView(makeStatTile(value, label, valueColor), tileParams)
        }
        val summaryParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(20)
            bottomMargin = dp(20)
        }
        listLayout.addView(summaryRow, summaryParams)

        // Banner "Update tersedia" (v0.21): dari cache cek terakhir.
        // Cuma tag versi + tombol Download. Download membuka URL APK
        // di browser (alir instalasi sistem, user yang mengonfirmasi).
        // TIDAK PERNAH download/instal diam-diam.
        val cachedUpdate = UpdateChecker.cachedUpdate(this)
        if (cachedUpdate != null &&
            UpdateChecker.isNewer(cachedUpdate.tag, BuildConfig.VERSION_NAME)
        ) {
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.bg_account_card)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            val bannerText = TextView(this).apply {
                text = "Update tersedia ${cachedUpdate.tag}"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
            }
            val downloadButton = Button(this).apply {
                text = "Download"
                isAllCaps = false
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = ContextCompat.getDrawable(context, R.drawable.bg_add_button)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener {
                    try {
                        startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(cachedUpdate.apkUrl)),
                        )
                    } catch (_: Exception) {
                        Toast.makeText(
                            this@MainActivity,
                            "Tidak bisa membuka link download",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            banner.addView(bannerText)
            banner.addView(downloadButton)
            val bannerParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(20) }
            listLayout.addView(banner, bannerParams)
        }

        // Label section
        val section = TextView(this).apply {
            text = "AKUN SAYA"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, 0, 0, dp(12))
        }
        listLayout.addView(section)

        // State kosong: belum ada akun sama sekali
        if (accounts.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Belum ada akun. Tambah akun Muse dulu di bawah."
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, 0, 0, dp(12))
            }
            listLayout.addView(empty)
        }

        // Kartu akun (dashboard v0.23; ramping v0.3): bawaan cuma
        // avatar + nama + bar token supaya daftar panjang tetap
        // pendek. Semua info & tombol kartu besar lama (status,
        // identitas terdeteksi, mini-stat, detail token, aksi
        // cepat, Cek token) pindah ke wadah "detail" yang tampil
        // saat tombol Detail diketuk.
        // TANPA cuplikan balasan terakhir
        // (dihapus atas permintaan user 2 Des 21:04).
        val avatarColors = listOf(
            R.color.avatar_1,
            R.color.avatar_2,
            R.color.avatar_3,
            R.color.avatar_4,
            R.color.avatar_5,
        )
        val rippleOut = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, rippleOut, true)
        // Urutan kartu: akun yang terakhir dibuka (AKTIF) dulu, lalu
        // yang ada belum dibaca (paling banyak dulu), lalu sisanya
        // berdasarkan terakhir dibuka.
        val activeSlotId = accounts
            .maxByOrNull { statsBySlot[it.first]?.lastOpenedAt ?: 0L }
            ?.first
            ?.takeIf { (statsBySlot[it]?.lastOpenedAt ?: 0L) > 0L }
        val sortedAccounts = accounts.sortedWith(
            compareByDescending<Pair<String, String>> { it.first == activeSlotId }
                .thenByDescending { (statsBySlot[it.first]?.unread ?: 0) > 0 }
                .thenByDescending { statsBySlot[it.first]?.unread ?: 0 }
                .thenByDescending { statsBySlot[it.first]?.lastOpenedAt ?: 0L },
        )
        sortedAccounts.forEach { (slotId, name) ->
            val slot = AccountRegistry.slotById(slotId) ?: return@forEach
            val stats = statsBySlot[slotId] ?: DashboardStore.Stats()
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.bg_account_card)
                isClickable = true
                isFocusable = true
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setOnClickListener { openAccount(slot.activity) }
                // Long-press: menu akun (ubah nama / ubah warna /
                // hapus akun).
                setOnLongClickListener { showAccountMenu(slotId, name); true }
            }
            if (rippleOut.resourceId != 0) {
                card.foreground = ContextCompat.getDrawable(this, rippleOut.resourceId)
            }

            // Wadah detail (v0.3): diisi bertahap di bawah (baris
            // status, identitas terdeteksi, mini-stat, teks detail
            // token, baris aksi, tombol Cek token), lalu ditempel ke
            // kartu PALING AKHIR — di bawah bar token yang selalu
            // tampil. Tersembunyi sampai tombol Detail diketuk.
            val expanded = slotId in expandedSlots
            val detail = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (expanded) View.VISIBLE else View.GONE
            }

            // Baris 1: avatar warna + nama + tombol Detail.
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val slotIndex = AccountRegistry.slots.indexOf(slot)
            val colorIndex = stats.colorIndex
            val avatarColorRes = avatarColors[
                if (colorIndex in avatarColors.indices) colorIndex
                else (if (slotIndex >= 0) slotIndex else 0) % avatarColors.size
            ]
            val avatarColor = ContextCompat.getColor(this, avatarColorRes)
            // Eka Corp: foto akun bila ada, fallback avatar huruf.
            val avatar = makeAccountAvatar(slotId, name, avatarColor)
            // Jabatan/divisi manual user (v0.4): tampil setelah
            // nama sebagai "Nama · Jabatan" — bagian jabatan warna
            // sekunder dan sedikit lebih kecil, satu TextView.
            val role = AccountRoleStore.get(this, slotId)
            val nameView = TextView(this).apply {
                text = if (role.isEmpty()) {
                    name
                } else {
                    SpannableString("$name · $role").apply {
                        val roleStart = name.length + 3
                        setSpan(
                            ForegroundColorSpan(
                                ContextCompat.getColor(context, R.color.text_secondary),
                            ),
                            roleStart,
                            length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        setSpan(
                            RelativeSizeSpan(0.82f),
                            roleStart,
                            length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                }
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                ellipsize = TextUtils.TruncateAt.END
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
                setPadding(dp(16), 0, dp(4), 0)
            }
            topRow.addView(avatar)
            topRow.addView(nameView)
            // Indikator persetujuan (v0.5): jam pasir kecil di
            // baris nama bila sesi akun ini terdeteksi sedang
            // menunggu persetujuan user (flag dari ApprovalStore,
            // ditulis deteksi di MuseActivity) — supaya kelihatan
            // dari daftar tanpa membuka Detail.
            val approvalPending = ApprovalStore.isPending(this, slotId)
            if (approvalPending) {
                val approvalMark = TextView(this).apply {
                    text = "⏳"
                    textSize = 13f
                    gravity = Gravity.CENTER
                    contentDescription = "$name menunggu persetujuan"
                    setPadding(0, 0, dp(2), 0)
                }
                topRow.addView(approvalMark)
            }
            // Tombol Detail (v0.3): expand/collapse wadah detail
            // kartu ini di tempat, tanpa menggambar ulang daftar.
            // Klik di kartu di luar tombol ini tetap masuk sesi
            // (listener kartu), dan tombol ini menelan kliknya
            // sendiri jadi tidak ikut membuka sesi.
            // Tombol telepon (v0.4): HANYA tampil bila sesi akun
            // ini terdeteksi punya tombol panggilan Muse (flag
            // dari CallStore, ditulis deteksi di MuseActivity).
            // Kliknya membuka sesi dengan penanda telepon — sesi
            // otomatis menekan tombol panggilan Muse di dalamnya.
            // Klik tombol ini ditelan sendiri, tidak ikut membuka
            // sesi biasa seperti klik badan kartu.
            if (CallStore.isAvailable(this, slotId)) {
                val callButton = TextView(this).apply {
                    text = "📞"
                    textSize = 13f
                    gravity = Gravity.CENTER
                    contentDescription = "Telepon $name"
                    background = ContextCompat.getDrawable(
                        context,
                        R.drawable.bg_action_secondary,
                    )
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(8) }
                    setOnClickListener { openAccount(slot.activity, call = true) }
                }
                topRow.addView(callButton)
            }
            val detailButton = TextView(this).apply {
                text = if (expanded) "Tutup" else "Detail"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                background = ContextCompat.getDrawable(context, R.drawable.bg_action_secondary)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener {
                    val wasExpanded = slotId in expandedSlots
                    if (wasExpanded) expandedSlots.remove(slotId) else expandedSlots.add(slotId)
                    detail.visibility = if (wasExpanded) View.GONE else View.VISIBLE
                    text = if (wasExpanded) "Detail" else "Tutup"
                }
            }
            topRow.addView(detailButton)
            card.addView(topRow)

            // Baris status (di dalam detail, v0.3): pill Online /
            // Perlu login + pill AKTIF + tombol hapus × — dulu
            // tampil permanen di baris atas kartu besar.
            val statusRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            statusRow.addView(
                makePill(
                    if (stats.loggedIn) "Online" else "Perlu login",
                    ContextCompat.getColor(
                        this,
                        if (stats.loggedIn) R.color.badge_online else R.color.badge_offline,
                    ),
                ),
            )
            if (slotId == activeSlotId) {
                statusRow.addView(
                    makePill(
                        "AKTIF",
                        ContextCompat.getColor(this, R.color.accent),
                    ),
                )
            }
            // Pill persetujuan (v0.5, di dalam detail): label
            // eksplisit pendamping indikator jam pasir di baris
            // nama kartu ringkas.
            if (approvalPending) {
                statusRow.addView(
                    makePill(
                        "⏳ Menunggu persetujuan",
                        ContextCompat.getColor(this, R.color.accent_orange),
                    ),
                )
            }
            statusRow.addView(
                View(this),
                LinearLayout.LayoutParams(0, 1, 1f),
            )
            val deleteView = TextView(this).apply {
                text = "×"
                textSize = 22f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), 0, dp(8))
                setOnClickListener { showDeleteDialog(slotId, name) }
            }
            statusRow.addView(deleteView)
            detail.addView(statusRow)

            // Baris jabatan/divisi (v0.4, di dalam detail): info
            // yang sama seperti sesudah nama di kartu ringkas, di
            // sini ditulis dengan label eksplisit.
            if (role.isNotEmpty()) {
                val roleView = TextView(this).apply {
                    text = "Jabatan / divisi: $role"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(64), dp(6), 0, 0)
                }
                detail.addView(roleView)
            }

            // Subtitle nama terdeteksi + pill status sesi (v0.28;
            // pindah ke dalam detail v0.3): identitas akun dari
            // judul tab "Chat — <nama>" — nama manual di atas tetap
            // label utama (kalau sama persis, tidak ditampilkan dua
            // kali). Status sesi dari /api/session (VM state +
            // kedaluwarsa) sebagai info TAMBAHAN; badge Online/
            // Perlu login yang sudah ada tidak diubah. Kalau belum
            // terdeteksi apa-apa, bagian ini kosong seperti
            // sebelumnya.
            val acct = DashboardStore.getAccountInfo(this, slotId)
            val detected = acct.detectedName
            if (detected.isNotEmpty() && !detected.equals(name, ignoreCase = true)) {
                val detectedView = TextView(this).apply {
                    text = detected
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(64), dp(2), 0, 0)
                }
                detail.addView(detectedView)
            }
            if (acct.sessionExpired) {
                val expiredRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(64), dp(6), 0, 0)
                }
                expiredRow.addView(
                    makePill(
                        "Sesi kedaluwarsa",
                        ContextCompat.getColor(this, R.color.badge_offline),
                    ),
                )
                detail.addView(expiredRow)
            } else if (acct.vmState.isNotEmpty()) {
                val vmRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(64), dp(6), 0, 0)
                }
                val vmText = if (acct.vmName.isNotEmpty() &&
                    !acct.vmName.equals(acct.vmState, ignoreCase = true)
                ) {
                    "${acct.vmState} • ${acct.vmName}"
                } else {
                    acct.vmState
                }
                vmRow.addView(
                    makePill(
                        vmText,
                        ContextCompat.getColor(this, R.color.text_secondary),
                    ),
                )
                detail.addView(vmRow)
            }

            // Mini-stat (v0.23; di dalam detail v0.3): 3 kolom —
            // nilai tebal + label kecil, menggantikan 1 baris teks
            // panjang yang susah dibaca.
            val miniStats = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(12), 0, dp(2))
            }
            val miniValues = listOf(
                Triple(
                    stats.repliesToday.toString(),
                    "Balasan hari ini",
                    ContextCompat.getColor(this, R.color.text_primary),
                ),
                Triple(
                    stats.unread.toString(),
                    "Belum dibaca",
                    if (stats.unread > 0) ContextCompat.getColor(this, R.color.accent)
                    else ContextCompat.getColor(this, R.color.text_primary),
                ),
                Triple(
                    formatLastOpened(stats.lastOpenedAt),
                    "Terakhir dibuka",
                    ContextCompat.getColor(this, R.color.text_primary),
                ),
            )
            miniValues.forEach { (miniValue, miniLabel, miniColor) ->
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    val valueView = TextView(context).apply {
                        text = miniValue
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(miniColor)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    val labelView = TextView(context).apply {
                        text = miniLabel
                        textSize = 11f
                        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    }
                    addView(valueView)
                    addView(labelView)
                }
                miniStats.addView(
                    col,
                    LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    ),
                )
            }
            detail.addView(miniStats)

            // Baris token (v0.23; selalu tampil v0.3): persen sisa +
            // bar warna — ini bagian kartu ramping yang tetap
            // kelihatan tanpa membuka Detail. Teks reset/tambahan
            // pindah ke dalam detail. Kalau belum pernah terbaca:
            // "Token: belum terbaca" — jangan tampilkan angka palsu.
            // Nilai dibaca dari layar Usage akun itu (lihat
            // TOKEN_JS di MuseActivity).
            val token = DashboardStore.getToken(this, slotId)
            if (token.remainingPct < 0) {
                val tokenUnknown = TextView(this).apply {
                    text = "Token: belum terbaca"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(0, dp(8), 0, dp(2))
                }
                card.addView(tokenUnknown)
            } else {
                val tokenColor = when {
                    token.remainingPct > 50 ->
                        ContextCompat.getColor(this, R.color.badge_online)
                    token.remainingPct >= 20 ->
                        ContextCompat.getColor(this, R.color.token_warn)
                    else -> ContextCompat.getColor(this, R.color.badge_offline)
                }
                val tokenRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(2))
                }
                val tokenLabel = TextView(this).apply {
                    text = "Token"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(0, 0, dp(8), 0)
                }
                val tokenBar = ProgressBar(
                    this,
                    null,
                    android.R.attr.progressBarStyleHorizontal,
                ).apply {
                    max = 100
                    progress = token.remainingPct
                    progressTintList = ColorStateList.valueOf(tokenColor)
                    progressBackgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(context, R.color.surface_border),
                    )
                    layoutParams = LinearLayout.LayoutParams(0, dp(6), 1f)
                }
                val tokenPct = TextView(this).apply {
                    text = "${token.remainingPct}% sisa"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(tokenColor)
                    setPadding(dp(8), 0, 0, 0)
                }
                tokenRow.addView(tokenLabel)
                tokenRow.addView(tokenBar)
                tokenRow.addView(tokenPct)
                card.addView(tokenRow)
                val tokenDetail = buildString {
                    if (token.resetText.isNotEmpty()) append(token.resetText)
                    if (token.extraText.isNotEmpty()) {
                        if (isNotEmpty()) append(" • ")
                        append(token.extraText)
                    }
                }
                if (tokenDetail.isNotEmpty()) {
                    val tokenDetailView = TextView(this).apply {
                        text = tokenDetail
                        textSize = 11f
                        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(2), 0, dp(8))
                    }
                    detail.addView(tokenDetailView)
                }
            }

            // Baris aksi cepat (di dalam detail, v0.3).
            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4), 0, 0)
            }
            val openButton = Button(this).apply {
                text = "Buka"
                isAllCaps = false
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = ContextCompat.getDrawable(context, R.drawable.bg_add_button)
                setPadding(0, dp(8), 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { marginEnd = dp(6) }
                setOnClickListener { openAccount(slot.activity) }
            }
            val muteButton = Button(this).apply {
                text = if (stats.muted) "🔕 Dibisukan" else "🔔 Bisukan"
                isAllCaps = false
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                background = ContextCompat.getDrawable(context, R.drawable.bg_action_secondary)
                setPadding(0, dp(8), 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { marginStart = dp(6) }
                setOnClickListener {
                    DashboardStore.setMuted(this@MainActivity, slotId, !stats.muted)
                    refresh()
                }
            }
            actionsRow.addView(openButton)
            actionsRow.addView(muteButton)
            detail.addView(actionsRow)

            // Baris 4 (v0.23, diperbaiki v0.24, v0.25): "Cek token" —
            // buka sesi akun ini lalu pandu klik Settings → General/
            // Umum untuk membaca meter token. User TIDAK dipindahkan
            // dari chat kecuali menekan tombol ini.
            val tokenButton = Button(this).apply {
                text = "Cek token"
                isAllCaps = false
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.accent))
                background = ContextCompat.getDrawable(context, R.drawable.bg_action_secondary)
                setPadding(0, dp(10), 0, dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
                setOnClickListener { openAccount(slot.activity, usage = true) }
            }
            detail.addView(tokenButton)

            // Wadah detail ditempel terakhir: tampil di bawah bar
            // token yang selalu kelihatan (atau menggantung GONE
            // sama sekali saat kartu tertutup).
            card.addView(detail)

            val cardParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
            listLayout.addView(card, cardParams)
        }

        // Tombol tambah akun
        val addButton = Button(this).apply {
            text = "＋ Tambah akun Muse"
            isAllCaps = false
            textSize = 16f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = ContextCompat.getDrawable(context, R.drawable.bg_add_button)
            setPadding(0, dp(16), 0, dp(16))
            setOnClickListener { showAddDialog() }
        }
        val addParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }
        listLayout.addView(addButton, addParams)

        // (Tombol "Periksa update" manual v0.21 yang dulu tampil
        // di sini sudah DIPINDAH ke modal Pengaturan sejak v0.6 —
        // lihat showSettingsDialog(). Banner "Update tersedia"
        // otomatis di atas tetap ada.)

        // Footer
        val footer = TextView(this).apply {
            text = "Maksimal ${AccountRegistry.slots.size} akun · tiap akun punya proses & cookie sendiri"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(20), 0, 0)
        }
        listLayout.addView(footer)

        // Badge ikon launcher (v0.21): sinkronkan setiap kali dashboard
        // digambar ulang (dibuka, bisukan diubah, akun dihapus).
        BadgeHelper.syncBadge(this)
    }

    /** File foto satu akun di internal storage (Eka Corp). */
    private fun accountPhotoFile(slotId: String): File =
        File(File(filesDir, "account_photos"), "$slotId.jpg")

    /** Salin foto yang dipilih ke internal storage. true bila berhasil. */
    private fun saveAccountPhoto(slotId: String, uri: Uri): Boolean {
        return try {
            val file = accountPhotoFile(slotId)
            file.parentFile?.mkdirs()
            val input = contentResolver.openInputStream(uri) ?: return false
            input.use { stream ->
                FileOutputStream(file).use { out -> stream.copyTo(out) }
            }
            file.isFile && file.length() > 0
        } catch (_: Exception) {
            false
        }
    }

    /** Hapus file foto satu akun (dipanggil saat akun dihapus). */
    private fun deleteAccountPhoto(slotId: String) {
        try {
            accountPhotoFile(slotId).delete()
        } catch (_: Exception) {
            // Abaikan — akunnya sendiri sudah terhapus dari daftar.
        }
    }

    /** Buka pemilih foto untuk satu akun. */
    private fun pickAccountPhoto(slotId: String) {
        pendingPhotoSlotId = slotId
        try {
            photoPicker.launch("image/*")
        } catch (_: Exception) {
            pendingPhotoSlotId = null
            Toast.makeText(this, "Tidak ada aplikasi pemilih foto", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Avatar kartu akun (Eka Corp): foto akun berbentuk lingkaran
     * bila file fotonya ada dan bisa dibaca; kalau tidak, avatar
     * huruf berwarna seperti sebelumnya.
     */
    private fun makeAccountAvatar(slotId: String, name: String, avatarColor: Int): View {
        val photoFile = accountPhotoFile(slotId)
        val bitmap = if (photoFile.isFile) {
            try {
                BitmapFactory.decodeFile(photoFile.absolutePath)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        if (bitmap != null) {
            return ImageView(this).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = name
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(avatarColor)
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            }
        }
        return TextView(this).apply {
            text = name.firstOrNull()?.uppercase() ?: "?"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(avatarColor)
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }
    }

    /** Satu tile statistik ringkasan (v0.23): angka besar + label kecil. */
    private fun makeStatTile(value: String, label: String, valueColor: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.bg_stat_tile)
            setPadding(dp(4), dp(12), dp(4), dp(12))
            val valueView = TextView(context).apply {
                text = value
                textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(valueColor)
                gravity = Gravity.CENTER
            }
            val labelView = TextView(context).apply {
                text = label
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
            }
            addView(valueView)
            addView(labelView)
        }
    }

    /** Badge kecil berbentuk pil (status Online / Perlu login / AKTIF). */
    private fun makePill(text: String, color: Int): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(6) }
        }
    }

    /** "Terakhir dibuka": jam kalau hari ini, "Kemarin jam" kalau
     * kemarin, tanggal kalau lebih lama. */
    private fun formatLastOpened(millis: Long): String {
        if (millis <= 0L) return "belum pernah"
        val timeFmt = SimpleDateFormat("HH:mm", Locale("id"))
        val dateFmt = SimpleDateFormat("d MMM", Locale("id"))
        val startOfToday = (Calendar.getInstance() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val startOfYesterday = startOfToday - 24L * 60L * 60L * 1000L
        return when {
            millis >= startOfToday -> timeFmt.format(Date(millis))
            millis >= startOfYesterday -> "Kemarin ${timeFmt.format(Date(millis))}"
            else -> dateFmt.format(Date(millis))
        }
    }

    /** Long-press kartu akun: ubah nama / atur jabatan / pilih foto / ubah warna / hapus akun. */
    private fun showAccountMenu(slotId: String, name: String) {
        val items = arrayOf(
            "Ubah nama",
            "Atur jabatan / divisi",
            "Pilih / ganti foto",
            "Ubah warna",
            "Hapus akun",
        )
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showRenameDialog(slotId, name)
                    1 -> showRoleDialog(slotId, name)
                    2 -> pickAccountPhoto(slotId)
                    3 -> showColorDialog(slotId, name)
                    4 -> showDeleteDialog(slotId, name)
                }
            }
            .show()
    }

    /** Atur jabatan/divisi satu akun (v0.4): disimpan terpisah di
     * AccountRoleStore; mengosongkan isian = menghapus jabatan. */
    private fun showRoleDialog(slotId: String, name: String) {
        val input = EditText(this).apply {
            hint = "Mis. Direktur, Tim Berita"
            setText(AccountRoleStore.get(this@MainActivity, slotId))
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("Jabatan / divisi $name")
            .setMessage("Tampil setelah nama akun di kartu. Kosongkan untuk menghapusnya.")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                AccountRoleStore.set(this, slotId, input.text.toString())
                refresh()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showColorDialog(slotId: String, name: String) {
        val colorNames = arrayOf("Biru", "Teal", "Oranye", "Merah muda", "Ungu")
        val current = DashboardStore.getStats(this, slotId).colorIndex
        AlertDialog.Builder(this)
            .setTitle("Warna akun $name")
            .setSingleChoiceItems(colorNames, current) { dialog, which ->
                DashboardStore.setColorIndex(this, slotId, which)
                refresh()
                dialog.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showAddDialog() {
        val input = EditText(this).apply {
            hint = "Nama profil, mis. Dhy"
        }
        AlertDialog.Builder(this)
            .setTitle("Tambah akun Muse")
            .setMessage("Nama profil bebas, sesuai keinginan sendiri. Akun baru dapat slot proses sendiri, loginnya tidak akan menimpa akun lain.")
            .setView(input)
            .setPositiveButton("Tambah & buka") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(this, "Isi dulu namanya", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val slotId = AccountStore.addAccount(this, name)
                if (slotId == null) {
                    Toast.makeText(
                        this,
                        "Slot penuh — maksimal ${AccountRegistry.slots.size} akun",
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setPositiveButton
                }
                val slot = AccountRegistry.slotById(slotId)!!
                refresh()
                openAccount(slot.activity)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showRenameDialog(slotId: String, name: String) {
        val input = EditText(this).apply {
            setText(name)
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("Ubah nama akun")
            .setMessage("Nama ini yang tampil di menu utama. Biasanya nama akun Muse yang login di sesi ini.")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isEmpty()) {
                    Toast.makeText(this, "Nama tidak boleh kosong", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                AccountStore.renameAccount(this, slotId, newName)
                refresh()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showDeleteDialog(slotId: String, name: String) {
        AlertDialog.Builder(this)
            .setTitle("Hapus akun $name?")
            .setMessage("Akun dihapus dari daftar dan sesi loginnya ikut kehapus. Kalau nanti ditambah lagi, harus login ulang.")
            .setPositiveButton("Hapus") { _, _ ->
                AccountStore.removeAccount(this, slotId)
                AccountStore.deleteAccountData(this, slotId)
                DashboardStore.clearSlot(this, slotId)
                AccountRoleStore.clear(this, slotId)
                CallStore.clear(this, slotId)
                ApprovalStore.clear(this, slotId)
                deleteAccountPhoto(slotId)
                refresh()
                Toast.makeText(this, "Akun $name dihapus", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun openAccount(
        activity: Class<out MuseActivity>,
        usage: Boolean = false,
        call: Boolean = false,
    ) {
        val intent = Intent(this, activity).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            if (usage) putExtra(MuseActivity.EXTRA_USAGE, true)
            if (call) putExtra(MuseActivity.EXTRA_CALL, true)
        }
        startActivity(intent)
    }

    companion object {
        private const val REQUEST_POST_NOTIFICATIONS = 3001

        /** Penanda dialog izin notifikasi sudah pernah ditampilkan
         * (v0.5) — lihat requestNotificationPermission(). */
        private const val PREFS_NOTIF = "notif_perm"
        private const val KEY_NOTIF_ASKED = "asked"
    }
}
