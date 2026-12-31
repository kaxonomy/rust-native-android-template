package dev.rustnative.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ServicePolicyTest {
    @Test
    fun disabledCapabilitiesAreDeniedAndPolicyCopiesInput() {
        val enabled = mutableSetOf(Capability.Haptic)
        val policy = ServicePolicy(enabled = enabled)
        enabled.add(Capability.Clipboard)
        enabled.remove(Capability.Haptic)

        assertNull(policy.check(ServiceCall(Int.MAX_VALUE, Service.Haptic)))
        assertEquals(Failure.Invalid, policy.check(ServiceCall(0, Service.Haptic)))
        assertEquals(Failure.Disabled, policy.check(ServiceCall(1, Service.Clipboard("text"))))
        assertEquals(Failure.Disabled, ServicePolicy().check(ServiceCall(1, Service.Haptic)))
    }

    @Test
    fun onlyRegisteredPermissionsAndJobsAreAllowed() {
        val policy =
            ServicePolicy(
                enabled = setOf(Capability.Permission, Capability.Background, Capability.Notify),
                permissions = setOf("android.permission.POST_NOTIFICATIONS"),
                jobs = mapOf("sync.local" to {}),
            )

        assertNull(
            policy.check(
                ServiceCall(1, Service.Permission("android.permission.POST_NOTIFICATIONS"))
            )
        )
        assertEquals(
            Failure.Denied,
            policy.check(ServiceCall(1, Service.Permission("android.permission.CAMERA"))),
        )
        assertEquals(
            Failure.Invalid,
            policy.check(ServiceCall(1, Service.Permission("not a permission"))),
        )
        assertNull(policy.check(ServiceCall(1, Service.Background("sync.local"))))
        assertEquals(Failure.Invalid, policy.check(ServiceCall(1, Service.Background("../sync"))))
        assertEquals(
            Failure.Unsupported,
            policy.check(ServiceCall(1, Service.Background("sync.remote"))),
        )
        assertEquals(
            Failure.Unsupported,
            policy.check(ServiceCall(1, Service.Notify("Title", "Message"))),
        )
    }

    @Test
    fun externalUrlsRequireWellFormedHttpsWithoutCredentials() {
        val policy = ServicePolicy(enabled = setOf(Capability.OpenUrl))
        assertNull(
            policy.check(ServiceCall(1, Service.OpenUrl("https://example.org/path?q=value")))
        )
        for (url in
            listOf(
                "http://example.org",
                "https:example.org",
                "https://user@example.org",
                "https://example.org:65536",
                "https://example.org/path\\segment",
                "https://example.org\n",
                "intent://example.org",
                "javascript:doSomething()",
                "//example.org",
            )) {
            assertEquals(url, Failure.Invalid, policy.check(ServiceCall(1, Service.OpenUrl(url))))
        }
    }

    @Test
    fun cameraAndPickerValidateInputsBeforeCallingAndroid() {
        val authority = "com.example.app.captures"
        val policy =
            ServicePolicy(
                enabled = setOf(Capability.Camera, Capability.PickFile),
                cameraAuthorities = setOf(authority),
            )

        assertNull(
            policy.check(
                ServiceCall(1, Service.Camera("content://$authority/camera/new%20file.jpg"))
            )
        )
        assertEquals(
            Failure.Denied,
            policy.check(ServiceCall(1, Service.Camera("content://other.provider/camera/new.jpg"))),
        )
        for (uri in
            listOf(
                "file:///camera/new.jpg",
                "content://$authority/camera/%2e%2e/new.jpg",
                "content://$authority/camera%2fnew.jpg",
                "content://$authority/camera/new.jpg?extra=true",
                "content://$authority@elsewhere/camera/new.jpg",
                "content://$authority:5/camera/new.jpg",
            )) {
            assertEquals(uri, Failure.Invalid, policy.check(ServiceCall(1, Service.Camera(uri))))
        }

        assertNull(policy.check(ServiceCall(1, Service.PickFile("application/ld+json"))))
        assertNull(policy.check(ServiceCall(1, Service.PickFile("image/*"))))
        assertNull(policy.check(ServiceCall(1, Service.PickFile("*/*"))))
        assertEquals(
            Failure.Invalid,
            policy.check(ServiceCall(1, Service.PickFile("image/png; charset=UTF-8"))),
        )
    }

    @Test
    fun credentialPayloadsAreBoundedAndRedacted() {
        val policy = ServicePolicy(enabled = setOf(Capability.SecureStorage, Capability.Share))
        val key = "api.token"
        val put = ServiceCall(1, Service.SecurePut(key, ByteArray(MAX_SERVICE_PAYLOAD)))
        assertNull(policy.check(put))
        assertFalse(put.toString().contains(key))
        assertFalse(Service.SecureGet(key).toString().contains(key))
        assertFalse(Service.SecureDelete(key).toString().contains(key))
        assertFalse(Service.Share(key).toString().contains(key))
        assertFalse(ServiceReply(1, Outcome.Text(key)).toString().contains(key))

        assertEquals(Failure.Invalid, policy.check(ServiceCall(1, Service.SecureGet("../token"))))
        assertEquals(
            Failure.Invalid,
            policy.check(
                ServiceCall(1, Service.SecurePut(key, ByteArray(MAX_SERVICE_PAYLOAD + 1)))
            ),
        )
        assertNull(policy.check(ServiceCall(1, Service.Share("é".repeat(MAX_SERVICE_PAYLOAD / 2)))))
        assertEquals(
            Failure.Invalid,
            policy.check(ServiceCall(1, Service.Share("é".repeat(MAX_SERVICE_PAYLOAD / 2 + 1)))),
        )
        assertEquals(Failure.Invalid, policy.check(ServiceCall(1, Service.Share("\uD800"))))
    }
}
