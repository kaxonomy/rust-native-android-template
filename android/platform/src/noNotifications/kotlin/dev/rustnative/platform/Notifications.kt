package dev.rustnative.platform

import androidx.activity.ComponentActivity

internal fun postNotification(
    activity: ComponentActivity,
    policy: ServicePolicy,
    ticket: Int,
    request: Service.Notify,
): Outcome = Outcome.Failed(Failure.Disabled)
