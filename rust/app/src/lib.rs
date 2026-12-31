//! App composition. The host provides platform facts, never business decisions.
#![forbid(unsafe_code)]

#[cfg(feature = "storage")]
mod persistence;
#[cfg(all(feature = "demo", feature = "network"))]
#[path = "demo/sample.rs"]
mod sample;

#[cfg(feature = "storage")]
use persistence::Persistence;

use native_design::{Appearance, Mode, Preferences, Theme, radius, space};
use native_state::Navigation;
use native_ui::{Environment, Event, Id, Kind, MAX_TEXT, Node, Op, Property, Style, Typography};
use serde::{Deserialize, Serialize};

const COUNT: Id = 5;
const INCREASE: Id = 6;
const FIELD: Id = 7;
const ECHO: Id = 8;
const PREFERENCES: Id = 9;
const LIGHT: Id = 11;
const BACK: Id = 12;
#[cfg(feature = "storage")]
const RETRY: Id = 14;
#[cfg(all(feature = "demo", feature = "network"))]
const SAMPLE: Id = 15;

#[derive(Copy, Clone, PartialEq, Eq, Debug, Deserialize, Serialize)]
enum Route {
    Home,
    Settings,
}

#[derive(Deserialize, Serialize)]
struct State {
    count: u32,
    text: String,
    navigation: Navigation<Route>,
    preferences: Preferences,
}

impl Default for State {
    fn default() -> Self {
        Self {
            count: 0,
            text: String::new(),
            navigation: Navigation::new(Route::Home, []),
            preferences: Preferences::default(),
        }
    }
}

#[derive(Default)]
pub struct App {
    state: State,
    appearance: Appearance,
    effects: Vec<Op>,
    #[cfg(feature = "storage")]
    persistence: Persistence,
    #[cfg(all(feature = "demo", feature = "network"))]
    sample: sample::Sample,
    #[cfg(all(feature = "demo", feature = "network"))]
    sample_failed: bool,
}

impl App {
    pub fn restore(saved: &[u8]) -> Option<Self> {
        if saved.is_empty() {
            return Some(Self::default());
        }
        let (state, rest) = postcard::take_from_bytes::<State>(saved.strip_prefix(&[1])?).ok()?;
        (rest.is_empty()
            && state.text.len() <= MAX_TEXT
            && state
                .navigation
                .validate(&[Route::Home], |route| *route == Route::Settings))
        .then_some(Self {
            state,
            ..Self::default()
        })
    }

    pub fn snapshot(&self) -> Result<Vec<u8>, postcard::Error> {
        postcard::to_allocvec(&(1_u8, &self.state))
    }

    pub fn attach(&mut self, env: &Environment) {
        #[cfg(feature = "storage")]
        self.persistence
            .attach(&env.files_dir, &mut self.state.preferences);
        self.appearance.night = env.night;
        self.appearance.high_contrast = env.high_contrast;
        self.appearance.reduced_motion = env.reduced_motion;
        if !env.link.is_empty() {
            self.update(Event::Link(env.link.clone()));
        }
    }

    pub fn theme(&self) -> Theme {
        native_design::resolve(self.state.preferences, self.appearance)
    }

    pub fn can_go_back(&self) -> bool {
        self.state.navigation.can_go_back()
    }

    pub fn take_effects(&mut self) -> Vec<Op> {
        std::mem::take(&mut self.effects)
    }

    pub fn view(&self, environment: &Environment) -> Node {
        use Kind::*;
        let state = &self.state;
        let body = match *state.navigation.page() {
            Route::Home => Node::new(3, Column)
                .style(Style {
                    gap: space::S,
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
                        .text(state.count.to_string())
                        .label(format!("Count: {}", state.count))
                        .property(Property::Live(true)),
                    Node::new(INCREASE, Button).text("Increase count"),
                    Node::new(FIELD, TextField)
                        .label("Enter a short label")
                        .text(&state.text),
                    Node::new(ECHO, Text).text(&state.text),
                    Node::new(PREFERENCES, Button)
                        .text("Settings")
                        .style(Style {
                            radius: radius::CONTROL,
                            ..Style::default()
                        }),
                ]),
            Route::Settings => Node::new(10, Column).children([
                Node::new(BACK, TopAppBar)
                    .text("Settings")
                    .label("Navigate up")
                    .property(Property::Icon("back".into())),
                Node::new(LIGHT, Switch)
                    .text("Light")
                    .property(Property::Checked(state.preferences.mode == Mode::Light)),
            ]),
        };
        #[cfg(all(feature = "demo", feature = "network"))]
        let body = if *state.navigation.page() == Route::Home {
            body.children([
                Node::new(SAMPLE, Button).text("Fill sample text"),
                Node::new(16, ErrorState)
                    .text("Something went wrong. Try again.")
                    .visible(self.sample_failed),
            ])
        } else {
            body
        };
        #[cfg(feature = "storage")]
        let body = match self.persistence {
            Persistence::ReadFailed(_)
            | Persistence::Open {
                write_failed: true, ..
            } => {
                let message = if matches!(self.persistence, Persistence::ReadFailed(_)) {
                    "Saved settings could not be read"
                } else {
                    "Could not save settings on this device."
                };
                body.children([
                    Node::new(13, ErrorState).text(message),
                    Node::new(RETRY, Button).text("Retry"),
                ])
            }
            _ => body,
        };
        Node::new(1, Screen)
            .style(Style {
                padding: space::GUTTER,
                ..Style::default()
            })
            .child(Node::new(2, ScrollView).child(body))
    }

    pub fn update(&mut self, event: Event) -> bool {
        let state = &mut self.state;
        match event {
            #[cfg(feature = "storage")]
            Event::Tap(RETRY) => return self.persistence.retry(&mut state.preferences),
            #[cfg(all(feature = "demo", feature = "network"))]
            Event::Tap(SAMPLE) if *state.navigation.page() == Route::Home => {
                match self.sample.label() {
                    Ok(label) => {
                        state.text = label;
                        self.sample_failed = false;
                    }
                    Err(error) => {
                        tracing::warn!(target: "native_app", reason = %error, "could not load local sample");
                        self.sample_failed = true;
                    }
                }
            }
            Event::Tap(INCREASE) if *state.navigation.page() == Route::Home => {
                state.count = state.count.saturating_add(1)
            }
            Event::Edit(FIELD, text) if *state.navigation.page() == Route::Home => {
                state.text = text
            }
            Event::Tap(PREFERENCES) => return state.navigation.push(Route::Settings),
            Event::Back | Event::Tap(BACK) => return state.navigation.back(),
            Event::Toggle(LIGHT, light) if *state.navigation.page() == Route::Settings => {
                state.preferences.mode = if light { Mode::Light } else { Mode::Dark };
                #[cfg(feature = "storage")]
                self.persistence.save(state.preferences);
            }
            Event::Appearance(dark, light) => {
                self.appearance.dark_accent = dark;
                self.appearance.light_accent = light;
            }
            Event::Link(uri) if uri.ends_with("://open/settings") => {
                return state.navigation.push(Route::Settings);
            }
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
        app.update(Event::Tap(PREFERENCES));
        assert!(!app.update(Event::Tap(INCREASE)));
        assert!(!app.update(Event::Edit(FIELD, "stale".into())));
        app.update(Event::Toggle(LIGHT, true));
        let mut restored = App::restore(&app.snapshot().unwrap()).unwrap();
        assert!(!restored.theme().dark);
        assert!(restored.can_go_back());
        assert!(restored.update(Event::Back));
        assert_eq!(restored.state.count, 1);
        assert_eq!(restored.state.text, "Olá");
        assert!(App::restore(&[9, 1]).is_none());
    }
}
