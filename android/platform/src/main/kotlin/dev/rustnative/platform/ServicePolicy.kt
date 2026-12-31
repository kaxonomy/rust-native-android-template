package dev.rustnative.platform

import java.net.URI
import java.net.URISyntaxException

enum class Capability {
    Permission,
    Notify,
    Clipboard,
    Haptic,
    PickFile,
    Camera,
    Share,
    OpenUrl,
    Keyboard,
    SystemBars,
    DeviceInfo,
    Connectivity,
    Background,
    SecureStorage,
}

/** The host creates the notification channel and supplies its small icon. */
data class NotificationTarget(val channelId: String, val smallIcon: Int)

/** Android capabilities and their app-specific configuration. */
class ServicePolicy(
    enabled: Set<Capability> = emptySet(),
    permissions: Set<String> = emptySet(),
    cameraAuthorities: Set<String> = emptySet(),
    val notification: NotificationTarget? = null,
    jobs: Map<String, () -> Unit> = emptyMap(),
) {
    internal val enabled = enabled.toSet()
    private val permissions = permissions.toSet()
    private val cameraAuthorities = cameraAuthorities.toSet()
    internal val jobs = jobs.toMap()

    internal fun check(call: ServiceCall): Failure? {
        if (call.ticket <= 0) return Failure.Invalid
        val service = call.service
        if (service.capability !in enabled) return Failure.Disabled
        return when (service) {
            is Service.Permission ->
                when {
                    service.name.length > 255 || !service.name.matches(permissionName) ->
                        Failure.Invalid
                    service.name !in permissions -> Failure.Denied
                    else -> null
                }
            is Service.Notify ->
                when {
                    !service.title.fitsPayload() || !service.message.fitsPayload() ->
                        Failure.Invalid
                    notification == null -> Failure.Unsupported
                    else -> null
                }
            is Service.Clipboard -> invalidUnless(service.text.fitsPayload())
            is Service.PickFile ->
                invalidUnless(service.mime.length <= 255 && service.mime.matches(mimeType))
            is Service.Camera ->
                when (contentAuthority(service.destination, forCamera = true)) {
                    null -> Failure.Invalid
                    in cameraAuthorities -> null
                    else -> Failure.Denied
                }
            is Service.Share -> invalidUnless(service.text.fitsPayload())
            is Service.OpenUrl -> invalidUnless(isHttpsUrl(service.url))
            is Service.Background ->
                when {
                    !validName(service.job) -> Failure.Invalid
                    service.job !in jobs -> Failure.Unsupported
                    else -> null
                }
            is Service.SecurePut ->
                invalidUnless(validName(service.key) && service.value.size <= MAX_SERVICE_PAYLOAD)
            is Service.SecureGet -> invalidUnless(validName(service.key))
            is Service.SecureDelete -> invalidUnless(validName(service.key))
            Service.Haptic,
            is Service.Keyboard,
            is Service.SystemBars,
            Service.DeviceInfo,
            Service.Connectivity -> null
        }
    }

    private val Service.capability: Capability
        get() =
            when (this) {
                is Service.Permission -> Capability.Permission
                is Service.Notify -> Capability.Notify
                is Service.Clipboard -> Capability.Clipboard
                Service.Haptic -> Capability.Haptic
                is Service.PickFile -> Capability.PickFile
                is Service.Camera -> Capability.Camera
                is Service.Share -> Capability.Share
                is Service.OpenUrl -> Capability.OpenUrl
                is Service.Keyboard -> Capability.Keyboard
                is Service.SystemBars -> Capability.SystemBars
                Service.DeviceInfo -> Capability.DeviceInfo
                Service.Connectivity -> Capability.Connectivity
                is Service.Background -> Capability.Background
                is Service.SecurePut,
                is Service.SecureGet,
                is Service.SecureDelete -> Capability.SecureStorage
            }

    private fun invalidUnless(condition: Boolean): Failure? =
        if (condition) null else Failure.Invalid

    private companion object {
        val permissionName = Regex("[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_][a-zA-Z0-9_]*)+")
        val token = "[A-Za-z0-9][A-Za-z0-9!#\$&^_.+\\-]{0,126}"
        val mimeType = Regex("\\*/\\*|$token/(\\*|$token)")
        val name = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

        fun validName(value: String): Boolean = value.length <= 128 && value.matches(name)
    }
}

internal const val MAX_SERVICE_PAYLOAD = 8192
private val authorityName = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]*")

internal fun String.fitsPayload(): Boolean =
    length <= MAX_SERVICE_PAYLOAD &&
        toByteArray(Charsets.UTF_8).size <= MAX_SERVICE_PAYLOAD &&
        Charsets.UTF_8.newEncoder().canEncode(this)

internal fun isHttpsUrl(value: String): Boolean {
    val uri = parseUri(value) ?: return false
    return uri.scheme == "https" &&
        !uri.host.isNullOrEmpty() &&
        uri.rawUserInfo == null &&
        (uri.port == -1 || uri.port in 1..65_535)
}

internal fun contentAuthority(value: String, forCamera: Boolean = false): String? {
    val uri = parseUri(value) ?: return null
    if (uri.scheme != "content" || uri.isOpaque || uri.rawAuthority.isNullOrEmpty()) return null
    val authority = uri.rawAuthority
    if (!authority.matches(authorityName)) return null
    if (forCamera) {
        val path = uri.path ?: return null
        if (
            !path.startsWith("/") ||
                path.length == 1 ||
                uri.query != null ||
                uri.fragment != null ||
                uri.rawPath.contains("%2f", ignoreCase = true)
        ) {
            return null
        }
        if (path.split('/').drop(1).any { it.isEmpty() || it == "." || it == ".." }) return null
        if (path.any { it.isISOControl() || it == '\\' }) return null
    }
    return authority
}

private fun parseUri(value: String): URI? {
    if (!value.fitsPayload()) return null
    return try {
        URI(value)
    } catch (_: URISyntaxException) {
        null
    }
}
