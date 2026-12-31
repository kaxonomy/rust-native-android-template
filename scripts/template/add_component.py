#!/usr/bin/env python3
"""Generate a reusable Rust component from existing native controls."""

import argparse
import re
from pathlib import Path

from common import Changes, ROOT, TemplateError, module_name, run_cli


COMPONENTS = Path("rust/app/src/components")
REGISTRY = COMPONENTS / "mod.rs"

SOURCE = """//! A reusable card with a heading, supporting text, and an action.

use native_design::{radius, space};
use native_ui::{Id, Kind, Node, Property, Style, Typography};

/// Stable IDs supplied by the screen, unique and in `1..=i32::MAX`.
#[derive(Clone, Copy, Debug)]
pub struct Ids {
    pub card: Id,
    pub heading: Id,
    pub body: Id,
    pub action: Id,
}

/// Text and action state supplied by the feature.
pub struct Content<'a> {
    pub heading: &'a str,
    pub body: &'a str,
    pub action: &'a str,
    pub action_enabled: bool,
}

/// Build the card. Its enabled action emits `Event::Tap(ids.action)`.
pub fn view(ids: Ids, content: Content<'_>) -> Node {
    Node::new(ids.card, Kind::Card)
        .style(Style {
            padding: space::M,
            gap: space::XS,
            radius: radius::CARD,
            ..Style::default()
        })
        .children([
            super::heading(ids.heading, content.heading),
            Node::new(ids.body, Kind::Text)
                .text(content.body)
                .style(Style {
                    typography: Typography::Body,
                    ..Style::default()
                }),
            Node::new(ids.action, Kind::Button)
                .text(content.action)
                .property(Property::Enabled(content.action_enabled)),
        ])
}

#[cfg(test)]
mod tests {
    use native_ui::{Event, reconcile};

    use super::*;

    const IDS: Ids = Ids {
        card: 10,
        heading: 11,
        body: 12,
        action: 13,
    };
    const OTHER_IDS: Ids = Ids {
        card: 20,
        heading: 21,
        body: 22,
        action: 23,
    };

    fn content(action_enabled: bool) -> Content<'static> {
        Content {
            heading: "Loading",
            body: "Task finished.",
            action: "Run sample task",
            action_enabled,
        }
    }

    #[test]
    fn renders_supplied_text_and_heading_semantics() {
        let node = view(IDS, content(true));
        assert_eq!(node.id, IDS.card);
        assert_eq!(node.kind, Kind::Card);
        let heading = node.find(IDS.heading).unwrap();
        assert_eq!(heading.text, "Loading");
        assert_eq!(heading.properties, [Property::Heading(true)]);
        assert_eq!(node.find(IDS.body).unwrap().text, "Task finished.");
        assert_eq!(node.find(IDS.action).unwrap().text, "Run sample task");
    }

    #[test]
    fn mounts_two_instances_and_accepts_only_the_enabled_action() {
        let root = Node::new(1, Kind::Screen)
            .children([view(IDS, content(true)), view(OTHER_IDS, content(false))]);
        assert!(reconcile(None, &root).is_ok());
        assert!(root.accepts(&Event::Tap(IDS.action)));
        assert!(!root.accepts(&Event::Tap(OTHER_IDS.action)));
        assert!(!root.accepts(&Event::Tap(IDS.heading)));
    }
}
"""

EXAMPLE = """# `{name}`

`components::{name}::view` builds a native card with a heading, body text,
and a button. Pass the screen's labels and current action state as `Content`.

```rust
use crate::components::{name}::{Content, Ids, view};
use native_ui::Node;

const TASK_CARD: Ids = Ids {
    card: 100,
    heading: 101,
    body: 102,
    action: 103,
};

fn task_card(running: bool, status: &str) -> Node {
    view(
        TASK_CARD,
        Content {
            heading: "Loading",
            body: status,
            action: "Run sample task",
            action_enabled: !running,
        },
    )
}
```

Add the returned node to a screen. In its reducer, handle
`Event::Tap(id) if id == TASK_CARD.action` and refresh the declaration
when state changes. Keep the same IDs across renders and allocate a different
set of positive IDs for each instance on that screen.

Run the component tests from the repository root.

```console
cargo test --manifest-path rust/app/Cargo.toml --locked --lib components::{name}
```
"""


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("name", help="component module name in lower_snake_case")
    parser.add_argument("--dry-run", action="store_true", help="validate and list planned changes")
    args = parser.parse_args()

    name = module_name(args.name)
    changes = Changes()
    registry = changes.read(REGISTRY)
    source = COMPONENTS / f"{name}.rs"
    occupied = {name, source.name}
    if any(path.name.casefold() in occupied for path in (ROOT / COMPONENTS).iterdir()):
        raise TemplateError(f"Component path already exists for {name}.")
    if re.search(rf"\bmod\s+(?:r#)?{re.escape(name)}\b", registry):
        raise TemplateError(f"Component {name} is already registered in {REGISTRY.as_posix()}.")

    changes.create(source, SOURCE)
    changes.create(Path("docs/examples/components") / f"{name}.md", EXAMPLE.replace("{name}", name))
    changes.update(REGISTRY, registry.rstrip("\n") + f"\n\npub mod {name};\n")
    changes.apply(dry_run=args.dry_run)


if __name__ == "__main__":
    run_cli(main)
