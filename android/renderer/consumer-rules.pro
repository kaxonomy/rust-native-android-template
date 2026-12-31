# Rust resolves this framework class and its native method names at runtime.
-keep,includedescriptorclasses class dev.rustnative.renderer.NativeBridge {
    native <methods>;
}
