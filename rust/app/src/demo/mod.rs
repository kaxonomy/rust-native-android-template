#[cfg(feature = "network")]
mod sample;

use native_design::{Mode, Preferences, radius, space};
use native_state::Navigation;
use native_ui::{Environment, Event, Id, Kind, MAX_TEXT, Node, Op, Property, Style};
use serde::{Deserialize, Serialize};

use crate::{components, features};

const COUNT: Id = 5;
const INCREASE: Id = 6;
const FIELD: Id = 7;
const ECHO: Id = 8;
const PREFERENCES: Id = 9;
const LIGHT: Id = 11;
const BACK: Id = 12;
#[cfg(feature = "network")]
const SAMPLE: Id = 15;

#[derive(Copy, Clone, PartialEq, Eq, Debug, Deserialize, Serialize)]
enum Route {
    Home,
    Settings,
}

#[derive(Deserialize, Serialize)]
pub(crate) struct Page {
    count: u32,
    text: String,
    navigation: Navigation<Route>,
    #[cfg(feature = "network")]
    #[serde(skip)]
    sample: sample::Sample,
    #[cfg(feature = "network")]
    #[serde(skip)]
    sample_failed: bool,
}

impl Default for Page {
    fn default() -> Self {
        Self {
            count: 0,
            text: String::new(),
            navigation: Navigation::new(Route::Home, []),
            #[cfg(feature = "network")]
            sample: sample::Sample::default(),
            #[cfg(feature = "network")]
            sample_failed: false,
        }
    }
}

impl Page {
    pub fn valid(&self) -> bool {
        self.text.len() <= MAX_TEXT
            && self
                .navigation
                .validate(&[Route::Home], |route| *route == Route::Settings)
    }

    pub fn attach(&mut self, _env: &Environment) {}
    pub fn can_go_back(&self) -> bool {
        self.navigation.can_go_back()
    }
    pub fn is_home(&self) -> bool {
        *self.navigation.current() == Route::Home
    }

    pub fn view(&self, environment: &Environment, preferences: &Preferences) -> Node {
        use Kind::*;
        let body = match *self.navigation.page() {
            Route::Home => Node::new(3, Column)
                .style(Style {
                    gap: space::S,
                    ..Style::default()
                })
                .children([
                    components::heading(4, &environment.name),
                    Node::new(COUNT, Text)
                        .text(self.count.to_string())
                        .label(format!("Count: {}", self.count))
                        .property(Property::Live(true)),
                    Node::new(INCREASE, Button).text("Increase count"),
                    Node::new(FIELD, TextField)
                        .label("Enter a short label")
                        .text(&self.text),
                    Node::new(ECHO, Text).text(&self.text),
                    Node::new(PREFERENCES, Button)
                        .text("Settings")
                        .style(Style {
                            radius: radius::CONTROL,
                            ..Style::default()
                        }),
                ])
                .children(features::links()),
            Route::Settings => Node::new(10, Column).children([
                Node::new(BACK, TopAppBar)
                    .text("Settings")
                    .label("Navigate up")
                    .property(Property::Icon("back".into())),
                Node::new(LIGHT, Switch)
                    .text("Light")
                    .property(Property::Checked(preferences.mode == Mode::Light)),
            ]),
        };
        #[cfg(feature = "network")]
        let body = if *self.navigation.page() == Route::Home {
            body.children([
                Node::new(SAMPLE, Button).text("Fill sample text"),
                Node::new(16, ErrorState)
                    .text("Something went wrong. Try again.")
                    .visible(self.sample_failed),
            ])
        } else {
            body
        };
        Node::new(1, Screen)
            .style(Style {
                padding: space::GUTTER,
                ..Style::default()
            })
            .child(Node::new(2, ScrollView).child(body))
    }

    pub fn update(
        &mut self,
        event: Event,
        preferences: &mut Preferences,
        _effects: &mut Vec<Op>,
    ) -> bool {
        match event {
            #[cfg(feature = "network")]
            Event::Tap(SAMPLE) if *self.navigation.page() == Route::Home => {
                match self.sample.label() {
                    Ok(label) => {
                        self.text = label;
                        self.sample_failed = false;
                    }
                    Err(error) => {
                        tracing::warn!(target: "native_app", reason = %error, "could not load local sample");
                        self.sample_failed = true;
                    }
                }
            }
            Event::Tap(INCREASE) if *self.navigation.page() == Route::Home => {
                self.count = self.count.saturating_add(1)
            }
            Event::Edit(FIELD, text) if *self.navigation.page() == Route::Home => self.text = text,
            Event::Tap(PREFERENCES) => return self.navigation.push(Route::Settings),
            Event::Back | Event::Tap(BACK) => return self.navigation.back(),
            Event::Toggle(LIGHT, light) if *self.navigation.page() == Route::Settings => {
                preferences.mode = if light { Mode::Light } else { Mode::Dark };
            }
            Event::Link(uri) if uri.ends_with("://open/settings") => {
                return self.navigation.push(Route::Settings);
            }
            _ => return false,
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::App;

    #[test]
    fn round_trip_offline_state() {
        let mut app = App::default();
        app.update(Event::Tap(INCREASE));
        app.update(Event::Edit(FIELD, "Olá".into()));
        app.update(Event::Tap(PREFERENCES));
        assert!(!app.update(Event::Tap(INCREASE)));
        assert!(!app.update(Event::Edit(FIELD, "stale".into())));
        app.update(Event::Toggle(LIGHT, true));
        let mut restored = App::restore(&app.snapshot().unwrap()).unwrap();
        assert!(!restored.theme().dark);
        assert!(restored.can_go_back());
        assert!(restored.update(Event::Back));
        assert_eq!(restored.state.page.count, 1);
        assert_eq!(restored.state.page.text, "Olá");
        assert!(App::restore(&[9, 1]).is_none());
    }
}
