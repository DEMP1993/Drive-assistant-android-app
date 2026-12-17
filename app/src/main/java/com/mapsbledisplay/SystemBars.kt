package com.mapsbledisplay

import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Ab targetSdk 35 zeichnet Android jede App randlos (edge-to-edge).
 * Damit nichts unter Status- oder Navigationsleiste verschwindet, bekommt
 * die Wurzel-View die Leisten- und Kamera-Aussparung als Innenabstand.
 * Aufruf direkt nach setContentView().
 */
fun ComponentActivity.applySystemBarInsets(root: View) {
    enableEdgeToEdge()
    val base = intArrayOf(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        v.updatePadding(
            left = base[0] + bars.left,
            top = base[1] + bars.top,
            right = base[2] + bars.right,
            bottom = base[3] + bars.bottom,
        )
        insets
    }
}
