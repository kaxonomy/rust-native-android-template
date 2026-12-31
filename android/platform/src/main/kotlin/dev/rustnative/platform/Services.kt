package dev.rustnative.platform

data class ServiceCall(val ticket: Int, val service: Service) {
    override fun toString(): String = "ServiceCall(ticket=$ticket, service=$service)"
}

sealed class Service {
    data class Permission(val name: String) : Service()

    data class Notify(val title: String, val message: String) : Service()

    data class Clipboard(val text: String) : Service()

    data object Haptic : Service()

    data class PickFile(val mime: String) : Service()

    data class Camera(val destination: String) : Service()

    data class Share(val text: String) : Service()

    data class OpenUrl(val url: String) : Service()

    data class Keyboard(val show: Boolean) : Service()

    data class SystemBars(val lightIcons: Boolean) : Service()

    data object DeviceInfo : Service()

    data object Connectivity : Service()

    data class Background(val job: String) : Service()

    data class SecurePut(val key: String, val value: ByteArray) : Service()

    data class SecureGet(val key: String) : Service()

    data class SecureDelete(val key: String) : Service()

    final override fun toString(): String = javaClass.simpleName
}

data class ServiceReply(val ticket: Int, val outcome: Outcome)

sealed interface Outcome {
    data object Done : Outcome

    data class Flag(val value: Boolean) : Outcome

    data class Text(val value: String) : Outcome {
        override fun toString(): String = "Text"
    }

    data class Bytes(val value: ByteArray) : Outcome {
        override fun toString(): String = "Bytes"
    }

    data class Failed(val reason: Failure) : Outcome
}

enum class Failure {
    Disabled,
    Denied,
    Cancelled,
    Unsupported,
    Invalid,
    Busy,
    Missing,
    Unavailable,
}
