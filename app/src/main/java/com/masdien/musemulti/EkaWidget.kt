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
        } catch (_: Exception) {
            // Widget tidak terpasang / launcher tidak mendukung:
            // abaikan, dashboard tidak boleh terganggu.
        }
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
