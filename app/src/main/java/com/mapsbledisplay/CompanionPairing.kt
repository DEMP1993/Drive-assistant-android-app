package com.mapsbledisplay

import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * Einmalige Kopplung ueber den Companion Device Manager (ab Android 12).
 *
 * Warum: Den eigenen Hintergrund-Scan ([BackgroundScan]) haelt z. B. HyperOS
 * schon ~40 s nach dem Verlassen der App an ("Suspended") - das Einschalten
 * des Geraets weckt die App dann nicht mehr. Nach der Kopplung sucht ANDROID
 * SELBST nach dem Drive Assistant und startet die App ueber den
 * [DevicePresenceService], sobald er auftaucht. Gekoppelte Apps bekommen
 * ausserdem Hintergrund-Ausnahmen (Akku, Vordergrund-Dienst-Start).
 *
 * Wichtig: Die Firmware advertised nur, solange sie NICHT verbunden ist. Vor
 * dem Koppeln muss eine bestehende Verbindung daher getrennt werden.
 */
object CompanionPairing {

    private const val TAG = "CompanionPairing"

    /**
     * true, solange der System-Kopplungsdialog laeuft. Auto-Verbinden ist dann
     * gesperrt - eine Verbindung wuerde das Advertising stoppen und der Dialog
     * faende das Geraet nicht.
     */
    @Volatile
    var inProgress = false
        private set

    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    private fun cdm(context: Context): CompanionDeviceManager? =
        context.getSystemService(CompanionDeviceManager::class.java)

    /** MAC-Adressen aller System-Kopplungen (Grossbuchstaben). */
    fun associatedAddresses(context: Context): List<String> {
        if (!isSupported(context)) return emptyList()
        val mgr = cdm(context) ?: return emptyList()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mgr.myAssociations.mapNotNull { it.deviceMacAddress?.toString() }
            } else {
                @Suppress("DEPRECATION")
                mgr.associations.toList()
            }.map { it.uppercase() }
        } catch (e: Exception) {
            Log.w(TAG, "Kopplungen nicht lesbar: ${e.message}")
            emptyList()
        }
    }

    /** System-Kopplung eines geloeschten Geraets aufheben. */
    fun disassociate(context: Context, address: String) {
        if (address.uppercase() !in associatedAddresses(context)) return
        try {
            @Suppress("DEPRECATION")
            cdm(context)?.disassociate(address)
        } catch (e: Exception) {
            Log.w(TAG, "disassociate: ${e.message}")
        }
    }

    /**
     * Beim System anmelden, auf welche Geraete es achten soll: nur die auf
     * "automatisch" gestellten. Mehrfachaufruf ist unschaedlich.
     */
    fun ensureObserving(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val auto =
            if (AppSettings.isOn(context, AppSettings.Feature.BACKGROUND))
                DeviceRegistry.allowed(context, byUser = false)
            else emptyList()
        for (address in associatedAddresses(context)) {
            try {
                @Suppress("DEPRECATION")
                if (address in auto) cdm(context)?.startObservingDevicePresence(address)
                else cdm(context)?.stopObservingDevicePresence(address)
            } catch (e: Exception) {
                Log.w(TAG, "Praesenz-Beobachtung $address: ${e.message}")
            }
        }
    }

    /**
     * Koppelt genau das Geraet mit [address]. [onDialog] bekommt den System-Dialog (IntentSender)
     * und muss ihn per ActivityResult-Launcher anzeigen; danach [finish] aufrufen.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    fun start(
        context: Context,
        address: String,
        onDialog: (IntentSender) -> Unit,
        onFailed: (String) -> Unit
    ) {
        val mgr = cdm(context) ?: return onFailed("CompanionDeviceManager fehlt")

        val filter = BluetoothLeDeviceFilter.Builder()
            .setScanFilter(
                ScanFilter.Builder()
                    .setServiceUuid(ParcelUuid(BleManager.SERVICE_UUID))
                    .setDeviceAddress(address)
                    .build()
            )
            .build()
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(true)
            .build()

        val callback = object : CompanionDeviceManager.Callback() {
            // Android 12: Dialog kommt hier an
            @Deprecated("Deprecated in Java")
            override fun onDeviceFound(intentSender: IntentSender) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onDialog(intentSender)
            }

            // Android 13+
            override fun onAssociationPending(intentSender: IntentSender) = onDialog(intentSender)

            @RequiresApi(Build.VERSION_CODES.TIRAMISU) // wird erst ab Android 13 aufgerufen
            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                Log.i(TAG, "Gekoppelt: ${associationInfo.deviceMacAddress}")
            }

            override fun onFailure(error: CharSequence?) {
                Log.w(TAG, "Kopplung fehlgeschlagen: $error")
                onFailed(error?.toString() ?: "")
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mgr.associate(request, context.mainExecutor, callback)
            } else {
                @Suppress("DEPRECATION")
                mgr.associate(request, callback, null)
            }
            Log.i(TAG, "Kopplung gestartet")
        } catch (e: Exception) {
            onFailed(e.message ?: "")
        }
    }

    /** Geraet hinzufuegen beginnt: kein automatisches Verbinden, bis [finish]. */
    fun begin() {
        inProgress = true
    }

    /** Hinzufuegen beendet: Sperre aufheben, beobachten. */
    fun finish(context: Context) {
        inProgress = false
        ensureObserving(context)
    }
}
