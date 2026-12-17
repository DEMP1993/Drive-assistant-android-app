package com.mapsbledisplay

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.mapsbledisplay.databinding.ActivityDevicesBinding
import com.mapsbledisplay.databinding.ItemDeviceBinding
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** "Meine Geraete": Liste, Verbindungsart, verbinden, umbenennen, loeschen. */
class DevicesActivity : AppCompatActivity() {

    companion object {
        fun start(context: Context) =
            context.startActivity(Intent(context, DevicesActivity::class.java))
    }

    private lateinit var b: ActivityDevicesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityDevicesBinding.inflate(layoutInflater)
        setContentView(b.root)
        applySystemBarInsets(b.root)
        BleManager.init(applicationContext)

        b.btnAdd.setOnClickListener { AddDeviceActivity.start(this) }
        b.btnClose.setOnClickListener { finish() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    BleManager.state, BleManager.address, DeviceRegistry.changes
                ) { _, _, _ -> }.collect { render() }
            }
        }
    }

    private fun render() {
        val devices = DeviceRegistry.all(this)
        b.tvEmpty.isVisible = devices.isEmpty()
        b.list.removeAllViews()
        devices.forEach { addRow(it) }
    }

    private fun addRow(device: SavedDevice) {
        val row = ItemDeviceBinding.inflate(layoutInflater, b.list, true)
        val address = device.address
        val current = BleManager.address.value == address
        val connected = current && BleManager.state.value == BleManager.State.CONNECTED

        row.tvName.text = DeviceRegistry.displayName(this, device)
        row.tvDetail.text = getString(R.string.device_id, DeviceList.shortId(address), address)
        row.tvStatus.text = when {
            connected -> getString(R.string.ble_connected)
            current -> getString(R.string.ble_connecting)
            device.lastUsed > 0 -> getString(
                R.string.device_last_used,
                DateUtils.getRelativeTimeSpanString(device.lastUsed)
            )
            else -> getString(R.string.device_never_used)
        }

        row.modeGroup.check(
            when (device.mode) {
                ConnectMode.AUTO -> R.id.modeAuto
                ConnectMode.MANUAL -> R.id.modeManual
                ConnectMode.NEVER -> R.id.modeNever
            }
        )
        row.modeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) setMode(address, when (id) {
                R.id.modeAuto -> ConnectMode.AUTO
                R.id.modeManual -> ConnectMode.MANUAL
                else -> ConnectMode.NEVER
            })
        }

        row.btnConnect.setText(if (current) R.string.btn_disconnect else R.string.btn_connect_short)
        row.btnConnect.isEnabled = device.mode != ConnectMode.NEVER
        row.btnConnect.setOnClickListener {
            if (current) DeviceService.stop(this) else connect(address)
        }
        row.btnRename.setOnClickListener { rename(device) }
        row.btnDelete.setOnClickListener { confirmDelete(device) }
    }

    private fun setMode(address: String, mode: ConnectMode) {
        if (mode == ConnectMode.NEVER && BleManager.address.value == address) BleManager.disconnect()
        DeviceRegistry.setMode(this, address, mode)
        syncSystem()
    }

    /** Hintergrund-Scan und System-Kopplung an die Liste anpassen. */
    private fun syncSystem() {
        BackgroundScan.ensure(this)
        CompanionPairing.ensureObserving(this)
    }

    private fun connect(address: String) {
        if (!BleManager.isBluetoothOn() && !Simulator.isFake(this, address)) {
            Toast.makeText(this, R.string.bt_off, Toast.LENGTH_SHORT).show()
            return
        }
        BleManager.disconnect()
        BackgroundScan.start(this)
        BleManager.connectTo(address, byUser = true)
    }

    private fun rename(device: SavedDevice) {
        val input = EditText(this).apply {
            setText(DeviceRegistry.displayName(this@DevicesActivity, device))
            setSingleLine()
            selectAll()
        }
        val margin = (24 * resources.displayMetrics.density).toInt()
        val frame = FrameLayout(this).apply {
            setPadding(margin, 0, margin, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.device_rename)
            .setView(frame)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                DeviceRegistry.rename(this, device.address, input.text.toString())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(device: SavedDevice) {
        AlertDialog.Builder(this)
            .setTitle(R.string.device_delete)
            .setMessage(
                getString(R.string.device_delete_body, DeviceRegistry.displayName(this, device))
            )
            .setPositiveButton(R.string.device_delete) { _, _ -> delete(device.address) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun delete(address: String) {
        if (BleManager.address.value == address) BleManager.disconnect()
        CompanionPairing.disassociate(this, address)
        DeviceRegistry.remove(this, address)
        syncSystem()
    }
}
