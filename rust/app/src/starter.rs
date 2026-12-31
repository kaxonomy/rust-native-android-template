//! Starting point for an application created without the component showcase.
use native_design::{Preferences, space};
use native_ui::{Color, Environment, Event, Kind, Node, Op, Style, Typography};
use serde::{Deserialize, Serialize};

use crate::{components, features};

#[derive(Default, Deserialize, Serialize)]
pub(crate) struct Page;

impl Page {
    pub fn valid(&self) -> bool {
        true
    }
    pub fn is_home(&self) -> bool {
        true
    }
    pub fn can_go_back(&self) -> bool {
        false
    }
    pub fn attach(&mut self, _environment: &Environment) {}

    pub fn update(
        &mut self,
        _event: Event,
        _preferences: &mut Preferences,
        _effects: &mut Vec<Op>,
    ) -> bool {
        false
    }

    pub fn view(&self, env: &Environment, _preferences: &Preferences) -> Node {
        use Kind::*;
        let spanish = env.language.split(['-', '_']).next() == Some("es");
        let heading = if spanish {
            "Listo para empezar"
        } else {
            "Ready to build"
        };
        let content = Node::new(3, Column)
            .style(super::section())
            .children([
                components::heading(4, &env.name),
                Node::new(5, Card)
                    .style(Style {
                        padding: space::L,
                        gap: space::M,
                        ..Style::default()
                    })
                    .child(Node::new(6, Text).text(heading).style(Style {
                        foreground: Color::Accent,
                        typography: Typography::Section,
                        ..Style::default()
                    })),
            ])
            .children(features::links());
        Node::new(1, Screen).child(Node::new(2, ScrollView).child(content))
    }
}
