package com.mapsbledisplay

/** Wie sich die App gegenueber einem gespeicherten Geraet verhaelt. */
enum class ConnectMode { AUTO, MANUAL, NEVER }

data class SavedDevice(
    val address: String,
    val name: String = "",
    val mode: ConnectMode = ConnectMode.AUTO,
    val lastUsed: Long = 0L
)

/**
 * Reine Logik der Geraeteliste (ohne Android, damit per JUnit testbar).
 * Speicherform: eine Zeile je Geraet, Felder durch Tab getrennt.
 */
object DeviceList {

    /** Kurze Kennung zum Unterscheiden: die letzten vier Stellen der Adresse. */
    fun shortId(address: String): String = address.replace(":", "").takeLast(4).uppercase()

    fun encode(devices: List<SavedDevice>): String = devices.joinToString("\n") {
        listOf(it.address, it.mode.name, it.lastUsed, clean(it.name)).joinToString("\t")
    }

    fun decode(text: String): List<SavedDevice> = text.split('\n').mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 4 || f[0].isBlank()) return@mapNotNull null
        SavedDevice(
            address = f[0].uppercase(),
            // Unbekannter Modus: lieber nicht von selbst verbinden
            mode = ConnectMode.values().firstOrNull { it.name == f[1] } ?: ConnectMode.MANUAL,
            lastUsed = f[2].toLongOrNull() ?: 0L,
            name = f[3]
        )
    }

    fun clean(name: String): String = name.replace('\t', ' ').replace('\n', ' ').trim()

    /**
     * Adressen, mit denen verbunden werden darf, die zuletzt benutzte zuerst.
     * [byUser] = der Nutzer hat selbst auf "Verbinden" getippt.
     */
    fun allowed(devices: List<SavedDevice>, byUser: Boolean): List<String> = devices
        .filter { it.mode == ConnectMode.AUTO || (byUser && it.mode == ConnectMode.MANUAL) }
        .sortedByDescending { it.lastUsed }
        .map { it.address }

    /** Aus den sichtbaren Adressen die bevorzugte erlaubte waehlen (oder null). */
    fun pick(devices: List<SavedDevice>, visible: Collection<String>, byUser: Boolean): String? {
        val seen = visible.map { it.uppercase() }.toSet()
        return allowed(devices, byUser).firstOrNull { it in seen }
    }
}
