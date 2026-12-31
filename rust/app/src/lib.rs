//! App-owned composition root. All state transitions run on the bridge worker.
#![forbid(unsafe_code)]

pub mod components;
/// Application features can share a single configured client when the module is enabled.
#[cfg(feature = "network")]
pub use native_network as network;
mod features;
#[cfg(feature = "storage")]
mod persistence;

#[cfg(feature = "demo")]
mod demo;
#[cfg(not(feature = "demo"))]
mod starter;
#[cfg(feature = "demo")]
use demo as content;
#[cfg(not(feature = "demo"))]
use starter as content;

use features::{FeatureId, Features};
use native_design::{Appearance, Preferences, Theme, space};
use native_ui::{Environment, Event, Id, Kind, Node, Op, Style};
#[cfg(feature = "storage")]
use persistence::Persistence;
use serde::{Deserialize, Serialize};

const SNAPSHOT_VERSION: u8 = 3;
const FEATURE_BACK: Id = 60_001;
#[cfg(feature = "storage")]
const RETRY: Id = 60_010;
#[cfg(feature = "storage")]
const CONTINUE: Id = 60_011;

#[derive(Default, Serialize, Deserialize)]
struct State {
    page: content::Page,
    feature: Option<FeatureId>,
    features: Features,
    preferences: Preferences,
}

#[derive(Default)]
pub struct App {
    state: State,
    appearance: Appearance,
    effects: Vec<Op>,
    #[cfg(feature = "storage")]
    persistence: Persistence,
    #[cfg(feature = "storage")]
    notice_dismissed: bool,
}

impl App {
    pub fn restore(saved: &[u8]) -> Option<Self> {
        if saved.is_empty() {
            return Some(Self::default());
        }
        let (state, rest) =
            postcard::take_from_bytes::<State>(saved.strip_prefix(&[SNAPSHOT_VERSION])?).ok()?;
        (rest.is_empty()
            && state.page.valid()
            && state
                .feature
                .is_none_or(|id| id.is_valid() && state.page.is_home()))
        .then_some(Self {
            state,
            ..Self::default()
        })
    }

    pub fn snapshot(&self) -> Result<Vec<u8>, postcard::Error> {
        postcard::to_allocvec(&(SNAPSHOT_VERSION, &self.state))
    }

    pub fn attach(&mut self, env: &Environment) {
        #[cfg(feature = "storage")]
        self.persistence
            .attach(&env.files_dir, &mut self.state.preferences);
        self.appearance.night = env.night;
        self.appearance.high_contrast = env.high_contrast;
        self.appearance.reduced_motion = env.reduced_motion;
        self.state.page.attach(env);
        if !env.link.is_empty() {
            self.update(Event::Link(env.link.clone()));
        }
    }

    pub fn theme(&self) -> Theme {
        native_design::resolve(self.state.preferences, self.appearance)
    }

    pub fn can_go_back(&self) -> bool {
        #[cfg(feature = "storage")]
        if self.storage_notice().is_some() {
            return true;
        }
        self.state.feature.is_some() || self.state.page.can_go_back()
    }

    pub fn take_effects(&mut self) -> Vec<Op> {
        std::mem::take(&mut self.effects)
    }

    #[cfg(feature = "storage")]
    fn storage_notice(&self) -> Option<&'static str> {
        if self.notice_dismissed {
            return None;
        }
        match self.persistence {
            Persistence::ReadFailed(_) => Some("Saved settings could not be read"),
            Persistence::Open {
                write_failed: true, ..
            } => Some("Could not save settings on this device."),
            _ => None,
        }
    }

    pub fn view(&self, env: &Environment) -> Node {
        use Kind::*;
        #[cfg(feature = "storage")]
        if let Some(message) = self.storage_notice() {
            return Node::new(60_012, Screen).child(Node::new(60_013, ScrollView).child(
                Node::new(60_014, Column).style(section()).children([
                    Node::new(60_015, ErrorState).text(message),
                    Node::new(RETRY, Button).text("Retry"),
                    Node::new(CONTINUE, Button).text("Continue"),
                ]),
            ));
        }
        if let Some(id) = self.state.feature {
            return Node::new(60_000, Screen).children([
                Node::new(FEATURE_BACK, TopAppBar)
                    .text(id.title())
                    .label("Navigate up")
                    .property(native_ui::Property::Icon("back".into())),
                Node::new(60_002, ScrollView).child(
                    Node::new(60_003, Column)
                        .style(section())
                        .child(self.state.features.view(id)),
                ),
            ]);
        }
        self.state.page.view(env, &self.state.preferences)
    }

    pub fn update(&mut self, event: Event) -> bool {
        #[cfg(feature = "storage")]
        if self.storage_notice().is_some() {
            match event {
                Event::Tap(RETRY) => return self.persistence.retry(&mut self.state.preferences),
                Event::Tap(CONTINUE) | Event::Back => {
                    self.notice_dismissed = true;
                    return true;
                }
                _ => return false,
            }
        }
        if let Event::Appearance(dark, light) = event {
            self.appearance.dark_accent = dark;
            self.appearance.light_accent = light;
            self.state
                .page
                .update(event, &mut self.state.preferences, &mut self.effects);
            return true;
        }
        let state = &mut self.state;
        if matches!(event, Event::Platform(_)) {
            return state
                .page
                .update(event, &mut state.preferences, &mut self.effects);
        }
        if let Some(id) = state.feature {
            if matches!(event, Event::Back | Event::Tap(FEATURE_BACK)) {
                state.feature = None;
                return true;
            }
            return state.features.update(id, &event);
        }
        if let Event::Tap(id) = event
            && state.page.is_home()
            && let Some(feature) = features::find(id)
        {
            state.feature = Some(feature);
            return true;
        }
        #[cfg(feature = "storage")]
        let before = state.preferences;
        let changed = state
            .page
            .update(event, &mut state.preferences, &mut self.effects);
        #[cfg(feature = "storage")]
        if state.preferences != before {
            self.persistence.save(state.preferences);
            self.notice_dismissed = false;
        }
        changed
    }
}

fn section() -> Style {
    Style {
        padding: space::L,
        gap: space::M,
        ..Style::default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_unknown_and_partial_snapshots() {
        let mut saved = App::default().snapshot().unwrap();
        assert!(App::restore(&saved).is_some());
        assert!(App::restore(&saved[..saved.len() - 1]).is_none());
        saved[0] = 255;
        assert!(App::restore(&saved).is_none());
    }

    #[test]
    fn registered_routes_open_update_and_return() {
        for button in features::links() {
            let mut app = App::default();
            assert!(app.update(Event::Tap(button.id)));
            assert!(app.can_go_back());
            let saved = app.snapshot().unwrap();
            let mut restored = App::restore(&saved).unwrap();
            assert!(restored.update(Event::Back));
            assert!(!restored.can_go_back());
        }
    }
}
