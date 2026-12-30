package com.mapsbledisplay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.PackageInfoCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.mapsbledisplay.AppSettings.Feature
import com.mapsbledisplay.databinding.ActivitySettingsBinding

/** Einstellungen: einzelne Funktionen erlauben oder abschalten. */
class SettingsActivity : AppCompatActivity() {

    companion object {
        fun start(context: Context) =
            context.startActivity(Intent(context, SettingsActivity::class.java))
    }

    private lateinit var b: ActivitySettingsBinding
    private lateinit var switches: Map<Feature, MaterialSwitch>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        applySystemBarInsets(b.root)
        BleManager.init(applicationContext)

        val info = packageManager.getPackageInfo(packageName, 0)
        b.tvVersion.text = getString(
            R.string.app_version, info.versionName, PackageInfoCompat.getLongVersionCode(info)
        )

        switches = mapOf(
            Feature.NAVIGATION to b.swNavigation,
            Feature.MUSIC to b.swMusic,
            Feature.NAV_END to b.swNavEnd,
            Feature.AUTO_CONNECT to b.swAutoConnect,
            Feature.BACKGROUND to b.swBackground
        )
        switches.forEach { (feature, view) ->
            view.isChecked = AppSettings.isOn(this, feature)
            view.setOnCheckedChangeListener { _, on -> change(feature, on) }
        }

        b.btnAllOn.setOnClickListener { switches.values.forEach { it.isChecked = true } }
        b.btnDevices.setOnClickListener { DevicesActivity.start(this) }
        b.btnSystem.setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
        }
        b.btnClose.setOnClickListener { finish() }
    }

    private fun change(feature: Feature, on: Boolean) {
        AppSettings.set(this, feature, on)
        when (feature) {
            Feature.AUTO_CONNECT, Feature.BACKGROUND -> {
                BackgroundScan.ensure(this)
                CompanionPairing.ensureObserving(this)
            }
            else -> BleManager.applySettings()
        }
    }
}
