package com.masdien.musemulti

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.nio.ByteBuffer
import android.media.MediaMetadataRetriever
import android.graphics.ImageDecoder
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.Gravity
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Satu WebView = satu akun. Activity ini selalu jalan di proses
 * :acc_* (satu subclass per akun, masing-masing proses sendiri),
 * jadi CookieManager di proses ini cuma melihat cookie akun ini saja.
 *
 * Suffix data directory sudah di-set di MuseApplication.onCreate()
 * sebelum WebView pertama dibuat — jangan panggil
 * WebView.setDataDirectorySuffix() lagi di sini.
 *
 * Tombol pill nama akun di pojok kanan atas membuka menu pindah akun
 * tanpa kembali ke menu utama. Nama akun diatur manual oleh pengguna
 * (saat tambah akun / long-press kartu di menu utama) — aplikasi
 * tidak menebak nama dari sesi Muse (auto-detect dicabut di v0.8:
 * terlalu rapuh, struktur halaman muse.ai tidak didokumentasikan).
 * Tombolnya bisa DIGESER (drag) ke mana saja di layar; posisinya
 * tersimpan (fraksi dari ukuran layar, jadi tetap proporsional walau
 * layar diputar). Tap tanpa geser tetap membuka menu.
 *
 * Download: WebView bawaan tidak menangani download sendiri, jadi
 * DownloadListener meneruskan file ke DownloadManager Android —
 * tersimpan di folder Downloads publik, memakai cookie sesi akun
 * yang sedang dibuka (tiap proses punya CookieManager sendiri).
 *
 * Notifikasi (v0.14): saat Muse selesai menjawab di akun ini,
 * aplikasi menampilkan notifikasi dengan nama akun — ketuk untuk
 * membuka sesi akun itu. Deteksi "selesai" mengawasi tombol Stop
 * di halaman (best-effort, lihat NOTIFY_JS). Kalau sesi ini sedang
 * dibuka, notif dilewati karena user sudah melihat jawabannya.
 *
 * Enter di keyboard = baris baru (v0.14; v0.11–v0.13 Enter malah
 * mengirim pesan). Pesan dikirim lewat tombol kirim di layar.
 */
open class MuseActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var switchButton: LinearLayout
    private lateinit var switchAvatar: ImageView
    private lateinit var switchNameLabel: TextView
    private lateinit var switchRoleLabel: TextView
    private lateinit var rootLayout: FrameLayout
    private var bottomTabBar: View? = null
    private var webUserAgent: String = ""
    private var avatarSyncPending = false

    /** Status drag tombol switch (dipakai OnTouchListener). */
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragMoved = false

    /** Download yang tertunda karena menunggu izin tulis (Android 9 saja). */
    private var pendingDownload: DownloadRequest? = null

    /** Callback file chooser yang menunggu hasil pemilih file. */
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    /** Permintaan izin WebView (mikrofon v0.3; + kamera v0.4) yang
     * ditahan sambil menunggu hasil dialog izin runtime Android.
     * WebView mengharuskan request ini dijawab (grant/deny) —
     * menggantung tanpa jawaban membuat getUserMedia halaman
     * menggantung juga. */
    private var pendingPermissionRequest: PermissionRequest? = null

    /** True saat "Telepon" diminta dari dashboard tapi TOKEN_JS
     * belum terpasang (halaman belum selesai dimuat) — diproses di
     * onPageFinished (v0.4), pola yang sama seperti tokenCheckPending. */
    private var callStartPending = false
    /** Penanda telepon SUDAH ditangani instance ini (v0.4): satu
     * kali pakai per intent — recreate oleh sistem (rotasi, dsb.)
     * tidak boleh menekan tombol panggilan lagi. Disimpan juga di
     * savedInstanceState. */
    private var callStartHandled = false
    /** Hitungan retry pemanggil __museStartCall (v0.4), pola sama
     * seperti tokenCheckRetryCount. */
    private var callStartRetryCount = 0

    /** True saat sesi ini sedang tampil di depan (dipakai NotifyBridge:
     * kalau user sedang melihat sesi ini, tidak perlu notif). */
    private var isForeground = false

    /** True saat "Cek token" diminta dari dashboard tapi TOKEN_JS
     * belum terpasang (halaman belum selesai dimuat) — diproses di
     * onPageFinished (v0.24). */
    private var tokenCheckPending = false

    /** Hitungan retry pemanggil __museRequestTokenCheck (v0.25).
     * evaluateJavascript jalan async, jadi panggilan langsung
     * setelah inject TOKEN_JS bisa jadi no-op kalau fungsinya
     * belum terdefinisi — tokenCheckPending sudah di-false-kan
     * dan tidak ada yang mencoba lagi (bug v0.24). */
    private var tokenCheckRetryCount = 0
    /** True selama satu permintaan "Cek token" masih berjalan —
     * dipakai watchdog 30 detik (v0.25). Diakses dari thread
     * bridge juga, jadi volatile. */
    @Volatile
    private var tokenCheckActive = false
    @Volatile
    private var tokenCheckFound = false
    private val tokenCheckHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var tokenCheckWatchdog: Runnable? = null

    /** Mode "Ambil email" (v0.7): sesi dibuka dari tombol di
     * Detail dashboard untuk membaca email asli akun dari pusat
     * akun Meta, BUKAN untuk chat — WebView memuat
     * accountscenter.meta.com, EMAIL_JS mencari alamat email di
     * halamannya, lalu activity selesai dan kembali ke dashboard. */
    private var fetchEmailMode = false
    /** Penjaga satu kali: hasil email hanya diproses sekali,
     * walau onPageFinished terpanggil berkali-kali (SPA/redirect). */
    private var fetchEmailHandled = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Pulihkan penanda telepon (v0.4): recreate oleh sistem
        // tidak mengulang penekanan tombol panggilan.
        callStartHandled =
            savedInstanceState?.getBoolean(STATE_CALL_HANDLED, false) ?: false

        // Cookie hasil impor yang menunggu (v0.7): pasang ke
        // CookieManager proses ini SEBELUM WebView memuat
        // muse.ai, supaya sesi langsung masuk dengan cookie
        // impor. Ditulis dashboard ke CookieImportStore (dari
        // file cadangan terenkripsi atau tempel manual di
        // Detail). Antrean dihapus setelah diterapkan.
        applyPendingCookieImport()

        // Mode "Ambil email" (v0.7): ditentukan intent pembuka.
        fetchEmailMode = intent.getBooleanExtra(EXTRA_FETCH_EMAIL, false)
        avatarSyncPending = intent.getBooleanExtra(EXTRA_SYNC_AVATAR, false)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true // muse.ai butuh JS
            webUserAgent = settings.userAgentString ?: ""
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            // Panel "Browser session" muse.ai (v0.15): di tablet
            // user panel ini berhenti selamanya di "Connecting"
            // padahal di HP tampil normal. Panel itu konten
            // lintas-origin di dalam halaman (iframe/streaming) —
            // WebView secara bawaan menolak cookie pihak ketiga
            // dan jendela baru, dan dua penolakan itulah yang
            // membuatnya tidak pernah tersambung. Longgarkan:
            // cookie pihak ketiga diterima untuk WebView ini,
            // jendela baru didukung (ditangani onCreateWindow di
            // WebChromeClient), konten campuran mode kompatibel,
            // dan media boleh berputar tanpa gestur (streaming
            // panel tidak menunggu ketukan).
            settings.setSupportMultipleWindows(true)
            settings.mediaPlaybackRequiresUserGesture = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                settings.mixedContentMode =
                    android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                try {
                    CookieManager.getInstance()
                        .setAcceptThirdPartyCookies(this, true)
                } catch (_: Exception) {
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    // Status login terakhir diketahui (dashboard
                    // v0.20): halaman login/auth berarti sesi mati;
                    // halaman muse.ai lain berarti sesi masih hidup.
                    // Heuristik URL saja — tidak menebak DOM.
                    mySlotId()?.let { slotId ->
                        val lower = url.lowercase()
                        val onLoginPage = "login" in lower ||
                            "signin" in lower ||
                            "sign-in" in lower ||
                            "/auth" in lower
                        DashboardStore.setLoggedIn(this@MuseActivity, slotId, !onLoginPage)
                    }
                    // Enter di keyboard = baris baru (bukan kirim
                    // pesan). Di-inject sekali per dokumen; listener-
                    // nya menempel di document jadi tetap jalan
                    // walau muse.ai pindah halaman ala SPA.
                    // Mode Tampilan Tab (v0.17): JS ini TIDAK
                    // disuntikkan — Enter mengikuti perilaku
                    // bawaan muse.ai ala desktop (Enter = kirim,
                    // Shift+Enter = baris baru), sesuai keyboard
                    // fisik tablet.
                    if (!AppSettings.isTabViewEnabled(this@MuseActivity)) {
                        view.evaluateJavascript(ENTER_NEWLINE_JS, null)
                    }
                    // Penangkap klik link download blob: + pengirim isi
                    // file ke aplikasi (lihat DOWNLOAD_BRIDGE_JS).
                    view.evaluateJavascript(DOWNLOAD_BRIDGE_JS, null)
                    // Pengawas jawaban Muse: saat Muse selesai
                    // menjawab, bridge "MuseNotifyBridge" dipanggil
                    // (lihat NOTIFY_JS).
                    view.evaluateJavascript(NOTIFY_JS, null)
                    // Pembaca meter token (v0.23): mencoba membaca
                    // persen sisa + reset dari layar Usage — lihat
                    // TOKEN_JS. Best-effort, diam kalau tidak ketemu.
                    view.evaluateJavascript(TOKEN_JS, null)
                    // Foto Muse otomatis (v0.18): cari avatar Muse
                    // di halaman sesi ini dan simpan sebagai foto
                    // akun, supaya user tidak perlu upload manual
                    // untuk tiap akun. Hanya di muse.ai, bukan di
                    // halaman pusat akun Meta.
                    val host = try {
                        Uri.parse(url).host.orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    if (!fetchEmailMode &&
                        (host == "muse.ai" || host.endsWith(".muse.ai"))
                    ) {
                        view.evaluateJavascript(AVATAR_JS, null)
                        if (avatarSyncPending) {
                            avatarSyncPending = false
                            view.postDelayed({ requestAvatarSync() }, 1200)
                        }
                    }
                    // Tangkap cookie sesi (v0.7): proses ini pemilik
                    // CookieManager akun ini — simpan cookie mentah
                    // per domain ke CookieStore untuk ekspor sesi
                    // dari dashboard. Hanya menulis bila berubah.
                    captureSessionCookies()
                    // Mode "Ambil email" (v0.7): halaman pusat akun
                    // Meta selesai dimuat -> beri waktu SPA-nya
                    // menggambar, lalu cari alamat email di teks
                    // halaman lewat EMAIL_JS (sekali saja).
                    if (fetchEmailMode && !fetchEmailHandled &&
                        url.contains("accountscenter.meta.com")
                    ) {
                        view.postDelayed({
                            if (!fetchEmailHandled) {
                                view.evaluateJavascript(EMAIL_JS, null)
                            }
                        }, 1500)
                    }
                    // "Cek token" dari dashboard (v0.24, diperkuat
                    // v0.25, alur v0.28): TOKEN_JS mencoba Server
                    // Action dulu (tanpa buka Settings), lalu fallback
                    // memandu buka Settings → General. startTokenCheck()
                    // menampilkan toast langsung + watchdog 45 detik,
                    // dan memanggil TOKEN_JS dengan retry (v0.25).
                    if (tokenCheckPending) {
                        tokenCheckPending = false
                        startTokenCheck()
                    }
                    // "Telepon" dari dashboard (v0.4): halaman baru
                    // selesai dimuat dan TOKEN_JS baru saja dipasang
                    // di atas — mulai pencarian tombol panggilan.
                    if (callStartPending) {
                        callStartPending = false
                        callStartHandled = true
                        startCallSearch()
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                // Jendela baru (window.open / target=_blank,
                // v0.15): tanpa override ini permintaan jendela
                // baru hilang begitu saja. Panel Browser muse.ai
                // termasuk yang bisa lewat jalur ini. Trik umum:
                // buat WebView sementara, tangkap URL tujuannya,
                // lalu muat di WebView utama ini.
                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?,
                ): Boolean {
                    val transport =
                        resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val popup = WebView(view.context)
                    popup.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            v: WebView,
                            request: android.webkit.WebResourceRequest,
                        ): Boolean {
                            view.loadUrl(request.url.toString())
                            return true
                        }
                    }
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }

                // Tanpa ini, tap tombol + (attach file) di chat tidak
                // menghasilkan apa-apa — WebView tidak membuka pemilih
                // file sendiri.
                override fun onShowFileChooser(
                    view: WebView,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: FileChooserParams,
                ): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = filePathCallback
                    val intent = fileChooserParams.createIntent().apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    return try {
                        startActivityForResult(intent, FILE_CHOOSER_REQUEST)
                        true
                    } catch (_: Exception) {
                        fileChooserCallback = null
                        Toast.makeText(
                            this@MuseActivity,
                            "Tidak bisa membuka pemilih file",
                            Toast.LENGTH_SHORT,
                        ).show()
                        false
                    }
                }

                // Izin mikrofon/kamera untuk getUserMedia (v0.3
                // audio; v0.4 + video): tanpa override ini WebView
                // menolak getUserMedia SEKETIKA (perilaku default =
                // deny semua) — halaman cuma melihat "tidak
                // diizinkan" dan dialog izin Android tidak pernah
                // muncul. Alur: kumpulkan izin Android yang
                // dibutuhkan resource yang diminta (audio →
                // RECORD_AUDIO, video → CAMERA). Semua sudah ada →
                // grant resource-nya langsung. Ada yang kurang →
                // tahan request-nya, minta izin yang kurang saja
                // (satu dialog gabungan), jawab di
                // onRequestPermissionsResult dengan subset yang
                // akhirnya diizinkan.
                override fun onPermissionRequest(request: PermissionRequest) {
                    val wantAudio =
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources
                    val wantVideo =
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE in request.resources
                    if (!wantAudio && !wantVideo) {
                        request.deny()
                        return
                    }
                    val missing = mutableListOf<String>()
                    val grantable = mutableListOf<String>()
                    if (wantAudio) {
                        if (ContextCompat.checkSelfPermission(
                                this@MuseActivity,
                                android.Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            grantable += PermissionRequest.RESOURCE_AUDIO_CAPTURE
                        } else {
                            missing += android.Manifest.permission.RECORD_AUDIO
                        }
                    }
                    if (wantVideo) {
                        if (ContextCompat.checkSelfPermission(
                                this@MuseActivity,
                                android.Manifest.permission.CAMERA,
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            grantable += PermissionRequest.RESOURCE_VIDEO_CAPTURE
                        } else {
                            missing += android.Manifest.permission.CAMERA
                        }
                    }
                    if (missing.isEmpty()) {
                        request.grant(grantable.toTypedArray())
                    } else {
                        // Request lama yang belum terjawab ditolak
                        // dulu supaya tidak ada dua yang menggantung.
                        pendingPermissionRequest?.deny()
                        pendingPermissionRequest = request
                        ActivityCompat.requestPermissions(
                            this@MuseActivity,
                            missing.toTypedArray(),
                            REQUEST_WEB_MEDIA,
                        )
                    }
                }

                override fun onPermissionRequestCanceled(request: PermissionRequest) {
                    if (pendingPermissionRequest === request) {
                        pendingPermissionRequest = null
                    }
                }
            }
            // Tanpa listener ini, tap link download di WebView tidak
            // menghasilkan apa-apa — file tidak ke mana-mana.
            setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                onDownloadRequested(url, userAgent, contentDisposition, mimetype)
            }
            // Bridge untuk download blob:/data: — DownloadManager tidak
            // bisa mengambil URL seperti itu, jadi isi file dikirim
            // lewat sini sebagai base64 lalu disimpan ke Downloads.
            addJavascriptInterface(DownloadBridge(), "MuseDownloadBridge")
            // Bridge untuk notif "Muse selesai menjawab" (lihat
            // NOTIFY_JS + NotifyBridge).
            addJavascriptInterface(NotifyBridge(), "MuseNotifyBridge")
            // Bridge untuk pembaca token (v0.23, lihat TOKEN_JS).
            addJavascriptInterface(TokenBridge(), "MuseTokenBridge")
            // Bridge deteksi akun (v0.28): nama akun terdeteksi +
            // status sesi (lihat TOKEN_JS + AccountBridge).
            addJavascriptInterface(AccountBridge(), "MuseAccountBridge")
            // "Cek token" dari dashboard (v0.24): JANGAN lagi memuat
            // URL settings/usage langsung — koreksi user 3 Des: meter
            // token ada di dalam dialog Settings > General/Umum,
            // bukan URL tersendiri. Jadi buka chat seperti biasa,
            // lalu TOKEN_JS memandu klik Settings → General setelah
            // halaman dimuat (tokenCheckPending + onPageFinished).
            if (intent.getBooleanExtra(EXTRA_USAGE, false)) tokenCheckPending = true
            // "Telepon" dari dashboard (v0.4): tandai sekarang,
            // jalankan di onPageFinished setelah halaman termuat.
            if (intent.getBooleanExtra(EXTRA_CALL, false) && !callStartHandled) {
                callStartPending = true
            }
            // Mode "Ambil email" (v0.7) memuat pusat akun Meta;
            // mode biasa tetap muse.ai seperti sebelumnya.
            loadUrl(
                if (fetchEmailMode) "https://accountscenter.meta.com/"
                else "https://muse.ai",
            )
        }

        // Pill switch akun: pill gelap melayang di pojok kanan
        // atas. Sejak v0.8 isinya foto akun + nama + jabatan
        // (sebelumnya hanya nama), supaya akun yang sedang
        // dibuka dikenali sekilas. Tap = buka menu; geser =
        // pindah posisi — OnTouchListener yang membedakan tap
        // vs drag (lihat onSwitchButtonTouch).
        switchButton = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_switch_button)
            setPadding(dp(10), dp(6), dp(14), dp(6))
            elevation = dp(6).toFloat()
            alpha = 0.95f
            setOnTouchListener { v, event -> onSwitchButtonTouch(v, event) }
        }
        switchAvatar = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginEnd = dp(8)
            }
        }
        switchButton.addView(switchAvatar)
        val switchTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        switchNameLabel = TextView(this).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        switchRoleLabel = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.rgb(200, 215, 205))
            maxLines = 1
        }
        switchTexts.addView(switchNameLabel)
        switchTexts.addView(switchRoleLabel)
        switchButton.addView(switchTexts)
        switchButton.addView(TextView(this).apply {
            text = " ▾"
            textSize = 14f
            setTextColor(Color.WHITE)
        })
        refreshSwitchPill()

        val tabView = AppSettings.isTabViewEnabled(this)
        rootLayout = FrameLayout(this).apply {
            addView(
                webView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ).apply {
                    // Mode Tab: sisakan ruang untuk bilah bawah.
                    if (tabView) bottomMargin = dp(64)
                },
            )
            if (!tabView) {
                val margin = (16 * resources.displayMetrics.density).toInt()
                val params = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    setMargins(margin, margin, margin, margin)
                }
                addView(switchButton, params)
            }
        }
        setContentView(rootLayout)
        if (tabView) {
            // Bilah ganti akun bawah (v0.17): foto + nama akun
            // berjajar di tengah, meniru aplikasi Tab.
            bottomTabBar = buildBottomTabBar()
            rootLayout.addView(
                bottomTabBar,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    dp(64),
                ).apply { gravity = Gravity.BOTTOM },
            )
        } else {
            // Tempelkan posisi tombol yang terakhir disimpan (kalau ada);
            // kalau belum pernah digeser, tetap di pojok kanan atas.
            rootLayout.post { restoreSwitchButtonPosition() }
        }
    }

    /** Bilah ganti akun bawah (v0.17, mode Tampilan Tab):
     * foto + nama tiap akun berjajar DI TENGAH di bawah sesi —
     * meniru bilah aplikasi Tab, tapi rata tengah sesuai
     * permintaan Pak Bos. Ketuk foto = buka sesi akun itu
     * (sesi ini tetap hidup di latar, sama seperti menu pill). */
    private fun buildBottomTabBar(): android.view.View {
        val currentSlotId =
            AccountRegistry.slots.firstOrNull { it.activity == this::class.java }?.id
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        for ((slotId, name) in AccountStore.load(this)) {
            val isCurrent = slotId == currentSlotId
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(4), dp(8), dp(4))
                if (isCurrent) {
                    setBackgroundColor(Color.rgb(0x1E, 0x2A, 0x27))
                }
                setOnClickListener {
                    if (!isCurrent) {
                        AccountRegistry.slotById(slotId)?.let { slot ->
                            startActivity(
                                Intent(
                                    this@MuseActivity,
                                    slot.activity,
                                ).apply {
                                    addFlags(
                                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                                    )
                                },
                            )
                        }
                    }
                }
            }
            item.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                setImageBitmap(pillAvatarBitmap(slotId, name))
            })
            item.addView(TextView(this).apply {
                text = name
                textSize = 10f
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(
                    if (isCurrent) Color.rgb(0xE0, 0x8A, 0x3B)
                    else Color.rgb(0x8F, 0xA8, 0x9A),
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(2) }
            })
            row.addView(item)
        }
        return android.widget.HorizontalScrollView(this).apply {
            setBackgroundColor(Color.rgb(0x12, 0x1C, 0x1B))
            isHorizontalScrollBarEnabled = false
            addView(
                row,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ).apply { gravity = Gravity.CENTER_HORIZONTAL },
            )
        }
    }

    /** Gambar ulang bilah bawah Tampilan Tab setelah foto akun
     * berubah oleh sinkronisasi avatar otomatis (v0.18). */
    private fun refreshBottomTabBar() {
        val oldBar = bottomTabBar ?: return
        if (!::rootLayout.isInitialized) return
        val index = rootLayout.indexOfChild(oldBar)
        if (index < 0) return
        val params = oldBar.layoutParams
        rootLayout.removeViewAt(index)
        bottomTabBar = buildBottomTabBar()
        rootLayout.addView(bottomTabBar, index, params)
    }

    /** Minta AVATAR_JS mengambil ulang avatar Muse sekarang
     * (menu "Ambil foto Muse otomatis" di dashboard). */
    private fun requestAvatarSync() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript(
            "if (window.__museSyncAvatar) { window.__museSyncAvatar(true); true; } else { false; }",
        ) { result ->
            if (result != "true") {
                webView.evaluateJavascript(AVATAR_JS, null)
                webView.postDelayed({
                    webView.evaluateJavascript(
                        "if (window.__museSyncAvatar) window.__museSyncAvatar(true);",
                        null,
                    )
                }, 900)
            }
        }
    }

    /** Segarkan isi pill switch (v0.8): foto, nama, dan jabatan
     * akun ini — dipanggil saat pill dibuat dan tiap sesi
     * kembali ke foreground (nama/jabatan/foto bisa berubah
     * dari dashboard selagi sesi terbuka). */
    private fun refreshSwitchPill() {
        if (!::switchButton.isInitialized) return
        val slotId = mySlotId()
        val name = AccountStore.load(this)
            .firstOrNull { (id, _) -> id == slotId }?.second ?: "Akun"
        switchNameLabel.text = name
        val role = slotId?.let { AccountRoleStore.get(this, it) } ?: ""
        switchRoleLabel.text = role
        switchRoleLabel.visibility = if (role.isEmpty()) View.GONE else View.VISIBLE
        switchAvatar.setImageBitmap(pillAvatarBitmap(slotId, name))
    }

    /** Bitmap bulat untuk pill: foto akun bila ada; selain itu
     * huruf pertama nama di atas lingkaran warna aksen. */
    private fun pillAvatarBitmap(slotId: String?, name: String): Bitmap {
        val size = dp(34)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val photoFile = slotId?.let {
            File(File(filesDir, "account_photos"), "$it.jpg")
        }
        val photoBmp = if (photoFile != null && photoFile.exists()) {
            try {
                BitmapFactory.decodeFile(photoFile.absolutePath)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        if (photoBmp != null) {
            val shader = BitmapShader(
                photoBmp,
                Shader.TileMode.CLAMP,
                Shader.TileMode.CLAMP,
            )
            val scale = maxOf(
                size.toFloat() / photoBmp.width,
                size.toFloat() / photoBmp.height,
            )
            val matrix = android.graphics.Matrix().apply {
                setScale(scale, scale)
                postTranslate(
                    (size - photoBmp.width * scale) / 2f,
                    (size - photoBmp.height * scale) / 2f,
                )
            }
            shader.setLocalMatrix(matrix)
            paint.shader = shader
            canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        } else {
            paint.color = ContextCompat.getColor(this, R.color.accent)
            canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = size * 0.5f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val letter = name.trim().firstOrNull()?.toString()?.uppercase() ?: "?"
            val baseline = size / 2f - (tp.descent() + tp.ascent()) / 2f
            canvas.drawText(letter, size / 2f, baseline, tp)
        }
        return bmp
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rotasi mengubah ukuran layar — tempelkan lagi posisi tombol
        // yang tersimpan (disimpan sebagai fraksi, jadi proporsional).
        if (::rootLayout.isInitialized) {
            rootLayout.post { restoreSwitchButtonPosition() }
        }
    }

    /**
     * Tap tombol switch = buka menu; geser = pindah posisi tombol.
     * Yang membedakan keduanya: kalau jari bergerak melewati ambang
     * sentuh sistem, itu drag; kalau tidak, itu tap. Posisi hasil
     * drag disimpan supaya tetap di tempat yang sama saat sesi
     * dibuka lagi.
     */
    private fun onSwitchButtonTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragDownRawX = event.rawX
                dragDownRawY = event.rawY
                dragStartX = v.x
                dragStartY = v.y
                dragMoved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - dragDownRawX
                val dy = event.rawY - dragDownRawY
                val slop = ViewConfiguration.get(this).scaledTouchSlop
                if (!dragMoved && (abs(dx) > slop || abs(dy) > slop)) {
                    dragMoved = true
                }
                if (dragMoved) {
                    val parent = v.parent as View
                    val maxX = (parent.width - v.width).toFloat().coerceAtLeast(0f)
                    val maxY = (parent.height - v.height).toFloat().coerceAtLeast(0f)
                    v.x = (dragStartX + dx).coerceIn(0f, maxX)
                    v.y = (dragStartY + dy).coerceIn(0f, maxY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragMoved) {
                    showSwitchMenu()
                } else {
                    saveSwitchButtonPosition()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
            else -> return false
        }
    }

    private fun saveSwitchButtonPosition() {
        if (!::rootLayout.isInitialized || !::switchButton.isInitialized) return
        val w = rootLayout.width
        val h = rootLayout.height
        if (w <= 0 || h <= 0) return
        getSharedPreferences(PREFS_SWITCH_POS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_POS_X_FRAC, switchButton.x / w)
            .putFloat(KEY_POS_Y_FRAC, switchButton.y / h)
            .apply()
    }

    private fun restoreSwitchButtonPosition() {
        if (!::rootLayout.isInitialized || !::switchButton.isInitialized) return
        val w = rootLayout.width
        val h = rootLayout.height
        if (w <= 0 || h <= 0) return
        val prefs = getSharedPreferences(PREFS_SWITCH_POS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_POS_X_FRAC)) return
        val fx = prefs.getFloat(KEY_POS_X_FRAC, 1f).coerceIn(0f, 1f)
        val fy = prefs.getFloat(KEY_POS_Y_FRAC, 0f).coerceIn(0f, 1f)
        val maxX = (w - switchButton.width).toFloat().coerceAtLeast(0f)
        val maxY = (h - switchButton.height).toFloat().coerceAtLeast(0f)
        switchButton.x = (fx * w).coerceIn(0f, maxX)
        switchButton.y = (fy * h).coerceIn(0f, maxY)
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        // Kalau akun ini sudah dihapus dari menu utama selagi sesinya
        // masih kebuka di belakang, tutup sesi ini — jangan biarkan
        // akun yang sudah dihapus tetap bisa dibuka.
        val mySlotId =
            AccountRegistry.slots.firstOrNull { it.activity == this::class.java }?.id
        if (mySlotId != null &&
            AccountStore.load(this).none { it.first == mySlotId }
        ) {
            finish()
            return
        }
        // Dashboard (v0.20): sesi ini dibuka = tandai sudah dibaca +
        // catat waktu dibuka. Mencakup semua jalur masuk (tap kartu
        // di dashboard, menu pill, ketuk notifikasi).
        mySlotId?.let { DashboardStore.markOpened(this, it) }
        BadgeHelper.syncBadge(this)
        // Nama/jabatan/foto akun bisa berubah dari dashboard —
        // segarkan pill switch setiap kali sesi dibuka lagi.
        refreshSwitchPill()
    }

    /** Mulai satu permintaan "Cek token" (v0.25, alur v0.28):
     * toast langsung supaya user tahu aplikasi sedang bekerja,
     * lalu panggil TOKEN_JS dengan retry dan pasang watchdog.
     * v0.28: jalur utama Server Action dulu (tanpa buka Settings)
     * — toast awal "Mengecek token…"; kalau Server Action gagal,
     * TOKEN_JS memberi tahu lewat onTokenDomFallback dan toast
     * "Membuka Settings…" muncul saat alur DOM mulai. Watchdog
     * 45 detik total (10 detik Server Action + ~29 detik alur DOM
     * terburuk + margin). */
    private fun startTokenCheck() {
        if (!::webView.isInitialized) return
        tokenCheckActive = true
        tokenCheckFound = false
        tokenCheckRetryCount = 0
        Toast.makeText(this, "Mengecek token…", Toast.LENGTH_SHORT).show()
        tokenCheckWatchdog?.let { tokenCheckHandler.removeCallbacks(it) }
        val watchdog = Runnable {
            if (tokenCheckActive && !tokenCheckFound) {
                tokenCheckActive = false
                Toast.makeText(
                    this,
                    "Token belum terbaca — buka sendiri Settings → General",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        tokenCheckWatchdog = watchdog
        tokenCheckHandler.postDelayed(watchdog, 45_000)
        requestTokenCheck()
    }

    /** Minta TOKEN_JS memandu buka Settings → General/Umum
     * ("Cek token", v0.24, diperkuat v0.25). evaluateJavascript
     * jalan async — panggilan langsung setelah inject TOKEN_JS
     * bisa jadi no-op kalau __museRequestTokenCheck belum
     * terdefinisi (bug v0.24: tokenCheckPending sudah di-false-kan,
     * tidak ada yang mencoba lagi). Karena itu dicek dulu apakah
     * fungsinya ada, dan diulang sampai 5x tiap 800 ms. Kalau
     * tetap tidak ada, TOKEN_JS dipasang ulang lalu dipanggil. */
    private fun requestTokenCheck() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript(
            "typeof window.__museRequestTokenCheck === 'function' ? 'ok' : 'missing';",
        ) { result ->
            if (result?.contains("ok") == true) {
                tokenCheckRetryCount = 0
                webView.evaluateJavascript("window.__museRequestTokenCheck();", null)
            } else if (tokenCheckRetryCount < 5) {
                tokenCheckRetryCount++
                tokenCheckHandler.postDelayed({ requestTokenCheck() }, 800)
            } else {
                // TOKEN_JS belum terpasang (mis. halaman dimuat ulang
                // sebelum inject selesai) — pasang ulang lalu panggil.
                tokenCheckRetryCount = 0
                webView.evaluateJavascript(TOKEN_JS, null)
                webView.evaluateJavascript(
                    "window.__museRequestTokenCheck && window.__museRequestTokenCheck();",
                    null,
                )
            }
        }
    }

    /** Mulai pencarian tombol panggilan Muse (v0.4, "Telepon"
     * dari dashboard). Pencarian & penekanan tombolnya sendiri
     * berjalan di TOKEN_JS (__museStartCall, polling ±10 detik);
     * hasil akhir dilaporkan balik lewat AccountBridge
     * .onCallButtonResult — tidak ketemu = toast di sana. Di sini
     * cukup pastikan fungsinya ada, dengan retry + pasang ulang
     * TOKEN_JS persis pola requestTokenCheck (v0.25). */
    private fun startCallSearch() {
        if (!::webView.isInitialized) return
        callStartRetryCount = 0
        requestStartCall()
    }

    private fun requestStartCall() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript(
            "typeof window.__museStartCall === 'function' ? 'ok' : 'missing';",
        ) { result ->
            if (result?.contains("ok") == true) {
                callStartRetryCount = 0
                webView.evaluateJavascript("window.__museStartCall();", null)
            } else if (callStartRetryCount < 5) {
                callStartRetryCount++
                tokenCheckHandler.postDelayed({ requestStartCall() }, 800)
            } else {
                // TOKEN_JS belum terpasang — pasang ulang lalu panggil.
                callStartRetryCount = 0
                webView.evaluateJavascript(TOKEN_JS, null)
                webView.evaluateJavascript(
                    "window.__museStartCall && window.__museStartCall();",
                    null,
                )
            }
        }
    }

    /** Slot akun sesi ini (dari class activity-nya). */
    private fun mySlotId(): String? =
        AccountRegistry.slots.firstOrNull { it.activity == this::class.java }?.id

    /**
     * Terapkan cookie impor yang menunggu untuk akun ini (v0.7).
     * CookieManager proses ini hanya melihat cookie akun ini,
     * jadi memasang di sini aman per akun. Setiap pasangan
     * "nama=nilai" dari string cookie per domain dipasang satu
     * per satu, lalu antreannya dihapus. Dipanggil di onCreate
     * SEBELUM WebView dibuat/dimuat.
     */
    private fun applyPendingCookieImport() {
        val slotId = mySlotId() ?: return
        val pending = CookieImportStore.get(this, slotId) ?: return
        try {
            val json = org.json.JSONObject(pending)
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            val domains = json.keys()
            var applied = 0
            while (domains.hasNext()) {
                val domain = domains.next()
                val cookieString = json.optString(domain, "")
                if (cookieString.isBlank()) continue
                val url = "https://$domain/"
                cookieString.split(";")
                    .map { it.trim() }
                    .filter { it.contains("=") }
                    .forEach { pair ->
                        cm.setCookie(url, pair)
                        applied++
                    }
            }
            cm.flush()
            if (applied > 0) {
                Toast.makeText(
                    this,
                    "Cookie impor diterapkan",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        } catch (_: Exception) {
            // Format antrean rusak: abaikan isinya, tetap hapus
            // supaya tidak dicoba ulang selamanya.
        } finally {
            CookieImportStore.remove(this, slotId)
        }
    }

    /**
     * Tangkap cookie sesi akun ini untuk ekspor (v0.7): baca
     * CookieManager untuk domain Muse + Meta dan simpan yang
     * tidak kosong ke CookieStore. CookieStore.set() sendiri
     * hanya menulis bila nilainya berubah.
     */
    private fun captureSessionCookies() {
        val slotId = mySlotId() ?: return
        try {
            val cm = CookieManager.getInstance()
            for (domain in CookieStore.DOMAINS) {
                val cookie = cm.getCookie("https://$domain/")
                if (!cookie.isNullOrBlank()) {
                    CookieStore.set(this, slotId, domain, cookie)
                }
            }
        } catch (_: Exception) {
            // Best-effort: gagal menangkap cookie tidak boleh
            // mengganggu sesi.
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // "Cek token" dari kartu dashboard saat sesi sudah jalan
        // (v0.24, diperkuat v0.25): JANGAN arahkan ke URL
        // settings/usage lagi — meter token ada di dialog Settings
        // > General/Umum. Sesi sudah dimuat, jadi langsung mulai
        // permintaan (toast + watchdog + retry di startTokenCheck);
        // tokenCheckPending tidak dipakai di jalur ini supaya
        // onPageFinished berikutnya tidak memicu pengecekan basi.
        if (intent.getBooleanExtra(EXTRA_USAGE, false)) {
            startTokenCheck()
        }
        // "Telepon" dari dashboard saat sesi sudah jalan (v0.4):
        // halaman sudah termuat, langsung cari tombol panggilan —
        // sekali saja per intent (callStartHandled).
        if (intent.getBooleanExtra(EXTRA_CALL, false) && !callStartHandled) {
            callStartHandled = true
            startCallSearch()
        }
        if (intent.getBooleanExtra(EXTRA_SYNC_AVATAR, false)) {
            requestAvatarSync()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Penanda telepon ikut disimpan (v0.4): recreate oleh
        // sistem memulihkannya lewat onCreate, jadi tombol
        // panggilan tidak ditekan dua kali.
        outState.putBoolean(STATE_CALL_HANDLED, callStartHandled)
    }

    override fun onPause() {
        super.onPause()
        isForeground = false
        // Simpan cookie ke disk setiap kali sesi ditinggalkan, supaya
        // login tidak hilang kalau proses dimatikan Android.
        CookieManager.getInstance().flush()
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        // Jangan destroy WebView saat switch akun: MainActivity memakai
        // REORDER_TO_FRONT, jadi proses ini tetap hidup di background.
        if (::webView.isInitialized) {
            webView.destroy()
        }
        // Request media (mikrofon/kamera) yang masih tertahan
        // tidak dijawab di sini — WebView-nya ikut hancur, jadi
        // cukup lupakan saja.
        pendingPermissionRequest = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_WEB_MEDIA) {
            // Jawab request getUserMedia yang ditahan di
            // onPermissionRequest (v0.3 audio; v0.4 audio+video):
            // grant SUBSET resource yang izin Android-nya sekarang
            // terpenuhi (dicek ulang langsung, bukan dari urutan
            // grantResults); kosong = semua ditolak → deny supaya
            // halaman tahu media tidak bisa dipakai + toast.
            val req = pendingPermissionRequest
            pendingPermissionRequest = null
            if (req != null) {
                val granted = mutableListOf<String>()
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in req.resources &&
                    ContextCompat.checkSelfPermission(
                        this,
                        android.Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    granted += PermissionRequest.RESOURCE_AUDIO_CAPTURE
                }
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in req.resources &&
                    ContextCompat.checkSelfPermission(
                        this,
                        android.Manifest.permission.CAMERA,
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    granted += PermissionRequest.RESOURCE_VIDEO_CAPTURE
                }
                if (granted.isNotEmpty()) {
                    req.grant(granted.toTypedArray())
                } else {
                    req.deny()
                    Toast.makeText(
                        this,
                        "Izin mikrofon/kamera ditolak — panggilan tidak bisa dipakai",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
        if (requestCode == REQUEST_WRITE_STORAGE) {
            val req = pendingDownload
            pendingDownload = null
            if (grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED && req != null
            ) {
                startDownload(req.url, req.userAgent, req.contentDisposition, req.mimetype)
            } else {
                Toast.makeText(
                    this,
                    "Izin penyimpanan ditolak — download dibatalkan",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_CHOOSER_REQUEST) {
            val result = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            fileChooserCallback?.onReceiveValue(result)
            fileChooserCallback = null
        }
    }

    private fun onDownloadRequested(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimetype: String,
    ) {
        // blob: — DownloadManager tidak bisa mengambilnya; isi file
        // masih hidup di halaman, jadi ambil lewat JS lalu kirim ke
        // aplikasi lewat bridge. Nama file diambil dari anchor yang
        // terakhir diklik (kalau ada).
        if (url.startsWith("blob:")) {
            val safeUrl = url.replace("\\", "\\\\").replace("'", "\\'")
            webView.evaluateJavascript(
                "(function(){var a=window.__lastAnchor;" +
                    "var n=(a&&a.href==='$safeUrl'&&a.download)?a.download:'download';" +
                    "window.__museFetchAndSend('$safeUrl',n);})();",
                null,
            )
            return
        }
        // data: — isinya sudah ada di URL-nya (base64), simpan langsung.
        if (url.startsWith("data:")) {
            val comma = url.indexOf(',')
            if (comma > 0) {
                val meta = url.substring(5, comma)
                val mime = meta.substringBefore(';').ifEmpty { "application/octet-stream" }
                val bytes = try {
                    Base64.decode(url.substring(comma + 1), Base64.DEFAULT)
                } catch (_: Exception) {
                    null
                }
                if (bytes != null) {
                    val name = sanitizeFilename("download", mime)
                    val ok = saveBytesToDownloads(bytes, name, mime)
                    Toast.makeText(
                        this,
                        if (ok) "Download selesai: $name" else "Download gagal",
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    Toast.makeText(this, "Download gagal", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        // DownloadManager hanya bisa URL http/https biasa.
        if (!URLUtil.isNetworkUrl(url)) {
            Toast.makeText(
                this,
                "File ini tidak bisa di-download dari aplikasi",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        // Android 9 (API 28) masih butuh izin tulis untuk folder publik;
        // Android 10+ tidak butuh.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownload = DownloadRequest(url, userAgent, contentDisposition, mimetype)
            ActivityCompat.requestPermissions(
                this,
                arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQUEST_WRITE_STORAGE,
            )
            return
        }
        startDownload(url, userAgent, contentDisposition, mimetype)
    }

    private fun startDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimetype: String,
    ) {
        try {
            val filename = URLUtil.guessFileName(url, contentDisposition, mimetype)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimetype)
                addRequestHeader("User-Agent", userAgent)
                // Cookie sesi akun yang sedang dibuka — penting supaya
                // file yang butuh login tetap bisa diunduh.
                CookieManager.getInstance().getCookie(url)?.let {
                    addRequestHeader("Cookie", it)
                }
                setTitle(filename)
                setDescription("Download dari Muse")
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED,
                )
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(this, "Download dimulai: $filename", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Download gagal dimulai", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Dipanggil halaman web lewat JavascriptInterface "MuseDownloadBridge".
     * Berjalan di thread background (bukan UI) — Toast harus lewat
     * runOnUiThread. Dipakai untuk file blob: yang tidak bisa
     * diambil DownloadManager: halaman mengirim isinya sebagai base64.
     */
    private inner class DownloadBridge {
        @JavascriptInterface
        fun onFileData(base64: String, filename: String, mimeType: String) {
            try {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                val name = sanitizeFilename(filename, mimeType)
                val ok = saveBytesToDownloads(bytes, name, mimeType)
                runOnUiThread {
                    Toast.makeText(
                        this@MuseActivity,
                        if (ok) "Download selesai: $name" else "Download gagal",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this@MuseActivity, "Download gagal", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun onFileError(message: String) {
            runOnUiThread {
                Toast.makeText(
                    this@MuseActivity,
                    "Download gagal: $message",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    /**
     * Dipanggil halaman web lewat JavascriptInterface "MuseNotifyBridge"
     * saat Muse selesai menjawab (lihat NOTIFY_JS). Berjalan di thread
     * background — NotificationManager boleh dipanggil dari thread
     * mana saja. Kalau sesi ini sedang dibuka (foreground), user
     * sudah melihat jawabannya, jadi notif dilewati.
     */
    private inner class NotifyBridge {
        @JavascriptInterface
        fun onReplyStarted() {
            // v0.13: catat status "sedang menjawab" untuk widget
            // fokus (dulu sinyal ini tidak diapa-apakan).
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            DashboardStore.setGenerating(this@MuseActivity, slotId, true)
            EkaWidget.notifyWidgetsChanged(this@MuseActivity)
        }

        @JavascriptInterface
        fun onReplyFinished(snippet: String) {
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            val fg = isForeground
            // Statistik dashboard (v0.20) selalu dicatat: balasan
            // dihitung walau sedang dibuka; "belum dibaca" cuma naik
            // kalau user tidak sedang melihat sesi ini.
            DashboardStore.recordReply(this@MuseActivity, slotId, markUnread = !fg)
            // v0.13: simpan cuplikan + akhiri status menjawab
            // untuk widget fokus, lalu segarkan widget.
            DashboardStore.saveLastReply(this@MuseActivity, slotId, snippet)
            DashboardStore.setGenerating(this@MuseActivity, slotId, false)
            EkaWidget.notifyWidgetsChanged(this@MuseActivity)
            BadgeHelper.syncBadge(this@MuseActivity)
            if (fg) return
            // Akun yang dibisukan tetap menghitung statistik tapi
            // tidak memunculkan notifikasi.
            if (DashboardStore.getStats(this@MuseActivity, slotId).muted) return
            val slotIndex =
                AccountRegistry.slots.indexOfFirst {
                    it.activity == this@MuseActivity::class.java
                }
            if (slotIndex < 0) return
            val name = AccountStore.load(this@MuseActivity)
                .firstOrNull { (id, _) ->
                    AccountRegistry.slotById(id)?.activity ==
                        this@MuseActivity::class.java
                }?.second ?: "Muse"
            NotificationHelper.notifyReplyDone(
                this@MuseActivity,
                name,
                slotIndex,
                snippet.trim(),
                this@MuseActivity::class.java,
            )
        }
    }

    /**
     * Dipanggil halaman web lewat JavascriptInterface
     * "MuseTokenBridge" saat TOKEN_JS berhasil membaca meter
     * pemakaian dari layar Usage (lihat TOKEN_JS). Berjalan di
     * thread background — Toast harus lewat runOnUiThread.
     *
     * Toast HANYA saat pembacaan terjadi di halaman Usage (tombol
     * "Cek token" di dashboard) dan angkanya berubah / baru pertama
     * kali terbaca — supaya buka chat biasa tidak memunculkan toast
     * acak. Nilai yang disimpan dipakai kartu dashboard.
     */
    private inner class TokenBridge {
        @JavascriptInterface
        fun onTokenFound(
            remainingPct: Int,
            resetText: String,
            extraText: String,
            isUsagePage: Boolean,
        ) {
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            val pct = remainingPct.coerceIn(-1, 100)
            val prev = DashboardStore.getToken(this@MuseActivity, slotId)
            val changed = pct != prev.remainingPct ||
                resetText != prev.resetText || extraText != prev.extraText
            DashboardStore.saveToken(
                this@MuseActivity,
                slotId,
                DashboardStore.TokenInfo(
                    remainingPct = if (pct >= 0) pct else prev.remainingPct,
                    resetText = resetText.ifEmpty { prev.resetText },
                    extraText = extraText.ifEmpty { prev.extraText },
                    checkedAt = System.currentTimeMillis(),
                ),
            )
            // "Cek token" berhasil (v0.25): matikan watchdog 30 detik
            // supaya toast "tidak bisa membuka Settings" tidak muncul
            // padahal angkanya sudah terbaca.
            if (tokenCheckActive) {
                tokenCheckFound = true
                tokenCheckActive = false
                tokenCheckWatchdog?.let { tokenCheckHandler.removeCallbacks(it) }
            }
            if (!isUsagePage || pct < 0 || !changed) return
            val name = AccountStore.load(this@MuseActivity)
                .firstOrNull { (id, _) ->
                    AccountRegistry.slotById(id)?.activity ==
                        this@MuseActivity::class.java
                }?.second ?: "Muse"
            runOnUiThread {
                // Paket unlimited dilaporkan TOKEN_JS sebagai sisa
                // 100% + extraText "Tanpa batas" — toast-nya jangan
                // bilang "sisa 100%".
                val msg = if (extraText.startsWith("Tanpa batas", ignoreCase = true)) {
                    "Token $name: tanpa batas"
                } else {
                    "Token $name: sisa $pct%"
                }
                Toast.makeText(
                    this@MuseActivity,
                    msg,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }

        /** Server Action gagal → TOKEN_JS lanjut ke alur DOM v0.27:
         * beri tahu user bahwa aplikasi sekarang membuka Settings
         * (toast "Membuka Settings…" hanya untuk jalur ini — jalur
         * Server Action yang berhasil tidak pernah menampilkannya). */
        @JavascriptInterface
        fun onTokenDomFallback() {
            if (!tokenCheckActive) return
            runOnUiThread {
                Toast.makeText(
                    this@MuseActivity,
                    "Membuka Settings…",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    /**
     * Dipanggil halaman web lewat JavascriptInterface
     * "MuseAccountBridge" (v0.28, lihat TOKEN_JS): nama akun yang
     * terdeteksi dari judul tab + status sesi dari /api/session.
     * Disimpan per akun di DashboardStore; dashboard menampilkan
     * nama terdeteksi sebagai SUBTITLE dan status sesi sebagai pill
     * tambahan. Nama MANUAL user TIDAK pernah diganti oleh ini.
     */
    private inner class AccountBridge {
        @JavascriptInterface
        fun onIdentityDetected(name: String) {
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            DashboardStore.setDetectedName(this@MuseActivity, slotId, name)
        }

        @JavascriptInterface
        fun onSessionStatus(vmState: String, vmName: String, expired: Boolean) {
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            DashboardStore.setSessionStatus(
                this@MuseActivity,
                slotId,
                vmState,
                vmName,
                expired,
            )
        }

        /** Ketersediaan tombol telepon Muse di sesi ini (v0.4,
         * dari detectCallButton di TOKEN_JS). Disimpan di
         * CallStore; dashboard hanya menampilkan tombol telepon
         * di kartu akun yang flag-nya true. CallStore sendiri
         * hanya menulis saat nilai berubah. */
        @JavascriptInterface
        fun onCallAvailabilityDetected(available: Boolean) {
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            CallStore.setAvailable(this@MuseActivity, slotId, available)
        }

        /** Permintaan persetujuan yang sedang tampil di sesi ini
         * (v0.5, dari detectApproval di TOKEN_JS). Statusnya
         * SELALU disimpan di ApprovalStore (dipakai indikator
         * dashboard), apa pun foreground/bisu. Notif khusus hanya
         * dimunculkan bila sesi tidak sedang dibuka dan akun
         * tidak dibisukan — pola sama seperti onReplyFinished.
         * Saat pending hilang, notif persetujuan akun ini
         * dibatalkan. */
        @JavascriptInterface
        fun onApprovalDetected(pending: Boolean, snippet: String) {
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            ApprovalStore.setPending(this@MuseActivity, slotId, pending)
            // Widget fokus (v0.13) menampilkan status persetujuan.
            EkaWidget.notifyWidgetsChanged(this@MuseActivity)
            val slotIndex =
                AccountRegistry.slots.indexOfFirst {
                    it.activity == this@MuseActivity::class.java
                }
            if (slotIndex < 0) return
            if (!pending) {
                NotificationHelper.cancelApproval(this@MuseActivity, slotIndex)
                return
            }
            if (isForeground) return
            // Akun yang dibisukan tidak memunculkan notifikasi.
            if (DashboardStore.getStats(this@MuseActivity, slotId).muted) return
            val name = AccountStore.load(this@MuseActivity)
                .firstOrNull { (id, _) ->
                    AccountRegistry.slotById(id)?.activity ==
                        this@MuseActivity::class.java
                }?.second ?: "Muse"
            NotificationHelper.notifyApproval(
                this@MuseActivity,
                name,
                slotIndex,
                snippet.trim(),
                this@MuseActivity::class.java,
            )
        }

        /** Hasil "Ambil email" (v0.7, dari EMAIL_JS di halaman
         * pusat akun Meta): email pertama yang masuk akal dari
         * teks halaman, atau string kosong kalau tidak ketemu
         * (halaman login / belum tertaut). Disimpan ke
         * AccountEmailStore, user diberi tahu lewat toast, lalu
         * activity selesai kembali ke dashboard. Sekali saja —
         * panggilan berikutnya diabaikan. */
        @JavascriptInterface
        fun onEmailDetected(email: String) {
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            runOnUiThread {
                if (fetchEmailHandled) return@runOnUiThread
                fetchEmailHandled = true
                val clean = email.trim()
                if (clean.isNotEmpty()) {
                    AccountEmailStore.set(this@MuseActivity, slotId, clean)
                    Toast.makeText(
                        this@MuseActivity,
                        "Email tersimpan: $clean",
                        Toast.LENGTH_LONG,
                    ).show()
                } else {
                    Toast.makeText(
                        this@MuseActivity,
                        "Email tidak terbaca di halaman ini",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                finish()
            }
        }

        /** Nama yang dipakai AVATAR_JS untuk mengenali avatar
         * Muse akun ini: nama manual dashboard + nama terdeteksi
         * dari sesi + "Muse" sebagai fallback. */
        @JavascriptInterface
        fun getAvatarNamesJson(): String {
            val slotId = mySlotId()
            val names = linkedSetOf<String>()
            AccountStore.load(this@MuseActivity)
                .firstOrNull { (id, _) -> id == slotId }
                ?.second
                ?.takeIf { it.isNotBlank() }
                ?.let { names.add(it) }
            if (slotId != null) {
                DashboardStore.getAccountInfo(this@MuseActivity, slotId)
                    .detectedName
                    .takeIf { it.isNotBlank() }
                    ?.let { names.add(it) }
            }
            names.add("Muse")
            return org.json.JSONArray(names.toList()).toString()
        }

        /** Avatar Muse berhasil dibaca halaman sebagai base64
         * (v0.18). Disimpan sebagai foto akun ini kecuali user
         * mengunci foto manual setelah v0.18. */
        @JavascriptInterface
        fun onAvatarDetected(base64: String, sourceKey: String) {
            onAvatarMediaDetected(base64, sourceKey, "", false)
        }

        /** Avatar Muse (diam atau bergerak) dibaca halaman
         * sebagai base64 + tipe MIME (v0.19). */
        @JavascriptInterface
        fun onAvatarMediaDetected(
            base64: String,
            sourceKey: String,
            mimeType: String,
            isDefault: Boolean,
        ) {
            if (base64.length > 14_000_000) return
            try {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                saveAutoAvatar(bytes, sourceKey, mimeType, isDefault)
            } catch (_: Exception) {
                // Best-effort: foto lama tetap dipakai.
            }
        }

        /** Halaman menemukan URL avatar tapi tidak bisa membaca
         * isinya (CORS). Native mengunduhnya hanya dari host
         * Muse/Meta/CDN gambar yang dikenal, memakai cookie
         * sesi akun ini bila ada. */
        @JavascriptInterface
        fun onAvatarUrl(url: String) {
            onAvatarUrlChecked(url, false)
        }

        @JavascriptInterface
        fun onAvatarUrlChecked(url: String, isDefault: Boolean) {
            val slotId = mySlotId() ?: return
            if (AccountPhotoStore.isManualLocked(this@MuseActivity, slotId)) return
            val photoFile = File(
                File(filesDir, "account_photos"),
                "$slotId.jpg",
            )
            if (photoFile.isFile &&
                AccountPhotoStore.autoSourceKey(this@MuseActivity, slotId) == url
            ) {
                return
            }
            Thread {
                val bytes = downloadAvatarBytes(url) ?: return@Thread
                saveAutoAvatar(bytes, url, "", isDefault)
            }.start()
        }

        /** Saklar "Setujui otomatis yang aman" (v0.7) untuk
         * TOKEN_JS: dibaca segar dari AppSettings tiap panggilan
         * (SharedPreferences antar-proses bisa basi bila di-cache,
         * jadi jangan simpan hasilnya). */
        @JavascriptInterface
        fun isAutoApproveEnabled(): Boolean =
            AppSettings.isAutoApproveEnabled(this@MuseActivity)

        /** Laporan TOKEN_JS bahwa satu permintaan persetujuan
         * barusan disetujui OTOMATIS (v0.7): catat kejadian
         * terakhirnya di ApprovalStore (tampil di Detail akun)
         * dan kirim notif "Disetujui otomatis" — NotificationHelper
         * sendiri yang menahan bila saklar notifikasi internal
         * sedang mati. */
        @JavascriptInterface
        fun onAutoApproved(snippet: String) {
            val slotId =
                AccountRegistry.slots.firstOrNull {
                    it.activity == this@MuseActivity::class.java
                }?.id ?: return
            ApprovalStore.setLastAutoApproved(
                this@MuseActivity,
                slotId,
                snippet.trim(),
            )
            val slotIndex =
                AccountRegistry.slots.indexOfFirst {
                    it.activity == this@MuseActivity::class.java
                }
            if (slotIndex < 0) return
            val name = AccountStore.load(this@MuseActivity)
                .firstOrNull { (id, _) ->
                    AccountRegistry.slotById(id)?.activity ==
                        this@MuseActivity::class.java
                }?.second ?: "Muse"
            // Panel sudah terverifikasi hilang (v0.11): notif
            // "Menunggu persetujuan" untuk akun ini tidak berlaku
            // lagi — batalkan supaya tidak tertinggal menyesatkan.
            NotificationHelper.cancelApproval(this@MuseActivity, slotIndex)
            NotificationHelper.notifyAutoApproved(
                this@MuseActivity,
                name,
                slotIndex,
                snippet.trim(),
                this@MuseActivity::class.java,
            )
        }

        /** Hasil pencarian tombol panggilan (v0.4, dari
         * __museStartCall): ketemu = tombol sudah ditekan (atau
         * panggilan memang sedang berjalan) dan tidak ada yang
         * perlu ditampilkan; tidak ketemu setelah ±10 detik =
         * beri tahu user lewat toast. */
        @JavascriptInterface
        fun onCallButtonResult(found: Boolean) {
            if (found) return
            runOnUiThread {
                Toast.makeText(
                    this@MuseActivity,
                    "Tombol telepon tidak ditemukan di akun ini",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    /** Ekstensi avatar bergerak dari magic bytes/MIME, atau
     * null bila ini gambar diam (v0.19). WebP hanya dianggap
     * bergerak bila ada chunk ANIM. */
    private fun detectAnimatedExt(bytes: ByteArray, mimeType: String): String? {
        val mime = mimeType.lowercase()
        fun ascii(start: Int, len: Int): String =
            if (bytes.size >= start + len) {
                String(bytes, start, len, Charsets.US_ASCII)
            } else {
                ""
            }
        return when {
            ascii(0, 6).startsWith("GIF8") -> "gif"
            ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP" &&
                String(bytes, Charsets.ISO_8859_1).contains("ANIM") -> "webp"
            ascii(4, 4) == "ftyp" || mime.startsWith("video/mp4") -> "mp4"
            bytes.size > 4 &&
                bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte() -> "webm"
            mime == "image/gif" -> "gif"
            mime == "video/webm" -> "webm"
            else -> null
        }
    }

    /** Poster diam dari frame pertama avatar bergerak, untuk
     * widget/pill yang tidak bisa memutar animasi. */
    private fun animatedPosterBitmap(
        bytes: ByteArray,
        ext: String,
        dir: File,
        slotId: String,
    ): Bitmap? {
        return try {
            if (ext == "gif" || ext == "webp") {
                ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(ByteBuffer.wrap(bytes)),
                )
            } else {
                dir.mkdirs()
                val tmp = File(dir, "$slotId.anim.$ext.tmp")
                tmp.writeBytes(bytes)
                try {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(tmp.absolutePath)
                        val duration = retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_DURATION,
                        )?.toLongOrNull() ?: 0L
                        if (duration > 30_000L) return null
                        retriever.getFrameAtTime(
                            0,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        )
                    } finally {
                        retriever.release()
                    }
                } finally {
                    tmp.delete()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Tulis bitmap sebagai poster JPEG maks 512px. */
    private fun writePosterJpeg(bitmap: Bitmap, photoFile: File): Boolean {
        val scale = minOf(
            1f,
            512f / maxOf(bitmap.width, bitmap.height).toFloat(),
        )
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        if (!scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)) return false
        photoFile.parentFile?.mkdirs()
        val tmp = File(photoFile.parentFile, photoFile.name + ".tmp")
        tmp.writeBytes(out.toByteArray())
        if (!tmp.renameTo(photoFile)) {
            photoFile.writeBytes(out.toByteArray())
            tmp.delete()
        }
        return true
    }

    /** Simpan avatar Muse hasil sinkronisasi otomatis sebagai
     * foto akun ini (v0.18, bergerak v0.19). Gambar divalidasi,
     * diperkecil maks 512px, ditulis atomik, dan hanya diganti
     * bila isinya benar-benar berubah. Avatar bergerak disimpan
     * apa adanya untuk dashboard plus poster diam untuk
     * widget/pill. Foto manual yang dikunci user tidak ditimpa.
     * true bila file foto berubah. */
    private fun saveAutoAvatar(
        bytes: ByteArray,
        sourceKey: String,
        mimeType: String = "",
        isDefault: Boolean = false,
    ): Boolean {
        val slotId = mySlotId() ?: return false
        if (bytes.isEmpty() || bytes.size > 10_000_000) return false
        if (AccountPhotoStore.isManualLocked(this, slotId)) return false
        val dir = AccountPhotoFiles.dir(this)
        val photoFile = AccountPhotoFiles.staticFile(this, slotId)
        // Last-good (saran NOVA, v0.19): sinkronisasi yang hanya
        // menemukan gambar Muse default tidak boleh menimpa foto
        // custom/bergerak yang sudah tersimpan.
        if (isDefault &&
            (photoFile.isFile ||
                AccountPhotoFiles.animatedFile(this, slotId) != null)
        ) {
            return false
        }
        if (sourceKey.isNotBlank() && photoFile.isFile &&
            AccountPhotoStore.autoSourceKey(this, slotId) == sourceKey
        ) {
            return false
        }
        return try {
            val animExt = detectAnimatedExt(bytes, mimeType)
            if (animExt != null) {
                val hash = MessageDigest.getInstance("SHA-256")
                    .digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                val existingAnim = AccountPhotoFiles.animatedFile(this, slotId)
                if (existingAnim != null &&
                    AccountPhotoStore.autoHash(this, slotId) == hash
                ) {
                    AccountPhotoStore.markAuto(this, slotId, sourceKey, hash)
                    return false
                }
                val poster = animatedPosterBitmap(bytes, animExt, dir, slotId)
                    ?: return false
                if (poster.width < 32 || poster.height < 32 ||
                    poster.width > 4096 || poster.height > 4096
                ) {
                    return false
                }
                dir.mkdirs()
                val animFile = AccountPhotoFiles.animatedFileFor(
                    this,
                    slotId,
                    animExt,
                )
                val tmpAnim = File(dir, "$slotId.anim.$animExt.tmp")
                tmpAnim.writeBytes(bytes)
                if (!tmpAnim.renameTo(animFile)) {
                    animFile.writeBytes(bytes)
                    tmpAnim.delete()
                }
                AccountPhotoFiles.deleteAnimated(
                    this,
                    slotId,
                    exceptExt = animExt,
                )
                if (!writePosterJpeg(poster, photoFile)) return false
                AccountPhotoStore.markAuto(this, slotId, sourceKey, hash)
                EkaWidget.notifyWidgetsChanged(this)
                runOnUiThread {
                    refreshSwitchPill()
                    refreshBottomTabBar()
                }
                return true
            }
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth < 32 || bounds.outHeight < 32 ||
                bounds.outWidth > 4096 || bounds.outHeight > 4096
            ) {
                return false
            }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return false
            val scale = minOf(
                1f,
                512f / maxOf(decoded.width, decoded.height).toFloat(),
            )
            val bitmap = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                return false
            }
            val jpeg = out.toByteArray()
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(jpeg)
                .joinToString("") { "%02x".format(it) }
            if (photoFile.isFile &&
                AccountPhotoStore.autoHash(this, slotId) == hash
            ) {
                AccountPhotoStore.markAuto(this, slotId, sourceKey, hash)
                return false
            }
            dir.mkdirs()
            val tmp = File(dir, "$slotId.jpg.tmp")
            tmp.writeBytes(jpeg)
            if (!tmp.renameTo(photoFile)) {
                photoFile.writeBytes(jpeg)
                tmp.delete()
            }
            AccountPhotoFiles.deleteAnimated(this, slotId)
            AccountPhotoStore.markAuto(this, slotId, sourceKey, hash)
            EkaWidget.notifyWidgetsChanged(this)
            runOnUiThread {
                refreshSwitchPill()
                refreshBottomTabBar()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Unduh avatar dari URL yang ditemukan halaman. Hanya
     * HTTPS dari host Muse/Meta/CDN gambar dikenal; ukuran dan
     * tipe dibatasi, lalu isinya tetap divalidasi sebagai gambar
     * oleh saveAutoAvatar(). */
    private fun downloadAvatarBytes(urlText: String): ByteArray? {
        return try {
            val url = URL(urlText)
            val host = url.host.lowercase()
            val allowed = listOf(
                "muse.ai",
                "meta.com",
                "facebook.com",
                "fbcdn.net",
                "cloudfront.net",
                "googleusercontent.com",
            ).any { host == it || host.endsWith(".$it") }
            if (url.protocol != "https" || !allowed) return null
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept", "image/*,video/*")
            if (webUserAgent.isNotBlank()) {
                conn.setRequestProperty("User-Agent", webUserAgent)
            }
            try {
                val cookie = CookieManager.getInstance().getCookie(urlText)
                if (!cookie.isNullOrBlank()) {
                    conn.setRequestProperty("Cookie", cookie)
                }
            } catch (_: Exception) {
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val type = conn.contentType.orEmpty().lowercase()
            if (type.isNotEmpty() && !type.startsWith("image/") &&
                !type.startsWith("video/") &&
                type != "application/octet-stream"
            ) {
                return null
            }
            if (conn.contentLength > 10_000_000) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > 10_000_000) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Simpan byte ke folder Downloads publik. Android 10+ pakai
     * MediaStore (tanpa izin); Android 9 tulis langsung ke file
     * (butuh izin tulis — kalau belum ada, tulisnya gagal). */
    private fun saveBytesToDownloads(bytes: ByteArray, filename: String, mimeType: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, filename)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    values,
                ) ?: return false
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                true
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS,
                )
                if (!dir.exists()) dir.mkdirs()
                File(dir, filename).outputStream().use { it.write(bytes) }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun sanitizeFilename(filename: String, mimeType: String): String {
        var name = filename.substringAfterLast('/').substringAfterLast('\\').trim()
        if (name.isEmpty()) name = "download"
        if (!name.contains('.')) {
            val ext = when (mimeType) {
                "application/vnd.android.package-archive" -> ".apk"
                "image/png" -> ".png"
                "image/jpeg" -> ".jpg"
                "application/pdf" -> ".pdf"
                "video/mp4" -> ".mp4"
                "audio/mpeg" -> ".mp3"
                "text/plain" -> ".txt"
                "application/zip" -> ".zip"
                else -> ""
            }
            name += ext
        }
        return name
    }

    /**
     * Menu ganti akun (v0.9): panel kustom (bukan PopupMenu
     * bawaan, yang cuma bisa teks) — tiap akun tampil dengan
     * FOTO + nama + jabatan, sama seperti pill-nya. Akun yang
     * sedang dibuka diberi tanda ✓. Di bawah daftar ada
     * "Menu utama" dan "＋ Tambah akun".
     */
    private fun showSwitchMenu() {
        val accounts = AccountStore.load(this)
        val currentSlotId =
            AccountRegistry.slots.firstOrNull { it.activity == this::class.java }?.id

        val popup = android.widget.PopupWindow(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(0x1B, 0x26, 0x24))
                cornerRadius = dp(14).toFloat()
            }
        }

        fun addRow(
            slotId: String?,
            name: String,
            role: String,
            current: Boolean,
            onClick: () -> Unit,
        ) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(5), dp(8), dp(5))
                isClickable = true
                setOnClickListener { onClick() }
            }
            if (slotId != null) {
                row.addView(ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                        marginEnd = dp(8)
                    }
                    setImageBitmap(pillAvatarBitmap(slotId, name))
                })
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            texts.addView(TextView(this).apply {
                text = if (current) "✓ $name" else name
                textSize = 13f
                if (current) setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                maxLines = 1
            })
            if (role.isNotEmpty()) {
                texts.addView(TextView(this).apply {
                    text = role
                    textSize = 10f
                    setTextColor(Color.rgb(200, 215, 205))
                    maxLines = 1
                })
            }
            row.addView(texts)
            panel.addView(row)
        }

        accounts.forEach { (slotId, name) ->
            addRow(
                slotId,
                name,
                AccountRoleStore.get(this, slotId),
                slotId == currentSlotId,
            ) {
                popup.dismiss()
                val slot = AccountRegistry.slotById(slotId)
                if (slot != null) {
                    startActivity(
                        Intent(this, slot.activity).apply {
                            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        },
                    )
                }
            }
        }
        val goMain = {
            popup.dismiss()
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }
        addRow(null, "Menu utama", "", false) { goMain() }
        // "Tambah akun" adanya di menu utama — tombolnya di sana.
        addRow(null, "＋ Tambah akun", "", false) { goMain() }

        popup.contentView = android.widget.ScrollView(this).apply { addView(panel) }
        // Ukuran ramping (v0.10): panel v0.9 dinilai Pak Bos
        // terlalu besar — lebar dipangkas dan tinggi dibatasi
        // separuh layar, sisanya bisa digeser.
        popup.width = dp(228)
        popup.height = if (accounts.size > 6) {
            (resources.displayMetrics.heightPixels * 0.5).toInt()
        } else {
            android.view.WindowManager.LayoutParams.WRAP_CONTENT
        }
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.elevation = dp(8).toFloat()
        popup.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(Color.TRANSPARENT),
        )
        popup.showAsDropDown(switchButton, 0, dp(6))
    }

    companion object {
        private const val MENU_MAIN = 1001
        private const val MENU_ADD = 1002
        private const val REQUEST_WRITE_STORAGE = 2001
        private const val FILE_CHOOSER_REQUEST = 2002
        /** Kode request gabungan izin media WebView (v0.4;
         * menggantikan REQUEST_RECORD_AUDIO v0.3): RECORD_AUDIO
         * dan/atau CAMERA dalam satu dialog. */
        private const val REQUEST_WEB_MEDIA = 2004
        /** Key savedInstanceState penanda telepon (v0.4). */
        private const val STATE_CALL_HANDLED = "state_call_handled"
        /** Intent extra dari dashboard: minta sesi akun ini membuka
         * panel Usage ("Cek token") — v0.24: via guided-click
         * Settings → General/Umum, bukan navigasi URL. */
        const val EXTRA_USAGE = "extra_usage"
        /** Intent extra dari dashboard: minta sesi akun ini menekan
         * tombol panggilan Muse begitu halaman termuat (v0.4,
         * tombol "Telepon" di kartu akun). */
        const val EXTRA_CALL = "extra_call"
        /** Intent extra dari dashboard: minta sesi akun ini
         * membuka pusat akun Meta untuk membaca email asli akun
         * ("Ambil email" di Detail kartu, v0.7). */
        const val EXTRA_FETCH_EMAIL = "extra_fetch_email"
        /** Intent extra dari dashboard: ambil ulang foto Muse
         * akun ini sekarang (v0.18). */
        const val EXTRA_SYNC_AVATAR = "extra_sync_avatar"
        /** JALUR LAMA (v0.23, SUDAH TIDAK DIPAKAI): layar Usage
         * diduga ada di URL "https://muse.ai/settings/usage".
         * Koreksi user 3 Des: meter token sebenarnya ada di dalam
         * dialog Settings > General/Umum (panel Usage di dalam
         * SPA), bukan URL tersendiri — jadi memuat URL ini
         * kemungkinan besar salah alamat. Konstanta dipertahankan
         * hanya sebagai referensi/fallback dokumentasi; alur utama
         * v0.24 adalah guided-click di TOKEN_JS. */
        const val USAGE_URL = "https://muse.ai/settings/usage"

        /**
         * Pembaca meter token (v0.27, ditulis ulang dari v0.26).
         *
         * KOREKSI USER 3 Des: meter token BUKAN di URL tersendiri —
         * dia ada di dalam dialog Settings > General/Umum (panel
         * Usage di dalam SPA muse.ai). v0.23 salah alamat karena
         * membuka "https://muse.ai/settings/usage" langsung.
         *
         * Muse TIDAK punya API publik untuk sisa token — satu-satunya
         * sumber adalah panel Usage di dalam sesi login akun itu.
         *
         * v0.27 (user 3 Des: "masih belum bisa cek token", rujuk
         * proyek referensi MusangAPI — TEKNIKNYA dipelajari, kode
         * ditulis ulang sendiri, bukan salinan): tiga perbaikan
         * utama. (1) Pintu masuk Settings kini tombol "more" di
         * dock bawah (data-testid hatch-dock-more) DULUAN, lalu
         * tombol yang aria-label-nya persis Settings/設定/设置,
         * baru cara lama (teks/ikon gerigi/hamburger/profil) —
         * v0.24–v0.26 tidak pernah menargetkan dock-more, itu
         * kemungkinan besar penyebab gagal di HP user. (2) Item
         * Settings di dalam menu dicocokkan per anak span/div,
         * karena teksnya membawa akhiran shortcut (mis.
         * "設定Ctrl+,"). (3) Pembacaan Usage diambil dari
         * DIALOG-nya saja ([role=dialog]/[aria-modal=true] yang
         * terlihat), dibatasi baris "Usage" sampai "Language":
         * persen mingguan dari baris sebelum "Additional tokens",
         * persen + "(... left)" token tambahan dari baris
         * sesudahnya. Klik dua cara (el.click() dulu, fallback
         * event mouse sintetis di titik tengah — WebView tidak
         * punya CDP). Tiap langkah ditunggu polling interval
         * pendek + timeout sendiri (8/6/5/10 detik, total
         * ~29 detik, masih di dalam watchdog 30 detik); kalau
         * gagal total, menu/dialog sisa ditutup dengan Escape.
         * Tetap dipertahankan: toast "Membuka Settings…",
         * watchdog 30 detik + pesan buka manual (Kotlin), scan
         * berkala + MutationObserver (throttle 2 detik), dedupe
         * bridge, dukungan "Terpakai 74%", dan "belum terbaca"
         * tanpa angka tebakan.
         *
         * v0.28 (user 3 Des: terapkan cara baca token ala Server
         * Action dari proyek referensi muse-multi — tekniknya
         * dipelajari, kode ditulis ulang sendiri, bukan salinan):
         * JALUR UTAMA BARU — Server Action `fetchSubscriptionAction`
         * (POST '/' + header Next-Action, actionId dicari runtime
         * dari bundle /_next/static/, fallback ID hardcode yang bisa
         * basi saat muse.ai redeploy), respons RSC diparse cari objek
         * "subscription" → persen weekly, reset, plan, token tambahan.
         * TIDAK membuka menu Settings sama sekali. Timeout 10 detik;
         * kalau gagal/tidak ada data → alur DOM v0.27 di bawah tetap
         * jalan sebagai fallback (watchdog Kotlin jadi 45 detik total).
         * Auto-sync senyap sekali per halaman (~1,5 detik setelah
         * load) supaya bar token terisi tanpa menekan tombol.
         * Plus deteksi akun (v0.28, teknik referensi yang sama):
         * nama akun dari judul tab "Chat — <nama>" (fallback elemen
         * identity di panel status) + status sesi dari intersepsi
         * fetch /api/session (vm_state/vm_name, 401 = kedaluwarsa) —
         * keduanya dikirim lewat bridge "MuseAccountBridge" dan
         * tampil di kartu dashboard sebagai subtitle + pill.
         * Intersepsi fetch minimal & pass-through: request apa pun
         * tidak diubah/diblokir, hanya respons /api/session yang
         * di-clone dan dibaca.
         */
        private const val TOKEN_JS = """
            (function() {
              if (window.__museTokenReader) return;
              window.__museTokenReader = true;
              var lastSentKey = '';
              var checkRequested = false;
              var phase = 0;
              var phaseStart = 0;
              var phaseDeadline = 0;
              var phaseClicked = false;
              var phaseRetried = false;
              var phaseEl = null;
              var burgerTried = false;
              var profileTried = false;
              var ENTRY_MS = 8000;
              var MENU_MS = 6000;
              var GENERAL_MS = 5000;
              var DIALOG_MS = 10000;
              // Jalur Server Action (v0.28): timeout 10 detik per
              // percobaan; ID cadangan di bawah bisa basi saat
              // muse.ai redeploy — resolusi runtime yang utama.
              var SA_TIMEOUT_MS = 10000;
              var FALLBACK_SUB_ACTION_ID = '406cd44441421b58cea8309747129141947de9f499';
              var lastSessionKey = '';
              var lastIdentity = '';
              function now() { return Date.now(); }
              function clean(s, max) {
                return String(s || '').replace(/\s+/g, ' ').trim().slice(0, max || 120);
              }
              // Intersepsi fetch MINIMAL (v0.28, untuk status sesi):
              // pass-through penuh — request tidak diubah/diblokir
              // sama sekali; hanya respons yang URL-nya mengandung
              // /api/session yang di-clone lalu dibaca JSON-nya
              // (vm_state/vm_name, 401 = sesi kedaluwarsa). Fetch
              // aslinya disimpan di __museRawFetch supaya jalur
              // Server Action memakai yang asli, bukan yang terbungkus.
              function parseSessionResponse(status, data) {
                var vmState = '';
                var vmName = '';
                if (data && typeof data === 'object') {
                  var s = data.vm_state || data.status;
                  if (s !== undefined && s !== null) vmState = String(s);
                  if (data.vm_name !== undefined && data.vm_name !== null) vmName = String(data.vm_name);
                }
                return { vmState: vmState, vmName: vmName, expired: status === 401 };
              }
              window.__museParseSession = parseSessionResponse;
              function sendSessionStatus(vmState, vmName, expired) {
                var key = (vmState || '') + '|' + (vmName || '') + '|' + (expired ? '1' : '0');
                if (key === lastSessionKey) return;
                lastSessionKey = key;
                try {
                  if (window.MuseAccountBridge && window.MuseAccountBridge.onSessionStatus) {
                    window.MuseAccountBridge.onSessionStatus(vmState || '', vmName || '', !!expired);
                  }
                } catch (e) {}
              }
              try {
                if (!window.__museFetchWrapped) {
                  window.__museFetchWrapped = true;
                  window.__museRawFetch = window.fetch.bind(window);
                  window.fetch = function() {
                    var args = arguments;
                    var url = '';
                    try { url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || ''; } catch (e) {}
                    var p;
                    try { p = window.__museRawFetch.apply(window, args); }
                    catch (e) { return Promise.reject(e); }
                    try {
                      if (url && url.indexOf('/api/session') !== -1) {
                        p.then(function(res) {
                          try {
                            res.clone().json().then(function(d) {
                              var parsed = parseSessionResponse(res.status, d);
                              sendSessionStatus(parsed.vmState, parsed.vmName, parsed.expired);
                            }).catch(function() {
                              if (res.status === 401) sendSessionStatus('', '', true);
                            });
                          } catch (e) {}
                        }).catch(function() {});
                      }
                    } catch (e) {}
                    return p;
                  };
                }
              } catch (e) {}
              function visible(el) {
                try {
                  if (!el.getClientRects || el.getClientRects().length === 0) return false;
                  var cs = getComputedStyle(el);
                  if (cs && cs.visibility === 'hidden') return false;
                  return true;
                } catch (e) { return false; }
              }
              function attr(el, name) {
                try { return el.getAttribute(name) || ''; } catch (e) { return ''; }
              }
              function signals(el) {
                try {
                  var parts = [
                    el.innerText || '',
                    attr(el, 'aria-label'),
                    attr(el, 'title'),
                    attr(el, 'data-testid'),
                    el.id || '',
                    (typeof el.className === 'string' ? el.className : '')
                  ];
                  return parts.join(' ').toLowerCase();
                } catch (e) { return ''; }
              }
              // Satu klik, dua cara: el.click() dulu; kalau itu lempar error,
              // kirim event mouse sintetis (mousedown + mouseup + click) di
              // titik tengah elemen. WebView Android tidak punya CDP, jadi
              // tidak ada klik koordinat asli — ini padanannya.
              function press(el, syntheticOnly) {
                if (!syntheticOnly) {
                  try { el.click(); return true; } catch (e) {}
                }
                try {
                  var r = el.getBoundingClientRect();
                  var x = r.left + r.width / 2;
                  var y = r.top + r.height / 2;
                  var opts = { bubbles: true, cancelable: true, view: window, button: 0, clientX: x, clientY: y };
                  el.dispatchEvent(new MouseEvent('mousedown', opts));
                  el.dispatchEvent(new MouseEvent('mouseup', opts));
                  el.dispatchEvent(new MouseEvent('click', opts));
                  return true;
                } catch (e) { return false; }
              }
              // Pintu masuk Settings, urutan prioritas (v0.27):
              // 1) tombol "more" di dock bawah (data-testid hatch-dock-more) —
              //    ini yang selama ini tidak pernah dicoba dan kemungkinan
              //    besar penyebab gagal di HP user;
              // 2) tombol yang aria-label-nya persis Settings / 設定 / 设置;
              // 3) tombol berteks settings/pengaturan atau ikon gerigi (cara lama).
              function findDockMore() {
                try {
                  var els = document.querySelectorAll('[data-testid="hatch-dock-more"]');
                  for (var i = 0; i < els.length; i++) {
                    if (visible(els[i])) return els[i];
                  }
                } catch (e) {}
                return null;
              }
              function findAriaSettings() {
                try {
                  var els = document.querySelectorAll('button, [role="button"]');
                  var labels = ['settings', '設定', '设置'];
                  for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    if (!visible(el)) continue;
                    var lab = attr(el, 'aria-label').trim().toLowerCase();
                    if (labels.indexOf(lab) !== -1) return el;
                  }
                } catch (e) {}
                return null;
              }
              function findTextSettings() {
                try {
                  var els = document.querySelectorAll('button, [role="button"], a, [role="menuitem"], [role="tab"]');
                  var tiers = [
                    /(^|[\s"'])(settings|pengaturan)([\s"']|$)/,
                    /(settings|pengaturan)/,
                    /(setting|gear)/
                  ];
                  for (var m = 0; m < tiers.length; m++) {
                    for (var i = 0; i < els.length; i++) {
                      var el = els[i];
                      if (!visible(el)) continue;
                      if (tiers[m].test(signals(el))) return el;
                    }
                  }
                } catch (e) {}
                return null;
              }
              function findEntryButton() {
                return findDockMore() || findAriaSettings() || findTextSettings();
              }
              // Tombol menu hamburger (v0.26) — bukti screenshot user 3 Des:
              // halaman chat punya hamburger di pojok kiri atas dan di
              // bottom-nav; Settings kemungkinan ada di balik salah satu
              // drawer/menu itu. Tombol yang sudah diklik sekali ditandai dan
              // dilewati supaya tidak diklik berulang (toggle tutup).
              function findBurger() {
                try {
                  var els = document.querySelectorAll('button, [role="button"], a, [role="menuitem"]');
                  var matchers = [
                    /(^|[\s"'])(menu|navigation|nav|sidebar|drawer|hamburger)([\s"']|$)/,
                    /(menu|navigation|sidebar|drawer|hamburger)/
                  ];
                  for (var m = 0; m < matchers.length; m++) {
                    for (var i = 0; i < els.length; i++) {
                      var el = els[i];
                      try { if (el.dataset && el.dataset.__museMenuTried) continue; } catch (e) {}
                      if (!visible(el)) continue;
                      if (!matchers[m].test(signals(el))) continue;
                      return el;
                    }
                  }
                } catch (e) {}
                return null;
              }
              // Tombol menu profil/avatar — jalur darurat kalau tombol
              // Settings tidak ketemu langsung.
              function findProfile() {
                try {
                  var els = document.querySelectorAll('button, [role="button"], a, [role="menuitem"]');
                  var tiers = [
                    /(^|[\s"'])(profile|account|akun)([\s"']|$)/,
                    /(profile|account|akun)/
                  ];
                  for (var m = 0; m < tiers.length; m++) {
                    for (var i = 0; i < els.length; i++) {
                      if (!visible(els[i])) continue;
                      if (tiers[m].test(signals(els[i]))) return els[i];
                    }
                  }
                } catch (e) {}
                return null;
              }
              // Item "Settings" di dalam menu: teksnya bisa membawa akhiran
              // shortcut (mis. "設定Ctrl+,") — jadi yang diperiksa teks elemen
              // DAN teks tiap anak span/div-nya satu per satu, bukan hanya
              // innerText utuh yang persis. Cari juga di dalam [role=menu].
              var SETTINGS_LABELS = ['settings', '設定', '设置'];
              function menuItemMatches(el) {
                var own = '';
                try { own = (el.textContent || '').trim().toLowerCase(); } catch (e) {}
                if (SETTINGS_LABELS.indexOf(own) !== -1) return true;
                try {
                  var kids = el.querySelectorAll('span, div');
                  for (var i = 0; i < kids.length; i++) {
                    var t = (kids[i].textContent || '').trim().toLowerCase();
                    if (SETTINGS_LABELS.indexOf(t) !== -1) return true;
                  }
                } catch (e) {}
                return false;
              }
              function findMenuSettings() {
                try {
                  var items = document.querySelectorAll('[role="menuitem"]');
                  for (var i = 0; i < items.length; i++) {
                    if (visible(items[i]) && menuItemMatches(items[i])) return items[i];
                  }
                  var inner = document.querySelectorAll('[role="menu"] button, [role="menu"] span, [role="menu"] div');
                  for (var j = 0; j < inner.length; j++) {
                    if (visible(inner[j]) && menuItemMatches(inner[j])) return inner[j];
                  }
                } catch (e) {}
                return null;
              }
              function findGeneralTab() {
                try {
                  var els = document.querySelectorAll('button, [role="button"], a, [role="tab"], [role="menuitem"]');
                  var tiers = [
                    /(^|[\s"'])(general|umum)([\s"']|$)/,
                    /(general|umum)/
                  ];
                  for (var m = 0; m < tiers.length; m++) {
                    for (var i = 0; i < els.length; i++) {
                      if (!visible(els[i])) continue;
                      if (tiers[m].test(signals(els[i]))) return els[i];
                    }
                  }
                } catch (e) {}
                return null;
              }
              // Dialog Settings yang sedang terlihat — SATU-SATUNYA sumber
              // bacaan Usage (v0.27). Dulu scan membaca seluruh body, jadi
              // teks chat biasa bisa ikut terbaca; sekarang hanya isi dialog.
              function findDialog() {
                try {
                  var ds = document.querySelectorAll('[role="dialog"], [aria-modal="true"]');
                  for (var i = 0; i < ds.length; i++) {
                    if (visible(ds[i])) return ds[i];
                  }
                } catch (e) {}
                return null;
              }
              function dialogText() {
                var d = findDialog();
                if (!d) return '';
                try { return d.innerText || d.textContent || ''; } catch (e) { return ''; }
              }
              function toPct(s) {
                var v = parseFloat(s);
                if (isNaN(v) || v < 0 || v > 100) return null;
                return v;
              }
              function usedPctOf(line) {
                var m = line.match(/(\d{1,3}(?:\.\d+)?)\s*%\s*(used|terpakai|digunakan)\b/i);
                if (m) return toPct(m[1]);
                m = line.match(/(used|terpakai|digunakan)[^\d]{0,20}(\d{1,3}(?:\.\d+)?)\s*%/i);
                if (m) return toPct(m[2]);
                return null;
              }
              function remPctOf(line) {
                var m = line.match(/(\d{1,3}(?:\.\d+)?)\s*%\s*(sisa|remaining|tersisa|left|remains)\b/i);
                if (m) return toPct(m[1]);
                m = line.match(/(sisa|remaining|tersisa|left|remains)[^\d]{0,20}(\d{1,3}(?:\.\d+)?)\s*%/i);
                if (m) return toPct(m[2]);
                return null;
              }
              // Parse teks dialog Usage, dibatasi dari baris "Usage" sampai
              // baris "Language" supaya teks akun/profil di luar bagian itu
              // tidak ikut terbaca. Persen mingguan diambil dari baris SEBELUM
              // "Additional tokens"; persen + "(... left)" token tambahan dari
              // baris SESUDAHNYA. Dukung urutan Indonesia ("Terpakai 74%").
              function parseDialogText(text) {
                var raw = String(text || '');
                if (!/usage|pemakaian|penggunaan/i.test(raw)) return null;
                var lines = [];
                var parts = raw.split('\n');
                for (var i = 0; i < parts.length; i++) {
                  var ln = parts[i].replace(/\s+/g, ' ').trim();
                  if (ln) lines.push(ln);
                }
                var start = 0;
                for (var s = 0; s < lines.length; s++) {
                  var l = lines[s].toLowerCase();
                  if (l === 'usage' || l === 'pemakaian' || l === 'penggunaan') { start = s + 1; break; }
                }
                var end = lines.length;
                for (var e = start; e < lines.length; e++) {
                  var l2 = lines[e].toLowerCase();
                  if (l2 === 'language' || l2 === 'bahasa' || l2 === '语言' || l2 === '語言') { end = e; break; }
                }
                var seg = lines.slice(start, end);
                if (seg.length === 0) return null;
                var joined = seg.join('\n');
                if (!/token|remaining|sisa|left|used|terpakai|digunakan|kuota|unlimited/i.test(joined)) return null;
                var plan = '';
                for (var p = 0; p < seg.length; p++) {
                  var pm = seg[p].match(/^(free|power|maximum)\s+plan$/i);
                  if (pm) { plan = pm[1].charAt(0).toUpperCase() + pm[1].slice(1).toLowerCase(); break; }
                }
                var unlimited = /unlimited/i.test(joined);
                var resetText = '';
                var rm = joined.match(/weekly\s+limit\s+resets?\s*(?:on|in|at)?\s*([^\n]{1,60})/i) ||
                  joined.match(/batas\s+mingguan[^\n]*?(?:direset|reset)[^\n]*?(?:pada|tanggal)?\s*:?\s*([^\n]{1,60})/i) ||
                  joined.match(/resets?\s*(?:on|in|at)?\s*([^\n]{1,60})/i) ||
                  joined.match(/reset\s*(?:pada|tanggal)?\s*:?\s*([^\n]{1,60})/i);
                if (rm) {
                  var r = clean(rm[1] || rm[0], 60).replace(/^(on|in|at|pada|tanggal)\s+/i, '');
                  r = r.split(/\.|Additional|Token tambahan|Upgrade|Language|Bahasa|Appearance/i)[0].trim();
                  if (r) resetText = 'Reset ' + r;
                }
                var extraAt = seg.length;
                for (var a = 0; a < seg.length; a++) {
                  if (/^(additional|extra)\s+tokens/i.test(seg[a]) || /^token\s+tambahan/i.test(seg[a])) { extraAt = a; break; }
                }
                var usedPct = null;
                var remainingPct = null;
                for (var w = 0; w < extraAt; w++) {
                  var u = usedPctOf(seg[w]);
                  if (u !== null) { usedPct = u; break; }
                  var rr = remPctOf(seg[w]);
                  if (rr !== null) { remainingPct = rr; break; }
                }
                if (remainingPct === null && usedPct !== null) remainingPct = 100 - usedPct;
                if (usedPct === null && remainingPct !== null) usedPct = 100 - remainingPct;
                var extraUsed = null;
                var extraLeft = '';
                for (var x = extraAt; x < seg.length; x++) {
                  var eu = usedPctOf(seg[x]);
                  if (eu !== null) {
                    extraUsed = eu;
                    var lm = seg[x].match(/\(([^)]+)\)/);
                    if (lm) extraLeft = clean(lm[1], 60);
                    break;
                  }
                }
                if (!unlimited && remainingPct === null) return null;
                var additionalText = '';
                if (extraAt < seg.length) {
                  additionalText = clean(seg.slice(extraAt, extraAt + 3).join(' '), 140)
                    .split(/Never expires|Upgrade|Language|Bahasa|Appearance/i)[0].trim();
                  if (extraLeft && additionalText.indexOf(extraLeft) === -1) {
                    additionalText = (additionalText + ' (' + extraLeft + ')').trim();
                  }
                }
                return {
                  remainingPct: remainingPct,
                  usedPct: usedPct,
                  plan: plan,
                  resetText: resetText,
                  additionalText: additionalText,
                  extraUsedPct: extraUsed,
                  unlimited: !!unlimited
                };
              }
              window.__museTokenExtract = parseDialogText;
              // Satu jalur kirim hasil ke aplikasi (v0.28), dipakai
              // scan DOM di bawah DAN jalur Server Action — dedupe di
              // sini supaya angka yang sama tidak dikirim dua kali.
              // remainingPct null (hanya token tambahan yang terbaca)
              // dikirim sebagai -1: bridge menyimpan teks reset/extra
              // tapi mempertahankan persen lama (lihat TokenBridge).
              function emitParsed(data, isUsagePage) {
                if (!data) return false;
                var key = JSON.stringify([
                  data.remainingPct, data.usedPct, data.resetText,
                  data.additionalText, data.unlimited, data.plan
                ]);
                if (key === lastSentKey) return true;
                lastSentKey = key;
                var remaining = -1;
                if (data.remainingPct !== null && data.remainingPct !== undefined) remaining = Math.round(data.remainingPct);
                else if (data.unlimited) remaining = 100;
                var extra = data.additionalText || '';
                if (data.plan) extra = extra ? data.plan + ' plan \u2022 ' + extra : data.plan + ' plan';
                if (data.unlimited) extra = extra ? 'Tanpa batas \u2022 ' + extra : 'Tanpa batas';
                try {
                  window.MuseTokenBridge.onTokenFound(remaining, data.resetText || '', extra, !!isUsagePage);
                } catch (e) {}
                return true;
              }
              function scan() {
                try {
                  var txt = dialogText();
                  if (!txt) return false;
                  var data = parseDialogText(txt);
                  if (!data) return false;
                  return emitParsed(data, true);
                } catch (e) {
                  return false;
                }
              }
              // ---- Jalur utama v0.28: Server Action fetchSubscriptionAction ----
              // muse.ai dibangun di Next.js — panel Usage yang sama ternyata
              // juga disajikan lewat Server Action: POST ke '/' dengan header
              // Next-Action mengembalikan teks RSC yang memuat objek
              // "subscription" lengkap (persen, reset, plan, token tambahan).
              // TIDAK perlu membuka menu Settings sama sekali. Teknik
              // dipelajari dari proyek referensi muse-multi, ditulis ulang
              // dengan kode sendiri; kalau muse.ai mengganti framework/
              // endpoint, jalur ini mati dan fallback DOM v0.27 yang jalan.
              function parseSubscriptionObject(sub) {
                if (!sub || typeof sub !== 'object') return null;
                var usage = (sub.usage && typeof sub.usage === 'object') ? sub.usage : {};
                var weeklyPct = null;
                if (typeof usage.percentUsed === 'number' && isFinite(usage.percentUsed)) weeklyPct = Math.round(usage.percentUsed);
                if (weeklyPct === null && typeof sub.usageRowValueLabel === 'string') {
                  var wm = sub.usageRowValueLabel.match(/(\d{1,3}(?:\.\d+)?)\s*%/);
                  if (wm) weeklyPct = Math.round(parseFloat(wm[1]));
                }
                if (weeklyPct !== null && (weeklyPct < 0 || weeklyPct > 100)) weeklyPct = null;
                var resetText = '';
                if (typeof sub.statusSubtitle === 'string' && sub.statusSubtitle.trim()) {
                  var rs = sub.statusSubtitle.replace(/^weekly\s+limit\s+resets?(?:\s+on)?\s+/i, '').replace(/^resets?(?:\s+on)?\s+/i, '').trim();
                  if (rs) resetText = 'Reset ' + clean(rs, 60);
                } else if (typeof usage.resetsAt === 'number' && usage.resetsAt > 0) {
                  try {
                    var d = new Date(usage.resetsAt * 1000);
                    resetText = 'Reset ' + d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
                  } catch (e) {}
                }
                var plan = '';
                var planRaw = '';
                if (typeof sub.usageRowLabel === 'string' && sub.usageRowLabel.trim()) planRaw = sub.usageRowLabel.trim();
                else if (sub.tier && typeof sub.tier.name === 'string') planRaw = sub.tier.name.trim();
                if (planRaw) {
                  plan = planRaw.replace(/\s+plan$/i, '').trim();
                  if (plan) plan = plan.charAt(0).toUpperCase() + plan.slice(1);
                }
                var addPct = null;
                var addLeft = '';
                var additionalText = '';
                if (typeof sub.topupRowValueLabel === 'string' && sub.topupRowValueLabel.trim()) {
                  additionalText = clean(sub.topupRowValueLabel, 140);
                  var am = sub.topupRowValueLabel.match(/(\d{1,3}(?:\.\d+)?)\s*%\s*used(?:\s*\(([^)]+)\))?/i);
                  if (am) {
                    addPct = Math.round(parseFloat(am[1]));
                    if (am[2]) addLeft = clean(am[2], 60);
                  }
                }
                if (addPct === null && typeof sub.topupTotal === 'number' && sub.topupTotal > 0 && typeof sub.topupBalance === 'number') {
                  addPct = Math.max(0, Math.min(100, Math.round((1 - (sub.topupBalance / sub.topupTotal)) * 100)));
                }
                if (addLeft && additionalText.indexOf(addLeft) === -1) additionalText = (additionalText + ' (' + addLeft + ')').trim();
                var unlimited = false;
                if (usage.unlimited === true || sub.unlimited === true) unlimited = true;
                else {
                  var probe = ((typeof sub.usageRowLabel === 'string') ? sub.usageRowLabel : '') + ' ' +
                    ((typeof sub.statusSubtitle === 'string') ? sub.statusSubtitle : '') + ' ' +
                    ((typeof sub.topupRowLabel === 'string') ? sub.topupRowLabel : '');
                  if (/unlimited/i.test(probe)) unlimited = true;
                }
                if (weeklyPct === null && addPct === null && !unlimited) return null;
                return {
                  remainingPct: weeklyPct === null ? null : 100 - weeklyPct,
                  usedPct: weeklyPct,
                  plan: plan,
                  resetText: resetText,
                  additionalText: additionalText,
                  extraUsedPct: addPct,
                  unlimited: !!unlimited
                };
              }
              window.__museParseSubscription = parseSubscriptionObject;
              function findSubscriptionIn(node, depth) {
                if (!node || depth > 4 || typeof node !== 'object') return null;
                if (node.subscription && typeof node.subscription === 'object') return node.subscription;
                if (Array.isArray(node)) {
                  for (var i = 0; i < node.length; i++) {
                    var hit = findSubscriptionIn(node[i], depth + 1);
                    if (hit) return hit;
                  }
                  return null;
                }
                for (var k in node) {
                  if (!Object.prototype.hasOwnProperty.call(node, k)) continue;
                  var v = node[k];
                  if (v && typeof v === 'object') {
                    var h2 = findSubscriptionIn(v, depth + 1);
                    if (h2) return h2;
                  }
                }
                return null;
              }
              function extractBalancedJson(text, openIdx) {
                var depth = 0;
                var inStr = false;
                var esc = false;
                for (var i = openIdx; i < text.length; i++) {
                  var ch = text[i];
                  if (inStr) {
                    if (esc) esc = false;
                    else if (ch === '\\') esc = true;
                    else if (ch === '"') inStr = false;
                  } else {
                    if (ch === '"') inStr = true;
                    else if (ch === '{') depth++;
                    else if (ch === '}') {
                      depth--;
                      if (depth === 0) return text.slice(openIdx, i + 1);
                    }
                  }
                }
                return null;
              }
              function parseRscText(text) {
                var raw = String(text || '');
                if (!raw || raw.indexOf('"subscription"') === -1) return null;
                var lines = raw.split(/\r?\n/);
                for (var i = 0; i < lines.length; i++) {
                  var line = lines[i].trim();
                  var colonIdx = line.indexOf(':');
                  var jsonPart = (colonIdx > 0 && colonIdx <= 4) ? line.slice(colonIdx + 1) : line;
                  if (jsonPart.charAt(0) !== '{' && jsonPart.charAt(0) !== '[') continue;
                  try {
                    var parsed = JSON.parse(jsonPart);
                    var sub = findSubscriptionIn(parsed, 0);
                    if (sub) return parseSubscriptionObject(sub);
                  } catch (e) {}
                }
                try {
                  var keyIdx = raw.indexOf('"subscription"');
                  var braceIdx = raw.indexOf('{', raw.indexOf(':', keyIdx));
                  if (braceIdx !== -1) {
                    var objJson = extractBalancedJson(raw, braceIdx);
                    if (objJson) return parseSubscriptionObject(JSON.parse(objJson));
                  }
                } catch (e) {}
                return null;
              }
              window.__museParseRsc = parseRscText;
              function resolveSubscriptionActionId() {
                if (window.__museSubActionId) return Promise.resolve(window.__museSubActionId);
                var rawFetch = window.__museRawFetch || window.fetch.bind(window);
                var list = [];
                try {
                  var scripts = document.querySelectorAll('script[src*="/_next/static/"]');
                  for (var i = 0; i < scripts.length; i++) {
                    if (scripts[i].src) list.push(scripts[i].src);
                  }
                } catch (e) {}
                var chain = Promise.resolve(null);
                list.forEach(function(src) {
                  chain = chain.then(function(found) {
                    if (found) return found;
                    return rawFetch(src, { cache: 'force-cache' }).then(function(r) { return r.text(); }).then(function(txt) {
                      var idx = txt.indexOf('fetchSubscriptionAction');
                      if (idx === -1) return null;
                      var head = txt.slice(Math.max(0, idx - 4000), idx);
                      var m = head.match(/["']([0-9a-f]{40,42})["']/g);
                      if (m && m.length) {
                        var last = m[m.length - 1].replace(/["']/g, '');
                        window.__museSubActionId = last;
                        return last;
                      }
                      return null;
                    }).catch(function() { return null; });
                  });
                });
                return chain.then(function(found) {
                  if (found) return found;
                  window.__museSubActionId = FALLBACK_SUB_ACTION_ID;
                  return FALLBACK_SUB_ACTION_ID;
                });
              }
              function fetchQuotaDirect(isManual) {
                if (window.__museQuotaFetching) return Promise.resolve(false);
                if (!location.hostname || location.hostname.indexOf('muse.ai') === -1) return Promise.resolve(false);
                window.__museQuotaFetching = true;
                var rawFetch = window.__museRawFetch || window.fetch.bind(window);
                return resolveSubscriptionActionId().then(function(actionId) {
                  return rawFetch('/', {
                    method: 'POST',
                    credentials: 'include',
                    headers: {
                      'Accept': 'text/x-component',
                      'Content-Type': 'text/plain;charset=UTF-8',
                      'Next-Action': actionId
                    },
                    body: JSON.stringify([{ includeAgreement: false }])
                  });
                }).then(function(res) {
                  if (!res || !res.ok) return false;
                  return res.text().then(function(txt) {
                    var parsed = parseRscText(txt);
                    if (parsed) return emitParsed(parsed, !!isManual);
                    return false;
                  });
                }).catch(function() { return false; }).then(function(ok) {
                  window.__museQuotaFetching = false;
                  return ok;
                });
              }
              // Gagal total: tutup sisa menu/dialog dengan Escape supaya UI
              // tidak nyangkut setengah terbuka (menu drawer / dialog Settings
              // ketinggalan buka di layar chat).
              function dismissUi() {
                try {
                  for (var round = 0; round < 2; round++) {
                    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true, cancelable: true }));
                    document.dispatchEvent(new KeyboardEvent('keyup', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true, cancelable: true }));
                  }
                } catch (e) {}
              }
              function setPhase(p, timeoutMs) {
                phase = p;
                phaseStart = now();
                phaseDeadline = phaseStart + timeoutMs;
                phaseClicked = false;
                phaseRetried = false;
                phaseEl = null;
              }
              // Mesin fase (v0.27): tiap langkah ditunggu dengan polling
              // interval pendek + timeout sendiri, bukan hitungan tick kaku.
              // 0 = cari + klik pintu masuk Settings (8 detik)
              // 1 = cari + klik item Settings di menu (6 detik)
              // 2 = cari + klik tab General/Umum (5 detik)
              // 3 = tunggu dialog Usage terbaca (10 detik)
              // Total terburuk ~29 detik — masih di dalam watchdog 30 detik.
              function step() {
                if (!checkRequested) return;
                var t = now();
                if (phase === 0) {
                  var entry = findEntryButton();
                  if (entry) {
                    if (!phaseClicked) {
                      phaseClicked = true;
                      phaseEl = entry;
                      press(entry, false);
                      return;
                    }
                    if (findMenuSettings() || findDialog() || findGeneralTab()) {
                      setPhase(1, MENU_MS);
                      return;
                    }
                    if (t >= phaseDeadline) {
                      if (!phaseRetried && phaseEl) {
                        phaseRetried = true;
                        press(phaseEl, true);
                        phaseDeadline = t + 2000;
                        return;
                      }
                      setPhase(1, MENU_MS);
                    }
                    return;
                  }
                  if (!burgerTried && t - phaseStart > 3000) {
                    var burger = findBurger();
                    if (burger) {
                      burgerTried = true;
                      try { burger.dataset.__museMenuTried = '1'; } catch (e) {}
                      press(burger, false);
                      return;
                    }
                  }
                  if (!profileTried && t - phaseStart > 5000) {
                    var prof = findProfile();
                    if (prof) {
                      profileTried = true;
                      press(prof, false);
                      return;
                    }
                  }
                  if (t >= phaseDeadline) {
                    checkRequested = false;
                    dismissUi();
                  }
                  return;
                }
                if (phase === 1) {
                  var item = findMenuSettings();
                  if (item) {
                    press(item, false);
                    setPhase(2, GENERAL_MS);
                    return;
                  }
                  if (findDialog() || findGeneralTab()) {
                    setPhase(2, GENERAL_MS);
                    return;
                  }
                  if (t >= phaseDeadline) setPhase(2, GENERAL_MS);
                  return;
                }
                if (phase === 2) {
                  var tab = findGeneralTab();
                  if (tab) {
                    press(tab, false);
                    setPhase(3, DIALOG_MS);
                    return;
                  }
                  if (t >= phaseDeadline) setPhase(3, DIALOG_MS);
                  return;
                }
                if (t >= phaseDeadline) {
                  checkRequested = false;
                  dismissUi();
                }
              }
              function tick() {
                if (scan()) {
                  checkRequested = false;
                  return;
                }
                if (checkRequested) step();
              }
              window.__museRequestTokenCheck = function() {
                // Jalur utama v0.28: Server Action dulu — tanpa membuka
                // Settings sama sekali. Timeout 10 detik; kalau gagal /
                // tidak ada data, lanjut ke alur DOM v0.27 (fase 0).
                var settled = false;
                var timer = setTimeout(function() {
                  if (!settled) { settled = true; startDomCheck(); }
                }, SA_TIMEOUT_MS);
                try {
                  fetchQuotaDirect(true).then(function(ok) {
                    if (settled) return;
                    settled = true;
                    clearTimeout(timer);
                    if (ok) { checkRequested = false; return; }
                    startDomCheck();
                  }).catch(function() {
                    if (settled) return;
                    settled = true;
                    clearTimeout(timer);
                    startDomCheck();
                  });
                } catch (e) {
                  if (!settled) { settled = true; clearTimeout(timer); startDomCheck(); }
                }
                function startDomCheck() {
                  try {
                    if (window.MuseTokenBridge && window.MuseTokenBridge.onTokenDomFallback) window.MuseTokenBridge.onTokenDomFallback();
                  } catch (e) {}
                  checkRequested = true;
                  burgerTried = false;
                  profileTried = false;
                  setPhase(0, ENTRY_MS);
                  tick();
                }
              };
              // Deteksi nama akun yang sedang login (v0.28, teknik dari
              // proyek referensi muse-multi): judul tab berpola
              // "Chat — <nama>", fallback elemen identity di panel
              // status. Nama MANUAL user tetap label utama di dashboard;
              // yang terdeteksi ini hanya subtitle. Dedupe: hanya kirim
              // kalau berubah (dan bukan sekadar kata "Muse").
              function parseIdentityTitle(title) {
                var mm = String(title || '').match(/Chat\s*[—\-]\s*(.+)$/i);
                if (!mm || !mm[1]) return null;
                var n = mm[1].replace(/\s+/g, ' ').trim().slice(0, 60);
                if (!n || n.toLowerCase() === 'muse') return null;
                return n;
              }
              window.__museParseIdentityTitle = parseIdentityTitle;
              function detectIdentity() {
                try {
                  var name = parseIdentityTitle(document.title || '');
                  if (!name) {
                    var idEl = null;
                    try {
                      idEl = document.querySelector('[data-testid="hatch-status-panel-sliding-surface"] [data-testid*="identity"], header [data-testid*="user"]');
                    } catch (e) {}
                    if (idEl && idEl.textContent) name = idEl.textContent.trim().split('\n')[0].trim();
                  }
                  if (name) name = name.replace(/\s+/g, ' ').trim().slice(0, 60);
                  if (!name || name.toLowerCase() === 'muse') return;
                  if (name === lastIdentity) return;
                  lastIdentity = name;
                  try {
                    if (window.MuseAccountBridge && window.MuseAccountBridge.onIdentityDetected) {
                      window.MuseAccountBridge.onIdentityDetected(name);
                    }
                  } catch (e) {}
                } catch (e) {}
              }
              window.__museDetectIdentity = detectIdentity;
              // Deteksi tombol telepon Muse (v0.4): tombol
              // panggilan ada di area header halaman (ikon telepon
              // di kanan atas, di samping ikon kado — lihat
              // screenshot user). Strategi berurutan: cari dulu di
              // elemen header/nav/banner, fallback seluruh dokumen;
              // kandidat button/[role=button]/a yang aria-label,
              // title, data-testid, teks, id, atau class-nya (via
              // signals()) cocok pola panggilan. Tombol tutup
              // panggilan (hang up) yang sedang tampil juga berarti
              // TERSEDIA — panggilan sedang berjalan. Hasil
              // dilaporkan lewat onCallAvailabilityDetected dengan
              // dedupe lastCallAvailable (null = belum pernah lapor,
              // jadi laporan pertama selalu terkirim).
              var lastCallAvailable = null;
              function findCallIn(root) {
                if (!root || !root.querySelectorAll) return null;
                var startRe = /(voice[\s-]*call|video[\s-]*call|start[\s-]*call|\bcall\b|telepon|panggilan)/i;
                var hangRe = /(hang\s*up|end\s*call|akhiri\s*panggilan|tutup\s*panggilan)/i;
                var startEl = null;
                try {
                  var els = root.querySelectorAll('button, [role="button"], a');
                  for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    if (!visible(el)) continue;
                    var sig = signals(el);
                    if (hangRe.test(sig)) return { el: el, active: true };
                    if (!startEl && startRe.test(sig)) startEl = el;
                  }
                } catch (e) {}
                return startEl ? { el: startEl, active: false } : null;
              }
              function findCallButton() {
                try {
                  var scopes = document.querySelectorAll('header, nav, [role="banner"]');
                  for (var i = 0; i < scopes.length; i++) {
                    var inScope = findCallIn(scopes[i]);
                    if (inScope) return inScope;
                  }
                } catch (e) {}
                return findCallIn(document);
              }
              function detectCallButton() {
                try {
                  var avail = !!findCallButton();
                  if (lastCallAvailable === avail) return;
                  lastCallAvailable = avail;
                  try {
                    if (window.MuseAccountBridge && window.MuseAccountBridge.onCallAvailabilityDetected) {
                      window.MuseAccountBridge.onCallAvailabilityDetected(avail);
                    }
                  } catch (e) {}
                } catch (e) {}
              }
              window.__museDetectCallButton = detectCallButton;
              // Deteksi permintaan persetujuan (v0.5): Muse bisa
              // berhenti DI TENGAH pekerjaan menunggu user
              // menyetujui/menolak — kejadian itu tidak pernah
              // memicu notif "selesai menjawab", jadi user sering
              // melewatkannya. Sinyal KUAT (salah satu cukup):
              // (a) elemen terlihat dengan data-testid mengandung
              // approv/permission/consent; (b) SATU kontainer yang
              // memuat pasangan tombol setuju DAN tolak yang sama-
              // sama terlihat — syarat pasangan ini yang menjaga
              // tombol chat biasa tidak ikut terdeteksi. Dedupe
              // lastApprovalPending: lapor hanya saat status
              // berubah (cuplikan diambil saat pertama terdeteksi).
              // Penguatan tingkat 1 (v0.6), dari screenshot UI
              // persetujuan asli muse.ai yang dikirim user:
              // (c) judul panel "Perlu ditinjau" yang terlihat —
              // panel persetujuan aslinya memang berjudul begitu,
              // tapi tombol-tombolnya mungkin belum/tidak terbaca
              // sinyal (b); (d) item menu "persetujuan" yang
              // disertai lencana jumlah/titik — panelnya sendiri
              // belum tentu terbuka, tapi penanda di menu sudah
              // cukup jadi bukti ada yang menunggu. Teks
              // "persetujuan" TANPA lencana tidak dihitung (itu
              // menu biasa).
              var lastApprovalPending = false;
              var APPROVE_RE = /(approve|allow|accept|setuju|setujui|izinkan|ya,?\s*lanjut|lanjutkan)/i;
              var DENY_RE = /(deny|reject|decline|tolak|batalkan)/i;
              var APPROVAL_TESTID_RE = /(approv|permission|consent)/i;
              function findApprovalContainer(approveEl) {
                var node = approveEl;
                for (var depth = 0; depth < 6 && node && node !== document.body; depth++) {
                  node = node.parentElement;
                  if (!node || !node.querySelectorAll) break;
                  var inner = node.querySelectorAll('button, [role="button"]');
                  for (var i = 0; i < inner.length; i++) {
                    if (inner[i] !== approveEl && visible(inner[i]) && DENY_RE.test(signals(inner[i]))) return node;
                  }
                }
                return null;
              }
              function findApproval() {
                try {
                  var tagged = document.querySelectorAll('[data-testid]');
                  for (var i = 0; i < tagged.length; i++) {
                    var t = tagged[i];
                    if (APPROVAL_TESTID_RE.test(attr(t, 'data-testid')) && visible(t)) {
                      return { el: t, container: t };
                    }
                  }
                } catch (e) {}
                try {
                  var btns = document.querySelectorAll('button, [role="button"]');
                  for (var j = 0; j < btns.length; j++) {
                    var b = btns[j];
                    if (!visible(b) || !APPROVE_RE.test(signals(b))) continue;
                    var box = findApprovalContainer(b);
                    if (box) return { el: b, container: box };
                  }
                } catch (e) {}
                var panel = findReviewPanel();
                if (panel) return panel;
                var badged = findBadgedApprovalItem();
                if (badged) return badged;
                return null;
              }
              // Sinyal (c) v0.6: judul panel "Perlu ditinjau".
              // Dicari dari teks LANGSUNG elemen (node teks anak)
              // supaya yang kena elemen judulnya, bukan kontainer
              // raksasa yang kebetulan memuat frasa itu. Kontainer
              // cuplikan: naik leluhur, utamakan leluhur pertama
              // yang memuat pasangan kata setuju+tolak (isi panel
              // utuh); kalau tidak ada, leluhur terluar yang
              // sempat dinaiki.
              function findReviewPanel() {
                try {
                  var cands = document.querySelectorAll(
                    'h1, h2, h3, h4, h5, h6, [role="heading"], div, span, p, li, section, aside'
                  );
                  for (var i = 0; i < cands.length; i++) {
                    var el = cands[i];
                    if (!visible(el)) continue;
                    var own = '';
                    try {
                      for (var k = 0; k < el.childNodes.length; k++) {
                        if (el.childNodes[k].nodeType === 3) own += el.childNodes[k].textContent;
                      }
                      if (el.children.length === 0) own = el.textContent || own;
                    } catch (e) {}
                    if (own.indexOf('Perlu ditinjau') < 0) continue;
                    var box = el;
                    var node = el;
                    for (var d = 0; d < 6 && node && node !== document.body; d++) {
                      node = node.parentElement;
                      if (!node) break;
                      box = node;
                      var txt = '';
                      try { txt = String(node.innerText || ''); } catch (e) {}
                      if (APPROVE_RE.test(txt) && DENY_RE.test(txt)) break;
                    }
                    return { el: el, container: box };
                  }
                } catch (e) {}
                return null;
              }
              // Sinyal (d) v0.6: lencana di elemen yang sama atau
              // saudaranya — angka di aria-label ("Persetujuan,
              // 2 menunggu"), elemen anak/saudara berteks angka
              // murni (badge count), atau elemen berpetunjuk
              // class/data-testid lencana (badge/dot/indicator/
              // unread/count/pill, biasanya titik penanda).
              var BADGE_HINT_RE = /(badge|dot|indicator|unread|count|pill)/i;
              var COUNT_TEXT_RE = /^\s*\d{1,3}\s*$/;
              function badgeNear(el) {
                try {
                  var label = attr(el, 'aria-label');
                  if (/persetujuan/i.test(label) && /\d/.test(label)) return true;
                } catch (e) {}
                var scopes = [el];
                try {
                  if (el.parentElement) {
                    var sibs = el.parentElement.children;
                    for (var s = 0; s < sibs.length; s++) {
                      if (sibs[s] !== el) scopes.push(sibs[s]);
                    }
                  }
                } catch (e) {}
                for (var i = 0; i < scopes.length; i++) {
                  var pool = [scopes[i]];
                  try {
                    var kids = scopes[i].querySelectorAll('*');
                    for (var j = 0; j < kids.length && j < 40; j++) pool.push(kids[j]);
                  } catch (e) {}
                  for (var m = 0; m < pool.length; m++) {
                    var n = pool[m];
                    if (n === el || !visible(n)) continue;
                    var hint = attr(n, 'data-testid') + ' ' +
                      (typeof n.className === 'string' ? n.className : '');
                    if (BADGE_HINT_RE.test(hint)) return true;
                    if (n.children.length === 0 && COUNT_TEXT_RE.test(n.textContent || '')) return true;
                  }
                }
                return false;
              }
              function findBadgedApprovalItem() {
                try {
                  var els = document.querySelectorAll(
                    'a, button, [role="button"], [role="menuitem"], li, div, span'
                  );
                  for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    if (!visible(el)) continue;
                    if (signals(el).indexOf('persetujuan') < 0) continue;
                    // Item menu itu ringkas; kontainer besar yang
                    // sekadar memuat kata "persetujuan" (panel,
                    // halaman) bukan item — lewati.
                    var txt = '';
                    try { txt = String(el.innerText || el.textContent || ''); } catch (e) {}
                    if (txt.length > 120) continue;
                    if (badgeNear(el)) return { el: el, container: el };
                  }
                } catch (e) {}
                return null;
              }
              // Setujui otomatis yang aman (v0.7; klik TERVERIFIKASI
              // v0.11): hanya berjalan saat saklar di Pengaturan
              // dashboard MENYALA (ditanya ke native lewat
              // isAutoApproveEnabled tiap kali — tidak di-cache
              // di JS). Teks panel diperiksa daftar kata
              // BERBAHAYA: kalau memuat salah satunya, TIDAK
              // diklik — laporan onApprovalDetected biasa yang
              // berlaku, user yang memutuskan. Aman -> tombol
              // setuju ASLI di panel ditekan dengan rangkaian
              // event realistis (pointer/mouse/click), lalu
              // hasilnya DIVERIFIKASI: panel dicari ulang setelah
              // jeda. "Disetujui otomatis" (onAutoApproved) hanya
              // dilaporkan bila panel BENAR-BENAR hilang; kalau
              // masih ada, dicoba sekali lagi dengan click()
              // biasa, dan bila tetap ada, yang berlaku laporan
              // "Menunggu persetujuan" biasa — tidak ada klaim
              // sukses palsu seperti v0.7 (di HP user kliknya
              // tidak kena tapi sukses tetap dilaporkan).
              // Selama percobaan berjalan, laporan pending
              // ditunda supaya user tidak menerima dua notif
              // bertentangan; hasil verifikasi yang menentukan
              // notif mana yang terbit. Dipanggil hanya pada
              // transisi pending false->true dari detectApproval,
              // jadi satu panel hanya dicoba sekali.
              var DANGER_RE = /(hapus|delete|keluar|log\s*out|logout|bayar|payment|checkout|kata sandi|password|langganan|subscription|nonaktifkan|deactivate|tutup akun|close account)/i;
              function findApproveButton(found) {
                var btn = null;
                if (found.el && visible(found.el) &&
                    APPROVE_RE.test(signals(found.el))) {
                  btn = found.el;
                }
                if (!btn && found.container && found.container.querySelectorAll) {
                  var inner = found.container.querySelectorAll(
                    'button, [role="button"]'
                  );
                  for (var i = 0; i < inner.length; i++) {
                    if (visible(inner[i]) && APPROVE_RE.test(signals(inner[i]))) {
                      btn = inner[i];
                      break;
                    }
                  }
                }
                return btn;
              }
              // Tekan tombol seperti jari sungguhan: rangkaian
              // pointerdown/mousedown/pointerup/mouseup/click
              // dengan koordinat tengah tombol — click() polos
              // v0.7 terbukti tidak selalu menggerakkan UI.
              function realisticClick(el) {
                try { if (el.focus) el.focus(); } catch (e) {}
                var x = 0, y = 0;
                try {
                  var r = el.getBoundingClientRect();
                  x = r.left + r.width / 2;
                  y = r.top + r.height / 2;
                } catch (e) {}
                var opts = {
                  bubbles: true, cancelable: true, view: window,
                  clientX: x, clientY: y, button: 0
                };
                function fire(type, Ctor) {
                  try { el.dispatchEvent(new Ctor(type, opts)); } catch (e) {}
                }
                if (window.PointerEvent) fire('pointerdown', PointerEvent);
                fire('mousedown', MouseEvent);
                if (window.PointerEvent) fire('pointerup', PointerEvent);
                fire('mouseup', MouseEvent);
                fire('click', MouseEvent);
              }
              // Kembalikan true bila klik benar-benar dicoba
              // (laporan pending ditunda ke hasil verifikasi);
              // false bila tidak dicoba (saklar mati / panel
              // berbahaya / tombol tak ketemu) — pemanggil lalu
              // memakai laporan biasa.
              function tryAutoApprove(found, snippet) {
                try {
                  if (!window.MuseAccountBridge) return false;
                  if (!window.MuseAccountBridge.isAutoApproveEnabled) return false;
                  if (!window.MuseAccountBridge.isAutoApproveEnabled()) return false;
                  var panelText = '';
                  try {
                    panelText = String(
                      (found.container && found.container.innerText) || snippet || ''
                    );
                  } catch (e) {}
                  if (DANGER_RE.test(panelText)) return false;
                  var btn = findApproveButton(found);
                  if (!btn) return false;
                  realisticClick(btn);
                  var reportApproved = function() {
                    try {
                      if (window.MuseAccountBridge.onAutoApproved) {
                        window.MuseAccountBridge.onAutoApproved(snippet || '');
                      }
                    } catch (e) {}
                  };
                  var reportWaiting = function() {
                    try {
                      if (window.MuseAccountBridge.onApprovalDetected) {
                        window.MuseAccountBridge.onApprovalDetected(true, snippet || '');
                      }
                    } catch (e) {}
                  };
                  setTimeout(function() {
                    var still = null;
                    try { still = findApproval(); } catch (e) {}
                    if (!still) { reportApproved(); return; }
                    // Panel masih ada: satu percobaan terakhir
                    // dengan click() biasa pada tombol yang
                    // ditemukan ulang, lalu verifikasi lagi.
                    var btn2 = null;
                    try { btn2 = findApproveButton(still); } catch (e) {}
                    if (!btn2) { reportWaiting(); return; }
                    try { btn2.click(); } catch (e) {}
                    setTimeout(function() {
                      var still2 = null;
                      try { still2 = findApproval(); } catch (e) {}
                      if (!still2) reportApproved(); else reportWaiting();
                    }, 800);
                  }, 1000);
                  return true;
                } catch (e) {}
                return false;
              }
              function detectApproval() {
                try {
                  var found = findApproval();
                  var pending = !!found;
                  if (pending === lastApprovalPending) return;
                  lastApprovalPending = pending;
                  var snippet = '';
                  if (found) {
                    try {
                      snippet = String((found.container && found.container.innerText) || '')
                        .replace(/\s+/g, ' ').trim().slice(0, 140);
                    } catch (e) {}
                  }
                  // Panel baru + setujui otomatis dicoba: laporan
                  // pending DITUNDA ke hasil verifikasi klik
                  // (sukses -> onAutoApproved; gagal -> laporan
                  // "Menunggu persetujuan" dari reportWaiting).
                  var attempted = false;
                  if (pending && found) {
                    attempted = tryAutoApprove(found, snippet);
                  }
                  if (!attempted) {
                    try {
                      if (window.MuseAccountBridge && window.MuseAccountBridge.onApprovalDetected) {
                        window.MuseAccountBridge.onApprovalDetected(pending, snippet);
                      }
                    } catch (e) {}
                  }
                } catch (e) {}
              }
              window.__museDetectApproval = detectApproval;
              function reportCallResult(found) {
                try {
                  if (window.MuseAccountBridge && window.MuseAccountBridge.onCallButtonResult) {
                    window.MuseAccountBridge.onCallButtonResult(!!found);
                  }
                } catch (e) {}
              }
              // Pencarian aktif tombol panggilan (v0.4): dipanggil
              // aplikasi saat sesi dibuka dari tombol "Telepon" di
              // dashboard. Polling 500 ms sampai ±10 detik; ketemu
              // -> tekan tombolnya (kecuali panggilan sudah berjalan
              // — tombol hang up tampil — itu juga sukses, tanpa
              // klik); hasil akhir selalu dilaporkan lewat
              // onCallButtonResult supaya aplikasi bisa toast kalau
              // tidak ketemu.
              window.__museStartCall = function() {
                if (window.__museCallSearchActive) return;
                window.__museCallSearchActive = true;
                var deadline = Date.now() + 10000;
                var timer = setInterval(function() {
                  var done = false;
                  try {
                    var found = findCallButton();
                    if (found && found.active) {
                      done = true;
                      reportCallResult(true);
                    } else if (found && press(found.el, false)) {
                      done = true;
                      reportCallResult(true);
                    }
                  } catch (e) {}
                  if (!done && Date.now() >= deadline) {
                    done = true;
                    reportCallResult(false);
                  }
                  if (done) {
                    clearInterval(timer);
                    window.__museCallSearchActive = false;
                  }
                }, 500);
              };
              setInterval(tick, 400);
              var lastObserverRun = 0;
              try {
                new MutationObserver(function() {
                  var n = Date.now();
                  if (n - lastObserverRun < 2000) return;
                  lastObserverRun = n;
                  scan();
                  detectIdentity();
                  detectCallButton();
                  detectApproval();
                }).observe(document.body, { childList: true, subtree: true, characterData: true });
              } catch (e) {}
              // Sinkronisasi token senyap sekali per halaman (v0.28):
              // bar token terisi tanpa menekan tombol. Hanya Server
              // Action (tanpa buka Settings), sekali saja, ~1,5 detik
              // setelah halaman dimuat.
              if (!window.__museInitialSyncScheduled) {
                window.__museInitialSyncScheduled = true;
                setTimeout(function() {
                  try { fetchQuotaDirect(false); } catch (e) {}
                }, 1500);
              }
              // Deteksi nama + tombol telepon + persetujuan
              // sekali setelah halaman tenang.
              setTimeout(function() { detectIdentity(); detectCallButton(); detectApproval(); }, 2500);
            })();
        """
        /**
         * Sinkronisasi foto Muse otomatis (v0.18).
         *
         * Muse tidak menyediakan API publik untuk avatar akun,
         * jadi script ini mencari kandidat gambar avatar di
         * halaman sesi dan memberi skor: kecocokan nama akun,
         * sinyal avatar/agent/assistant, posisi header, bentuk
         * persegi membulat, dan pengulangan gambar yang sama di
         * pesan-pesan Muse. Kandidat yang sinyalnya akun user /
         * pengaturan / logo diberi penalti besar. Hanya kandidat
         * melewati ambang yang dikirim ke native; kalau ragu,
         * foto lama dibiarkan.
         *
         * Isi gambar dibaca di halaman (fetch + FileReader) lalu
         * dikirim base64 lewat MuseAccountBridge. Bila CORS
         * menghalangi, URL-nya saja yang dikirim dan native yang
         * mengunduh dari host yang dikenal. Pengecekan diulang
         * berkala supaya perubahan avatar Muse ikut terambil
         * tanpa user upload manual lagi.
         */
        private const val AVATAR_JS = """
            (function() {
              if (window.__museAvatarSync) {
                if (window.__museSyncAvatar) window.__museSyncAvatar(false);
                return;
              }
              window.__museAvatarSync = true;
              var lastSent = '';
              var sending = false;
              function norm(s) {
                return String(s || '').toLowerCase().replace(/\s+/g, ' ').trim();
              }
              function accountNames() {
                try {
                  var raw = window.MuseAccountBridge.getAvatarNamesJson();
                  var arr = JSON.parse(raw || '[]');
                  var out = [];
                  for (var i = 0; i < arr.length; i++) {
                    var n = norm(arr[i]);
                    if (n && out.indexOf(n) === -1) out.push(n);
                  }
                  return out;
                } catch (e) { return ['muse']; }
              }
              function attr(el, name) {
                try { return el.getAttribute(name) || ''; } catch (e) { return ''; }
              }
              function ownSignals(el) {
                return norm([
                  attr(el, 'alt'), attr(el, 'title'), attr(el, 'aria-label'),
                  attr(el, 'data-testid'), el.id || '',
                  typeof el.className === 'string' ? el.className : ''
                ].join(' '));
              }
              function visibleRect(el) {
                try {
                  var r = el.getBoundingClientRect();
                  if (!r || r.width < 18 || r.height < 18) return null;
                  if (r.width > 240 || r.height > 240) return null;
                  var ratio = r.width / r.height;
                  if (ratio < 0.65 || ratio > 1.55) return null;
                  var cs = getComputedStyle(el);
                  if (!cs || cs.display === 'none' || cs.visibility === 'hidden' ||
                      Number(cs.opacity || 1) === 0) return null;
                  return r;
                } catch (e) { return null; }
              }
              function backgroundUrl(el) {
                try {
                  var bg = getComputedStyle(el).backgroundImage || '';
                  var m = bg.match(/url\(["']?([^"')]+)["']?\)/);
                  return m ? m[1] : '';
                } catch (e) { return ''; }
              }
              function candidateSrc(el) {
                try {
                  var tag = (el.tagName || '').toLowerCase();
                  if (tag === 'img') return el.currentSrc || el.src || '';
                  if (tag === 'video') {
                    // Avatar bergerak: utamakan berkas videonya,
                    // bukan poster diamnya (v0.19).
                    if (el.currentSrc) return el.currentSrc;
                    if (el.src) return el.src;
                    try {
                      var source = el.querySelector('source[src]');
                      if (source && source.src) return source.src;
                    } catch (e) {}
                    return el.poster || '';
                  }
                  return backgroundUrl(el);
                } catch (e) { return ''; }
              }
              function ancestorInfo(el) {
                var signals = '';
                var text = '';
                var inHeader = false;
                var node = el;
                for (var depth = 0; depth < 6 && node && node !== document.body; depth++) {
                  node = node.parentElement;
                  if (!node) break;
                  var tag = (node.tagName || '').toLowerCase();
                  var role = norm(attr(node, 'role'));
                  if (tag === 'header' || tag === 'nav' || tag === 'aside' ||
                      role === 'banner' || role === 'navigation') inHeader = true;
                  signals += ' ' + ownSignals(node);
                  if (depth < 3) {
                    try {
                      var tx = norm(node.innerText || node.textContent || '');
                      if (tx && tx.length <= 240) text += ' ' + tx;
                    } catch (e) {}
                  }
                }
                return { signals: signals, text: text, inHeader: inHeader };
              }
              function scoreCandidate(el, src, counts, names) {
                var r = visibleRect(el);
                if (!r || !src) return -999;
                var own = ownSignals(el);
                var anc = ancestorInfo(el);
                var all = own + ' ' + anc.signals;
                var alt = norm(attr(el, 'alt') || attr(el, 'aria-label') || attr(el, 'title'));
                var score = 0;
                for (var i = 0; i < names.length; i++) {
                  var name = names[i];
                  if (!name) continue;
                  if (alt === name) score += 90;
                  else if (alt.indexOf(name) !== -1) score += 65;
                  else if (anc.text.indexOf(name) !== -1) score += 35;
                }
                if (/(agent|assistant|muse)[-_ ]?avatar|avatar[-_ ]?(agent|assistant|muse)/.test(all)) score += 55;
                else if (/avatar/.test(all)) score += 28;
                if (/profile[-_ ]?(photo|picture|image)/.test(all)) score += 18;
                if (anc.inHeader) score += 18;
                if (r.top >= -20 && r.top < 190) score += 12;
                var ratio = r.width / r.height;
                if (ratio >= 0.85 && ratio <= 1.18) score += 10;
                try {
                  var radius = parseFloat(getComputedStyle(el).borderTopLeftRadius || '0');
                  if (radius >= Math.min(r.width, r.height) * 0.35) score += 10;
                } catch (e) {}
                var repeated = counts[src] || 1;
                if (repeated > 1) score += Math.min(24, (repeated - 1) * 8);
                try {
                  if (el.naturalWidth >= 256) score += 10;
                  else if (el.naturalWidth >= 64) score += 6;
                } catch (e) {}
                // Avatar bergerak harus menang atas gambar diam,
                // dan gambar Muse default/Jolly jangan mengalahkan
                // profil bergerak asli akun ini (v0.19).
                var tagName = (el.tagName || '').toLowerCase();
                var srcNorm = norm(src);
                if (tagName === 'video') score += 80;
                if (/\.(gif|mp4|webm)(\?|#|$)/.test(srcNorm)) score += 45;
                else if (/\.webp(\?|#|$)/.test(srcNorm)) score += 25;
                el.__museAvatarDefault = /(jolly|default[-_ ]?avatar|avatar[-_ ]?default|muse[-_ ]?default|default[-_ ]?muse)/.test(own + ' ' + srcNorm);
                if (el.__museAvatarDefault) score -= 60;
                if (/(user|owner|account|settings|logout|sign out|your profile|akun saya|pengaturan)/.test(own)) score -= 85;
                if (/(logo|icon|favicon|sprite|emoji|sticker|badge)/.test(norm(src))) score -= 60;
                try {
                  var button = el.closest ? el.closest('button, a, [role="button"]') : null;
                  if (button && /(account|profile|settings|logout|pengaturan|akun)/.test(ownSignals(button))) score -= 70;
                } catch (e) {}
                return score;
              }
              function collectBest() {
                var selector = 'img, video, [data-testid*="avatar" i], ' +
                  '[class*="avatar" i], [aria-label*="avatar" i], ' +
                  'header img, nav img, aside img';
                var els = [];
                try { els = document.querySelectorAll(selector); } catch (e) { return null; }
                var seen = [];
                var items = [];
                var counts = {};
                for (var i = 0; i < els.length; i++) {
                  var el = els[i];
                  if (seen.indexOf(el) !== -1) continue;
                  seen.push(el);
                  if (!visibleRect(el)) continue;
                  var src = candidateSrc(el);
                  if (!src || src.indexOf('data:image/svg') === 0) continue;
                  try { src = new URL(src, location.href).href; } catch (e) {}
                  counts[src] = (counts[src] || 0) + 1;
                  items.push({ el: el, src: src });
                }
                var names = accountNames();
                var best = null;
                for (var j = 0; j < items.length; j++) {
                  var score = scoreCandidate(items[j].el, items[j].src, counts, names);
                  if (!best || score > best.score) {
                    best = {
                      src: items[j].src,
                      score: score,
                      isDefault: !!items[j].el.__museAvatarDefault
                    };
                  }
                }
                return best && best.score >= 55 ? best : null;
              }
              function sendAvatar(src, force, isDefault) {
                if (!src || sending) return;
                if (!force && src === lastSent) return;
                sending = true;
                lastSent = src;
                function done() { sending = false; }
                function sendUrl() {
                  try { window.MuseAccountBridge.onAvatarUrlChecked(src, !!isDefault); } catch (e) {}
                  done();
                }
                if (src.indexOf('data:image/') === 0 ||
                    src.indexOf('data:video/') === 0) {
                  var comma = src.indexOf(',');
                  if (comma > 0 && src.indexOf(';base64') !== -1) {
                    try {
                      var mime = src.slice(5, src.indexOf(';'));
                      window.MuseAccountBridge.onAvatarMediaDetected(
                        src.slice(comma + 1), 'data-media', mime, !!isDefault);
                    } catch (e) {}
                    done();
                    return;
                  }
                  sendUrl();
                  return;
                }
                try {
                  fetch(src, { credentials: 'include', cache: 'force-cache' })
                    .then(function(res) {
                      if (!res || !res.ok) throw new Error('fetch failed');
                      return res.blob();
                    })
                    .then(function(blob) {
                      if (!blob || blob.size <= 0 || blob.size > 10000000) {
                        throw new Error('bad blob');
                      }
                      var reader = new FileReader();
                      reader.onloadend = function() {
                        try {
                          var dataUrl = String(reader.result || '');
                          var comma = dataUrl.indexOf(',');
                          if (comma > 0) {
                            window.MuseAccountBridge.onAvatarMediaDetected(
                              dataUrl.slice(comma + 1), src, blob.type || '', !!isDefault);
                            done();
                          } else {
                            sendUrl();
                          }
                        } catch (e) { sendUrl(); }
                      };
                      reader.onerror = sendUrl;
                      reader.readAsDataURL(blob);
                    })
                    .catch(sendUrl);
                } catch (e) { sendUrl(); }
              }
              window.__museSyncAvatar = function(force) {
                try {
                  if (force) lastSent = '';
                  var best = collectBest();
                  if (best) sendAvatar(best.src, !!force, best.isDefault);
                } catch (e) {}
              };
              var delays = [800, 2000, 4500, 9000];
              for (var d = 0; d < delays.length; d++) {
                setTimeout(function() { window.__museSyncAvatar(false); }, delays[d]);
              }
              setInterval(function() { window.__museSyncAvatar(false); }, 30000);
            })();
        """

        /**
         * Pencari email (v0.7, mode "Ambil email"): regex alamat
         * email pertama yang masuk akal dari teks halaman pusat
         * akun Meta, dilaporkan lewat onEmailDetected — string
         * kosong bila tidak ketemu (halaman login / tidak
         * tertaut), supaya sisi native bisa jujur bilang "tidak
         * terbaca". Best-effort: halaman Meta bisa berubah.
         */
        private const val EMAIL_JS = """
            (function() {
              function report(email) {
                try {
                  if (window.MuseAccountBridge && window.MuseAccountBridge.onEmailDetected) {
                    window.MuseAccountBridge.onEmailDetected(email || '');
                  }
                } catch (e) {}
              }
              try {
                var text = String(
                  (document.body && document.body.innerText) || ''
                );
                var m = text.match(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/);
                report(m ? m[0] : '');
              } catch (e) { report(''); }
            })();
        """

        private const val PREFS_SWITCH_POS = "switch_button_pos"
        private const val KEY_POS_X_FRAC = "x_frac"
        private const val KEY_POS_Y_FRAC = "y_frac"

        /**
         * Enter di keyboard = baris baru (bukan kirim pesan).
         * v0.11–v0.13 Enter malah mengirim pesan; atas permintaan
         * user (2 Des) Enter dikembalikan ke perilaku normal:
         * pindah baris. Pesan dikirim lewat tombol kirim di layar.
         *
         * muse.ai versi web memang mengirim pesan pakai Enter, jadi
         * script ini menangkap Enter polos di kolom ketik (capture
         * phase, sebelum handler halaman) lalu menyisipkan newline
         * di posisi kursor. Dibatasi ke textarea + contenteditable
         * (kolom chat) supaya Enter di kolom lain (misal kolom cari)
         * tidak ikut diubah. Shift+Enter juga tetap newline
         * (perilaku bawaan). Best-effort: struktur halaman muse.ai
         * tidak didokumentasikan.
         */
        private const val ENTER_NEWLINE_JS = """
            (function() {
              if (window.__museEnterNewline) return;
              window.__museEnterNewline = true;
              function isComposer(el) {
                if (!el) return false;
                var tag = (el.tagName || '').toLowerCase();
                if (tag === 'textarea') return true;
                if (el.isContentEditable) return true;
                return false;
              }
              function insertNewline(el) {
                try {
                  if (document.execCommand('insertText', false, '\n')) return;
                } catch (e) {}
                if (typeof el.selectionStart === 'number') {
                  var s = el.selectionStart, e2 = el.selectionEnd;
                  el.setRangeText('\n', s, e2, 'end');
                  el.dispatchEvent(new Event('input', {bubbles:true}));
                }
              }
              document.addEventListener('keydown', function(e) {
                if (e.key !== 'Enter' || e.shiftKey || e.ctrlKey || e.metaKey || e.altKey) return;
                if (!isComposer(e.target)) return;
                e.preventDefault();
                e.stopPropagation();
                insertNewline(e.target);
              }, true);
            })();
        """

        /**
         * Notifikasi "Muse selesai menjawab" (v0.14, diperkuat v0.16,
         * ditulis ulang v0.17).
         *
         * Pelajaran dari v0.15/v0.16: dua-duanya gagal total di HP user
         * (notif live tidak pernah muncul) padahal izin nyala dan JS
         * injeksi jalan (Enter jadi baris baru terbukti). Penyebabnya:
         * deteksi lama menebak-nebak struktur DOM muse.ai — selector
         * tombol Stop dan selector balasan asisten — dan ternyata
         * keduanya tidak cocok dengan halaman aslinya.
         *
         * v0.17 tidak lagi menebak DOM. Sinyal utamanya adalah
         * pertumbuhan teks halaman itu sendiri (tidak peduli elemen
         * apa): saat Muse menjawab, teks di <main> (atau body) tumbuh
         * terus; saat berhenti tumbuh ~3 detik (2x cek 1,5 detik),
         * jawaban dianggap selesai. Teks harus tumbuh >20 karakter
         * di 2 cek berurutan baru dianggap streaming (supaya render
         * malas / perubahan kecil tidak dikira balasan baru). Cek
         * pertama cuma mencatat panjang teks awal. Tombol Stop tetap
         * dipakai sebagai sinyal tambahan (selector lebar v0.16):
         * kalau tombol Stop pernah terlihat lalu hilang, notif
         * langsung dikirim tanpa menunggu stabilisasi.
         *
         * Pengawasnya MutationObserver di body (dibatasi max 1x per
         * 500 ms supaya innerText tidak dihitung tiap mutasi) +
         * pengecekan ulang tiap 1,5 detik. Cuplikan notif tetap dari
         * selector balasan asisten; kalau tidak ketemu, aplikasi
         * menampilkan "Muse selesai menjawab".
         */
        private const val NOTIFY_JS = """
            (function() {
              if (window.__museNotifyBridge) return;
              window.__museNotifyBridge = true;
              var generating = false;
              var stopSeen = false;
              var lastLen = 0;
              var stableChecks = 0;
              var growthChecks = 0;
              var initialized = false;
              var lastRun = 0;
              var startedNotified = false;
              function notifyStarted() {
                if (startedNotified) return;
                startedNotified = true;
                try { window.MuseNotifyBridge.onReplyStarted(); } catch (e) {}
              }
              function rootEl() {
                try { return document.querySelector('main') || document.body; }
                catch (e) { return document.body; }
              }
              function rootTextLen() {
                try {
                  var r = rootEl();
                  var t = r ? (r.innerText || '') : '';
                  return t.length;
                } catch (e) { return 0; }
              }
              function stopPresent() {
                var sels = [
                  '[aria-label*="Stop" i]',
                  '[aria-label*="Berhenti" i]',
                  '[aria-label*="Hentikan" i]',
                  '[title*="Stop" i]',
                  '[title*="Berhenti" i]',
                  '[title*="Hentikan" i]'
                ];
                for (var i = 0; i < sels.length; i++) {
                  try { if (document.querySelector(sels[i])) return true; } catch (e) {}
                }
                var els = document.querySelectorAll('button, [role="button"]');
                for (var j = 0; j < els.length; j++) {
                  var t = (els[j].innerText || '').trim().toLowerCase();
                  if (t === 'stop' || t === 'berhenti' || t === 'hentikan' ||
                      t === 'stop generating' || t === 'batalkan') return true;
                }
                return false;
              }
              function lastReplyText() {
                var sels = [
                  '[data-message-author-role="assistant"]',
                  '[data-role="assistant"]',
                  '[class*="assistant"]'
                ];
                for (var i = 0; i < sels.length; i++) {
                  var els = document.querySelectorAll(sels[i]);
                  for (var j = els.length - 1; j >= 0; j--) {
                    var t = (els[j].innerText || '').replace(/\s+/g, ' ').trim();
                    if (t.length > 10) return t;
                  }
                }
                return '';
              }
              // Cadangan cuplikan (v0.14): selektor balasan di
              // lastReplyText sering tidak cocok dengan DOM
              // muse.ai sehingga cuplikan kosong — ambil paragraf
              // terakhir yang masuk akal dari teks utama sebagai
              // gantinya (balasan terbaru ada di bawah).
              function fallbackSnippet() {
                try {
                  var r = rootEl();
                  var t = (r ? (r.innerText || '') : '').replace(/\n{2,}/g, '\n\n');
                  var parts = t.split('\n\n');
                  for (var i = parts.length - 1; i >= 0; i--) {
                    var p = parts[i].replace(/\s+/g, ' ').trim();
                    if (p.length > 10) return p;
                  }
                } catch (e) {}
                return '';
              }
              function finish() {
                generating = false;
                stopSeen = false;
                stableChecks = 0;
                growthChecks = 0;
                lastLen = 0;
                startedNotified = false;
                var snip = lastReplyText();
                if (!snip) snip = fallbackSnippet();
                try { window.MuseNotifyBridge.onReplyFinished(snip.slice(0, 140)); } catch (e) {}
              }
              function check() {
                var stop = stopPresent();
                var len = rootTextLen();
                if (!initialized) {
                  initialized = true;
                  lastLen = len;
                  if (stop) { stopSeen = true; generating = true; }
                  return;
                }
                if (stop) {
                  stopSeen = true;
                  generating = true;
                  stableChecks = 0;
                  growthChecks = 0;
                  lastLen = len;
                  notifyStarted();
                  return;
                }
                if (generating && stopSeen) { finish(); return; }
                var growth = len - lastLen;
                if (growth > 0) {
                  lastLen = len;
                  stableChecks = 0;
                  if (growth > 20) {
                    growthChecks++;
                    if (growthChecks >= 2) {
                      generating = true;
                      notifyStarted();
                    }
                  }
                  return;
                }
                if (growth < 0) { lastLen = len; stableChecks = 0; return; }
                if (generating) {
                  stableChecks++;
                  if (stableChecks >= 2) finish();
                } else {
                  growthChecks = 0;
                }
              }
              function checkThrottled() {
                var now = Date.now();
                if (now - lastRun < 500) return;
                lastRun = now;
                check();
              }
              new MutationObserver(checkThrottled).observe(document.body, {
                childList: true, subtree: true, characterData: true
              });
              setInterval(check, 1500);
            })();
        """

        /**
         * Download file APAPUN dari halaman web, termasuk yang
         * DownloadManager tidak bisa ambil:
         *
         * - Link blob: (dipakai chat untuk lampiran, termasuk APK yang
         *   dikirim di chat): ditangkap saat diklik, isinya diambil
         *   lewat fetch lalu dikirim ke aplikasi sebagai base64.
         * - Link dengan atribut download juga dicatat namanya supaya
         *   fallback DownloadListener tahu nama file aslinya.
         *
         * Link http/https biasa TIDAK disentuh script ini — tetap
         * lewat DownloadManager (lebih hemat memori untuk file besar).
         * Batasan: isi file lewat bridge (base64) — file yang sangat
         * besar (ratusan MB) bisa lambat; link blob: yang sudah
         * dicabut halamannya sebelum fetch jalan juga gagal.
         */
        private const val DOWNLOAD_BRIDGE_JS = """
            (function() {
              if (window.__museDownloadBridge) return;
              window.__museDownloadBridge = true;
              document.addEventListener('click', function(e) {
                var a = e.target && e.target.closest ? e.target.closest('a') : null;
                if (a) {
                  window.__lastAnchor = {
                    href: a.getAttribute('href') || '',
                    download: a.getAttribute('download') || ''
                  };
                }
              }, true);
              document.addEventListener('click', function(e) {
                var a = e.target && e.target.closest ? e.target.closest('a') : null;
                if (!a) return;
                var href = a.getAttribute('href') || '';
                if (href.indexOf('blob:') !== 0) return;
                e.preventDefault();
                e.stopPropagation();
                var filename = a.getAttribute('download') || 'download';
                window.__museFetchAndSend(href, filename);
              }, true);
              window.__museFetchAndSend = function(url, filename) {
                fetch(url, { credentials: 'include' }).then(function(r) {
                  if (!r.ok) throw new Error('HTTP ' + r.status);
                  return r.blob();
                }).then(function(blob) {
                  var reader = new FileReader();
                  reader.onloadend = function() {
                    var base64 = String(reader.result || '').split(',')[1] || '';
                    window.MuseDownloadBridge.onFileData(
                      base64, filename, blob.type || 'application/octet-stream');
                  };
                  reader.onerror = function() {
                    window.MuseDownloadBridge.onFileError('gagal membaca file');
                  };
                  reader.readAsDataURL(blob);
                }).catch(function(err) {
                  window.MuseDownloadBridge.onFileError(
                    String(err && err.message || err));
                });
              };
            })();
        """
    }

    /** Satu permintaan download yang menunggu izin tulis (Android 9 saja). */
    private data class DownloadRequest(
        val url: String,
        val userAgent: String,
        val contentDisposition: String,
        val mimetype: String,
    )
}

// Satu subclass per akun — WAJIB beda class, bukan activity-alias.
// Alasannya: MainActivity memakai FLAG_ACTIVITY_REORDER_TO_FRONT, dan
// Android mencocokkan activity yang sudah jalan lewat "real activity"
// (class target), bukan lewat alias. Kalau ketiga akun berbagi satu
// class MuseActivity, tap "Dhy" malah memajukan instance Elio yang
// sudah kebuka duluan — persis bug yang dilaporkan 1 Des 16:24.
// Dengan class beda, tiap akun dicocokkan ke instance-nya sendiri.
class MuseDhyActivity : MuseActivity()
class MuseElioActivity : MuseActivity()
class MuseMyonActivity : MuseActivity()
class MuseAcc04Activity : MuseActivity()
class MuseAcc05Activity : MuseActivity()
class MuseAcc06Activity : MuseActivity()
class MuseAcc07Activity : MuseActivity()
class MuseAcc08Activity : MuseActivity()
class MuseAcc09Activity : MuseActivity()
class MuseAcc10Activity : MuseActivity()
class MuseAcc11Activity : MuseActivity()
class MuseAcc12Activity : MuseActivity()
class MuseAcc13Activity : MuseActivity()
class MuseAcc14Activity : MuseActivity()
class MuseAcc15Activity : MuseActivity()
