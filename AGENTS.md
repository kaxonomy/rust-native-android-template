# Native Android template

- Before major edits, read ARCHITECTURE.md, relevant scoped instructions, existing tests and local changes. Check IMPLEMENTATION.md for open gates.
- Preserve Rust ownership of state, routes, validation, UI declarations and reconciliation. Keep Android Views, lifecycle, input composition and device APIs native.
- Change application identity in config/template.toml. Keep framework namespaces stable.
- Reuse components, tokens, helpers and established patterns. Keep product rules out of framework. Avoid unrelated rewrites, duplicate implementations and unjustified dependencies.
- Verify API and version compatibility. Document public contract changes. Update both bridge ends and fixtures together.
- Validate untrusted input. Bound buffers, queues, retries and waits. Keep JNI and disk off main. Apply Views only on main.
- Protect credentials, private data, originals and unrelated edits. No telemetry by default.
- Finish implementations. Preserve errors and tests. Never weaken checks for a pass.
- Run affected tests, builds and format checks. Report passes, failures, skips and environment limits. Update owning docs with behavior.
