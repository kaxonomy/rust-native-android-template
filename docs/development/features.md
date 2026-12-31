# Adding a feature

From the repository root, preview a feature named `account_history` and then
generate it.

```console
python scripts/dev.py add-feature account_history --dry-run
python scripts/dev.py add-feature account_history
```

The command also runs directly with `python scripts/template/add_feature.py account_history`. Use a short, non-reserved `lower_snake_case` name. The
generator refuses to overwrite an existing feature or its example.

Choose **Open Account History** on the app's home screen. **Increase count**
updates the counter. Use Android Back or **Navigate up** to return home. This
works with the demo enabled or disabled.

## Generated files

The Rust source goes under `rust/app/src/features/account_history/`.

| File | Responsibility |
| --- | --- |
| `mod.rs` | Title, node ID offsets and event dispatch |
| `state.rs` | Bounded transient state for the current app task |
| `actions.rs` | Translate native events into typed feature actions |
| `reducer.rs` | Apply actions and report whether state changed |
| `view.rs` | Declare the native nodes for the current state |
| `tests.rs` | Exercise the action and resulting UI declaration |

The generator also writes a feature walkthrough under
`docs/examples/features/` and registers the route in
[the Rust feature registry](../../rust/app/src/features/mod.rs). The registry
assigns each feature a stable block of 1,000 IDs. The base identifies the home
button and route. Use offsets 1 through 999 for nodes in the feature. Keep
existing offsets stable and use a distinct offset for each node.

Edit state, actions, the reducer and the UI together as you replace the
counter. Keep platform-specific calls behind the existing
[platform adapters](platform.md). Bump the app snapshot version when changing
the serialized feature state or registry layout. Keep durable data in the
optional storage layer.

```console
cargo test --locked --manifest-path rust/app/Cargo.toml features::account_history
python scripts/dev.py check --rust-only
```
