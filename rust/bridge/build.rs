fn main() {
    println!("cargo::rerun-if-changed=build.rs");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        // Match the stripped library in an APK to the correct archived symbols.
        println!("cargo::rustc-link-arg-cdylib=-Wl,--build-id");
    }
}
