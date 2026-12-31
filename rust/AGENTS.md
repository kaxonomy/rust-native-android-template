# Rust

- Keep portable crates free of JNI and Android dependencies. Confine platform bindings to adapters.
- Use typed events, explicit effects, stable node IDs and feature-local state. Keep transitions deterministic.
- Validate inputs before mutation. Bound restoration blobs and queues. Never hold locks across await.
- Pin shared dependencies in Cargo.toml. Commit Cargo.lock changes with their cause.
- Run `cargo fmt --all --check`, `cargo clippy --workspace --all-targets --all-features --locked -- -D warnings` and `cargo test --workspace --all-features --locked`. Check affected feature combinations.
