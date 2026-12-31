# JNI

- Keep dev.rustnative.renderer.NativeBridge and R8 rules synchronized. Preserve ABI across app renames.
- Enter via EnvUnowned::with_env. Contain panics. Keep release unwinding. Copy arrays within local JNI frame. Check lengths before allocation.
- Scope session to one serial worker. No Activity references. Close on owner thread. Discard stale epochs before dispatch.
- Change wire format on both sides. Bump version for incompatible changes. Verify positive, malformed, stale and oversized fixtures, then run Android round trip.
