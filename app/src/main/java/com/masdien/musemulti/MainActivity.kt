package com.masdien.musemulti

import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.graphics.BitmapFactory
import android.view.TextureView
import android.view.Surface
import android.media.MediaPlayer
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.SurfaceTexture
import android.graphics.Matrix
import android.graphics.ImageDecoder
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
import android.text.InputType
import android.util.Base64
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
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
                    // Pilihan manual setelah v0.18 dihormati:
                    // sinkronisasi avatar Muse tidak menimpanya.
                    AccountPhotoStore.markManual(this, slotId)
                    Toast.makeText(this, "Foto akun diperbarui", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Gagal menyimpan foto", Toast.LENGTH_SHORT).show()
                }
                refresh()
            }
        }

    /** Kata sandi ekspor yang menunggu file tujuannya dipilih
     * (v0.7) — hanya disimpan di memori selama dialog pemilih
     * file sistem tampil, tidak pernah ditulis ke disk. */
    private var pendingExportPassword: String? = null

    /** Penulis file cadangan terenkripsi (v0.7): user memilih
     * lokasi lewat dialog sistem (ACTION_CREATE_DOCUMENT);
     * isi file dibangun + dienkripsi di thread latar. */
    private val exportPicker =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream"),
        ) { uri: Uri? ->
            val password = pendingExportPassword
            pendingExportPassword = null
            if (uri == null || password == null) return@registerForActivityResult
            Thread {
                val ok = try {
                    val bytes = buildEncryptedBackup(password)
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    true
                } catch (_: Exception) {
                    false
                }
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (ok) "File cadangan sesi tersimpan" else "Gagal menulis file cadangan",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }.start()
        }

    /** Pembaca file cadangan terenkripsi (v0.7): user memilih
     * file (ACTION_OPEN_DOCUMENT), lalu diminta kata sandinya;
     * dekripsi + penerapan di thread latar. */
    private val importPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            val bytes = try {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
            if (bytes == null) {
                Toast.makeText(this, "Tidak bisa membaca file itu", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            showImportPasswordDialog(bytes)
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

        // -- Saklar Setujui otomatis yang aman (v0.7) --
        val autoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        val autoLabel = TextView(this).apply {
            text = "Setujui otomatis yang aman"
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }
        val autoSwitch = Switch(this).apply {
            isChecked = AppSettings.isAutoApproveEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                AppSettings.setAutoApproveEnabled(this@MainActivity, checked)
            }
        }
        autoRow.addView(autoLabel)
        autoRow.addView(autoSwitch)
        container.addView(autoRow)
        val autoHint = TextView(this).apply {
            text = "Panel persetujuan yang aman diklik Izinkan sendiri. " +
                "Yang berbahaya (hapus, bayar, ganti kata sandi, keluar akun) tetap menunggu Pak Bos."
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
        }
        container.addView(autoHint)

        // -- Saklar Tampilan Tab (v0.17) --
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        val tabLabel = TextView(this).apply {
            text = "Tampilan Tab"
            textSize = 16f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }
        val tabSwitch = Switch(this).apply {
            isChecked = AppSettings.isTabViewEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                AppSettings.setTabViewEnabled(this@MainActivity, checked)
                // Dashboard digambar ulang seketika supaya
                // perubahan kolomnya langsung kelihatan.
                refresh()
            }
        }
        tabRow.addView(tabLabel)
        tabRow.addView(tabSwitch)
        container.addView(tabRow)
        val tabHint = TextView(this).apply {
            text = "Ala tablet: dashboard 2 kolom, bilah foto akun " +
                "di bawah sesi, Enter = kirim (Shift+Enter = baris " +
                "baru). Sesi yang sedang terbuka berubah saat " +
                "dibuka lagi."
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
        }
        container.addView(tabHint)

        // -- Tombol Tes notifikasi (v0.7): memisahkan jalur
        // pengiriman dari pendeteksi — sekali ketuk, notifikasi
        // contoh langsung dikirim saat itu juga. --
        container.addView(makeSettingsButton("Tes notifikasi") {
            NotificationHelper.notifyTest(this)
            Toast.makeText(
                this,
                "Notifikasi tes dikirim — periksa panel notifikasi",
                Toast.LENGTH_SHORT,
            ).show()
        })

        // -- Ekspor / impor sesi terenkripsi (v0.7) --
        container.addView(makeSettingsButton("Ekspor sesi (file terenkripsi)") {
            showExportPasswordDialog()
        })
        container.addView(makeSettingsButton("Impor sesi") {
            importPicker.launch(arrayOf("*/*"))
        })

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

    /** Tombol lebar penuh gaya modal Pengaturan (v0.7). */
    private fun makeSettingsButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            background = ContextCompat.getDrawable(context, R.drawable.bg_action_secondary)
            setPadding(0, dp(12), 0, dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
            setOnClickListener { onClick() }
        }

    /** Dialog kata sandi ekspor (v0.7): dua isian (baru +
     * konfirmasi, min. 6 karakter). Kata sandi hanya disimpan
     * di memori sampai file tujuan dipilih lewat exportPicker. */
    private fun showExportPasswordDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val pw1 = EditText(this).apply {
            hint = "Kata sandi file cadangan"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val pw2 = EditText(this).apply {
            hint = "Ulangi kata sandi"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(pw1)
        layout.addView(pw2)
        AlertDialog.Builder(this)
            .setTitle("Ekspor sesi terenkripsi")
            .setMessage("File ini berisi cookie login semua akun — setara kata sandi. Kata sandinya tidak disimpan aplikasi; kalau lupa, file tidak bisa dibuka lagi.")
            .setView(layout)
            .setPositiveButton("Pilih file") { _, _ ->
                val a = pw1.text.toString()
                val b = pw2.text.toString()
                when {
                    a.length < 6 -> Toast.makeText(
                        this, "Kata sandi minimal 6 karakter", Toast.LENGTH_LONG,
                    ).show()
                    a != b -> Toast.makeText(
                        this, "Kata sandi tidak sama", Toast.LENGTH_LONG,
                    ).show()
                    else -> {
                        pendingExportPassword = a
                        exportPicker.launch("eka-corp-backup.ekabak")
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Dialog kata sandi impor (v0.7), dipanggil setelah file
     * dipilih lewat importPicker. Dekripsi di thread latar. */
    private fun showImportPasswordDialog(bytes: ByteArray) {
        val input = EditText(this).apply {
            hint = "Kata sandi file cadangan"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        AlertDialog.Builder(this)
            .setTitle("Impor sesi")
            .setMessage("Masukkan kata sandi yang dipakai saat mengekspor file ini.")
            .setView(input)
            .setPositiveButton("Impor") { _, _ ->
                val password = input.text.toString()
                Thread {
                    val ok = applyEncryptedBackup(bytes, password)
                    runOnUiThread {
                        if (ok) {
                            refresh()
                            Toast.makeText(
                                this,
                                "Sesi diimpor — buka tiap akun untuk menerapkan cookienya",
                                Toast.LENGTH_LONG,
                            ).show()
                        } else {
                            Toast.makeText(
                                this,
                                "Gagal membuka file — kata sandi salah atau file rusak",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Kunci AES-256 dari kata sandi (PBKDF2-HmacSHA256,
     * 100 ribu iterasi) untuk amplop cadangan (v0.7). */
    private fun deriveBackupKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 100_000, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    /** Bangun isi file cadangan terenkripsi (v0.7): JSON akun
     * (label, jabatan, email, cookie per domain) dienkripsi
     * AES-GCM; amplop luar {salt, iv, data} Base64. */
    private fun buildEncryptedBackup(password: String): ByteArray {
        val accounts = JSONArray()
        for ((slotId, name) in AccountStore.load(this)) {
            val obj = JSONObject()
            obj.put("slotId", slotId)
            obj.put("name", name)
            obj.put("role", AccountRoleStore.get(this, slotId))
            obj.put("email", AccountEmailStore.get(this, slotId))
            // Foto profil ikut dicadangkan (v0.16): file lama
            // tidak punya field ini dan aplikasi lama
            // mengabaikannya, jadi format tetap kompatibel.
            val photoFile = accountPhotoFile(slotId)
            if (photoFile.isFile) {
                obj.put(
                    "photo",
                    Base64.encodeToString(photoFile.readBytes(), Base64.NO_WRAP),
                )
            }
            // Avatar bergerak ikut dicadangkan (v0.19); aplikasi
            // lama mengabaikan field ini.
            val animFile = AccountPhotoFiles.animatedFile(this, slotId)
            if (animFile != null) {
                obj.put(
                    "photoAnim",
                    Base64.encodeToString(animFile.readBytes(), Base64.NO_WRAP),
                )
                obj.put("photoAnimExt", animFile.extension.lowercase())
            }
            val cookies = JSONObject()
            for ((domain, cookie) in CookieStore.allForSlot(this, slotId)) {
                cookies.put(domain, cookie)
            }
            obj.put("cookies", cookies)
            accounts.put(obj)
        }
        val root = JSONObject()
        root.put("app", "eka-corp-backup")
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())
        root.put("accounts", accounts)
        val plain = root.toString().toByteArray(Charsets.UTF_8)
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveBackupKey(password, salt), GCMParameterSpec(128, iv))
        val envelope = JSONObject()
        envelope.put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
        envelope.put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
        envelope.put("data", Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP))
        return envelope.toString().toByteArray(Charsets.UTF_8)
    }

    /** Dekripsi + terapkan file cadangan (v0.7): label, jabatan
     * dan email dipulihkan langsung; cookie ditulis ke antrean
     * impor dan diterapkan proses sesi akun itu sendiri saat
     * akun berikutnya dibuka. false = kata sandi salah / file
     * bukan cadangan Eka Corp / rusak. */
    private fun applyEncryptedBackup(bytes: ByteArray, password: String): Boolean {
        return try {
            val envelope = JSONObject(String(bytes, Charsets.UTF_8))
            val salt = Base64.decode(envelope.getString("salt"), Base64.DEFAULT)
            val iv = Base64.decode(envelope.getString("iv"), Base64.DEFAULT)
            val data = Base64.decode(envelope.getString("data"), Base64.DEFAULT)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                deriveBackupKey(password, salt),
                GCMParameterSpec(128, iv),
            )
            val root = JSONObject(String(cipher.doFinal(data), Charsets.UTF_8))
            if (root.optString("app") != "eka-corp-backup") return false
            val accounts = root.optJSONArray("accounts") ?: return false
            for (i in 0 until accounts.length()) {
                val obj = accounts.getJSONObject(i)
                val slotId = obj.optString("slotId")
                if (slotId.isBlank()) continue
                AccountStore.restoreAccount(this, slotId, obj.optString("name"))
                val role = obj.optString("role")
                if (role.isNotBlank()) AccountRoleStore.set(this, slotId, role)
                val email = obj.optString("email")
                if (email.isNotBlank()) AccountEmailStore.set(this, slotId, email)
                val photoB64 = obj.optString("photo")
                if (photoB64.isNotBlank()) {
                    try {
                        val file = accountPhotoFile(slotId)
                        file.parentFile?.mkdirs()
                        file.writeBytes(Base64.decode(photoB64, Base64.DEFAULT))
                        // Foto hasil impor boleh diperbarui otomatis
                        // dari avatar Muse saat sesi dibuka.
                        AccountPhotoStore.clear(this, slotId)
                    } catch (_: Exception) {
                    }
                }
                val photoAnimB64 = obj.optString("photoAnim")
                val photoAnimExt = obj.optString("photoAnimExt").lowercase()
                if (photoAnimB64.isNotBlank() &&
                    photoAnimExt in AccountPhotoFiles.ANIMATED_EXTENSIONS
                ) {
                    try {
                        val animFile = AccountPhotoFiles.animatedFileFor(
                            this,
                            slotId,
                            photoAnimExt,
                        )
                        animFile.parentFile?.mkdirs()
                        animFile.writeBytes(
                            Base64.decode(photoAnimB64, Base64.DEFAULT),
                        )
                        AccountPhotoFiles.deleteAnimated(
                            this,
                            slotId,
                            exceptExt = photoAnimExt,
                        )
                        AccountPhotoStore.clear(this, slotId)
                    } catch (_: Exception) {
                    }
                }
                val cookies = obj.optJSONObject("cookies")
                if (cookies != null && cookies.length() > 0) {
                    CookieImportStore.set(this, slotId, cookies.toString())
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Impor cookie tempel untuk satu akun (v0.7): teks ditempel
     * dianggap string header Cookie untuk domain muse.ai;
     * ditulis ke antrean impor, diterapkan saat akun dibuka. */
    private fun showPasteCookieDialog(slotId: String, name: String) {
        val input = EditText(this).apply {
            hint = "Tempel cookie di sini (format: nama=nilai; nama2=nilai2)"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        AlertDialog.Builder(this)
            .setTitle("Impor cookie — $name")
            .setMessage("Cookie ditempel sebagai cookie muse.ai akun ini dan diterapkan saat akun dibuka berikutnya.")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isBlank()) {
                    Toast.makeText(this, "Cookie kosong", Toast.LENGTH_SHORT).show()
                } else {
                    val cookies = JSONObject()
                    cookies.put("muse.ai", text)
                    CookieImportStore.set(this, slotId, cookies.toString())
                    Toast.makeText(
                        this,
                        "Cookie disimpan — buka akun $name untuk menerapkannya",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // Baris kartu dashboard yang sedang diisi pada mode
    // Tampilan Tab (kartu dipasang berpasangan, 2 kolom).
    private var pendingCardRow: LinearLayout? = null

    /** Tempel satu kartu akun ke dashboard. Mode mobile:
     * langsung satu kolom seperti biasa. Mode Tampilan Tab:
     * kartu dipasang berpasangan dalam baris 2 kolom. */
    private fun attachDashboardCard(
        card: LinearLayout,
        singleParams: LinearLayout.LayoutParams,
    ) {
        if (!AppSettings.isTabViewEnabled(this)) {
            listLayout.addView(card, singleParams)
            return
        }
        var row = pendingCardRow
        if (row == null) {
            row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(12) }
            }
            pendingCardRow = row
            listLayout.addView(row)
        }
        val first = row.childCount == 0
        card.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        ).apply {
            if (first) marginEnd = dp(6) else marginStart = dp(6)
        }
        row.addView(card)
        if (row.childCount == 2) pendingCardRow = null
    }

    /** Tutup baris kartu terakhir (jumlah akun ganjil): beri
     * pengganjal tak terlihat supaya kartu terakhir tetap
     * setengah lebar, tidak melebar penuh. */
    private fun finishCardRow() {
        val row = pendingCardRow ?: return
        pendingCardRow = null
        if (row.childCount == 1) {
            row.addView(
                View(this),
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { marginStart = dp(6) },
            )
        }
    }

    private fun refresh() {
        // Widget layar utama (v0.8) ikut disegarkan tiap
        // dashboard digambar ulang.
        EkaWidget.notifyWidgetsChanged(this)
        listLayout.removeAllViews()
        pendingCardRow = null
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

        // Urutan tampil (v0.8): yang paling sering dibuka di
        // atas; seri dipecahkan oleh yang terakhir dibuka.
        // Urutan simpanan AccountStore sendiri tidak diubah —
        // ini murni urutan gambar di dashboard & widget.
        val accounts = AccountStore.load(this).sortedWith(
            compareByDescending<Pair<String, String>> {
                DashboardStore.getStats(this, it.first).openCount
            }.thenByDescending {
                DashboardStore.getStats(this, it.first).lastOpenedAt
            },
        )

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
            // Penanda belum dibaca di kartu ringkas (v0.18):
            // terlihat tanpa membuka Detail, jadi jelas akun
            // mana yang punya balasan menunggu.
            if (stats.unread > 0) {
                topRow.addView(
                    makePill(
                        "● ${stats.unread}",
                        ContextCompat.getColor(this, R.color.accent_orange),
                    ).apply {
                        contentDescription =
                            "$name punya ${stats.unread} balasan belum dibaca"
                    },
                )
            }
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

            // Baris email (v0.7): email asli akun dari pusat akun
            // Meta, diambil lewat tombol "Ambil email" di bawah.
            val email = AccountEmailStore.get(this, slotId)
            val emailView = TextView(this).apply {
                text = if (email.isNotEmpty()) "Email: $email" else "Email: belum diambil"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(64), dp(8), 0, 0)
            }
            detail.addView(emailView)

            // Catatan persetujuan otomatis terakhir (v0.7): hanya
            // tampil bila auto approve pernah bekerja di akun ini.
            val lastAuto = ApprovalStore.lastAutoApprovedSnippet(this, slotId)
            if (lastAuto.isNotEmpty()) {
                val autoView = TextView(this).apply {
                    text = "Terakhir disetujui otomatis: $lastAuto"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(64), dp(4), 0, 0)
                }
                detail.addView(autoView)
            }

            // Baris tombol email + cookie (v0.7): "Ambil email"
            // membuka sesi akun ini dalam mode ambil email;
            // "Impor cookie" menempel cookie muse.ai yang
            // diterapkan saat akun dibuka berikutnya.
            val mailRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            val fetchEmailButton = Button(this).apply {
                text = "Ambil email"
                isAllCaps = false
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                background = ContextCompat.getDrawable(context, R.drawable.bg_action_secondary)
                setPadding(0, dp(8), 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { marginEnd = dp(6) }
                setOnClickListener { openAccount(slot.activity, fetchEmail = true) }
            }
            val pasteCookieButton = Button(this).apply {
                text = "Impor cookie"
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
                setOnClickListener { showPasteCookieDialog(slotId, name) }
            }
            mailRow.addView(fetchEmailButton)
            mailRow.addView(pasteCookieButton)
            detail.addView(mailRow)

            // Wadah detail ditempel terakhir: tampil di bawah bar
            // token yang selalu kelihatan (atau menggantung GONE
            // sama sekali saat kartu tertutup).
            card.addView(detail)

            val cardParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
            attachDashboardCard(card, cardParams)
        }
        finishCardRow()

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
        AccountPhotoFiles.staticFile(this, slotId)

    /** Salin foto yang dipilih ke internal storage. GIF/WebP
     * bergerak disimpan sebagai avatar animasi (v0.19) plus
     * poster diam untuk widget/pill. true bila berhasil. */
    private fun saveAccountPhoto(slotId: String, uri: Uri): Boolean {
        return try {
            val input = contentResolver.openInputStream(uri) ?: return false
            val bytes = input.use { it.readBytes() }
            if (bytes.isEmpty() || bytes.size > 10_000_000) return false
            val file = accountPhotoFile(slotId)
            file.parentFile?.mkdirs()
            val ext = when {
                bytes.size > 6 &&
                    String(bytes, 0, 6, Charsets.US_ASCII).startsWith("GIF8") -> "gif"
                bytes.size > 12 &&
                    String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" &&
                    String(bytes, Charsets.ISO_8859_1).contains("ANIM") -> "webp"
                else -> null
            }
            if (ext != null) {
                val animFile = AccountPhotoFiles.animatedFileFor(this, slotId, ext)
                animFile.writeBytes(bytes)
                AccountPhotoFiles.deleteAnimated(this, slotId, exceptExt = ext)
                // Poster diam dari frame pertama.
                val poster = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (poster != null) {
                    FileOutputStream(file).use { out ->
                        poster.compress(
                            android.graphics.Bitmap.CompressFormat.JPEG,
                            90,
                            out,
                        )
                    }
                } else {
                    file.writeBytes(bytes)
                }
            } else {
                AccountPhotoFiles.deleteAnimated(this, slotId)
                file.writeBytes(bytes)
            }
            file.isFile && file.length() > 0
        } catch (_: Exception) {
            false
        }
    }

    /** Hapus file foto satu akun (dipanggil saat akun dihapus). */
    private fun deleteAccountPhoto(slotId: String) {
        AccountPhotoFiles.deleteAll(this, slotId)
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
     * Avatar bergerak kartu dashboard (v0.19): GIF/WebP animasi
     * lewat AnimatedImageDrawable, MP4/WebM lewat TextureView +
     * MediaPlayer bisu berulang. Player dilepas saat view lepas
     * dari layar supaya dashboard panjang tidak menumpuk player.
     * null bila file tidak bisa diputar (fallback poster diam).
     */
    private fun makeAnimatedAvatar(
        animFile: File,
        name: String,
        avatarColor: Int,
    ): View? {
        val ext = animFile.extension.lowercase()
        return try {
            if (ext == "gif" || ext == "webp") {
                val drawable = ImageDecoder.decodeDrawable(
                    ImageDecoder.createSource(animFile),
                )
                ImageView(this).apply {
                    setImageDrawable(drawable)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = name
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(avatarColor)
                    }
                    clipToOutline = true
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                    if (drawable is AnimatedImageDrawable) {
                        drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                        drawable.start()
                    }
                }
            } else {
                var player: MediaPlayer? = null
                TextureView(this).apply {
                    contentDescription = name
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(avatarColor)
                    }
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setOval(0, 0, view.width, view.height)
                        }
                    }
                    clipToOutline = true
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int,
                        ) {
                            try {
                                player?.release()
                                player = MediaPlayer().apply {
                                    setDataSource(animFile.absolutePath)
                                    setSurface(Surface(surface))
                                    isLooping = true
                                    setVolume(0f, 0f)
                                    setOnPreparedListener { mp ->
                                        // Center-crop: skala sisi yang
                                        // kurang supaya tidak gepeng.
                                        val vw = mp.videoWidth.toFloat()
                                        val vh = mp.videoHeight.toFloat()
                                        if (vw > 0 && vh > 0 && width > 0 && height > 0) {
                                            val videoAspect = vw / vh
                                            val viewAspect = width.toFloat() / height
                                            val matrix = Matrix()
                                            if (videoAspect > viewAspect) {
                                                matrix.setScale(
                                                    videoAspect / viewAspect,
                                                    1f,
                                                    width / 2f,
                                                    height / 2f,
                                                )
                                            } else if (videoAspect < viewAspect) {
                                                matrix.setScale(
                                                    1f,
                                                    viewAspect / videoAspect,
                                                    width / 2f,
                                                    height / 2f,
                                                )
                                            }
                                            setTransform(matrix)
                                        }
                                        mp.start()
                                    }
                                    prepareAsync()
                                }
                            } catch (_: Exception) {
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int,
                        ) {
                        }

                        override fun onSurfaceTextureDestroyed(
                            surface: SurfaceTexture,
                        ): Boolean {
                            try {
                                player?.release()
                            } catch (_: Exception) {
                            }
                            player = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(
                            surface: SurfaceTexture,
                        ) {
                        }
                    }
                    addOnAttachStateChangeListener(
                        object : View.OnAttachStateChangeListener {
                            override fun onViewAttachedToWindow(view: View) {}
                            override fun onViewDetachedFromWindow(view: View) {
                                try {
                                    player?.release()
                                } catch (_: Exception) {
                                }
                                player = null
                            }
                        },
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Avatar kartu akun (Eka Corp): foto akun berbentuk lingkaran
     * bila file fotonya ada dan bisa dibaca; kalau tidak, avatar
     * huruf berwarna seperti sebelumnya.
     */
    private fun makeAccountAvatar(slotId: String, name: String, avatarColor: Int): View {
        // Avatar bergerak (v0.19) diputar langsung di kartu
        // dashboard; poster diam di bawahnya jadi fallback.
        val animFile = AccountPhotoFiles.animatedFile(this, slotId)
        if (animFile != null) {
            makeAnimatedAvatar(animFile, name, avatarColor)?.let { return it }
        }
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
            "Ambil foto Muse otomatis",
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
                    3 -> {
                        AccountPhotoStore.allowAutoSync(this, slotId)
                        Toast.makeText(
                            this,
                            "Membuka sesi untuk mengambil foto $name",
                            Toast.LENGTH_SHORT,
                        ).show()
                        val slot = AccountRegistry.slotById(slotId)
                        if (slot != null) {
                            openAccount(slot.activity, syncAvatar = true)
                        }
                    }
                    4 -> showColorDialog(slotId, name)
                    5 -> showDeleteDialog(slotId, name)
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
                AccountEmailStore.clear(this, slotId)
                CookieStore.clear(this, slotId)
                CookieImportStore.clear(this, slotId)
                deleteAccountPhoto(slotId)
                AccountPhotoStore.clear(this, slotId)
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
        fetchEmail: Boolean = false,
        syncAvatar: Boolean = false,
    ) {
        val intent = Intent(this, activity).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            if (usage) putExtra(MuseActivity.EXTRA_USAGE, true)
            if (call) putExtra(MuseActivity.EXTRA_CALL, true)
            if (fetchEmail) putExtra(MuseActivity.EXTRA_FETCH_EMAIL, true)
            if (syncAvatar) putExtra(MuseActivity.EXTRA_SYNC_AVATAR, true)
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
