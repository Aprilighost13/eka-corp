package com.masdien.musemulti

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java.io.File

/**
 * Widget layar utama (v0.8): daftar akun Eka Corp di home
 * screen Android — foto, nama, jabatan, dan jumlah belum
 * dibaca — urut paling sering dibuka (sama seperti dashboard).
 * Ketuk satu akun langsung membuka sesi akun itu.
 *
 * Isi daftar disediakan EkaWidgetService (RemoteViewsService)
 * karena daftarnya dinamis per akun. Data dibaca dari store
 * yang sama dengan dashboard (AccountStore / DashboardStore /
 * AccountRoleStore), jadi tidak ada sumber data kedua.
 */
class EkaWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        for (id in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_eka)
            val serviceIntent = Intent(context, EkaWidgetService::class.java).apply {
                // Data unik per instance widget supaya tiap widget
                // dapat factory-nya sendiri.
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                data = android.net.Uri.parse("eka://widget/$id")
            }
            views.setRemoteAdapter(R.id.widget_list, serviceIntent)
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)
            // Template klik item (v0.10): HARUS eksplisit ke
            // WidgetTapActivity — template implisit + FLAG_MUTABLE
            // ditolak Android 14+ (widget v0.8/v0.9 gagal jalan
            // karena ini). Factory hanya mengisi extra slotId per
            // item; WidgetTapActivity yang meneruskan ke sesi akun.
            val template = Intent(context, WidgetTapActivity::class.java)
            val pending = PendingIntent.getActivity(
                context,
                0,
                template,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            views.setPendingIntentTemplate(R.id.widget_list, pending)
            appWidgetManager.updateAppWidget(id, views)
        }
    }

    companion object {
        const val OPEN_ACTION = "com.ekacorp.muse.widget.OPEN"
    }
}

/** Penyuplai baris-baris daftar widget. */
class EkaWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        EkaWidgetFactory(applicationContext)
}

private class EkaWidgetFactory(
    private val context: Context,
) : RemoteViewsService.RemoteViewsFactory {

    private data class Row(
        val slotId: String,
        val name: String,
        val role: String,
        val unread: Int,
        val activity: Class<out MuseActivity>,
        /** Sisa token terakhir terbaca (v0.9, cermin dashboard);
         * -1 = belum pernah terbaca → bar token disembunyikan. */
        val tokenPct: Int,
        val tokenReset: String,
        val repliesToday: Int,
        val lastOpenedAt: Long,
    )

    // Snapshot data baris (v0.12): diganti UTUH secara atomik
    // oleh reload() — getViewAt tidak pernah membaca daftar
    // yang sedang berubah di tengah jalan.
    @Volatile
    private var rows: List<Row> = emptyList()
    private val reloadLock = Any()

    // Cache bitmap avatar per akun (kunci: slotId + nama +
    // waktu ubah file foto) — decode foto besar berulang kali
    // di getViewAt membuat launcher lama menampilkan baris
    // daur-ulang milik akun lain.
    private val avatarCache = HashMap<String, Pair<Long, Bitmap>>()

    override fun onCreate() = reload()

    override fun onDataSetChanged() = reload()

    override fun onDestroy() {
        rows = emptyList()
        avatarCache.clear()
    }

    /** Baca ulang akun + urutkan paling sering dibuka —
     * cerminan urutan dashboard (MainActivity.refresh). */
    private fun reload() {
        val newRows = AccountStore.load(context)
            .mapNotNull { (slotId, name) ->
                val slot = AccountRegistry.slotById(slotId) ?: return@mapNotNull null
                val stats = DashboardStore.getStats(context, slotId)
                val token = DashboardStore.getToken(context, slotId)
                Row(
                    slotId = slotId,
                    name = name,
                    role = AccountRoleStore.get(context, slotId),
                    unread = stats.unread,
                    activity = slot.activity,
                    tokenPct = token.remainingPct,
                    tokenReset = token.resetText,
                    repliesToday = stats.repliesToday,
                    lastOpenedAt = stats.lastOpenedAt,
                ) to stats
            }
            .sortedWith(
                compareByDescending<Pair<Row, DashboardStore.Stats>> {
                    it.second.openCount
                }.thenByDescending { it.second.lastOpenedAt },
            )
            .map { it.first }
        synchronized(reloadLock) { rows = newRows }
    }

    override fun getCount(): Int = rows.size

    /** Avatar baris ini, dari cache bila foto & nama tidak
     * berubah sejak terakhir dibuat. */
    private fun avatarFor(row: Row): Bitmap {
        val photoFile = File(
            File(context.filesDir, "account_photos"),
            "${row.slotId}.jpg",
        )
        val mtime = if (photoFile.exists()) photoFile.lastModified() else 0L
        val key = "${row.slotId}|${row.name}"
        val cached = avatarCache[key]
        if (cached != null && cached.first == mtime) return cached.second
        val bmp = widgetAvatarBitmap(context, row.slotId, row.name)
        avatarCache[key] = mtime to bmp
        return bmp
    }

    override fun getViewAt(position: Int): RemoteViews {
        // Satu snapshot untuk seluruh baris: foto, nama, dan
        // jabatan SELALU dari akun yang sama.
        val snapshot = rows
        val views = RemoteViews(context.packageName, R.layout.widget_eka_item)
        val row = snapshot.getOrNull(position)
        if (row == null) {
            // Posisi di luar snapshot (data baru saja berubah):
            // tampilkan baris kosong, jangan baris akun lain.
            views.setTextViewText(R.id.widget_name, "")
            views.setTextViewText(R.id.widget_role, "")
            views.setTextViewText(R.id.widget_unread, "")
            views.setTextViewText(R.id.widget_meta, "")
            views.setViewVisibility(R.id.widget_token_row, View.GONE)
            return views
        }
        views.setImageViewBitmap(R.id.widget_avatar, avatarFor(row))
        views.setTextViewText(R.id.widget_name, row.name)
        views.setTextViewText(R.id.widget_role, row.role)
        views.setTextViewText(
            R.id.widget_unread,
            if (row.unread > 0) "● ${row.unread}" else "",
        )
        // Bar sisa token (v0.9): nilai sinkron terakhir, sama
        // seperti kartu dashboard. Belum terbaca → bar disembunyikan.
        if (row.tokenPct >= 0) {
            views.setViewVisibility(R.id.widget_token_row, View.VISIBLE)
            views.setProgressBar(R.id.widget_token_bar, 100, row.tokenPct, false)
            views.setTextViewText(R.id.widget_token_pct, "${row.tokenPct}% sisa")
            views.setTextColor(
                R.id.widget_token_pct,
                when {
                    row.tokenPct > 50 -> Color.rgb(0x63, 0xE0, 0x8F)
                    row.tokenPct >= 20 -> Color.rgb(0xE0, 0x8A, 0x3B)
                    else -> Color.rgb(0xE0, 0x5A, 0x4F)
                },
            )
        } else {
            views.setViewVisibility(R.id.widget_token_row, View.GONE)
            views.setProgressBar(R.id.widget_token_bar, 100, 0, false)
            views.setTextViewText(R.id.widget_token_pct, "")
        }
        // Baris aktivitas: reset token • balasan hari ini •
        // terakhir dibuka — ringkasan "chat terakhir" versi
        // data yang memang tersimpan (cuplikan isi chat tidak
        // disimpan aplikasi).
        val meta = buildList {
            if (row.tokenReset.isNotEmpty()) add(row.tokenReset)
            if (row.repliesToday > 0) add("${row.repliesToday} balasan hari ini")
            val opened = relativeOpenedText(row.lastOpenedAt)
            if (opened.isNotEmpty()) add(opened)
        }.joinToString(" • ")
        views.setTextViewText(R.id.widget_meta, meta)
        // Isian per item (v0.10): hanya extra slotId — komponen
        // tujuan sudah dikunci template ke WidgetTapActivity.
        val fillIn = Intent().apply {
            putExtra(WidgetTapActivity.EXTRA_SLOT, row.slotId)
        }
        views.setOnClickFillInIntent(R.id.widget_root, fillIn)
        return views
    }

    /** "dibuka 2 jam lalu" dst. dari lastOpenedAt; "" bila
     * akun belum pernah dibuka. */
    private fun relativeOpenedText(ts: Long): String {
        if (ts <= 0) return ""
        val mins = (System.currentTimeMillis() - ts) / 60000
        return when {
            mins < 1 -> "baru saja dibuka"
            mins < 60 -> "dibuka $mins mnt lalu"
            mins < 60 * 24 -> "dibuka ${mins / 60} jam lalu"
            else -> "dibuka ${mins / (60 * 24)} hari lalu"
        }
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    // ID STABIL per akun (v0.12): sebelumnya ID = posisi dan
    // hasStableIds=false — begitu urutan berubah (akun dibuka
    // -> urutan paling-sering-dibuka bergeser), launcher memakai
    // ulang tampilan baris berdasarkan posisi dan foto/nama bisa
    // tertukar antar akun. ID dari slotId membuat tiap baris
    // tetap menempel pada akunnya ke mana pun ia bergeser.
    override fun getItemId(position: Int): Long =
        rows.getOrNull(position)?.slotId?.hashCode()?.toLong()
            ?: position.toLong()

    override fun hasStableIds(): Boolean = true
}

/** Minta semua widget yang terpasang menggambar ulang
 * daftarnya (dipanggil dashboard tiap refresh). */
object EkaWidget {
    fun notifyWidgetsChanged(context: Context) {
        try {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, EkaWidgetProvider::class.java),
            )
            if (ids.isNotEmpty()) {
                manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
            }
            // Widget fokus (v0.13) dirender statis: gambar ulang
            // penuh tiap ada perubahan.
            val focusIds = manager.getAppWidgetIds(
                ComponentName(context, EkaFocusWidgetProvider::class.java),
            )
            if (focusIds.isNotEmpty()) {
                val views = buildFocusWidgetViews(context)
                for (id in focusIds) manager.updateAppWidget(id, views)
            }
        } catch (_: Exception) {
            // Widget tidak terpasang / launcher tidak mendukung:
            // abaikan, dashboard tidak boleh terganggu.
        }
    }
}

/**
 * Widget fokus (v0.13): opsi widget KEDUA — khusus SATU akun
 * dengan aktivitas chat paling baru. Isinya: foto besar,
 * nama, jabatan, sisa token, status (⏳ minta persetujuan /
 * 💭 sedang menjawab / ✓ selesai menjawab + waktunya), dan
 * cuplikan chat terakhirnya. Ketuk untuk membuka akun itu.
 *
 * Dirender statis (bukan daftar koleksi): satu kartu utuh,
 * jadi foto, nama, status, dan tujuan kliknya tidak bisa
 * tertukar. Akun yang ditampilkan dipilih dari aktivitas
 * paling baru (balasan terakhir selesai, atau terakhir dibuka
 * bila belum ada balasan tercatat).
 *
 * Batas Android: foto widget selalu gambar DIAM — RemoteViews
 * tidak bisa memutar animasi, jadi foto profil yang bergerak
 * pun tampil diam di widget.
 */
class EkaFocusWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildFocusWidgetViews(context))
        }
    }
}

/** Render widget fokus untuk akun terakhir beraktivitas. */
private fun buildFocusWidgetViews(context: Context): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.widget_eka_focus)
    data class FocusData(
        val slotId: String,
        val name: String,
        val role: String,
        val unread: Int,
        val tokenPct: Int,
        val tokenReset: String,
        val repliesToday: Int,
        val lastOpenedAt: Long,
        val lastReplyAt: Long,
        val snippet: String,
        val generatingSince: Long,
        val approvalPending: Boolean,
        val vmText: String,
        val sessionExpired: Boolean,
        val email: String,
        val slotIndex: Int,
    )
    val acc = AccountStore.load(context)
        .mapNotNull { (slotId, name) ->
            val slot = AccountRegistry.slotById(slotId) ?: return@mapNotNull null
            val stats = DashboardStore.getStats(context, slotId)
            val lastReply = DashboardStore.getLastReply(context, slotId)
            val token = DashboardStore.getToken(context, slotId)
            val acct = DashboardStore.getAccountInfo(context, slotId)
            // Teks VM sama seperti Detail dashboard: "state • nama".
            val vmText = when {
                acct.vmState.isEmpty() -> ""
                acct.vmName.isNotEmpty() &&
                    !acct.vmName.equals(acct.vmState, ignoreCase = true) ->
                    "${acct.vmState} • ${acct.vmName}"
                else -> acct.vmState
            }
            FocusData(
                slotId = slotId,
                name = name,
                role = AccountRoleStore.get(context, slotId),
                unread = stats.unread,
                tokenPct = token.remainingPct,
                tokenReset = token.resetText,
                repliesToday = stats.repliesToday,
                lastOpenedAt = stats.lastOpenedAt,
                lastReplyAt = lastReply?.first ?: 0L,
                snippet = lastReply?.second ?: "",
                generatingSince = DashboardStore.getGeneratingSince(context, slotId),
                approvalPending = ApprovalStore.isPending(context, slotId),
                vmText = vmText,
                sessionExpired = acct.sessionExpired,
                email = AccountEmailStore.get(context, slotId),
                slotIndex = AccountRegistry.slots.indexOf(slot),
            )
        }
        .maxByOrNull { maxOf(it.lastReplyAt, it.lastOpenedAt) }
    if (acc == null) {
        views.setTextViewText(R.id.focus_name, "Eka Corp")
        views.setTextViewText(R.id.focus_role, "")
        views.setTextViewText(R.id.focus_status, "Belum ada akun")
        views.setTextViewText(R.id.focus_snippet, "")
        views.setTextViewText(R.id.focus_vm, "")
        views.setTextViewText(R.id.focus_meta, "")
        return views
    }
    views.setImageViewBitmap(
        R.id.focus_avatar,
        widgetAvatarBitmap(context, acc.slotId, acc.name),
    )
    views.setTextViewText(R.id.focus_name, acc.name)
    val sub = buildList {
        if (acc.role.isNotEmpty()) add(acc.role)
        if (acc.tokenPct >= 0) add("Token ${acc.tokenPct}% sisa")
        if (acc.tokenReset.isNotEmpty()) add(acc.tokenReset)
        if (acc.unread > 0) add("${acc.unread} belum dibaca")
    }.joinToString(" • ")
    views.setTextViewText(R.id.focus_role, sub)
    val now = System.currentTimeMillis()
    val generatingFresh = acc.generatingSince > 0 &&
        now - acc.generatingSince <= 10 * 60 * 1000L
    val status: String
    val statusColor: Int
    when {
        acc.approvalPending -> {
            status = "⏳ Minta persetujuan — ketuk untuk meninjau"
            statusColor = Color.rgb(0xE0, 0x8A, 0x3B)
        }
        generatingFresh -> {
            status = "💭 Sedang menjawab…"
            statusColor = Color.rgb(0x63, 0xE0, 0x8F)
        }
        acc.lastReplyAt > 0 -> {
            status = "✓ Selesai menjawab • ${focusRelativeText(acc.lastReplyAt)}"
            statusColor = Color.rgb(0x8F, 0xA8, 0x9A)
        }
        acc.lastOpenedAt > 0 -> {
            status = "Terakhir dibuka ${focusRelativeText(acc.lastOpenedAt)}"
            statusColor = Color.rgb(0x8F, 0xA8, 0x9A)
        }
        else -> {
            status = "Belum ada aktivitas"
            statusColor = Color.rgb(0x8F, 0xA8, 0x9A)
        }
    }
    views.setTextViewText(R.id.focus_status, status)
    views.setTextColor(R.id.focus_status, statusColor)
    views.setTextViewText(
        R.id.focus_snippet,
        if (acc.snippet.isNotEmpty()) "“${acc.snippet}”" else "",
    )
    // Baris VM (v0.14): mesin sesi akun ini + peringatan bila
    // sesinya kedaluwarsa.
    val vmLine = buildList {
        if (acc.vmText.isNotEmpty()) add("🖥 ${acc.vmText}")
        if (acc.sessionExpired) add("⚠ sesi kedaluwarsa")
    }.joinToString(" • ")
    views.setTextViewText(R.id.focus_vm, vmLine)
    // Baris meta (v0.14): email, aktivitas hari ini, terakhir dibuka.
    val metaLine = buildList {
        if (acc.email.isNotEmpty()) add(acc.email)
        if (acc.repliesToday > 0) add("${acc.repliesToday} balasan hari ini")
        if (acc.lastOpenedAt > 0) {
            add("dibuka ${focusRelativeText(acc.lastOpenedAt)}")
        }
    }.joinToString(" • ")
    views.setTextViewText(R.id.focus_meta, metaLine)
    // PendingIntent khusus widget fokus (requestCode 1000+slot
    // supaya tidak menimpa PendingIntent widget daftar —
    // kesetaraan PendingIntent mengabaikan extra).
    val tapIntent = Intent(context, WidgetTapActivity::class.java).apply {
        putExtra(WidgetTapActivity.EXTRA_SLOT, acc.slotId)
    }
    val tapPending = PendingIntent.getActivity(
        context,
        1000 + acc.slotIndex,
        tapIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    views.setOnClickPendingIntent(R.id.focus_root, tapPending)
    return views
}

/** "baru saja", "5 mnt lalu", "2 jam lalu", "3 hari lalu". */
private fun focusRelativeText(ts: Long): String {
    if (ts <= 0) return ""
    val mins = (System.currentTimeMillis() - ts) / 60000
    return when {
        mins < 1 -> "baru saja"
        mins < 60 -> "$mins mnt lalu"
        mins < 60 * 24 -> "${mins / 60} jam lalu"
        else -> "${mins / (60 * 24)} hari lalu"
    }
}

/** Bitmap bulat 96px untuk baris widget: foto akun bila ada;
 * selain itu huruf pertama nama di atas lingkaran aksen.
 * (Padanan kecil pillAvatarBitmap di MuseActivity untuk
 * RemoteViews, yang hanya bisa menerima Bitmap jadi.) */
private fun widgetAvatarBitmap(context: Context, slotId: String, name: String): Bitmap {
    val size = 96
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val photoFile = File(File(context.filesDir, "account_photos"), "$slotId.jpg")
    val photoBmp = if (photoFile.exists()) {
        try {
            // Perkecil saat decode (v0.12): foto asli bisa ribuan
            // piksel — decode penuh di jalur widget lambat dan
            // membuat baris basi tampil lebih lama.
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(photoFile.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 192 &&
                bounds.outHeight / (sample * 2) >= 192
            ) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                photoFile.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        } catch (_: Exception) {
            null
        }
    } else {
        null
    }
    if (photoBmp != null) {
        val shader = BitmapShader(photoBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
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
        paint.color = Color.rgb(0x63, 0xE0, 0x8F)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0x12, 0x1C, 0x1B)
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
