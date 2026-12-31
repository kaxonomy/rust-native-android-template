package dev.rustnative.platform

import android.Manifest
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.activity.ComponentActivity

internal fun queryConnectivity(activity: ComponentActivity): Outcome {
    if (
        activity.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) !=
            PackageManager.PERMISSION_GRANTED
    ) {
        return Outcome.Failed(Failure.Missing)
    }
    val manager =
        activity.getSystemService(ConnectivityManager::class.java)
            ?: return Outcome.Failed(Failure.Unavailable)
    val active = manager.activeNetwork ?: return Outcome.Flag(false)
    val capabilities =
        manager.getNetworkCapabilities(active) ?: return Outcome.Failed(Failure.Unavailable)
    return Outcome.Flag(
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    )
}
