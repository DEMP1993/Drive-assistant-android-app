package com.mapsbledisplay

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mapsbledisplay.databinding.ActivityAddDeviceBinding
import com.mapsbledisplay.databinding.ItemFoundDeviceBinding
import kotlinx.coroutines.launch

/**
 * Neues Geraet hinzufuegen: eigene Suche mit Kennung und Signalstaerke,
 * System-Kopplung (ab Android 12), Testpfeil und Rueckfrage. Gespeichert wird
 * erst, wenn der Nutzer den Pfeil auf SEINEM Geraet gesehen hat.
 */
@SuppressLint("MissingPermission") // gesucht wird nur mit erteilter Berechtigung
class AddDeviceActivity : AppCompatActivity() {

    companion object {
        private const val CONNECT_TIMEOUT_MS = 12_000L

        fun start(context: Context) =
            context.startActivity(Intent(context, AddDeviceActivity::class.java))
    }

    private lateinit var b: ActivityAddDeviceBinding
    private val main = Handler(Looper.getMainLooper())
    private val rows = mutableMapOf<String, ItemFoundDeviceBinding>()
    private var scanning = false
    /** Adresse, die gerade gekoppelt/getestet wird. */
    private var candidate: String? = null
    private var dialog: AlertDialog? = null

    private val adapter: BluetoothAdapter?
        get() = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (Permissions.hasBle(this)) startScan()
        else b.tvHint.setText(R.string.perm_denied)
    }

    private val enableBtLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { if (it.resultCode == Activity.RESULT_OK) startScan() else b.tvHint.setText(R.string.bt_off) }

    private val pairLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val address = candidate ?: return@registerForActivityResult
        if (result.resultCode == Activity.RESULT_OK) connectAndTest(address) else abort(null)
    }

    private val connectTimeout = Runnable { abort(getString(R.string.add_connect_failed)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityAddDeviceBinding.inflate(layoutInflater)
        setContentView(b.root)
        applySystemBarInsets(b.root)
        BleManager.init(applicationContext)

        // Solange hier hinzugefuegt wird, verbindet nichts von selbst; eine
        // bestehende Verbindung wird getrennt (ein Geraet zur Zeit)
        CompanionPairing.begin()
        BleManager.disconnect()

        b.btnRescan.setOnClickListener { prepare() }
        b.btnClose.setOnClickListener { finish() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                BleManager.state.collect { onState(it) }
            }
        }
        prepare()
    }

    override fun onDestroy() {
        stopScan()
        main.removeCallbacksAndMessages(null)
        dialog?.dismiss()
        // Unbestaetigte Kopplung nicht liegen lassen
        candidate?.let { drop(it) }
        CompanionPairing.finish(this)
        BackgroundScan.ensure(this)
        super.onDestroy()
    }

    // --------------------------------------------------------------- Suchen
    private fun prepare() {
        when {
            Simulator.isActive(this) -> startScan()
            !Permissions.hasBle(this) -> permissionLauncher.launch(Permissions.requestable())
            adapter?.isEnabled != true ->
                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            else -> startScan()
        }
    }

    private fun startScan() {
        stopScan()
        rows.clear()
        b.list.removeAllViews()
        b.tvHint.setText(R.string.add_searching)
        if (Simulator.isActive(this)) {
            Simulator.devices.forEach { (address, rssi) -> show(address, rssi) }
            // weiter unten zusaetzlich echt suchen (virtuelles Bluetooth)
        }
        val scanner = adapter?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleManager.SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(listOf(filter), settings, scanCallback)
        scanning = true
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) { }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            // Auch fremde Geraete nutzen diese Dienst-Kennung: nach Name filtern
            if (result.scanRecord?.deviceName != BleManager.DEVICE_NAME) return
            show(result.device.address.uppercase(), result.rssi)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            b.tvHint.setText(R.string.add_scan_failed)
        }
    }

    private fun show(address: String, rssi: Int) {
        val row = rows.getOrPut(address) {
            ItemFoundDeviceBinding.inflate(layoutInflater, b.list, true).also { item ->
                item.tvName.text = DeviceRegistry.defaultName(this, address)
                item.root.setOnClickListener { choose(address) }
            }
        }
        b.tvHint.setText(R.string.add_choose)
        val saved = DeviceRegistry.get(this, address)
        row.root.isEnabled = saved == null
        row.root.alpha = if (saved == null) 1f else 0.5f
        val signal = getString(
            when {
                rssi >= -60 -> R.string.signal_near
                rssi >= -75 -> R.string.signal_medium
                else -> R.string.signal_far
            }
        )
        row.tvDetail.text =
            if (saved == null) "$address · $signal" else getString(R.string.add_already, address)
    }

    // ------------------------------------------------------------- Koppeln
    private fun choose(address: String) {
        if (candidate != null || DeviceRegistry.get(this, address) != null) return
        stopScan()
        candidate = address
        b.tvHint.setText(R.string.add_pairing)
        if (Simulator.isFake(this, address) || !CompanionPairing.isSupported(this) ||
            address in CompanionPairing.associatedAddresses(this) ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        ) {
            connectAndTest(address)
            return
        }
        CompanionPairing.start(
            this, address,
            onDialog = { pairLauncher.launch(IntentSenderRequest.Builder(it).build()) },
            onFailed = { abort(getString(R.string.pair_failed)) }
        )
    }

    private fun connectAndTest(address: String) {
        b.tvHint.setText(R.string.ble_connecting)
        main.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
        BleManager.connectForPairing(address)
    }

    private fun onState(state: BleManager.State) {
        val address = candidate ?: return
        if (state != BleManager.State.CONNECTED || BleManager.address.value != address) return
        if (dialog?.isShowing == true) return
        main.removeCallbacks(connectTimeout)
        // bleibt stehen, bis die Frage beantwortet ist
        BleManager.sendTest(autoEnd = false)
        dialog = AlertDialog.Builder(this)
            .setTitle(R.string.add_confirm_title)
            .setMessage(getString(R.string.add_confirm_body, DeviceList.shortId(address)))
            .setCancelable(false)
            .setPositiveButton(R.string.yes) { _, _ -> save(address) }
            .setNegativeButton(R.string.no) { _, _ -> abort(null); prepare() }
            .setNeutralButton(R.string.add_send_again, null)
            .show()
        // "Nochmal senden" soll den Dialog nicht schliessen
        dialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            BleManager.sendTest(autoEnd = false)
        }
    }

    private fun save(address: String) {
        DeviceRegistry.add(this, address)
        DeviceRegistry.markUsed(this, address)
        candidate = null
        CompanionPairing.finish(this)
        BleManager.endTest()
        BackgroundScan.start(this)
        // Die Verbindung steht schon: Vordergrund-Dienst uebernimmt
        DeviceService.start(this)
        Toast.makeText(this, R.string.pair_done, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun abort(message: String?) {
        main.removeCallbacks(connectTimeout)
        candidate?.let { drop(it) }
        candidate = null
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        b.tvHint.setText(R.string.add_choose)
    }

    private fun drop(address: String) {
        BleManager.disconnect()
        CompanionPairing.disassociate(this, address)
    }
}
