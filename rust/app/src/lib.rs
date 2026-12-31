#![forbid(unsafe_code)]

use native_ui::{Environment, Event, Id, Kind, Op};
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
        (rest.is_empty() && state.text.len() <= 8192).then_some(state)
    }

    pub fn snapshot(&self) -> Result<Vec<u8>, postcard::Error> {
        postcard::to_allocvec(&(1_u8, self))
    }

    pub fn mount(&self, environment: &Environment) -> Vec<Op> {
        use Kind::*;
        use Op::*;
        vec![
            CreateView(1, Screen),
            CreateView(2, ScrollView),
            CreateView(3, Column),
            CreateView(4, Text),
            UpdateText(4, environment.name.clone()),
            CreateView(COUNT, Text),
            UpdateText(COUNT, self.count.to_string()),
            SetLabel(COUNT, format!("Count: {}", self.count)),
            CreateView(INCREASE, Button),
            UpdateText(INCREASE, "Increase count".into()),
            CreateView(FIELD, TextField),
            SetLabel(FIELD, "Enter a short label".into()),
            UpdateText(FIELD, self.text.clone()),
            CreateView(ECHO, Text),
            UpdateText(ECHO, self.text.clone()),
            InsertChild(1, 2, 0),
            InsertChild(2, 3, 0),
            InsertChild(3, 4, 0),
            InsertChild(3, COUNT, 1),
            InsertChild(3, INCREASE, 2),
            InsertChild(3, FIELD, 3),
            InsertChild(3, ECHO, 4),
            ReplaceScreen(1),
        ]
    }

    pub fn update(&mut self, events: Vec<Event>) -> Vec<Op> {
        let before = self.count;
        let mut edit = None;
        for event in events {
            match event {
                Event::Tap(INCREASE) => self.count = self.count.saturating_add(1),
                Event::Edit(FIELD, text) => edit = Some(text),
                _ => {}
            }
        }
        let mut ops = Vec::new();
        if self.count != before {
            ops.push(Op::UpdateText(COUNT, self.count.to_string()));
            ops.push(Op::SetLabel(COUNT, format!("Count: {}", self.count)));
        }
        if let Some(text) = edit {
            self.text.clone_from(&text);
            ops.push(Op::UpdateText(FIELD, text.clone()));
            ops.push(Op::UpdateText(ECHO, text));
        }
        ops
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip_offline_state() {
        let mut app = App::default();
        app.update(vec![Event::Tap(INCREASE), Event::Edit(FIELD, "Olá".into())]);
        let restored = App::restore(&app.snapshot().unwrap()).unwrap();
        assert_eq!(restored.count, 1);
        assert_eq!(restored.text, "Olá");
        assert!(App::restore(&[9, 1]).is_none());
    }
}
