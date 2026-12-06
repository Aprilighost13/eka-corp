package com.masdien.musemulti

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Penerus ketukan widget (v0.10). Template PendingIntent
 * widget harus menunjuk satu komponen eksplisit (template
 * implisit + FLAG_MUTABLE ditolak Android 14+ — itu sebabnya
 * widget v0.8/v0.9 tidak jalan), jadi semua ketukan masuk ke
 * sini membawa slotId sebagai extra isian (fill-in), lalu
 * diteruskan ke activity akun yang dituju.
 */
class WidgetTapActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val slotId = intent?.getStringExtra(EXTRA_SLOT)
        val slot = slotId?.let { AccountRegistry.slotById(it) }
        if (slot != null) {
            startActivity(
                Intent(this, slot.activity).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                },
            )
        } else {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }
        finish()
    }

    companion object {
        const val EXTRA_SLOT = "widget_slot"
    }
}
