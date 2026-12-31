#![forbid(unsafe_code)]

use native_ui::{Environment, Event, Id, Kind, MAX_TEXT, Node, Property, Style, Typography};
use serde::{Deserialize, Serialize};

const COUNT: Id = 5;
const INCREASE: Id = 6;
const FIELD: Id = 7;
const ECHO: Id = 8;

#[derive(Default, Deserialize, Serialize)]
pub struct App {
    count: u32,
    text: String,
}

impl App {
    pub fn restore(saved: &[u8]) -> Option<Self> {
        if saved.is_empty() {
            return Some(Self::default());
        }
        let (state, rest) = postcard::take_from_bytes::<Self>(saved.strip_prefix(&[1])?).ok()?;
        (rest.is_empty() && state.text.len() <= MAX_TEXT).then_some(state)
    }

    pub fn snapshot(&self) -> Result<Vec<u8>, postcard::Error> {
        postcard::to_allocvec(&(1_u8, self))
    }

    pub fn view(&self, environment: &Environment) -> Node {
        use Kind::*;
        let body = Node::new(3, Column)
            .style(Style {
                gap: 12,
                ..Style::default()
            })
            .children([
                Node::new(4, Text)
                    .text(&environment.name)
                    .property(Property::Heading(true))
                    .style(Style {
                        typography: Typography::Title,
                        ..Style::default()
                    }),
                Node::new(COUNT, Text)
                    .text(self.count.to_string())
                    .label(format!("Count: {}", self.count))
                    .property(Property::Live(true)),
                Node::new(INCREASE, Button).text("Increase count"),
                Node::new(FIELD, TextField)
                    .label("Enter a short label")
                    .text(&self.text),
                Node::new(ECHO, Text).text(&self.text),
            ]);
        Node::new(1, Screen)
            .style(Style {
                padding: 20,
                ..Style::default()
            })
            .child(Node::new(2, ScrollView).child(body))
    }

    pub fn update(&mut self, event: Event) -> bool {
        match event {
            Event::Tap(INCREASE) => self.count = self.count.saturating_add(1),
            Event::Edit(FIELD, text) => self.text = text,
            _ => return false,
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip_offline_state() {
        let mut app = App::default();
        app.update(Event::Tap(INCREASE));
        app.update(Event::Edit(FIELD, "Olá".into()));
        let restored = App::restore(&app.snapshot().unwrap()).unwrap();
        assert_eq!(restored.count, 1);
        assert_eq!(restored.text, "Olá");
        assert!(App::restore(&[9, 1]).is_none());
    }
}
