use native_design::{radius, space};
use native_platform::{Outcome, Service, ServiceCall};
use native_ui::{
    Align, Color, Environment, Event, Id, Kind, Motion, Node, Op, Property, Style, Typography,
};
use serde::{Deserialize, Serialize};

use super::{CopyText, card, gutter, muted, section, title};
use crate::features;

const COUNT: Id = 1011;
const MINUS: Id = 1012;
const PLUS: Id = 1013;
const RESET: Id = 1014;
const SHARE: Id = 1015;
const LIMIT: i32 = 9999;
pub(super) const OPEN_COMPONENTS: Id = 1100;
pub(super) const OPEN_LIST: Id = 1120;
pub(super) const OPEN_SETTINGS: Id = 1140;
pub(super) const OPEN_ABOUT: Id = 1160;

#[derive(Default, Deserialize, Serialize)]
pub(super) struct Home {
    count: i32,
    #[serde(skip)]
    sharing: bool,
    #[serde(skip)]
    failed: bool,
}

impl Home {
    pub(super) fn attach(&mut self) {
        self.sharing = false;
    }

    pub(super) fn valid(&self) -> bool {
        self.count.abs_diff(0) <= LIMIT as u32
    }

    pub(super) fn update(
        &mut self,
        event: &Event,
        c: CopyText,
        name: &str,
        effects: &mut Vec<Op>,
    ) -> bool {
        match event {
            Event::Tap(PLUS) if self.count < LIMIT => self.count += 1,
            Event::Tap(MINUS) if self.count > -LIMIT => self.count -= 1,
            Event::Tap(RESET) if self.count != 0 => self.count = 0,
            Event::Tap(SHARE) if !self.sharing => {
                self.sharing = true;
                self.failed = false;
                let text = if c.spanish {
                    format!("Contador de {name}: {}", self.count)
                } else {
                    format!("{name} count: {}", self.count)
                };
                effects.push(Op::Platform(ServiceCall {
                    ticket: SHARE,
                    service: Service::Share(text),
                }));
                return true;
            }
            Event::Platform(reply) if reply.ticket == SHARE && self.sharing => {
                self.sharing = false;
                self.failed = matches!(reply.outcome, Outcome::Failed(_));
                return true;
            }
            _ => return false,
        }
        self.failed = false;
        effects.push(Op::StartAnimation(COUNT, Motion::Pulse));
        true
    }

    pub(super) fn view(&self, env: &Environment, c: CopyText) -> Node {
        use Kind::*;
        let intro = Node::new(1002, Row).style(row(space::S)).children([
            icon(1003, "layers", 44, true),
            Node::new(1004, Column)
                .style(weighted(0))
                .child(title(1005, &env.name)),
            Node::new(1006, Badge)
                .text(c.t("Offline", "Sin conexión"))
                .label(c.t(
                    "Runs offline on this device",
                    "Funciona sin conexión en este dispositivo",
                ))
                .style(Style {
                    foreground: Color::Accent,
                    ..Style::default()
                }),
        ]);

        let count = self.count.to_string();
        let counter = card(1010).children([
            Node::new(1016, Row).style(row(space::XS)).children([
                Node::new(1017, Column)
                    .style(weighted(0))
                    .child(section(1018, c.t("Counter", "Contador"))),
                Node::new(RESET, IconButton)
                    .property(Property::Icon("reset".into()))
                    .property(Property::Enabled(self.count != 0))
                    .label(c.t("Reset count to 0", "Restablecer contador a 0")),
            ]),
            Node::new(1019, Row).style(row(space::XS)).children([
                action(
                    MINUS,
                    "minus",
                    c.t("Decrease count", "Disminuir contador"),
                    self.count > -LIMIT,
                ),
                Node::new(COUNT, Text)
                    .text(&count)
                    .label(format!("{}: {count}", c.t("Count", "Contador")))
                    .style(Style {
                        typography: Typography::Counter,
                        weight: 1,
                        align: Align::Center,
                        ..Style::default()
                    }),
                action(
                    PLUS,
                    "plus",
                    c.t("Increase count", "Aumentar contador"),
                    self.count < LIMIT,
                ),
            ]),
            Node::new(SHARE, Button)
                .text(c.t("Share count", "Compartir contador"))
                .property(Property::Enabled(!self.sharing))
                .style(Style {
                    foreground: Color::Accent,
                    background: Color::Subtle,
                    radius: radius::CARD,
                    ..Style::default()
                }),
            Node::new(1020, Text)
                .visible(self.failed)
                .text(c.t("Could not open share sheet.", "No se pudo abrir compartir."))
                .style(Style {
                    foreground: Color::Danger,
                    ..Style::default()
                }),
        ]);

        Node::new(1000, ScrollView).child(
            Node::new(1001, Column)
                .style(gutter())
                .children([
                    Node::new(1007, Column)
                        .style(Style {
                            gap: space::XS,
                            ..Style::default()
                        })
                        .children([
                            intro,
                            muted(
                                1008,
                                c.t(
                                    "Rust app state with native Android Views.",
                                    "Estado en Rust con vistas nativas de Android.",
                                ),
                            ),
                        ]),
                    counter,
                    section(1030, c.t("Examples", "Ejemplos")),
                    Node::new(1031, Column)
                        .style(Style {
                            gap: space::S,
                            ..Style::default()
                        })
                        .children([
                            example(
                                OPEN_COMPONENTS,
                                "components",
                                c.t("Components", "Componentes"),
                                c.t(
                                    "Inputs, dialogs, and motion.",
                                    "Campos, diálogos y movimiento.",
                                ),
                                c,
                            ),
                            example(
                                OPEN_LIST,
                                "speed",
                                c.t("Performance", "Rendimiento"),
                                c.t(
                                    "Search and update 10,000 rows.",
                                    "Busca y actualiza 10.000 filas.",
                                ),
                                c,
                            ),
                            example(
                                OPEN_SETTINGS,
                                "palette",
                                c.t("Settings", "Ajustes"),
                                c.t("Theme, accent, and motion.", "Tema, color y movimiento."),
                                c,
                            ),
                            example(
                                OPEN_ABOUT,
                                "info",
                                c.t("About", "Acerca de"),
                                c.t(
                                    "Version, modules, and licenses.",
                                    "Versión, módulos y licencias.",
                                ),
                                c,
                            ),
                        ]),
                ])
                .children(features::links()),
        )
    }
}

fn row(gap: u32) -> Style {
    Style {
        gap,
        align: Align::Center,
        ..Style::default()
    }
}
fn weighted(gap: u32) -> Style {
    Style {
        weight: 1,
        gap,
        ..Style::default()
    }
}

fn action(id: Id, icon: &str, label: &str, enabled: bool) -> Node {
    let primary = id == PLUS;
    Node::new(id, Kind::IconButton)
        .label(label)
        .property(Property::Enabled(enabled))
        .property(Property::Icon(icon.into()))
        .style(Style {
            foreground: if !enabled {
                Color::Muted
            } else if primary {
                Color::OnAccent
            } else {
                Color::Accent
            },
            background: if primary && enabled {
                Color::Accent
            } else {
                Color::Subtle
            },
            width: 56,
            height: 56,
            radius: 28,
            ..Style::default()
        })
}

fn icon(id: Id, name: &str, size: u32, filled: bool) -> Node {
    Node::new(id, Kind::Icon)
        .property(Property::Icon(name.into()))
        .style(Style {
            width: size,
            height: size,
            radius: radius::CARD,
            foreground: if filled {
                Color::OnAccent
            } else {
                Color::Accent
            },
            background: if filled { Color::Accent } else { Color::Subtle },
            ..Style::default()
        })
}

fn example(id: Id, symbol: &str, heading: &str, summary: &str, c: CopyText) -> Node {
    Node::new(id, Kind::Row)
        .label(format!("{} {heading}", c.t("Open", "Abrir")))
        .property(Property::Clickable(true))
        .style(Style {
            radius: radius::CARD,
            background: Color::Raised,
            padding: space::S,
            ..row(space::S)
        })
        .children([
            icon(id + 1, symbol, 40, false),
            Node::new(id + 2, Kind::Column)
                .style(weighted(space::XXS))
                .children([
                    Node::new(id + 3, Kind::Text).text(heading).style(Style {
                        typography: Typography::Section,
                        ..Style::default()
                    }),
                    muted(id + 4, summary),
                ]),
            Node::new(id + 5, Kind::Icon)
                .property(Property::Icon("chevron".into()))
                .style(Style {
                    foreground: Color::Muted,
                    ..Style::default()
                }),
        ])
}
