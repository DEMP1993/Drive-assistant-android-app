package com.mapsbledisplay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * BLE-Central: scannt nach dem Drive Assistant (ESP32), verbindet sich und
 * schreibt Navi-Updates in die Charakteristik. Gefunden wird das Geraet
 * ueber die Service-UUID, nicht ueber den Namen.
 *
 * Als Singleton (object) implementiert, damit Activity UND
 * NotificationListenerService dieselbe Verbindung teilen.
 */
@SuppressLint("MissingPermission") // Berechtigungen werden in MainActivity geprueft
object BleManager {

    private const val TAG = "BleManager"

    val SERVICE_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    val NAV_CHAR_UUID: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
    val ICON_CHAR_UUID: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
    val MEDIA_CHAR_UUID: UUID = UUID.fromString("6e400004-b5a3-f393-e0a9-e50e24dcca9e")
    val CMD_CHAR_UUID: UUID = UUID.fromString("6e400005-b5a3-f393-e0a9-e50e24dcca9e")
    private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    const val DEVICE_NAME = "Drive Assistant"
    private const val SCAN_TIMEOUT_MS = 15_000L
    private const val PREFER_WAIT_MS = 2_000L
    private const val TEST_MS = 8_000L
    private const val LINK_CHECK_MS = 5_000L
    private const val CONNECT_TIMEOUT_MS = 10_000L

    enum class State { DISCONNECTED, SCANNING, CONNECTING, CONNECTED }

    private val _state = MutableStateFlow(State.DISCONNECTED)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _lastSent = MutableStateFlow<String?>(null)
    val lastSent: StateFlow<String?> = _lastSent.asStateFlow()

    private lateinit var appContext: Context
    private val adapter: BluetoothAdapter? by lazy {
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }

    private val _address = MutableStateFlow<String?>(null)
    /** Adresse des Geraets, mit dem gerade verbunden (oder verbunden wird). */
    val address: StateFlow<String?> = _address.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var navChar: BluetoothGattCharacteristic? = null
    private var iconChar: BluetoothGattCharacteristic? = null
    private var mediaChar: BluetoothGattCharacteristic? = null
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var scanning = false
    private var scanByUser = false
    private val seen = mutableSetOf<String>()

    // Schreib-Koaleszenz: nur den jeweils neuesten Wert senden
    private var pendingPayload: String? = null
    private var pendingIcon: ByteArray? = null
    private var pendingMedia: String? = null
    private var writeInFlight = false

    // Letzter Stand - wird nach einem (Re-)Connect nachgesendet, damit ein
    // zwischenzeitlich neu gestarteter ESP32 nicht leer bleibt.
    private var lastPayload: String? = null
    private var lastIcon: ByteArray? = null
    private var lastMedia: String? = null

    fun init(context: Context) {
        if (this::appContext.isInitialized) return
        appContext = context.applicationContext
        ContextCompat.registerReceiver(
            appContext, bluetoothState,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    /**
     * Beim Ausschalten von Bluetooth meldet Android die getrennte Verbindung
     * nicht zuverlaessig: selbst aufraeumen, sonst bliebe "Verbunden" stehen.
     * Beim Einschalten die Suche wieder anmelden (ausser der Nutzer hat
     * "Trennen" gewaehlt).
     */
    private val bluetoothState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> disconnect()
                BluetoothAdapter.STATE_ON -> BackgroundScan.ensure(appContext)
            }
        }
    }

    fun isBluetoothOn(): Boolean = adapter?.isEnabled == true

    // ---------------------------------------------------------------- Scan
    fun startScanAndConnect(byUser: Boolean = false) {
        if (_state.value == State.CONNECTED || scanning) return
        // Nur nach gespeicherten Geraeten suchen
        val wanted = DeviceRegistry.allowed(appContext, byUser)
        if (wanted.isEmpty()) return
        val scanner = adapter?.bluetoothLeScanner ?: run {
            Log.w(TAG, "Kein BluetoothLeScanner (Bluetooth aus?)")
            return
        }
        val filters = wanted.map {
            ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(SERVICE_UUID))
                .setDeviceAddress(it)
                .build()
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanning = true
        scanByUser = byUser
        seen.clear()
        _state.value = State.SCANNING
        scanner.startScan(filters, settings, scanCallback)
        Log.i(TAG, "Scan gestartet")

        main.removeCallbacks(scanTimeout)
        main.postDelayed(scanTimeout, SCAN_TIMEOUT_MS)
    }

    private val scanTimeout = Runnable {
            if (scanning) {
                stopScan()
                if (_state.value == State.SCANNING) _state.value = State.DISCONNECTED
                Log.i(TAG, "Scan-Timeout, nichts gefunden")
            }
    }

    /** Aus den bisher gesehenen Geraeten das bevorzugte nehmen. */
    private val connectBest = Runnable {
        if (!scanning) return@Runnable
        val best = DeviceList.pick(DeviceRegistry.all(appContext), seen, scanByUser)
        stopScan()
        _state.value = State.DISCONNECTED
        if (best != null) connectTo(best, scanByUser)
    }

    private fun stopScan() {
        main.removeCallbacks(scanTimeout)
        main.removeCallbacks(connectBest)
        if (!scanning) return
        scanning = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan: ${e.message}")
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!scanning) return
            val found = result.device.address.uppercase()
            if (!seen.add(found)) return
            Log.i(TAG, "Gefunden: $found")
            // Ist es das zuletzt benutzte, sofort verbinden; sonst kurz warten,
            // ob sich das bevorzugte noch meldet
            val preferred = DeviceRegistry.allowed(appContext, scanByUser).firstOrNull()
            if (found == preferred) main.post(connectBest)
            else if (seen.size == 1) main.postDelayed(connectBest, PREFER_WAIT_MS)
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Scan fehlgeschlagen: $errorCode")
            scanning = false
            _state.value = State.DISCONNECTED
        }
    }

    // ------------------------------------------------------------- Connect
    /**
     * Direkt zu einer bekannten Adresse verbinden (vom Hintergrund-Scan
     * gemeldet) - ohne eigenen Scan, funktioniert daher auch im Hintergrund.
     */
    fun connectTo(address: String, byUser: Boolean = false) {
        if (_state.value != State.DISCONNECTED) return
        if (!DeviceRegistry.mayConnect(appContext, address, byUser)) {
            Log.i(TAG, "$address ist nicht gespeichert oder gesperrt - ignoriert")
            return
        }
        retried = false
        open(address)
    }

    /** Verbindung beim Hinzufuegen, BEVOR das Geraet gespeichert ist. */
    fun connectForPairing(address: String) {
        disconnect()
        retried = false
        open(address)
    }

    private var retried = false

    /**
     * Ein Verbindungsversuch kann haengen (z. B. direkt nach dem Einschalten
     * von Bluetooth, das System gibt erst nach rund 40 s auf): frueher
     * abbrechen und einmal neu versuchen, danach uebernimmt die Suche.
     */
    private val connectTimeout = Runnable {
        if (_state.value != State.CONNECTING) return@Runnable
        val target = _address.value
        Log.w(TAG, "Verbindungsversuch haengt, Abbruch")
        disconnect()
        if (target != null && !retried) {
            retried = true
            open(target)
        } else {
            BackgroundScan.ensure(appContext)
        }
    }

    private fun open(address: String) {
        if (Simulator.isFake(appContext, address)) {
            stopScan()
            _address.value = address.uppercase()
            _state.value = State.CONNECTED
            DeviceRegistry.markUsed(appContext, address)
            return
        }
        val device = try {
            adapter?.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Ungueltige Adresse $address"); null
        } ?: return
        stopScan()
        Log.i(TAG, "Direktverbindung zu $address")
        connect(device)
    }

    private fun connect(device: BluetoothDevice) {
        if (gatt != null || _state.value == State.CONNECTING || _state.value == State.CONNECTED) {
            Log.i(TAG, "Verbindung laeuft bereits - zweiter Versuch ignoriert")
            return
        }
        _address.value = device.address.uppercase()
        _state.value = State.CONNECTING
        main.removeCallbacks(connectTimeout)
        main.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(appContext, false, gattCallback)
        }
    }

    /**
     * Sicherheitsnetz, solange "Verbunden" angezeigt wird: kennt das System die
     * Verbindung noch? Manche Abbrueche werden der App nicht gemeldet.
     */
    private val linkCheck = object : Runnable {
        override fun run() {
            val g = gatt ?: return
            val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val alive = isBluetoothOn() &&
                manager.getConnectionState(g.device, BluetoothProfile.GATT) ==
                BluetoothProfile.STATE_CONNECTED
            if (alive) {
                main.postDelayed(this, LINK_CHECK_MS)
            } else {
                Log.w(TAG, "Verbindung verloren, ohne Meldung vom System")
                disconnect()
            }
        }
    }

    fun disconnect() {
        stopScan()
        main.removeCallbacks(testEnd)
        main.removeCallbacks(linkCheck)
        main.removeCallbacks(connectTimeout)
        navChar = null
        iconChar = null
        mediaChar = null
        cmdChar = null
        writeInFlight = false
        pendingPayload = null
        pendingIcon = null
        pendingMedia = null
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
        _address.value = null
        _state.value = State.DISCONNECTED
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.i(TAG, "Verbunden, frage MTU an")
                    g.requestMtu(256)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.w(TAG, "Getrennt (status=$status)")
                    navChar = null
                    iconChar = null
                    mediaChar = null
                    cmdChar = null
                    writeInFlight = false
                    g.close()
                    if (gatt === g) gatt = null
                    _address.value = null
                    _state.value = State.DISCONNECTED
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            Log.i(TAG, "MTU = $mtu, starte Service-Discovery")
            g.discoverServices()
        }

        // Die Rueckmeldungen kommen auf Bluetooth-Threads; die Warteschlange
        // wird aber nur auf dem Haupt-Thread angefasst.
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post { if (gatt === g) ready(g) }
        }

        private fun ready(g: BluetoothGatt) {
            val service = g.getService(SERVICE_UUID)
            val ch = service?.getCharacteristic(NAV_CHAR_UUID)
            // Die Dienst-Kennung ist die des verbreiteten "Nordic UART Service".
            // Erst der Tasten-Kanal unterscheidet unser Geraet von fremden -
            // ohne ihn wird nichts gesendet.
            if (ch == null || service.getCharacteristic(CMD_CHAR_UUID) == null) {
                Log.e(TAG, "Kein Drive Assistant (Charakteristik fehlt)")
                disconnect()
                return
            }
            navChar = ch
            // optional (aeltere Firmware hat sie nicht)
            iconChar = service.getCharacteristic(ICON_CHAR_UUID)
            if (iconChar == null) Log.w(TAG, "Icon-Charakteristik nicht vorhanden (alte Firmware?)")
            mediaChar = service.getCharacteristic(MEDIA_CHAR_UUID)
            cmdChar = service.getCharacteristic(CMD_CHAR_UUID)
            if (mediaChar == null) Log.w(TAG, "Media-Charakteristik nicht vorhanden (alte Firmware?)")
            Log.i(TAG, "Bereit zum Senden")
            DeviceRegistry.markUsed(appContext, g.device.address)
            // Verbindung steht -> Vordergrund-Dienst haelt den Prozess, solange
            // sie besteht (No-Op, wenn er uns gerade selbst gestartet hat).
            DeviceService.start(appContext)
            // letzten Stand nachsenden (ESP32 koennte neu gestartet sein) - aber
            // nicht an ein Geraet, das noch nicht gespeichert ist
            if (CompanionPairing.inProgress) {
                pendingPayload = null
                pendingIcon = null
                pendingMedia = null
            } else {
                if (pendingPayload == null) pendingPayload = lastPayload?.let { navPayload(it) }
                if (pendingIcon == null && isOn(AppSettings.Feature.NAVIGATION)) pendingIcon = lastIcon
                if (pendingMedia == null) pendingMedia = lastMedia?.let { mediaPayload(it) }
            }
            // Tasten-Notifications abonnieren, BEVOR "verbunden" gemeldet wird:
            // wer darauf reagiert, sendet sofort, und waehrend eines Schreibens
            // lehnt Android das Abonnieren ab. flush() folgt nach dem
            // Descriptor-Write (onDescriptorWrite) bzw. sofort, wenn es
            // keine Kommando-Charakteristik gibt.
            val subscribing = subscribeCmd(g)
            _state.value = State.CONNECTED
            main.removeCallbacks(connectTimeout)
            main.removeCallbacks(linkCheck)
            main.postDelayed(linkCheck, LINK_CHECK_MS)
            if (!subscribing) flush()
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            main.post {
                if (gatt !== g) return@post
                writeInFlight = false
                if (pendingPayload != null || pendingIcon != null || pendingMedia != null) flush()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (gatt !== g) return@post
                writeInFlight = false
                Log.i(TAG, "Kommando-Notifications abonniert (status=$status)")
                flush()
            }
        }

        // Tasten-Kommando vom ESP32 (1 Byte: 'P' / 'N' / 'V')
        override fun onCharacteristicChanged(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray
        ) {
            if (c.uuid == CMD_CHAR_UUID && value.isNotEmpty()) {
                main.post { MediaWatcher.handleCommand(value[0]) }
            }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value ?: return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                c.uuid == CMD_CHAR_UUID && v.isNotEmpty()
            ) {
                main.post { MediaWatcher.handleCommand(v[0]) }
            }
        }
    }

    /** Abonniert die Kommando-Charakteristik; true = Descriptor-Write laeuft. */
    @Suppress("DEPRECATION")
    private fun subscribeCmd(g: BluetoothGatt): Boolean {
        val ch = cmdChar ?: return false
        g.setCharacteristicNotification(ch, true)
        val d = ch.getDescriptor(CCCD_UUID) ?: return false
        writeInFlight = true
        val ok: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(d)
        }
        if (!ok) writeInFlight = false
        return ok
    }

    // ---------------------------------------------------------------- Senden
    /** Sendet eine Navi-Anweisung (koalesziert: nur der neueste Wert zaehlt). */
    fun send(nav: NavData) = sendRaw(nav.toPayload())

    fun sendRaw(payload: String) {
        lastPayload = payload
        if (CompanionPairing.inProgress) return
        val out = navPayload(payload) ?: return
        main.removeCallbacks(testEnd) // echte Daten loesen den Testpfeil ab
        pendingPayload = out
        if (_state.value == State.CONNECTED) flush()
    }

    /**
     * Testpfeil zeigen. Er wird NICHT als letzter Stand gemerkt, sonst stuende
     * er nach jedem neuen Verbinden wieder da. [autoEnd]: nach ein paar
     * Sekunden von selbst wieder wegnehmen.
     */
    fun sendTest(autoEnd: Boolean = true) {
        if (_state.value != State.CONNECTED) return
        main.removeCallbacks(testEnd)
        pendingPayload = "turn-right|200 m|Test"
        pendingIcon = byteArrayOf('I'.code.toByte(), 0, 0) // Vektorpfeil zeigen
        flush()
        if (autoEnd) main.postDelayed(testEnd, TEST_MS)
    }

    /** Testpfeil wegnehmen: wieder der echte Stand bzw. der Warte-Bildschirm. */
    fun endTest() {
        main.removeCallbacks(testEnd)
        if (_state.value != State.CONNECTED) return
        resend()
    }

    /** Geaenderte Einstellungen sofort aufs Geraet bringen. */
    fun applySettings() {
        if (_state.value == State.CONNECTED) resend()
    }

    /** Den aktuellen echten Stand (nach Einstellungen) neu senden. */
    private fun resend() {
        val nav = navPayload(Replay.afterTest(lastPayload))
        pendingPayload = nav ?: Replay.CLEAR
        pendingIcon = lastIcon?.takeIf { nav != null } ?: byteArrayOf('I'.code.toByte(), 0, 0)
        pendingMedia = mediaPayload(lastMedia ?: Replay.NO_MUSIC)
        flush()
    }

    private fun isOn(feature: AppSettings.Feature) = AppSettings.isOn(appContext, feature)

    private fun navPayload(payload: String) = Replay.navigation(
        payload, isOn(AppSettings.Feature.NAVIGATION), isOn(AppSettings.Feature.NAV_END)
    )

    private fun mediaPayload(payload: String) =
        if (isOn(AppSettings.Feature.MUSIC)) payload else Replay.NO_MUSIC

    private val testEnd = Runnable { endTest() }

    /** Sendet die Manoever-Icon-Bitmap (Format siehe PROTOCOL.md). */
    fun sendIcon(data: ByteArray) {
        lastIcon = data
        if (CompanionPairing.inProgress || !isOn(AppSettings.Feature.NAVIGATION)) return
        pendingIcon = data
        if (_state.value == State.CONNECTED) flush()
    }

    /** Sendet den Media-Status ("state|title|artist", siehe PROTOCOL.md). */
    fun sendMedia(payload: String) {
        lastMedia = payload
        if (CompanionPairing.inProgress) return
        pendingMedia = mediaPayload(payload)
        if (_state.value == State.CONNECTED) flush()
    }

    /** Schreibt ausstehende Werte: erst Navi-Text, dann Icon, dann Media. */
    private fun flush() {
        if (writeInFlight) return
        val g = gatt ?: return

        pendingPayload?.let { payload ->
            val ch = navChar ?: return
            pendingPayload = null
            if (writeChar(g, ch, payload.toByteArray(Charsets.UTF_8))) {
                _lastSent.value = payload
            }
            return
        }
        pendingIcon?.let { data ->
            val ch = iconChar ?: run { pendingIcon = null; return }
            pendingIcon = null
            if (writeChar(g, ch, data)) return
        }
        pendingMedia?.let { payload ->
            val ch = mediaChar ?: run { pendingMedia = null; return }
            pendingMedia = null
            writeChar(g, ch, payload.toByteArray(Charsets.UTF_8))
        }
    }

    @Suppress("DEPRECATION")
    private fun writeChar(g: BluetoothGatt, ch: BluetoothGattCharacteristic, bytes: ByteArray): Boolean {
        writeInFlight = true
        val ok: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(
                ch, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ch.value = bytes
            g.writeCharacteristic(ch)
        }
        if (!ok) {
            writeInFlight = false
            Log.w(TAG, "writeCharacteristic abgelehnt")
        }
        return ok
    }
}
