package com.mapsbledisplay

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build

/**
 * Nur zum Ausprobieren der Oberflaeche: Der Emulator hat kein echtes Bluetooth
 * zum Geraet. In Debug-Builds auf dem Emulator erscheinen deshalb zwei
 * erfundene Geraete; in Release-Builds und auf echten Handys ist das aus.
 */
object Simulator {

    /** Adresse -> Signalstaerke. Lokal verwaltete Adressen, kein echtes Geraet. */
    val devices = listOf("02:00:00:00:3F:2A" to -48, "02:00:00:00:91:C7" to -77)

    fun isActive(context: Context): Boolean =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")

    fun isFake(context: Context, address: String): Boolean =
        isActive(context) && devices.any { it.first == address.uppercase() }
}
