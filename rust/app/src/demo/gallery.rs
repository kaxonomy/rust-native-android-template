use native_design::{dimensions, space};
use native_platform::{Outcome, Service, ServiceCall, ServiceReply};
use native_ui::{Align, Color, Event, Id, Kind, Motion, Node, Op, Property, Style, Typography};
use serde::{Deserialize, Serialize};

use super::{CopyText, card, gutter, muted, secondary, section, title};

const TABS: Id = 2002;
const SCROLL: Id = 2003;
const ACTION_STATE: Id = 2012;
const HAPTIC: Id = 2013;
const FAVORITE: Id = 2014;
const FIELD: Id = 2032;
const CLEAR: Id = 2034;
const ERROR: Id = 2035;
const SAVE: Id = 2036;
const SAVED: Id = 2037;
const SHOW_HELP: Id = 2042;
const COMPACT: Id = 2043;
const OPEN_DIALOG: Id = 2062;
const OPEN_SHEET: Id = 2063;
const OPEN_SNACKBAR: Id = 2064;
const PROGRESS_SLIDER: Id = 2072;
const PROGRESS_BAR: Id = 2073;
const DIALOG: Id = 2080;
const SHEET: Id = 2081;
const SNACKBAR: Id = 2082;
const EXPAND: Id = 2092;
const PREVIEW: Id = 2093;

const LABEL_LIMIT: usize = 32;
const DRAFT_LIMIT: usize = 128;
const SAMPLE_LABEL: &str = "Rust";

#[derive(Clone, Copy, Default, PartialEq, Eq, Deserialize, Serialize)]
enum Section {
    #[default]
    Actions,
    Inputs,
    Feedback,
    Motion,
}

impl Section {
    fn from_selection(value: u32) -> Option<Self> {
        match value {
            0 => Some(Self::Actions),
            1 => Some(Self::Inputs),
            2 => Some(Self::Feedback),
            3 => Some(Self::Motion),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Default, PartialEq, Eq, Deserialize, Serialize)]
enum ActionState {
    #[default]
    Enabled,
    Disabled,
    Loading,
}

impl ActionState {
    fn from_selection(value: u32) -> Option<Self> {
        match value {
            0 => Some(Self::Enabled),
            1 => Some(Self::Disabled),
            2 => Some(Self::Loading),
            _ => None,
        }
    }
}

#[derive(Clone, Copy)]
enum Modal {
    Reset,
    Sheet,
}

impl Modal {
    fn id(self) -> Id {
        match self {
            Self::Reset => DIALOG,
            Self::Sheet => SHEET,
        }
    }
}

#[derive(Clone, Copy)]
enum Snackbar {
    Saved,
    Preview,
}

#[derive(Clone, Copy)]
enum Feedback {
    #[cfg(feature = "network")]
    SampleUnavailable,
    Reset,
    Cancelled,
    Filled,
    Closed,
    SnackbarAction,
    SnackbarDismissed,
}

impl Feedback {
    fn text(self, c: CopyText) -> &'static str {
        match self {
            Self::Reset => c.t("Form fields reset.", "Campos restablecidos."),
            Self::Cancelled => c.t("Reset canceled.", "Se canceló el restablecimiento."),
            #[cfg(feature = "network")]
            Self::SampleUnavailable => c.t(
                "Could not load the sample.",
                "No se pudo cargar el ejemplo.",
            ),
            Self::Filled => c.t("Sample text added.", "Se añadió el texto de ejemplo."),
            Self::Closed => c.t("Sheet closed.", "Se cerró la hoja."),
            Self::SnackbarAction => c.t(
                "Snackbar action selected.",
                "Acción del aviso seleccionada.",
            ),
            Self::SnackbarDismissed => c.t("Snackbar dismissed.", "Se cerró el aviso."),
        }
    }
}

enum Validation {
    Required,
    TooLong,
}

impl Validation {
    fn check(label: &str) -> Result<&str, Self> {
        if label.trim().is_empty() {
            Err(Self::Required)
        } else if label.chars().count() > LABEL_LIMIT {
            Err(Self::TooLong)
        } else {
            Ok(label.trim())
        }
    }

    fn message(self, c: CopyText) -> String {
        match self {
            Self::Required => c
                .t(
                    "Enter a value to continue.",
                    "Ingresa un valor para continuar.",
                )
                .into(),
            Self::TooLong if c.spanish => format!("Usa {LABEL_LIMIT} caracteres como máximo."),
            Self::TooLong => format!("Use at most {LABEL_LIMIT} characters."),
        }
    }
}

#[derive(Deserialize, Serialize)]
pub(super) struct Gallery {
    section: Section,
    action_state: ActionState,
    favorite: bool,
    draft: String,
    saved: Option<String>,
    attempted: bool,
    show_help: bool,
    compact: bool,
    progress: u8,
    expanded: bool,
    #[serde(skip)]
    modal: Option<Modal>,
    #[serde(skip)]
    snackbar: Option<Snackbar>,
    #[serde(skip)]
    feedback: Option<Feedback>,
    #[serde(skip)]
    haptic_serial: u32,
    #[serde(skip)]
    haptic_pending: Option<u32>,
    #[serde(skip)]
    haptic_applied: Option<bool>,
    #[cfg(feature = "network")]
    #[serde(skip)]
    sample: super::sample::Sample,
}

impl Default for Gallery {
    fn default() -> Self {
        Self {
            section: Section::Actions,
            action_state: ActionState::Enabled,
            favorite: false,
            draft: String::new(),
            saved: None,
            attempted: false,
            show_help: true,
            compact: false,
            progress: 40,
            expanded: false,
            modal: None,
            snackbar: None,
            feedback: None,
            haptic_serial: 0,
            haptic_pending: None,
            haptic_applied: None,
            #[cfg(feature = "network")]
            sample: super::sample::Sample::default(),
        }
    }
}

impl Gallery {
    pub(super) fn attach(&mut self) {
        if self.haptic_pending.take().is_some() {
            self.haptic_applied = Some(false);
        }
        self.snackbar = None;
    }

    pub(super) fn valid(&self) -> bool {
        self.draft.chars().count() <= DRAFT_LIMIT
            && self
                .saved
                .as_deref()
                .is_none_or(|saved| Validation::check(saved).is_ok_and(|label| label == saved))
            && self.progress <= 100
    }

    pub(super) fn has_modal(&self) -> bool {
        self.modal.is_some()
    }

    pub(super) fn view(&self, c: CopyText) -> Node {
        let content = match self.section {
            Section::Actions => self.actions(c),
            Section::Inputs => self.inputs(c),
            Section::Feedback => self.feedback(c),
            Section::Motion => self.motion(c),
        };
        let mut root = Node::new(2000, Kind::Column)
            .style(Style {
                weight: 1,
                ..Style::default()
            })
            .children([
                Node::new(2001, Kind::Column)
                    .style(Style {
                        padding: space::GUTTER,
                        ..Style::default()
                    })
                    .child(title(2004, c.t("Components", "Componentes"))),
                Node::new(TABS, Kind::Tabs)
                    .label(c.t("Component categories", "Categorías de componentes"))
                    .property(Property::Value(self.section as u32))
                    .property(Property::Options(vec![
                        c.t("Actions", "Acciones").into(),
                        c.t("Inputs", "Campos").into(),
                        c.t("Feedback", "Avisos").into(),
                        c.t("Motion", "Movimiento").into(),
                    ])),
                Node::new(SCROLL, Kind::ScrollView)
                    .style(Style {
                        weight: 1,
                        ..Style::default()
                    })
                    .child(content),
            ]);
        if let Some(modal) = self.modal {
            root = root.child(match modal {
                Modal::Reset => Node::new(DIALOG, Kind::Dialog)
                    .text(c.t("Reset form values?", "¿Restablecer formulario?"))
                    .property(Property::Hint(
                        c.t(
                            "Clear the fields on this screen.",
                            "Borra los campos de esta pantalla.",
                        )
                        .into(),
                    ))
                    .property(Property::Options(vec![
                        c.t("Reset fields", "Restablecer campos").into(),
                        c.t("Cancel", "Cancelar").into(),
                    ])),
                Modal::Sheet => Node::new(SHEET, Kind::BottomSheet)
                    .text(c.t("Quick actions", "Acciones rápidas"))
                    .property(Property::Options(vec![
                        c.t("Fill sample text", "Rellenar ejemplo").into(),
                        c.t("Close", "Cerrar").into(),
                    ])),
            });
        }
        if let Some(snackbar) = self.snackbar {
            let (message, options) = match snackbar {
                Snackbar::Saved => (
                    c.t("Saved for this session.", "Guardado para esta sesión."),
                    vec![],
                ),
                Snackbar::Preview => (
                    c.t("This is a snackbar.", "Este es un aviso temporal."),
                    vec![c.t("Done", "Listo").into()],
                ),
            };
            root = root.child(
                Node::new(SNACKBAR, Kind::Snackbar)
                    .text(message)
                    .property(Property::Options(options)),
            );
        }
        root
    }

    fn actions(&self, c: CopyText) -> Node {
        let enabled = self.action_state == ActionState::Enabled;
        let loading = self.action_state == ActionState::Loading || self.haptic_pending.is_some();
        let mut examples = card(2011).children([
            Node::new(ACTION_STATE, Kind::Dropdown)
                .label(c.t("Preview state", "Estado de la vista"))
                .property(Property::Value(self.action_state as u32))
                .property(Property::Options(vec![
                    c.t("Enabled", "Activo").into(),
                    c.t("Disabled", "Desactivado").into(),
                    c.t("Loading", "Cargando").into(),
                ])),
            Node::new(HAPTIC, Kind::Button)
                .text(if loading {
                    c.t("Loading…", "Cargando…")
                } else {
                    c.t("Try haptic feedback", "Probar respuesta háptica")
                })
                .property(Property::Icon("spark".into()))
                .property(Property::Enabled(enabled))
                .property(Property::Loading(loading)),
        ]);
        if self.action_state == ActionState::Loading {
            examples = examples.child(
                Node::new(2015, Kind::ProgressIndicator)
                    .label(c.t("Loading…", "Cargando…"))
                    .property(Property::Loading(true)),
            );
        } else if let Some(applied) = self.haptic_applied {
            let message = if applied {
                c.t("Haptic feedback played.", "Se activó la respuesta háptica.")
            } else {
                c.t(
                    "Haptic feedback unavailable.",
                    "Respuesta háptica no disponible.",
                )
            };
            examples = examples.child(muted(2016, message).property(Property::Live(true)));
        }
        Node::new(2010, Kind::Column).style(gutter()).children([
            section(2017, c.t("Buttons", "Botones")),
            examples,
            card(2020).child(
                Node::new(2021, Kind::Row)
                    .style(Style {
                        align: Align::Center,
                        gap: space::S,
                        ..Style::default()
                    })
                    .children([
                        Node::new(2022, Kind::Avatar).text("R").style(Style {
                            radius: dimensions::LIST_LEADING_SIZE / 2,
                            background: native_ui::Color::Subtle,
                            foreground: native_ui::Color::Accent,
                            width: dimensions::LIST_LEADING_SIZE,
                            height: dimensions::LIST_LEADING_SIZE,
                            ..Style::default()
                        }),
                        Node::new(2023, Kind::Column)
                            .style(Style {
                                gap: space::XXS,
                                weight: 1,
                                ..Style::default()
                            })
                            .children([
                                section(2024, SAMPLE_LABEL),
                                Node::new(2025, Kind::RichText)
                                    .text(c.t(
                                        "Native **Android** Views",
                                        "Vistas nativas de **Android**",
                                    ))
                                    .style(Style {
                                        typography: Typography::Label,
                                        foreground: Color::Muted,
                                        ..Style::default()
                                    }),
                            ]),
                        Node::new(FAVORITE, Kind::IconButton)
                            .label(if self.favorite {
                                c.t("Remove favorite", "Quitar de favoritos")
                            } else {
                                c.t("Add favorite", "Añadir a favoritos")
                            })
                            .property(Property::Icon("heart".into()))
                            .property(Property::Checked(self.favorite))
                            .property(Property::Enabled(enabled)),
                    ]),
            ),
        ])
    }

    fn inputs(&self, c: CopyText) -> Node {
        let count = self.draft.chars().count();
        let mut form = card(2031);
        if self.compact {
            form.style.padding = space::S;
            form.style.gap = space::XS;
        }
        form = form
            .child(
                Node::new(FIELD, Kind::TextField)
                    .label(c.t("Label", "Etiqueta"))
                    .text(&self.draft)
                    .property(Property::Hint(
                        c.t("Enter a short label", "Escribe una etiqueta corta")
                            .into(),
                    )),
            )
            .child(
                Node::new(2033, Kind::Row)
                    .style(Style {
                        align: Align::Center,
                        gap: space::XS,
                        ..Style::default()
                    })
                    .children([
                        muted(2038, format!("{count}/{LABEL_LIMIT}"))
                            .label(if c.spanish {
                                format!("{count} de {LABEL_LIMIT} caracteres")
                            } else {
                                format!("{count} of {LABEL_LIMIT} characters")
                            })
                            .visible(self.show_help),
                        Node::new(2039, Kind::Spacer).style(Style {
                            weight: 1,
                            ..Style::default()
                        }),
                        Node::new(CLEAR, Kind::IconButton)
                            .label(c.t("Clear text", "Borrar texto"))
                            .visible(count != 0)
                            .property(Property::Icon("close".into())),
                    ]),
            );
        if self.attempted
            && let Err(error) = Validation::check(&self.draft)
        {
            form = form.child(Node::new(ERROR, Kind::ErrorState).text(error.message(c)));
        }
        form = form.child(Node::new(SAVE, Kind::Button).text(c.t("Save entry", "Guardar entrada")));
        if let Some(saved) = &self.saved {
            let message = if c.spanish {
                format!("Entrada guardada: {saved}")
            } else {
                format!("Saved entry: {saved}")
            };
            form = form.child(muted(SAVED, message).style(Style {
                foreground: Color::Success,
                typography: Typography::Label,
                ..Style::default()
            }));
        }
        Node::new(2030, Kind::Column).style(gutter()).children([
            section(2040, c.t("Form inputs", "Campos de formulario")),
            form,
            section(2041, c.t("Switches", "Interruptores")),
            card(2044).children([
                Node::new(SHOW_HELP, Kind::Switch)
                    .text(c.t("Show helper text", "Mostrar texto de ayuda"))
                    .property(Property::Checked(self.show_help)),
                Node::new(COMPACT, Kind::Switch)
                    .text(c.t("Compact spacing", "Espaciado compacto"))
                    .property(Property::Checked(self.compact)),
            ]),
        ])
    }

    fn feedback(&self, c: CopyText) -> Node {
        let mut overlays = card(2061).children([
            secondary(OPEN_DIALOG, c.t("Open dialog", "Abrir diálogo")),
            secondary(OPEN_SHEET, c.t("Open sheet", "Abrir hoja")),
            secondary(OPEN_SNACKBAR, c.t("Show snackbar", "Mostrar aviso")),
        ]);
        if let Some(feedback) = self.feedback {
            overlays = overlays.child(muted(2065, feedback.text(c)).property(Property::Live(true)));
        }
        let progress = self.progress;
        let complete = if c.spanish {
            format!("{progress}% completado")
        } else {
            format!("{progress}% complete")
        };
        Node::new(2060, Kind::Column).style(gutter()).children([
            section(2066, c.t("Dialogs & sheet", "Diálogos y hoja")),
            overlays,
            section(2070, c.t("Progress", "Progreso")),
            card(2071).children([
                muted(2074, &complete),
                Node::new(PROGRESS_BAR, Kind::ProgressIndicator)
                    .label(c.t("Task progress", "Progreso de la tarea"))
                    .property(Property::Value(u32::from(progress)))
                    .property(Property::Hint(complete)),
                Node::new(PROGRESS_SLIDER, Kind::Slider)
                    .label(c.t("Set progress", "Ajustar progreso"))
                    .property(Property::Value(u32::from(progress))),
            ]),
        ])
    }

    fn motion(&self, c: CopyText) -> Node {
        let mut content = Node::new(2090, Kind::Column).style(gutter()).children([
            section(2091, c.t("Animation", "Animación")),
            secondary(
                EXPAND,
                if self.expanded {
                    c.t("Collapse preview", "Contraer vista")
                } else {
                    c.t("Expand preview", "Expandir vista")
                },
            ),
        ]);
        if self.expanded {
            content = content.child(
                card(PREVIEW).children([
                    Node::new(2094, Kind::Icon)
                        .property(Property::Icon("layers".into()))
                        .style(Style {
                            foreground: Color::Accent,
                            ..Style::default()
                        }),
                    Node::new(2095, Kind::Text).text(c.t(
                        "Transitions follow your motion preference in Settings.",
                        "Las transiciones respetan tu ajuste de movimiento.",
                    )),
                ]),
            );
        }
        content
    }

    pub(super) fn update(&mut self, event: &Event, effects: &mut Vec<Op>) -> bool {
        if let Event::Platform(reply) = event {
            return self.haptic_result(reply);
        }
        if let Some(modal) = self.modal {
            return self.update_modal(modal, event, effects);
        }
        match *event {
            Event::Select(TABS, value) => {
                let Some(section) = Section::from_selection(value) else {
                    return false;
                };
                if self.section == section {
                    return false;
                }
                self.show_section(section, effects);
                return true;
            }
            Event::Tap(SNACKBAR) if matches!(self.snackbar, Some(Snackbar::Preview)) => {
                self.snackbar = None;
                self.feedback = Some(Feedback::SnackbarAction);
                return true;
            }
            Event::Dismiss(SNACKBAR) if self.snackbar.is_some() => {
                if matches!(self.snackbar.take(), Some(Snackbar::Preview)) {
                    self.feedback = Some(Feedback::SnackbarDismissed);
                }
                return true;
            }
            _ => {}
        }
        match self.section {
            Section::Actions => self.update_actions(event, effects),
            Section::Inputs => self.update_inputs(event),
            Section::Feedback => self.update_feedback(event),
            Section::Motion if *event == Event::Tap(EXPAND) => {
                self.expanded = !self.expanded;
                if self.expanded {
                    effects.push(Op::StartAnimation(PREVIEW, Motion::Slide));
                }
                true
            }
            Section::Motion => false,
        }
    }

    fn show_section(&mut self, section: Section, effects: &mut Vec<Op>) {
        self.section = section;
        self.snackbar = None;
        effects.push(Op::ScrollTo(SCROLL, 0));
    }

    fn update_actions(&mut self, event: &Event, effects: &mut Vec<Op>) -> bool {
        let enabled = self.action_state == ActionState::Enabled;
        match *event {
            Event::Select(ACTION_STATE, value) => {
                let Some(state) = ActionState::from_selection(value) else {
                    return false;
                };
                if state == self.action_state {
                    return false;
                }
                self.action_state = state;
            }
            Event::Tap(FAVORITE) if enabled => self.favorite = !self.favorite,
            Event::Tap(HAPTIC) if enabled && self.haptic_pending.is_none() => {
                let ticket = 2_000 + self.haptic_serial;
                self.haptic_serial = (self.haptic_serial + 1) % 1_000;
                self.haptic_applied = None;
                self.haptic_pending = Some(ticket);
                effects.push(Op::Platform(ServiceCall {
                    ticket,
                    service: Service::Haptic,
                }));
            }
            _ => return false,
        }
        true
    }

    fn haptic_result(&mut self, reply: &ServiceReply) -> bool {
        if self.haptic_pending != Some(reply.ticket) {
            return false;
        }
        self.haptic_pending = None;
        self.haptic_applied = Some(matches!(reply.outcome, Outcome::Flag(true)));
        true
    }

    fn update_inputs(&mut self, event: &Event) -> bool {
        match event {
            Event::Edit(FIELD, value)
                if value.chars().count() <= DRAFT_LIMIT && *value != self.draft =>
            {
                self.draft.clone_from(value);
            }
            Event::Tap(CLEAR) if !self.draft.is_empty() => {
                self.draft.clear();
                self.attempted = false;
            }
            Event::Tap(SAVE) => {
                if let Ok(label) = Validation::check(&self.draft) {
                    self.saved = Some(label.to_owned());
                    self.attempted = false;
                    self.snackbar = Some(Snackbar::Saved);
                } else if self.attempted {
                    return false;
                } else {
                    self.attempted = true;
                }
            }
            Event::Toggle(SHOW_HELP, checked) if *checked != self.show_help => {
                self.show_help = *checked;
            }
            Event::Toggle(COMPACT, checked) if *checked != self.compact => self.compact = *checked,
            _ => return false,
        }
        true
    }

    fn update_feedback(&mut self, event: &Event) -> bool {
        match *event {
            Event::Tap(OPEN_DIALOG) => {
                self.snackbar = None;
                self.modal = Some(Modal::Reset);
            }
            Event::Tap(OPEN_SHEET) => {
                self.snackbar = None;
                self.modal = Some(Modal::Sheet);
            }
            Event::Tap(OPEN_SNACKBAR) if self.snackbar.is_none() => {
                self.feedback = None;
                self.snackbar = Some(Snackbar::Preview);
            }
            Event::Select(PROGRESS_SLIDER, value)
                if value <= 100 && value != u32::from(self.progress) =>
            {
                self.progress = value as u8;
            }
            _ => return false,
        }
        true
    }

    fn update_modal(&mut self, modal: Modal, event: &Event, effects: &mut Vec<Op>) -> bool {
        let confirmed = match *event {
            Event::Tap(id) if id == modal.id() => true,
            Event::Dismiss(id) if id == modal.id() => false,
            Event::Back => false,
            _ => return false,
        };
        self.modal = None;
        self.feedback = Some(match (modal, confirmed) {
            (Modal::Reset, true) => {
                self.draft.clear();
                self.attempted = false;
                Feedback::Reset
            }
            (Modal::Reset, false) => Feedback::Cancelled,
            (Modal::Sheet, true) => {
                #[cfg(feature = "network")]
                let label = match self.sample.label() {
                    Ok(value) => value,
                    Err(error) => {
                        tracing::warn!(target:"native_app", reason = %error, "could not read sample");
                        self.feedback = Some(Feedback::SampleUnavailable);
                        return true;
                    }
                };
                #[cfg(not(feature = "network"))]
                let label = SAMPLE_LABEL.to_owned();
                self.draft = label;
                self.attempted = false;
                self.show_section(Section::Inputs, effects);
                Feedback::Filled
            }
            (Modal::Sheet, false) => Feedback::Closed,
        });
        true
    }
}

#[cfg(test)]
mod tests {
    use native_ui::reconcile;

    use super::*;

    fn screen(gallery: &Gallery, spanish: bool) -> Node {
        Node::new(1, Kind::Screen).child(gallery.view(CopyText { spanish }))
    }

    fn apply(gallery: &mut Gallery, event: Event) -> Vec<Op> {
        let before = screen(gallery, false);
        let mut effects = Vec::new();
        assert!(before.accepts(&event));
        assert!(gallery.update(&event, &mut effects));
        for spanish in [false, true] {
            assert!(reconcile(Some(&before), &screen(gallery, spanish)).is_ok());
        }
        effects
    }

    #[test]
    fn validates_saves_and_restores_bounded_labels() -> Result<(), postcard::Error> {
        let mut gallery = Gallery::default();
        assert!(reconcile(None, &screen(&gallery, false)).is_ok());
        assert_eq!(
            apply(&mut gallery, Event::Select(TABS, 1)),
            [Op::ScrollTo(SCROLL, 0)]
        );
        apply(&mut gallery, Event::Tap(SAVE));
        assert_eq!(
            screen(&gallery, false)
                .find(ERROR)
                .map(|node| node.text.as_str()),
            Some("Enter a value to continue.")
        );
        apply(
            &mut gallery,
            Event::Edit(FIELD, "é".repeat(LABEL_LIMIT + 1)),
        );
        assert!(screen(&gallery, true).find(ERROR).is_some());
        assert!(!gallery.update(
            &Event::Edit(FIELD, "é".repeat(DRAFT_LIMIT + 1)),
            &mut Vec::new()
        ));
        apply(&mut gallery, Event::Tap(CLEAR));
        apply(&mut gallery, Event::Edit(FIELD, "  Mañana  ".into()));
        apply(&mut gallery, Event::Tap(SAVE));
        apply(&mut gallery, Event::Toggle(SHOW_HELP, false));
        apply(&mut gallery, Event::Toggle(COMPACT, true));

        let bytes = postcard::to_allocvec(&gallery)?;
        let restored: Gallery = postcard::from_bytes(&bytes)?;
        assert!(restored.valid());
        assert_eq!(restored.saved.as_deref(), Some("Mañana"));
        assert!(!restored.show_help && restored.compact);
        assert!(screen(&restored, false).find(SNACKBAR).is_none());
        assert!(screen(&restored, false).find(ERROR).is_none());
        Ok(())
    }

    #[test]
    fn dismisses_overlays_and_applies_only_the_confirmed_action() {
        let mut gallery = Gallery::default();
        apply(&mut gallery, Event::Select(TABS, 2));
        apply(&mut gallery, Event::Tap(OPEN_SHEET));
        assert!(gallery.has_modal());
        assert!(!gallery.update(&Event::Tap(DIALOG), &mut Vec::new()));
        assert!(!gallery.update(&Event::Select(TABS, 0), &mut Vec::new()));
        assert_eq!(
            apply(&mut gallery, Event::Tap(SHEET)),
            [Op::ScrollTo(SCROLL, 0)]
        );
        assert_eq!(gallery.draft, SAMPLE_LABEL);

        apply(&mut gallery, Event::Select(TABS, 2));
        apply(&mut gallery, Event::Tap(OPEN_DIALOG));
        apply(&mut gallery, Event::Back);
        assert!(!gallery.has_modal());
        assert_eq!(gallery.draft, SAMPLE_LABEL);
        apply(&mut gallery, Event::Tap(OPEN_DIALOG));
        apply(&mut gallery, Event::Tap(DIALOG));
        assert!(gallery.draft.is_empty());

        apply(&mut gallery, Event::Tap(OPEN_SNACKBAR));
        apply(&mut gallery, Event::Tap(SNACKBAR));
        assert!(matches!(gallery.feedback, Some(Feedback::SnackbarAction)));
        apply(&mut gallery, Event::Tap(OPEN_SNACKBAR));
        apply(&mut gallery, Event::Dismiss(SNACKBAR));
        assert!(matches!(
            gallery.feedback,
            Some(Feedback::SnackbarDismissed)
        ));

        apply(&mut gallery, Event::Select(PROGRESS_SLIDER, 80));
        assert!(
            screen(&gallery, false)
                .find(PROGRESS_BAR)
                .is_some_and(|bar| bar.properties.contains(&Property::Value(80)))
        );
    }

    #[test]
    fn follows_native_replies_control_states_and_motion() {
        let mut gallery = Gallery::default();
        apply(&mut gallery, Event::Tap(FAVORITE));
        assert!(gallery.favorite);
        apply(&mut gallery, Event::Select(ACTION_STATE, 2));
        assert!(!screen(&gallery, false).accepts(&Event::Tap(HAPTIC)));
        assert!(!gallery.update(&Event::Tap(FAVORITE), &mut Vec::new()));
        apply(&mut gallery, Event::Select(ACTION_STATE, 0));
        let effects = apply(&mut gallery, Event::Tap(HAPTIC));
        assert!(matches!(
            effects.as_slice(),
            [Op::Platform(ServiceCall {
                service: Service::Haptic,
                ..
            })]
        ));
        let Some(ticket) = gallery.haptic_pending else {
            panic!("the haptic request has no pending ticket");
        };
        assert!(!gallery.update(
            &Event::Platform(ServiceReply {
                ticket: ticket + 1,
                outcome: Outcome::Flag(true),
            }),
            &mut Vec::new(),
        ));

        apply(&mut gallery, Event::Select(TABS, 3));
        apply(
            &mut gallery,
            Event::Platform(ServiceReply {
                ticket,
                outcome: Outcome::Flag(false),
            }),
        );
        assert_eq!(gallery.haptic_applied, Some(false));
        assert_eq!(
            apply(&mut gallery, Event::Tap(EXPAND)),
            [Op::StartAnimation(PREVIEW, Motion::Slide)]
        );
        assert!(screen(&gallery, false).find(PREVIEW).is_some());
        apply(&mut gallery, Event::Tap(EXPAND));
        assert!(screen(&gallery, false).find(PREVIEW).is_none());
    }
}
