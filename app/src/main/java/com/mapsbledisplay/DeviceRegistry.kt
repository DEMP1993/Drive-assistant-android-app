package com.mapsbledisplay

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Die gespeicherten Drive Assistants. NUR diese werden verbunden; jede
 * Verbindung (Hintergrund-Scan, System-Kopplung, Knopf) prueft hier nach.
 * Die Liste bleibt auf dem Handy.
 */
object DeviceRegistry {

    private const val PREFS = "devices"
    private const val KEY_LIST = "list"
    private const val KEY_MIGRATED = "migrated"

    private val _changes = MutableStateFlow(0)
    /** Zaehlt bei jeder Aenderung hoch (fuer die Oberflaeche). */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(context: Context): List<SavedDevice> {
        val p = prefs(context)
        // Update von einer aelteren Version: die bestehende System-Kopplung
        // einmalig uebernehmen, damit niemand neu koppeln muss
        if (!p.getBoolean(KEY_MIGRATED, false)) {
            val old = CompanionPairing.associatedAddresses(context).map { SavedDevice(it) }
            p.edit().putBoolean(KEY_MIGRATED, true)
                .putString(KEY_LIST, DeviceList.encode(old)).apply()
        }
        return DeviceList.decode(p.getString(KEY_LIST, "").orEmpty())
    }

    fun get(context: Context, address: String): SavedDevice? =
        all(context).firstOrNull { it.address.equals(address, ignoreCase = true) }

    fun isEmpty(context: Context): Boolean = all(context).isEmpty()

    fun allowed(context: Context, byUser: Boolean): List<String> =
        if (!byUser && !AppSettings.isOn(context, AppSettings.Feature.AUTO_CONNECT)) emptyList()
        else DeviceList.allowed(all(context), byUser)

    fun mayConnect(context: Context, address: String, byUser: Boolean): Boolean =
        address.uppercase() in allowed(context, byUser)

    fun displayName(context: Context, device: SavedDevice): String =
        device.name.ifEmpty { defaultName(context, device.address) }

    fun defaultName(context: Context, address: String): String =
        context.getString(R.string.device_default_name, DeviceList.shortId(address))

    fun add(context: Context, address: String) {
        if (get(context, address) != null) return
        save(context, all(context) + SavedDevice(address.uppercase(), lastUsed = now()))
    }

    fun setMode(context: Context, address: String, mode: ConnectMode) =
        update(context, address) { it.copy(mode = mode) }

    fun rename(context: Context, address: String, name: String) =
        update(context, address) { it.copy(name = DeviceList.clean(name)) }

    fun markUsed(context: Context, address: String) =
        update(context, address) { it.copy(lastUsed = now()) }

    fun remove(context: Context, address: String) =
        save(context, all(context).filterNot { it.address.equals(address, ignoreCase = true) })

    private fun now() = System.currentTimeMillis()

    private fun update(context: Context, address: String, change: (SavedDevice) -> SavedDevice) =
        save(context, all(context).map {
            if (it.address.equals(address, ignoreCase = true)) change(it) else it
        })

    private fun save(context: Context, devices: List<SavedDevice>) {
        prefs(context).edit().putString(KEY_LIST, DeviceList.encode(devices)).apply()
        _changes.value++
    }
}
