package com.mapsbledisplay

/** Was nach einem Testpfeil (wieder) aufs Geraet gehoert (ohne Android, testbar). */
object Replay {

    /**
     * Der letzte echte Navi-Stand, sonst "clear" (Warte-Bildschirm). Ein "end"
     * wird nicht wiederholt: nach dem Test stuende sonst "Navigation beendet" da.
     */
    fun afterTest(lastPayload: String?): String =
        if (lastPayload == null || lastPayload.startsWith("end|")) CLEAR else lastPayload

    const val CLEAR = "clear||"
    const val NO_MUSIC = "none||"

    /** Navi-Stand nach Einstellungen: null = nicht senden. */
    fun navigation(payload: String, navigation: Boolean, navEnd: Boolean): String? = when {
        !navigation -> null
        !navEnd && payload.startsWith("end|") -> CLEAR
        else -> payload
    }
}
