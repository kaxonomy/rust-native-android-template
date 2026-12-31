package dev.rustnative.platform

import androidx.activity.ComponentActivity

internal fun queryConnectivity(activity: ComponentActivity): Outcome =
    Outcome.Failed(Failure.Disabled)
