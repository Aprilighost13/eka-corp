package com.masdien.musemulti

/**
 * Daftar slot akun. Satu slot = satu proses + satu data directory
 * WebView sendiri, jadi cookie/session tidak saling timpa.
 *
 * Slot TIDAK bisa dibuat sambil jalan — proses Android hanya bisa
 * dideklarasikan di Manifest. Makanya build ini menyiapkan 15 slot:
 * 3 slot pertama memakai suffix lama (acc_dhy / acc_elio / acc_myon)
 * supaya sesi yang sudah login di v0.1/v0.2 tidak hilang; slot 4-15
 * untuk akun tambahan. Kalau suatu hari butuh lebih dari 15, tambah
 * slot di sini + di Manifest + satu subclass di MuseActivity.kt.
 */
object AccountRegistry {

    data class Slot(
        val id: String,
        val defaultName: String,
        val activity: Class<out MuseActivity>,
    )

    val slots = listOf(
        Slot("acc_dhy", "Dhy", MuseDhyActivity::class.java),
        Slot("acc_elio", "Elio", MuseElioActivity::class.java),
        Slot("acc_myon", "Myon", MuseMyonActivity::class.java),
        Slot("acc_04", "Akun 4", MuseAcc04Activity::class.java),
        Slot("acc_05", "Akun 5", MuseAcc05Activity::class.java),
        Slot("acc_06", "Akun 6", MuseAcc06Activity::class.java),
        Slot("acc_07", "Akun 7", MuseAcc07Activity::class.java),
        Slot("acc_08", "Akun 8", MuseAcc08Activity::class.java),
        Slot("acc_09", "Akun 9", MuseAcc09Activity::class.java),
        Slot("acc_10", "Akun 10", MuseAcc10Activity::class.java),
        Slot("acc_11", "Akun 11", MuseAcc11Activity::class.java),
        Slot("acc_12", "Akun 12", MuseAcc12Activity::class.java),
        Slot("acc_13", "Akun 13", MuseAcc13Activity::class.java),
        Slot("acc_14", "Akun 14", MuseAcc14Activity::class.java),
        Slot("acc_15", "Akun 15", MuseAcc15Activity::class.java),
    )

    fun slotById(id: String): Slot? = slots.firstOrNull { it.id == id }
}
