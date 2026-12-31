package dev.rustnative.renderer

/** Stable ABI. Calls belong to one serial worker and retain no Java buffers. */
object NativeBridge {
    fun load() {
        System.loadLibrary("native_bridge")
        check(version() == 1) { "Incompatible native protocol" }
    }

    private external fun version(): Int

    external fun exchange(request: ByteArray): ByteArray

    external fun close()
}
