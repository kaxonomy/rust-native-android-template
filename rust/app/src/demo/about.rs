use native_design::space;
use native_platform::{Outcome, Service, ServiceCall};
use native_ui::{Color, Environment, Event, Id, Kind, Node, Op, Property, Style, Typography};
use serde::{Deserialize, Serialize};

use super::{CopyText, card, gutter, muted, secondary, section, title};

pub(super) const UP: Id = 5001;
pub(super) const LICENSE: Id = 5010;
pub(super) const LIBRARIES: Id = 5011;
pub(super) const NOTICES: Id = 5012;
const SHARE: Id = 5013;
const PREVIOUS: Id = 5050;
const NEXT: Id = 5051;
const TEXT: Id = 5052;
const PAGE_BYTES: usize = 6000;

#[derive(Clone, Copy, Debug, Eq, PartialEq, Deserialize, Serialize)]
pub(super) enum Document {
    License,
    Inventory,
    Notices,
}

impl Document {
    fn text(self) -> &'static str {
        match self {
            Self::License => concat!(
                include_str!("../../../../NOTICE"),
                "\n\n",
                include_str!("../../../../LICENSE")
            ),
            Self::Inventory => include_str!("../../../../docs/licenses/inventory.txt"),
            Self::Notices => include_str!("../../../../docs/licenses/THIRD-PARTY-NOTICES.txt"),
        }
    }

    fn label(self, c: CopyText) -> &'static str {
        match self {
            Self::License => c.t(
                "Template license (Apache 2.0)",
                "Licencia de la plantilla (Apache 2.0)",
            ),
            Self::Inventory => c.t("Template dependencies", "Dependencias de la plantilla"),
            Self::Notices => c.t("Open-source licenses", "Licencias de código abierto"),
        }
    }

    fn page(self, index: usize) -> Option<&'static str> {
        pages(self.text()).nth(index)
    }

    pub fn valid_page(self, index: usize) -> bool {
        self.page(index).is_some()
    }
}

fn pages(mut source: &str) -> impl Iterator<Item = &str> {
    std::iter::from_fn(move || {
        if source.is_empty() {
            return None;
        }
        let take = if source.len() <= PAGE_BYTES {
            source.len()
        } else {
            let cutoff = source.floor_char_boundary(PAGE_BYTES);
            source[..cutoff].rfind('\n').map_or(cutoff, |end| end + 1)
        };
        let (page, rest) = source.split_at(take);
        source = rest;
        Some(page)
    })
}

#[derive(Default, Deserialize, Serialize)]
pub(super) struct About {
    page: usize,
    #[serde(skip)]
    sharing: bool,
    #[serde(skip)]
    failed: bool,
}

impl About {
    pub fn attach(&mut self) {
        self.sharing = false;
    }

    pub fn reset_page(&mut self) {
        self.page = 0;
    }

    pub fn valid(&self, doc: Option<Document>) -> bool {
        doc.map_or(self.page == 0, |doc| doc.valid_page(self.page))
    }

    pub fn update(
        &mut self,
        event: &Event,
        name: &str,
        version: &str,
        effects: &mut Vec<Op>,
    ) -> bool {
        match event {
            Event::Tap(SHARE) if !self.sharing => {
                self.sharing = true;
                self.failed = false;
                effects.push(Op::Platform(ServiceCall {
                    ticket: SHARE,
                    service: Service::Share(format!(
                        "{name} {version} ({})",
                        std::env::consts::ARCH
                    )),
                }));
            }
            Event::Platform(reply) if self.sharing && reply.ticket == SHARE => {
                self.sharing = false;
                self.failed = matches!(reply.outcome, Outcome::Failed(_));
            }
            _ => return false,
        }
        true
    }

    pub fn paginate(&mut self, doc: Document, event: &Event, effects: &mut Vec<Op>) -> bool {
        match event {
            Event::Tap(PREVIOUS) if self.page > 0 => self.page -= 1,
            Event::Tap(NEXT) if doc.valid_page(self.page + 1) => self.page += 1,
            _ => return false,
        }
        effects.push(Op::ScrollTo(TEXT, 0));
        true
    }

    pub fn view(&self, env: &Environment, c: CopyText) -> Node {
        use Kind::*;
        let modules = env
            .modules
            .split(',')
            .filter(|name| !name.is_empty())
            .map(|name| match name {
                "core" => c.t("Core", "Base"),
                "storage" => "SQLite",
                "images" => c.t("Images", "Imágenes"),
                "network" => c.t("Networking", "Red"),
                "links" => c.t("Deep links", "Enlaces directos"),
                "notifications" => c.t("Notifications", "Notificaciones"),
                _ => name,
            })
            .collect::<Vec<_>>()
            .join(" · ");
        let version = format!(
            "{} {} · {}",
            c.t("Version", "Versión"),
            env.version,
            std::env::consts::ARCH
        );
        let body = Node::new(5003, Column).style(gutter()).children([
            card(5004).children([
                Node::new(5005, Icon)
                    .property(Property::Icon("layers".to_owned()))
                    .style(Style {
                        foreground: Color::Accent,
                        height: 40,
                        width: 40,
                        ..Style::default()
                    }),
                title(5006, &env.name),
                muted(5007, version),
                Node::new(5008, Text).text(c.t(
                    "Offline demo powered by Rust state and native Android Views.",
                    "Demo sin conexión con estado en Rust y vistas nativas de Android.",
                )),
                secondary(SHARE, c.t("Share app info", "Compartir información"))
                    .property(Property::Enabled(!self.sharing)),
                Node::new(5009, Text)
                    .visible(self.failed)
                    .text(c.t("Could not open share sheet.", "No se pudo abrir compartir."))
                    .style(Style {
                        foreground: Color::Danger,
                        ..Style::default()
                    }),
            ]),
            section(5020, c.t("Active modules", "Módulos activos")),
            Node::new(5021, Text).text(modules),
            section(5022, c.t("Licenses", "Licencias")),
            secondary(LICENSE, Document::License.label(c)),
            secondary(LIBRARIES, Document::Inventory.label(c)),
            secondary(NOTICES, Document::Notices.label(c)),
        ]);
        Node::new(5000, Column).style(fill()).children([
            bar(c.t("About", "Acerca de"), c),
            Node::new(5002, ScrollView).style(fill()).child(body),
        ])
    }

    pub fn document(&self, doc: Document, c: CopyText) -> Node {
        let pages = pages(doc.text());
        let total = pages.count();
        Node::new(5040, Kind::Column).style(fill()).children([
            bar(c.t("Licenses", "Licencias"), c),
            Node::new(TEXT, Kind::ScrollView).style(fill()).child(
                Node::new(5042, Kind::Column).style(gutter()).children([
                    section(5043, doc.label(c)),
                    muted(5044, format!("{} / {total}", self.page + 1)),
                    Node::new(5045, Kind::Text)
                        .text(doc.page(self.page).unwrap_or_default())
                        .style(Style {
                            typography: Typography::Body,
                            ..Style::default()
                        }),
                    Node::new(5046, Kind::Row)
                        .style(Style {
                            gap: space::S,
                            ..Style::default()
                        })
                        .children([
                            Node::new(PREVIOUS, Kind::Button)
                                .text(c.t("Previous", "Anterior"))
                                .style(fill())
                                .property(Property::Enabled(self.page > 0)),
                            Node::new(NEXT, Kind::Button)
                                .text(c.t("Next", "Siguiente"))
                                .style(fill())
                                .property(Property::Enabled(self.page + 1 < total)),
                        ]),
                ]),
            ),
        ])
    }
}

fn bar(name: &str, c: CopyText) -> Node {
    Node::new(UP, Kind::TopAppBar)
        .text(name)
        .label(c.t("Navigate up", "Volver"))
        .property(Property::Icon("back".to_owned()))
}

fn fill() -> Style {
    Style {
        weight: 1,
        ..Style::default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn all_documents_are_complete_and_fit_each_frame() {
        for doc in [Document::License, Document::Inventory, Document::Notices] {
            let chunks: Vec<_> = pages(doc.text()).collect();
            assert!(!chunks.is_empty());
            assert_eq!(chunks.concat(), doc.text());
            assert!(
                chunks
                    .iter()
                    .all(|part| !part.is_empty() && part.len() <= PAGE_BYTES)
            );
        }
        let long = "💡".repeat(9000);
        assert_eq!(pages(&long).collect::<String>(), long);
    }
}
