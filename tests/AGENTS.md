# Test evidence

- Keep binary fixtures shared across Rust and Kotlin. Change intentionally. Verify both byte directions, malformed input, limits, stale revisions and replay.
- Use local fixtures, synthetic records and disposable project copies. Keep tests offline. Never require signing keys or private services.
- Synchronize UI tests on observable state with a deadline. Exercise the real JNI library on Android. Record device, build variant and untested paths.
- Report measured timings with build and device context. Never invent or substitute results.
