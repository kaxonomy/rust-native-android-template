# Brand and theme an app

Use the [initializer](initialization.md) for the first rename. The generated [application manifest](../../config/template.toml) supplies the label and app name to both Android and Rust. Later changes to `name` take effect on rebuild. Preserve the application ID of a shipped app.

## Before the first Rust frame

Android displays the launch window and icon before a native session exists. Replace the paths in [launcher_mark.xml](../../android/app/src/main/res/drawable/launcher_mark.xml), adjust the launch colors in [theme.xml](../../android/app/src/main/res/values/theme.xml) and review the [adaptive icon](../../android/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml) under different masks and monochrome theming. Match the launch surface to the app's usual first screen. Put local images under `android/app/src/main/assets/images/` and enable [image loading](modules.md) to reference them with `asset://images/`.

## At runtime

[App::theme](../../rust/app/src/lib.rs) resolves the user's `Preferences` against Android's current `Appearance`. Set preferences from typed events and report a change so the next frame carries the new theme. The default mode is dark. Light and system modes use the same semantic roles. With storage enabled, the app saves preference changes from the active content reducer to SQLite. Without storage, settings can survive a restored task but a new task starts with defaults.

- To change the initial choice for one app, set its initial `State.preferences`. Keep honoring existing saved choices. For an app-wide customization, resolve the base theme in `App::theme`, then apply the app's overrides in one place.
- For shared defaults, edit [tokens.rs](../../rust/design-system/src/tokens.rs). Pair the dark and light palettes. The renderer expects eleven opaque RGB values from `Background` through `Success` and seven font roles from `Display` through `Counter`. Preserve their order. `Inherit` and `Transparent` are handled by the renderer. A schema change needs both codecs and the [protocol checks](../architecture/protocol.md).
- Use `space` for gaps, padding and margins, `radius` for corners, `border` for strokes and `dimensions` for control sizes. The standard design separates surfaces by tone and keeps elevation flat. System sans sizes are in sp, layout is in dp. The native text binding sets proportional line spacing per role in [ViewStyle.kt](../../android/renderer/src/main/kotlin/dev/rustnative/renderer/ViewStyle.kt). Update that mapping if changing the intended proportions.
- `Accent::Dynamic` uses the Android 12+ system accents when present. The [resolver](../../rust/design-system/src/lib.rs) adjusts contrast or falls back to Tide. It also supports Iris, Ember and Rose. The host samples system contrast on Android 14+ and disabled animation settings on attachment. Reduced motion from either the app or the system wins.

For a feature-local heading, keep the color and typography semantic.

```rust
use native_design::space;
use native_ui::{Color, Id, Kind, Node, Style, Typography};

fn summary(id: Id, text: &str) -> Node {
    Node::new(id, Kind::Text).text(text).style(Style {
        foreground: Color::Accent,
        typography: Typography::Section,
        padding: space::S,
        ..Style::default()
    })
}
```

## Verify the result

Run `cargo test --locked -p native-design` and `python scripts/dev.py check`. The palette tests check foreground contrast across the authored surfaces. Add the same checks for app overrides. Inspect selected, disabled, error and loading states. Keep interactive targets at least 48 dp. Label icon actions by purpose and expose state without relying on color alone.

On device, change the theme while editing, reopen after a task restart, test narrow and wide windows, increase text to 200%, try TalkBack and check both layout directions. Use start/end alignment and localize complete phrases. The Rust environment supplies the locale tag. The starter includes English and Spanish examples. Put host-only messages in Android string resources and add appropriate locale variants for your app.
