# Declaring native UI

Compose a tree of [Node](../../rust/ui/src/lib.rs) values in a feature's view function. IDs are positive and unique across the mounted screen. Allocate a stable ID for each logical control and its container. A declaration is a value. The runtime owns the previous tree and passes a patch to Android.

```rust
use native_ui::{Kind, Node, Property, Style, Typography};

fn counter(value: u32) -> Node {
    Node::new(101, Kind::Column)
        .style(Style { gap: 12, ..Style::default() })
        .child(Node::new(102, Kind::Text)
            .text(value.to_string())
            .style(Style { typography: Typography::Counter, ..Style::default() })
            .property(Property::Live(true)))
        .child(Node::new(103, Kind::Button).text("Increase count"))
}
```

Handle `Event::Tap(103)` in the feature reducer and request a refresh when state changes. Keep IDs independent of labels, sort order or translations. Reordering a retained child moves the native View. Changing its kind deliberately replaces it. Never use a fixed ID twice to represent two visible instances of a composite.

## Binding reference

| Kinds | Native behavior and inputs |
| --- | --- |
| Screen, Column, Row, Container, Card | One Screen per root. Vertical containers, horizontal rows, and a tonal card surface. Use weight for remaining space, gap between children and padding inside. |
| Stack, NavigationStack | Overlay children in order or show only the top page. |
| Grid, Spacer, Divider | Column count via Value, measured space, semantic separator. |
| ScrollView | One child. Let its content measure at its natural height. |
| VirtualizedList | Pass shared rows with positive stable keys, title and subtitle. Row taps emit Select with the key. Use a bounded viewport instead of nesting it inside a scroll surface. |
| Text, RichText | Plain text or inline `**bold**` and `*italic*` spans. Heading and Live supply native semantics. |
| Image, Avatar, Icon, Badge | Source for image models, Icon for local symbols, text for initials or badge content. Provide a descriptive label for informative images. |
| Button, IconButton | Tap. Use an Icon and a short verb label for icon-only actions. Loading disables input. |
| TextField, PasswordField, SearchField | Edit events. Label stays visible as a floating hint. Keep secrets transient and exclude them from snapshots, logs and metrics. |
| Checkbox, Switch, RadioButton | Checked sets state. Toggle carries the requested state. Coordinate radio groups in the reducer. |
| Slider, Dropdown | Select carries 0–100 for a slider or a zero-based Options index for a menu. Value controls selection. |
| TopAppBar | Text title and optional navigation Icon and label. Navigation sends Tap. |
| BottomNavigation, Tabs | Options and Value control labeled destinations. Supply Icons for the bottom bar and choose two to five items. Selecting the current bottom destination again sends Select so the app can return to its root. |
| NavigationDrawer | Native drawer with children as main content. Options hold destinations, Checked controls opening. Handle Select and Dismiss. |
| Dialog, BottomSheet | Text title, Hint body, optional content children. First and second Options are confirm and cancel. Confirm sends Tap. Cancel, outside touch or back sends Dismiss. |
| Snackbar, Tooltip | A snackbar action uses the first option. Remove on Tap or Dismiss. A tooltip uses Label as anchor text and Text for native help. |
| ProgressIndicator, SkeletonLoader | Value sets progress. Loading selects indeterminate presentation. Motion follows preference and system setting. |
| EmptyState, ErrorState | Text heading with optional Hint detail. Compose a separate recovery button if useful. |

Set a property once per node. Missing property values reset to their defaults. A disabled or loading parent disables interaction throughout its subtree. Re-enabling it preserves each child’s own declared state. Removing a node closes its native resources. Hide a retained node with `.visible(false)` when its transient state should survive. Prefer a conditional child for an expensive control that rarely appears.

## Extend the library

1. First compose existing kinds into a Rust function taking a base ID and typed inputs. Add tests for all shown states, event targets and ID reuse.
2. For a genuinely new native View, append its kind in Rust and Kotlin. Define supported text, children, events, input bounds and defaults. Update the reconciler and event validator if necessary.
3. Add the native factory and its registration in NativeViews. Update existing Views in place and suppress callbacks when binding Rust state. Clean up listeners, work and overlays on removal.
4. Exercise a real mount, update, move and removal. Test two instances, TalkBack labels, keyboard focus, dark and light palettes, RTL, larger fonts and motion disabled. Update the [wire contract](../architecture/protocol.md) and shared tests if the encoding changes.
