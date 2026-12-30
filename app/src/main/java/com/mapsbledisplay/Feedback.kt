package com.mapsbledisplay

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast

/**
 * Oeffnet die Mail-App des Nutzers mit vorbereiteter Nachricht. Die App selbst
 * sendet nichts (keine Internet-Berechtigung); der Nutzer sieht den ganzen
 * Inhalt und schickt ihn selbst ab.
 */
object Feedback {

    private const val MAIL = "info@getdriveassistant.com"

    private const val PRIVACY_URL = "https://getdriveassistant.com/legal.html#app"

    /** Oeffnet die Datenschutzerklaerung im Browser des Nutzers (kein Internetzugriff der App). */
    fun openPrivacyPolicy(context: Context) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(
                context, context.getString(R.string.privacy_no_browser, PRIVACY_URL), Toast.LENGTH_LONG
            ).show()
        }
    }

    fun send(context: Context) {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val body = context.getString(
            R.string.feedback_body, version, Build.VERSION.RELEASE,
            "${Build.MANUFACTURER} ${Build.MODEL}"
        )
        val mail = Intent(
            Intent.ACTION_SENDTO,
            Uri.parse(
                "mailto:$MAIL?subject=" + Uri.encode("Drive Assistant Feedback") +
                    "&body=" + Uri.encode(body)
            )
        )
        try {
            context.startActivity(mail)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(
                context, context.getString(R.string.feedback_no_mail, MAIL), Toast.LENGTH_LONG
            ).show()
        }
    }
}
