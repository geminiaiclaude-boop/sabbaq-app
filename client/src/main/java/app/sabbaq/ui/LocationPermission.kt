package app.sabbaq.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat

/**
 * After the system's «don't ask again» the permission request answers at once with no dialog, so pressing the button
 * again did nothing (audit 20 H-02). Asked right after a refusal: no rationale to show and no permission means the
 * dialog will not come back, and the app's settings page is the only way to grant it.
 */
internal object LocationPermission {
    fun permanentlyDenied(context: Context): Boolean {
        val activity = context.activity() ?: return false
        return !app.sabbaq.service.zones.DriverLocationTracker.hasPermission(context) &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_FINE_LOCATION) &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    /** The app's own settings page, where location is granted by hand. */
    fun openSettings(context: Context): Boolean = runCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    private fun Context.activity(): Activity? {
        var c: Context = this
        while (c !is Activity && c is ContextWrapper) c = c.baseContext
        return c as? Activity
    }
}
