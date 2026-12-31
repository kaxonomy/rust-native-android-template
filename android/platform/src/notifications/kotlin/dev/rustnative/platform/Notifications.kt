package dev.rustnative.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity

internal fun postNotification(
    activity: ComponentActivity,
    policy: ServicePolicy,
    ticket: Int,
    request: Service.Notify,
): Outcome {
    val target = policy.notification ?: return Outcome.Failed(Failure.Unsupported)
    if (
        Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
    ) {
        return Outcome.Failed(Failure.Denied)
    }
    val manager =
        activity.getSystemService(NotificationManager::class.java)
            ?: return Outcome.Failed(Failure.Unavailable)
    val channel =
        manager.getNotificationChannel(target.channelId) ?: return Outcome.Failed(Failure.Missing)
    if (
        !manager.areNotificationsEnabled() ||
            channel.importance == NotificationManager.IMPORTANCE_NONE
    ) {
        return Outcome.Failed(Failure.Denied)
    }
    val notification =
        Notification.Builder(activity, target.channelId)
            .setSmallIcon(target.smallIcon)
            .setContentTitle(request.title)
            .setContentText(request.message)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
    manager.notify("dev.rustnative.platform", ticket, notification)
    return Outcome.Done
}
