use native_design::{Accent, Mode, Preferences, space};
use native_ui::{Event, Id, Kind, Node, Property, Style};

use super::{CopyText, card, gutter, muted, secondary, section, title};

const DARK: Id = 4010;
const LIGHT: Id = 4011;
const SYSTEM: Id = 4012;
const TIDE: Id = 4020;
const IRIS: Id = 4021;
const EMBER: Id = 4022;
const ROSE: Id = 4023;
const DYNAMIC: Id = 4024;
const REDUCE: Id = 4030;
const RESET: Id = 4040;
pub(super) const ABOUT: Id = 4050;

pub(super) fn update(event: &Event, preferences: &mut Preferences) -> bool {
    let before = *preferences;
    match event {
        Event::Toggle(DARK, true) => preferences.mode = Mode::Dark,
        Event::Toggle(LIGHT, true) => preferences.mode = Mode::Light,
        Event::Toggle(SYSTEM, true) => preferences.mode = Mode::System,
        Event::Toggle(TIDE, true) => preferences.accent = Accent::Tide,
        Event::Toggle(IRIS, true) => preferences.accent = Accent::Iris,
        Event::Toggle(EMBER, true) => preferences.accent = Accent::Ember,
        Event::Toggle(ROSE, true) => preferences.accent = Accent::Rose,
        Event::Toggle(DYNAMIC, true) => preferences.accent = Accent::Dynamic,
        Event::Toggle(REDUCE, value) => preferences.reduced_motion = *value,
        Event::Tap(RESET) => *preferences = Preferences::default(),
        _ => return false,
    }
    before != *preferences
}

pub(super) fn view(prefs: &Preferences, c: CopyText, dynamic: bool) -> Node {
    use Kind::*;
    let theme = card(4003).children([
        section(4004, c.t("Theme", "Tema")),
        Node::new(4005, Column).children([
            radio(DARK, c.t("Dark", "Oscuro"), prefs.mode == Mode::Dark),
            radio(LIGHT, c.t("Light", "Claro"), prefs.mode == Mode::Light),
            radio(SYSTEM, c.t("System", "Sistema"), prefs.mode == Mode::System),
        ]),
    ]);
    let colors = card(4006).children([
        section(4007, c.t("Accent color", "Color de acento")),
        Node::new(4008, Grid)
            .property(Property::Value(2))
            .style(Style {
                gap: space::XS,
                ..Style::default()
            })
            .children([
                radio(TIDE, c.t("Tide", "Marea"), prefs.accent == Accent::Tide),
                radio(IRIS, "Iris", prefs.accent == Accent::Iris),
                radio(EMBER, c.t("Ember", "Brasa"), prefs.accent == Accent::Ember),
                radio(ROSE, c.t("Rose", "Rosa"), prefs.accent == Accent::Rose),
            ]),
        radio(
            DYNAMIC,
            c.t("Dynamic", "Dinámico"),
            prefs.accent == Accent::Dynamic,
        )
        .label(c.t("Dynamic Android color", "Color dinámico de Android")),
        muted(
            4009,
            if !dynamic && prefs.accent == Accent::Dynamic {
                c.t(
                    "Dynamic color unavailable. Using Tide.",
                    "Color dinámico no disponible. Se usa Marea.",
                )
            } else {
                c.t(
                    "Uses Android wallpaper color on Android 12+.",
                    "Usa el color del fondo en Android 12+.",
                )
            },
        ),
    ]);
    let motion = card(4031).children([
        section(4032, c.t("Motion", "Movimiento")),
        Node::new(REDUCE, Switch)
            .text(c.t("Reduce motion", "Reducir movimiento"))
            .property(Property::Checked(prefs.reduced_motion)),
        muted(
            4033,
            c.t(
                "Turn off optional animations.",
                "Desactiva las animaciones opcionales.",
            ),
        ),
    ]);
    Node::new(4000, ScrollView).child(
        Node::new(4001, Column).style(gutter()).children([
            title(4002, c.t("Settings", "Ajustes")),
            muted(
                4034,
                if cfg!(feature = "storage") {
                    c.t(
                        "Saved locally on this device.",
                        "Guardado en este dispositivo.",
                    )
                } else {
                    c.t(
                        "Session only. Resets when the app closes.",
                        "Solo esta sesión. Se reinicia al cerrar la app.",
                    )
                },
            ),
            theme,
            colors,
            motion,
            secondary(RESET, c.t("Reset theme", "Restablecer tema"))
                .property(Property::Enabled(*prefs != Preferences::default())),
            Node::new(ABOUT, Button).text(c.t("About", "Acerca de")),
        ]),
    )
}

fn radio(id: Id, name: &str, selected: bool) -> Node {
    Node::new(id, Kind::RadioButton)
        .text(name)
        .property(Property::Checked(selected))
}
