//! Removable showcase. Each section owns its events, state, and view IDs.
mod about;
mod gallery;
mod home;
mod performance;
#[cfg(feature = "network")]
mod sample;
mod settings;

use about::{About, Document};
use gallery::Gallery;
use home::Home;
use native_design::{Preferences, radius, space};
use native_state::Navigation;
use native_ui::{
    Color, Environment, Event, Id, Kind, Motion, Node, Op, Property, Style, Typography,
};
use performance::Performance;
use serde::{Deserialize, Serialize};

const NAV: Id = 2;
const TABS: [Route; 4] = [
    Route::Home,
    Route::Gallery,
    Route::Performance,
    Route::Settings,
];

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
enum Route {
    Home,
    Gallery,
    Performance,
    Settings,
    About,
    Document(Document),
}

impl Route {
    fn parse(path: &str) -> Option<Self> {
        Some(match path {
            "/home" => Self::Home,
            "/components" => Self::Gallery,
            "/performance" => Self::Performance,
            "/settings" => Self::Settings,
            "/about" => Self::About,
            "/about/licenses" => Self::Document(Document::Inventory),
            "/about/notices" => Self::Document(Document::Notices),
            "/about/template" => Self::Document(Document::License),
            _ => return None,
        })
    }
}

#[derive(Clone, Copy, Default)]
struct CopyText {
    spanish: bool,
}

impl CopyText {
    fn t<'a>(self, en: &'a str, es: &'a str) -> &'a str {
        if self.spanish { es } else { en }
    }

    fn labels(self) -> [&'static str; 4] {
        if self.spanish {
            ["Inicio", "Componentes", "Rendimiento", "Ajustes"]
        } else {
            ["Home", "Components", "Performance", "Settings"]
        }
    }
}

#[derive(Deserialize, Serialize)]
pub(crate) struct Page {
    navigation: Navigation<Route>,
    home: Home,
    gallery: Gallery,
    performance: Performance,
    about: About,
    #[serde(skip)]
    copy: CopyText,
    #[serde(skip)]
    name: String,
    #[serde(skip)]
    version: String,
    #[serde(skip)]
    dynamic: bool,
}

impl Default for Page {
    fn default() -> Self {
        Self {
            navigation: Navigation::new(Route::Home, TABS[1..].iter().copied()),
            home: Home::default(),
            gallery: Gallery::default(),
            performance: Performance::default(),
            about: About::default(),
            copy: CopyText::default(),
            name: String::new(),
            version: String::new(),
            dynamic: false,
        }
    }
}

impl Page {
    fn route(&self) -> Route {
        *self.navigation.page()
    }

    fn document_in_history(&self) -> Option<Document> {
        match self.navigation.history(3)?.last()? {
            Route::Document(doc) => Some(*doc),
            _ => None,
        }
    }

    pub fn valid(&self) -> bool {
        let nav = &self.navigation;
        if !nav.validate(&TABS, |route| {
            matches!(route, Route::About | Route::Document(_))
        }) || nav.modal().is_some()
            || !(0..3).all(|i| nav.history(i) == Some(&[]))
            || !matches!(
                nav.history(3),
                Some([] | [Route::About] | [Route::About, Route::Document(_)])
            )
            || !self.home.valid()
            || !self.gallery.valid()
            || !self.performance.valid()
        {
            return false;
        }
        self.about.valid(self.document_in_history())
            && (!self.gallery.has_modal() || self.route() == Route::Gallery)
            && (!self.performance.has_modal() || self.route() == Route::Performance)
    }

    pub fn attach(&mut self, environment: &Environment) {
        self.name.clone_from(&environment.name);
        self.version.clone_from(&environment.version);
        self.copy.spanish = environment.language.split(['-', '_']).next() == Some("es");
        self.home.attach();
        self.gallery.attach();
        self.about.attach();
        if self.route() == Route::Performance {
            self.performance.prepare(self.copy);
        }
    }

    pub fn can_go_back(&self) -> bool {
        self.gallery.has_modal() || self.performance.has_modal() || self.navigation.can_go_back()
    }

    pub fn is_home(&self) -> bool {
        self.route() == Route::Home
    }

    pub fn view(&self, environment: &Environment, preferences: &Preferences) -> Node {
        let labels = self.copy.labels();
        let route = self.route();
        let page = match route {
            Route::Home => self.home.view(environment, self.copy),
            Route::Gallery => self.gallery.view(self.copy),
            Route::Performance => self.performance.view(self.copy),
            Route::Settings => settings::view(preferences, self.copy, self.dynamic),
            Route::About => self.about.view(environment, self.copy),
            Route::Document(doc) => self.about.document(doc, self.copy),
        };
        let nav = &self.navigation;
        let pane = match route {
            Route::About => self.copy.t("About", "Acerca de"),
            Route::Document(_) => self.copy.t("Licenses", "Licencias"),
            _ => labels[nav.selected() as usize],
        };
        Node::new(1, Kind::Screen)
            .label(pane)
            .style(Style {
                background: Color::Background,
                ..Style::default()
            })
            .children([
                page,
                Node::new(NAV, Kind::BottomNavigation)
                    .property(Property::Options(
                        labels.into_iter().map(str::to_owned).collect(),
                    ))
                    .property(Property::Icons(
                        ["home", "components", "speed", "settings"]
                            .into_iter()
                            .map(str::to_owned)
                            .collect(),
                    ))
                    .property(Property::Value(nav.selected()))
                    .style(Style {
                        background: Color::Surface,
                        ..Style::default()
                    }),
            ])
    }

    pub fn update(
        &mut self,
        event: Event,
        preferences: &mut Preferences,
        effects: &mut Vec<Op>,
    ) -> bool {
        if let Event::Appearance(dark, light) = event {
            self.dynamic = dark != 0 && light != 0;
            return true;
        }
        if matches!(event, Event::Platform(_)) {
            return self.home.update(&event, self.copy, &self.name, effects)
                || self.gallery.update(&event, effects)
                || self
                    .about
                    .update(&event, &self.name, &self.version, effects);
        }
        if self.gallery.has_modal() {
            return self.gallery.update(&event, effects);
        }
        if self.performance.has_modal() {
            return self.performance.update(&event, effects);
        }

        let previous = self.route();
        let previous_document = self.document_in_history();
        let nav = &mut self.navigation;
        let changed = match (previous, &event) {
            (_, Event::Back) | (Route::About | Route::Document(_), Event::Tap(about::UP)) => {
                nav.back()
            }
            (_, Event::Select(NAV, tab)) => nav.select(*tab),
            (_, Event::Link(path)) => {
                let Some(target) = Route::parse(path) else {
                    return false;
                };
                if let Some(index) = TABS.iter().position(|route| *route == target) {
                    nav.select_root(index as u32);
                } else {
                    nav.select_root(3);
                    nav.push(Route::About);
                    if let Route::Document(_) = target {
                        nav.push(target);
                    }
                }
                true
            }
            (Route::Home, Event::Tap(home::OPEN_COMPONENTS)) => nav.select(1),
            (Route::Home, Event::Tap(home::OPEN_LIST)) => nav.select(2),
            (Route::Home, Event::Tap(home::OPEN_SETTINGS)) => nav.select_root(3),
            (Route::Home, Event::Tap(home::OPEN_ABOUT)) => {
                nav.select_root(3);
                nav.push(Route::About)
            }
            (Route::Settings, Event::Tap(settings::ABOUT)) => nav.push(Route::About),
            (Route::About, Event::Tap(about::LICENSE)) => {
                nav.push(Route::Document(Document::License))
            }
            (Route::About, Event::Tap(about::LIBRARIES)) => {
                nav.push(Route::Document(Document::Inventory))
            }
            (Route::About, Event::Tap(about::NOTICES)) => {
                nav.push(Route::Document(Document::Notices))
            }
            (Route::Home, _) => self.home.update(&event, self.copy, &self.name, effects),
            (Route::Gallery, _) => self.gallery.update(&event, effects),
            (Route::Performance, _) => self.performance.update(&event, effects),
            (Route::Settings, _) => settings::update(&event, preferences),
            (Route::About, _) => self
                .about
                .update(&event, &self.name, &self.version, effects),
            (Route::Document(doc), _) => self.about.paginate(doc, &event, effects),
        };
        let current = self.route();
        if previous_document != self.document_in_history()
            || matches!((&event, current), (Event::Link(_), Route::Document(_)))
        {
            self.about.reset_page();
        }
        if previous != current {
            if current == Route::Performance {
                self.performance.prepare(self.copy);
            }
            if !preferences.reduced_motion {
                let page = match current {
                    Route::Home => 1000,
                    Route::Gallery => 2000,
                    Route::Performance => 3000,
                    Route::Settings => 4000,
                    Route::About => 5000,
                    Route::Document(_) => 5040,
                };
                effects.push(Op::StartAnimation(page, Motion::Fade));
            }
        }
        changed
    }
}

fn title(id: Id, text: impl Into<String>) -> Node {
    crate::components::heading(id, text)
}
fn section(id: Id, text: impl Into<String>) -> Node {
    Node::new(id, Kind::Text)
        .text(text)
        .style(Style {
            typography: Typography::Section,
            ..Style::default()
        })
        .property(Property::Heading(true))
}
fn muted(id: Id, text: impl Into<String>) -> Node {
    Node::new(id, Kind::Text).text(text).style(Style {
        foreground: Color::Muted,
        typography: Typography::Label,
        ..Style::default()
    })
}
fn card(id: Id) -> Node {
    Node::new(id, Kind::Card).style(Style {
        padding: space::M,
        gap: space::S,
        radius: radius::PANEL,
        background: Color::Raised,
        ..Style::default()
    })
}
fn gutter() -> Style {
    Style {
        padding: space::GUTTER,
        gap: space::M,
        ..Style::default()
    }
}
fn secondary(id: Id, text: impl Into<String>) -> Node {
    Node::new(id, Kind::Button).text(text).style(Style {
        radius: radius::CARD,
        foreground: Color::Accent,
        background: Color::Subtle,
        ..Style::default()
    })
}

#[cfg(test)]
mod tests {
    use crate::App;
    use native_ui::reconcile;

    use super::*;

    fn env() -> Environment {
        Environment {
            name: "Local app".into(),
            files_dir: String::new(),
            language: "en".into(),
            version: "1.0 (1)".into(),
            modules: "core,storage".into(),
            link: String::new(),
            night: false,
            high_contrast: false,
            reduced_motion: false,
        }
    }

    fn step(app: &mut App, event: Event) {
        let before = app.view(&env());
        assert!(before.accepts(&event), "unavailable action");
        assert!(app.update(event));
        let after = app.view(&env());
        let updates = reconcile(Some(&before), &after).unwrap();
        assert!(!updates.iter().any(|op| matches!(op, Op::ReplaceScreen(_))));
        let snapshot = app.snapshot().unwrap();
        assert!(snapshot.len() < 16_384);
        let mut restored = App::restore(&snapshot).unwrap();
        restored.attach(&env());
        assert_eq!(restored.state.page.route(), app.state.page.route());
        reconcile(None, &restored.view(&env())).unwrap();
    }

    #[test]
    fn counter_is_a_targeted_update_and_stale_offscreen_actions_are_ignored() {
        let mut app = App::default();
        app.attach(&env());
        step(&mut app, Event::Tap(1013));
        assert_eq!(app.view(&env()).find(1011).unwrap().text, "1");
        step(&mut app, Event::Tap(home::OPEN_SETTINGS));
        assert!(!app.update(Event::Tap(1013)));
        step(&mut app, Event::Toggle(4011, true));
        step(&mut app, Event::Toggle(4022, true));
        step(&mut app, Event::Toggle(4030, true));
        assert!(!app.theme().dark);
        assert!(app.theme().reduced_motion);
        step(&mut app, Event::Back);
        assert!(!app.can_go_back());
        assert_eq!(app.view(&env()).find(1011).unwrap().text, "1");
        step(&mut app, Event::Tap(1014));
        assert!(!app.view(&env()).accepts(&Event::Tap(1014)));
    }

    #[test]
    fn deep_links_select_a_validated_document_and_keep_each_tab_history() {
        let mut app = App::default();
        let mut initial = env();
        initial.link = "/about/notices".into();
        app.attach(&initial);
        assert_eq!(app.state.page.route(), Route::Document(Document::Notices));
        let first = app.view(&env()).find(5045).unwrap().text.clone();
        step(&mut app, Event::Tap(5051));
        let second = app.view(&env()).find(5045).unwrap().text.clone();
        assert_ne!(first, second);
        step(&mut app, Event::Select(NAV, 1));
        app = App::restore(&app.snapshot().unwrap()).unwrap();
        app.attach(&env());
        step(&mut app, Event::Select(NAV, 3));
        assert_eq!(app.state.page.route(), Route::Document(Document::Notices));
        let view = app.view(&env());
        assert!(view.find(5044).unwrap().text.starts_with("2 / "));
        assert_eq!(view.find(5045).unwrap().text, second);
        step(&mut app, Event::Link(initial.link));
        let view = app.view(&env());
        assert!(view.find(5044).unwrap().text.starts_with("1 / "));
        assert_eq!(view.find(5045).unwrap().text, first);
        step(&mut app, Event::Tap(5051));
        step(&mut app, Event::Back);
        assert_eq!(app.state.page.route(), Route::About);
        step(&mut app, Event::Tap(about::NOTICES));
        let view = app.view(&env());
        assert!(view.find(5044).unwrap().text.starts_with("1 / "));
        assert_eq!(view.find(5045).unwrap().text, first);
        step(&mut app, Event::Back);
        step(&mut app, Event::Back);
        assert_eq!(app.state.page.route(), Route::Settings);
        step(&mut app, Event::Back);
        assert!(!app.can_go_back());
        for input in [
            "",
            "/other",
            "settings",
            "/about/",
            "/about?token",
            "https://external.example/about",
            "//settings",
        ] {
            assert!(!app.update(Event::Link(input.into())));
            assert!(app.state.page.is_home());
        }
    }

    #[test]
    fn remount_reenables_interrupted_shares_without_replaying_them() {
        let mut app = App::default();
        app.attach(&env());
        let home_share = Event::Tap(1015);
        let about_share = Event::Tap(5013);
        step(&mut app, home_share.clone());
        assert!(!app.view(&env()).accepts(&home_share));
        assert!(matches!(app.take_effects().as_slice(), [Op::Platform(_)]));

        step(&mut app, Event::Tap(home::OPEN_ABOUT));
        app.take_effects();
        step(&mut app, about_share.clone());
        assert!(!app.view(&env()).accepts(&about_share));
        assert!(matches!(app.take_effects().as_slice(), [Op::Platform(_)]));

        app.attach(&env());
        assert!(app.take_effects().is_empty());
        step(&mut app, about_share);
        assert!(matches!(app.take_effects().as_slice(), [Op::Platform(_)]));
        step(&mut app, Event::Select(NAV, 0));
        app.take_effects();
        step(&mut app, home_share);
        assert!(matches!(app.take_effects().as_slice(), [Op::Platform(_)]));
    }

    #[test]
    fn gallery_modal_intercepts_tab_switches_and_back() {
        let mut app = App::default();
        app.attach(&env());
        step(&mut app, Event::Select(NAV, 1));
        step(&mut app, Event::Select(2002, 2));
        step(&mut app, Event::Tap(2062));
        assert!(app.state.page.gallery.has_modal());
        assert!(!app.update(Event::Select(NAV, 2)));
        step(&mut app, Event::Back);
        assert_eq!(app.state.page.route(), Route::Gallery);
        step(&mut app, Event::Back);
        assert!(app.state.page.is_home());
    }

    #[test]
    fn performance_rehydrates_ten_thousand_rows_from_a_tiny_snapshot() {
        let mut app = App::default();
        app.attach(&env());
        step(&mut app, Event::Select(NAV, 2));
        assert_eq!(app.view(&env()).find(3005).unwrap().rows.len(), 10_000);
        assert!(app.snapshot().unwrap().len() < 256);
        step(&mut app, Event::Back);
        assert!(!app.update(Event::Select(3005, 1)));
    }

    #[test]
    fn an_incorrect_stack_cannot_be_restored() {
        let mut page = Page::default();
        page.navigation.push(Route::About);
        assert!(!page.valid());
        page.navigation.select_root(0);
        page.navigation.select(3);
        page.navigation.push(Route::Document(Document::Inventory));
        assert!(!page.valid());
    }

    #[test]
    fn an_out_of_range_page_in_inactive_settings_history_cannot_be_restored() {
        let mut app = App::default();
        app.attach(&env());
        step(&mut app, Event::Link("/about/notices".into()));
        step(&mut app, Event::Tap(5051));
        step(&mut app, Event::Tap(5051));
        step(&mut app, Event::Select(NAV, 0));
        let navigation = &mut app.state.page.navigation;
        navigation.select(3);
        navigation.back();
        navigation.push(Route::Document(Document::License));
        navigation.select(0);
        assert!(App::restore(&app.snapshot().unwrap()).is_none());
    }
}
