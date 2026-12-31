# Adding a reusable component

Run these commands from the repository root.

```console
python scripts/dev.py add-component task_card --dry-run
python scripts/dev.py add-component task_card
```

The generator creates `rust/app/src/components/task_card.rs`, registers the
module in `rust/app/src/components/mod.rs`, and writes a usage example in
`docs/examples/components/task_card.md`. Choose a name up to 48 characters
using lowercase letters and digits with single underscores between segments.
Start with a letter and avoid Rust keywords and reserved filenames. The
command refuses to replace existing files or registrations.

1. Open the generated example and call the component's `view` function from a
   screen. Pass visible text and action state from the owning feature.
2. Allocate a stable ID from `1..=i32::MAX` for every node. Use distinct IDs
   for simultaneous instances and preserve them when changing text or enabled
   state. Handle taps on the action ID in the owning feature's reducer.
3. Adapt the card with existing [native UI kinds](../components/README.md)
   and [design tokens](../../rust/design-system/src/tokens.rs). Keep product
   state and validation in the feature. The shared
   `components::heading(id, text)` helper provides title typography and native
   accessibility heading semantics.
4. Run `cargo fmt --all --check`, `cargo test --locked --workspace --all-features`,
   and `cargo clippy --locked --workspace --all-targets --all-features -- -D warnings`.
   Exercise the component on Android to check its text scaling, focus order,
   accessibility semantics, and interaction.
