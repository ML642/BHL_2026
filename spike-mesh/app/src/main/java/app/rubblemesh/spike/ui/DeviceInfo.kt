package app.rubblemesh.spike.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** One line for the device table in docs/PLAN.md. */
object DeviceInfo {
    fun summary(context: Context): String =
        "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" +
            " · GMS ${playServicesVersion(context)}"

    private fun playServicesVersion(context: Context): String = try {
        context.packageManager.getPackageInfo("com.google.android.gms", 0).versionName ?: "?"
    } catch (e: PackageManager.NameNotFoundException) {
        "missing"
    }
}
