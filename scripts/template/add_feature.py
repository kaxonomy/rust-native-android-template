#!/usr/bin/env python3
"""Create a Rust feature and register its route."""

import argparse
import os
import re
from pathlib import Path

from common import Changes, ROOT, TemplateError, module_name, run_cli


FEATURES = Path("rust/app/src/features")
REGISTRY = FEATURES / "mod.rs"
FIRST_BASE = 100_000
IDS_PER_FEATURE = 1_000
# Leave room for app-owned Home nodes within native-ui's 1,024-node limit.
MAX_FEATURES = 1_000
MODULE_NAME = r"[a-z][a-z0-9_]*"
REGISTRY_BLOCK = re.compile(
    r"^// Generated feature modules\n"
    rf"(?P<modules>(?:mod {MODULE_NAME};\n)*)"
    r"\nregister_features! (?:\{\}|\{\n"
    rf"(?P<entries>(?:    {MODULE_NAME} = [0-9]+,\n)+)"
    r"\})\n",
    re.MULTILINE,
)


def register(source: str, name: str) -> str:
    block = REGISTRY_BLOCK.search(source)
    if block is None or source.count("// Generated feature modules\n") != 1:
        raise TemplateError(f"The feature registry in {REGISTRY} is invalid")

    modules = re.findall(rf"mod ({MODULE_NAME});", block["modules"])
    registered = block["entries"] or ""
    entries = [
        (feature, int(base))
        for feature, base in re.findall(
            rf"    ({MODULE_NAME}) = ([0-9]+),", registered
        )
    ]
    bases = [base for _, base in entries]
    if (
        sorted(modules) != sorted(feature for feature, _ in entries)
        or len(modules) != len(set(modules))
        or bases != sorted(set(bases))
        or any(base < FIRST_BASE or base % IDS_PER_FEATURE for base in bases)
    ):
        raise TemplateError(f"The feature registry in {REGISTRY} is inconsistent")
    if name in modules:
        raise TemplateError(f"Feature {name!r} already exists")
    if len(entries) >= MAX_FEATURES:
        raise TemplateError(f"The feature registry is limited to {MAX_FEATURES} entries")

    base = bases[-1] + IDS_PER_FEATURE if bases else FIRST_BASE
    if base + IDS_PER_FEATURE - 1 > 2**32 - 1:
        raise TemplateError("The feature registry has no available node IDs")
    return (
        source[:block.start("modules")]
        + "".join(f"mod {module};\n" for module in sorted([*modules, name]))
        + "\nregister_features! {\n"
        + registered
        + f"    {name} = {base},\n}}\n"
        + source[block.end():]
    )


def feature_files(title: str) -> dict[str, str]:
    return {
        "mod.rs": """mod actions;
mod reducer;
mod state;
mod view;

#[cfg(test)]
mod tests;

use native_ui::{Event, Id};

use actions::Action;
pub(super) use state::State;
pub(super) use view::view;

"""
        + f'pub(super) const TITLE: &str = "{title}";\n'
        + """
const BODY: Id = 1;
const COUNT: Id = 2;
const INCREASE: Id = 3;

pub(super) fn update(state: &mut State, event: &Event, base: Id) -> bool {
    Action::from_event(event, base).is_some_and(|action| reducer::reduce(state, action))
}
""",
        "actions.rs": """use native_ui::{Event, Id};

use super::INCREASE;

pub(super) enum Action {
    Increase,
}

impl Action {
    pub(super) fn from_event(event: &Event, base: Id) -> Option<Self> {
        match *event {
            Event::Tap(id) if id == base + INCREASE => Some(Self::Increase),
            _ => None,
        }
    }
}
""",
        "state.rs": """use serde::{Deserialize, Serialize};

#[derive(Default, Deserialize, Serialize)]
pub(in crate::features) struct State {
    pub(super) count: u32,
}
""",
        "reducer.rs": """use super::{Action, State};

pub(super) fn reduce(state: &mut State, action: Action) -> bool {
    let next = match action {
        Action::Increase => state.count.saturating_add(1),
    };
    if next == state.count {
        return false;
    }
    state.count = next;
    true
}
""",
        "view.rs": """use native_design::space;
use native_ui::{Id, Kind, Node, Property, Style};

use super::{BODY, COUNT, INCREASE, State};

pub(in crate::features) fn view(state: &State, base: Id) -> Node {
    Node::new(base + BODY, Kind::Column)
        .style(Style {
            gap: space::S,
            ..Style::default()
        })
        .children([
            Node::new(base + COUNT, Kind::Text)
                .text(format!("Count: {}", state.count))
                .property(Property::Live(true)),
            Node::new(base + INCREASE, Kind::Button).text("Increase count"),
        ])
}
""",
        "tests.rs": """use native_ui::{Event, Id};

use super::{COUNT, INCREASE, State, update, view};

const BASE: Id = 100_000;

#[test]
fn only_the_local_button_updates_the_counter_and_view() {
    let mut state = State::default();

    let toggle = Event::Toggle(BASE + INCREASE, true);
    assert!(!update(&mut state, &Event::Tap(BASE + INCREASE + 1), BASE));
    assert!(!update(&mut state, &toggle, BASE));
    let before = view(&state, BASE);
    assert_eq!(before.find(BASE + COUNT).unwrap().text, "Count: 0");

    assert!(update(&mut state, &Event::Tap(BASE + INCREASE), BASE));
    let after = view(&state, BASE);
    assert_eq!(after.find(BASE + COUNT).unwrap().text, "Count: 1");
}

#[test]
fn increment_at_the_limit_leaves_state_unchanged() {
    let mut state = State { count: u32::MAX };

    assert!(!update(&mut state, &Event::Tap(BASE + INCREASE), BASE));
    assert_eq!(state.count, u32::MAX);
}
""",
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("name", help="Feature name in lower_snake_case")
    parser.add_argument("--dry-run", action="store_true", help="Validate and preview changes")
    args = parser.parse_args()

    name = module_name(args.name)
    folder = FEATURES / name
    title = name.replace("_", " ").title()
    changes = Changes()
    registry = register(changes.read(REGISTRY), name)
    if any(os.path.lexists(ROOT / path) for path in (folder, folder.with_suffix(".rs"))):
        raise TemplateError(f"Feature source for {name!r} already exists under {FEATURES}")

    for filename, content in feature_files(title).items():
        changes.create(folder / filename, content)
    changes.create(
        Path("docs/examples/features") / f"{name}.md",
        f"""# {title}

Choose **Open {title}** on Home. **Increase count** updates the counter and its
live region. Return to Home with Android Back or **Navigate up**.

The implementation lives in [`{name}`](../../../{folder.as_posix()}). The
feature maps a native event to a typed action and updates transient Rust state.
For the file layout and registration contract, see [Adding a feature](../../development/features.md).

```console
cargo test --locked --manifest-path rust/app/Cargo.toml features::{name}
```
""",
    )
    changes.update(REGISTRY, registry)
    changes.apply(dry_run=args.dry_run)


if __name__ == "__main__":
    run_cli(main)
