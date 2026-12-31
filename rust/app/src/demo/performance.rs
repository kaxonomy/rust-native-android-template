#[cfg(debug_assertions)]
use std::time::{Duration, Instant};
use std::{collections::HashMap, sync::Arc};

use native_design::space;
use native_platform::{Service, ServiceCall};
use native_ui::{Event, Id, Kind, ListRow, MAX_TEXT, Node, Op, Property, Style};
use serde::{Deserialize, Serialize};

use super::{CopyText, gutter, muted, secondary, title};

const TOTAL: Id = 10_000;
const PAGE: Id = 3000;
const TITLE: Id = 3001;
const SEARCH: Id = 3002;
const FILTER: Id = 3003;
const SUMMARY: Id = 3004;
const LIST: Id = 3005;
const EMPTY: Id = 3006;
const CLEAR: Id = 3007;
const ROW_HINT: Id = 3008;
const EMPTY_SCROLL: Id = 3009;
const EMPTY_CONTENT: Id = 3010;

#[cfg(debug_assertions)]
const DEBUG_HEADER: Id = 3011;
#[cfg(debug_assertions)]
const DEBUG_TITLE: Id = 3012;
#[cfg(debug_assertions)]
const DEBUG_OPEN: Id = 3013;
#[cfg(debug_assertions)]
const DEBUG_SHEET: Id = 3014;
#[cfg(debug_assertions)]
const DEBUG_FILTER_TIME: Id = 3015;
#[cfg(debug_assertions)]
const DEBUG_ROWS: Id = 3016;
#[cfg(debug_assertions)]
const DEBUG_REVISION: Id = 3017;

#[derive(Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
enum Status {
    Active,
    Paused,
    Archived,
}

const FILTERS: [Option<Status>; 4] = [
    None,
    Some(Status::Active),
    Some(Status::Paused),
    Some(Status::Archived),
];

impl Status {
    fn generated(key: Id) -> Self {
        match (key - 1) % 3 {
            0 => Self::Active,
            1 => Self::Paused,
            _ => Self::Archived,
        }
    }

    fn next(self) -> Self {
        match self {
            Self::Active => Self::Paused,
            Self::Paused => Self::Archived,
            Self::Archived => Self::Active,
        }
    }

    fn label(self, c: CopyText) -> &'static str {
        match self {
            Self::Active => c.t("Active", "Activa"),
            Self::Paused => c.t("Paused", "En pausa"),
            Self::Archived => c.t("Archived", "Archivada"),
        }
    }
}

#[derive(Default, Serialize, Deserialize)]
pub(super) struct Performance {
    filter: Option<Status>,
    // Query input can contain pasted text. Keep it in the retained session.
    #[serde(skip)]
    query: String,
    #[serde(skip)]
    edits: HashMap<Id, Status>,
    #[serde(skip)]
    rows: Option<Rows>,
    #[serde(skip)]
    last_edit: Option<(Id, Status)>,
    #[cfg(debug_assertions)]
    #[serde(skip)]
    debug: DebugMetrics,
}

impl Performance {
    pub(super) fn valid(&self) -> bool {
        self.query.len() <= MAX_TEXT
    }

    pub(super) fn prepare(&mut self, c: CopyText) {
        if self
            .rows
            .as_ref()
            .is_some_and(|rows| rows.c.spanish == c.spanish)
        {
            return;
        }
        self.rows = Some(Rows::new(c));
        self.refilter();
    }

    #[cfg(debug_assertions)]
    pub(super) fn has_modal(&self) -> bool {
        self.debug.open
    }

    #[cfg(not(debug_assertions))]
    pub(super) fn has_modal(&self) -> bool {
        false
    }

    pub(super) fn view(&self, c: CopyText) -> Node {
        let rows = self.rows.as_ref().map(|rows| &rows.visible);
        let count = rows.map_or(0, |rows| rows.len());
        let total = format_count(TOTAL as usize, c);
        let visible = format_count(count, c);
        let search_hint = if c.spanish {
            format!("Buscar en {total} filas")
        } else {
            format!("Search {total} rows")
        };
        let summary = if c.spanish {
            format!("Mostrando {visible} de {total} filas")
        } else {
            format!("Showing {visible} of {total} rows")
        };
        let selected = self.filter.map_or(0, |status| status as u32 + 1);
        let filters = [
            c.t("All", "Todas"),
            c.t("Active", "Activas"),
            c.t("Paused", "En pausa"),
            c.t("Archived", "Archivadas"),
        ]
        .map(str::to_owned)
        .into();
        let heading = title(TITLE, c.t("Performance", "Rendimiento"));
        #[cfg(debug_assertions)]
        let heading = Node::new(DEBUG_HEADER, Kind::Row)
            .style(Style {
                gap: space::XS,
                ..Style::default()
            })
            .children([
                Node::new(DEBUG_TITLE, Kind::Column)
                    .style(weighted())
                    .child(heading),
                Node::new(DEBUG_OPEN, Kind::IconButton)
                    .label(c.t("Debug metrics", "Métricas de depuración"))
                    .property(Property::Icon("info".into())),
            ]);

        let page = Node::new(PAGE, Kind::Column)
            .style(Style {
                weight: 1,
                gap: space::XS,
                ..gutter()
            })
            .children([
                heading,
                Node::new(SEARCH, Kind::SearchField)
                    .label(c.t("Search rows", "Buscar filas"))
                    .property(Property::Hint(search_hint))
                    .text(&self.query),
                Node::new(FILTER, Kind::Tabs)
                    .label(c.t("Filter rows by status", "Filtrar filas por estado"))
                    .property(Property::Value(selected))
                    .property(Property::Options(filters)),
                muted(SUMMARY, summary).property(Property::Live(true)),
            ]);

        let page = if let Some(rows) = rows.filter(|rows| !rows.is_empty()) {
            let hint = if let Some((key, status)) = self.last_edit {
                let status = status.label(c);
                if c.spanish {
                    format!("Fila #{key}: {status}.")
                } else {
                    format!("Row #{key} set to {status}.")
                }
            } else {
                c.t(
                    "Tap a row to update its status.",
                    "Toca una fila para cambiar su estado.",
                )
                .to_owned()
            };
            page.children([
                muted(ROW_HINT, hint).property(Property::Live(true)),
                Node::new(LIST, Kind::VirtualizedList)
                    .style(weighted())
                    .rows(Arc::clone(rows)),
            ])
        } else {
            page.child(
                Node::new(EMPTY_SCROLL, Kind::ScrollView)
                    .style(weighted())
                    .child(
                        Node::new(EMPTY_CONTENT, Kind::Column)
                            .style(Style {
                                gap: space::XS,
                                ..Style::default()
                            })
                            .children([
                                Node::new(EMPTY, Kind::EmptyState)
                                    .text(c.t("No matching rows", "Sin filas coincidentes")),
                                secondary(
                                    CLEAR,
                                    c.t("Clear search and filters", "Borrar búsqueda y filtros"),
                                ),
                            ]),
                    ),
            )
        };
        #[cfg(debug_assertions)]
        let page = if self.debug.open {
            page.child(self.debug.view(c, &visible, &total))
        } else {
            page
        };
        page
    }

    pub(super) fn update(&mut self, event: &Event, effects: &mut Vec<Op>) -> bool {
        #[cfg(debug_assertions)]
        if self.debug.open {
            if matches!(
                event,
                Event::Back | Event::Tap(DEBUG_SHEET) | Event::Dismiss(DEBUG_SHEET)
            ) {
                self.debug.open = false;
                return true;
            }
            return false;
        }

        match event {
            Event::Tap(SEARCH) => {
                effects.push(Op::Platform(ServiceCall {
                    ticket: SEARCH,
                    service: Service::Keyboard(false),
                }));
            }
            Event::Edit(SEARCH, text) if text.len() <= MAX_TEXT && *text != self.query => {
                let changed = !self.query.trim().eq_ignore_ascii_case(text.trim());
                self.query.clone_from(text);
                if changed {
                    self.last_edit = None;
                    self.refilter();
                }
            }
            Event::Select(FILTER, index) => {
                let Some(&filter) = FILTERS.get(*index as usize) else {
                    return false;
                };
                if self.filter == filter {
                    return false;
                }
                self.filter = filter;
                self.last_edit = None;
                self.refilter();
            }
            Event::Select(LIST, key) => {
                if !self.cycle_status(*key) {
                    return false;
                }
            }
            Event::Tap(CLEAR)
                if self
                    .rows
                    .as_ref()
                    .is_some_and(|rows| rows.visible.is_empty()) =>
            {
                self.query.clear();
                self.filter = None;
                self.last_edit = None;
                self.refilter();
            }
            #[cfg(debug_assertions)]
            Event::Tap(DEBUG_OPEN) => {
                self.debug.open = true;
                return true;
            }
            _ => return false,
        }
        #[cfg(debug_assertions)]
        {
            self.debug.revision = self.debug.revision.saturating_add(1);
        }
        true
    }

    fn refilter(&mut self) {
        if let Some(rows) = &mut self.rows {
            #[cfg(debug_assertions)]
            let start = Instant::now();
            rows.filter(self.query.trim(), self.filter, &self.edits);
            #[cfg(debug_assertions)]
            {
                self.debug.filter_time = Some(start.elapsed());
            }
        }
    }

    fn cycle_status(&mut self, key: Id) -> bool {
        let Some(rows) = &mut self.rows else {
            return false;
        };
        let Ok(index) = rows.visible.binary_search_by_key(&key, |row| row.key) else {
            return false;
        };
        let generated = Status::generated(key);
        let next = self.edits.get(&key).copied().unwrap_or(generated).next();
        if next == generated {
            self.edits.remove(&key);
        } else {
            self.edits.insert(key, next);
        }

        let subtitle = row_subtitle(key, next, rows.c);
        if self.filter.is_none_or(|status| status == next)
            && matches_query(&rows.visible[index].title, &subtitle, self.query.trim())
        {
            Arc::make_mut(&mut rows.visible)[index].subtitle = subtitle;
        } else {
            // Only the tapped key can stop matching. Leave the retained row order intact.
            rows.visible = rows.visible[..index]
                .iter()
                .chain(&rows.visible[index + 1..])
                .cloned()
                .collect();
        }
        self.last_edit = Some((key, next));
        true
    }
}

struct Rows {
    c: CopyText,
    generated: Arc<[ListRow]>,
    visible: Arc<[ListRow]>,
}

impl Rows {
    fn new(c: CopyText) -> Self {
        let generated: Arc<[_]> = (1..=TOTAL)
            .map(|key| ListRow {
                key,
                title: format!("{} #{key}", c.t("Row", "Fila")),
                subtitle: row_subtitle(key, Status::generated(key), c),
            })
            .collect();
        Self {
            c,
            visible: Arc::clone(&generated),
            generated,
        }
    }

    fn filter(&mut self, query: &str, filter: Option<Status>, edits: &HashMap<Id, Status>) {
        if query.is_empty() && filter.is_none() && edits.is_empty() {
            self.visible = Arc::clone(&self.generated);
            return;
        }
        self.visible = self
            .generated
            .iter()
            .filter_map(|row| {
                let edited = edits.get(&row.key).copied();
                if filter.is_some_and(|wanted| {
                    wanted != edited.unwrap_or_else(|| Status::generated(row.key))
                }) {
                    return None;
                }
                let updated = edited.map(|status| row_subtitle(row.key, status, self.c));
                let subtitle = updated.as_deref().unwrap_or(&row.subtitle);
                matches_query(&row.title, subtitle, query).then(|| ListRow {
                    key: row.key,
                    title: row.title.clone(),
                    subtitle: updated.unwrap_or_else(|| row.subtitle.clone()),
                })
            })
            .collect();
    }
}

fn matches_query(title: &str, subtitle: &str, query: &str) -> bool {
    // The generated terms in both locales use ASCII letters. Compare bytes without
    // building new case-folded strings for each row.
    query.is_empty()
        || [title, subtitle].into_iter().any(|text| {
            text.as_bytes()
                .windows(query.len())
                .any(|part| part.eq_ignore_ascii_case(query.as_bytes()))
        })
}

fn row_subtitle(key: Id, status: Status, c: CopyText) -> String {
    let group = (key - 1) % 4 + 1;
    format!("{} {group} · {}", c.t("Group", "Grupo"), status.label(c))
}

fn weighted() -> Style {
    Style {
        weight: 1,
        ..Style::default()
    }
}

fn format_count(count: usize, c: CopyText) -> String {
    if count < 1_000 {
        count.to_string()
    } else {
        let separator = c.t(",", "\u{202f}");
        format!("{}{separator}{:03}", count / 1_000, count % 1_000)
    }
}

#[cfg(debug_assertions)]
#[derive(Default)]
struct DebugMetrics {
    open: bool,
    filter_time: Option<Duration>,
    revision: u64,
}

#[cfg(debug_assertions)]
impl DebugMetrics {
    fn view(&self, c: CopyText, visible: &str, total: &str) -> Node {
        let mut sheet = Node::new(DEBUG_SHEET, Kind::BottomSheet)
            .text(c.t("Debug metrics", "Métricas de depuración"))
            .property(Property::Options(vec![c.t("Close", "Cerrar").into()]));
        if let Some(duration) = self.filter_time {
            let ms = duration.as_secs_f64() * 1_000.0;
            let text = if c.spanish {
                format!("Filtro: {ms:.3} ms")
            } else {
                format!("Filter time: {ms:.3} ms")
            };
            sheet = sheet.child(muted(DEBUG_FILTER_TIME, text));
        }
        let revision = self.revision;
        let (rows, revision) = if c.spanish {
            (
                format!("Filas: {visible} / {total}"),
                format!("Revisión de estado: #{revision}"),
            )
        } else {
            (
                format!("Rows: {visible} / {total}"),
                format!("State revision: #{revision}"),
            )
        };
        sheet.children([muted(DEBUG_ROWS, rows), muted(DEBUG_REVISION, revision)])
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use native_ui::reconcile;

    fn update(page: &mut Performance, event: Event) -> bool {
        page.update(&event, &mut Vec::new())
    }

    fn mounted(page: &Performance, c: CopyText) -> Node {
        Node::new(1, Kind::Screen).child(page.view(c))
    }

    fn prepared() -> Performance {
        let mut page = Performance::default();
        page.prepare(CopyText::default());
        page
    }

    #[test]
    fn lazily_mounts_ten_thousand_stable_keys_and_reuses_the_viewport_rows() {
        let mut page = Performance::default();
        assert!(page.rows.is_none());
        let c = CopyText::default();
        page.prepare(c);
        let initial = mounted(&page, c);
        let viewport = initial.find(LIST).unwrap();
        assert_eq!(viewport.style.weight, 1);
        assert_eq!(viewport.kind, Kind::VirtualizedList);
        assert_eq!(viewport.rows.len(), TOTAL as usize);
        assert!(viewport.rows.iter().map(|row| row.key).eq(1..=TOTAL));
        let ops = reconcile(None, &initial).unwrap();
        assert!(ops.iter().any(|op| matches!(op,
            Op::SpliceRows(LIST, 0, 0, rows) if rows.len() == TOTAL as usize
        )));

        page.prepare(c);
        let same = mounted(&page, c);
        assert!(Arc::ptr_eq(&viewport.rows, &same.find(LIST).unwrap().rows));
        assert!(reconcile(Some(&initial), &same).unwrap().is_empty());
    }

    #[test]
    fn combines_live_search_and_status_and_clears_an_empty_result() {
        let mut page = prepared();
        let c = CopyText::default();
        assert!(update(&mut page, Event::Select(FILTER, 1)));
        assert!(update(&mut page, Event::Edit(SEARCH, " rOw #6310 ".into())));
        let initial = mounted(&page, c);
        assert_eq!(initial.find(SEARCH).unwrap().text, " rOw #6310 ");
        let only_row = &initial.find(LIST).unwrap().rows;
        assert_eq!(only_row.len(), 1);
        assert_eq!(only_row[0].key, 6310);
        assert!(
            initial
                .find(SUMMARY)
                .unwrap()
                .properties
                .contains(&Property::Live(true))
        );

        assert!(update(&mut page, Event::Edit(SEARCH, "ROW #6310".into())));
        let same_result = mounted(&page, c);
        assert!(Arc::ptr_eq(only_row, &same_result.find(LIST).unwrap().rows));
        assert!(update(&mut page, Event::Select(FILTER, 3)));
        let empty = mounted(&page, c);
        assert!(empty.find(LIST).is_none());
        assert!(empty.find(EMPTY).is_some());
        assert_eq!(
            empty.find(SUMMARY).unwrap().text,
            "Showing 0 of 10,000 rows"
        );
        assert!(reconcile(Some(&same_result), &empty).is_ok());
        assert!(!update(&mut page, Event::Select(LIST, 6310)));
        assert!(!update(&mut page, Event::Select(FILTER, 4)));
        assert!(!update(
            &mut page,
            Event::Edit(SEARCH, "x".repeat(MAX_TEXT + 1))
        ));

        assert!(update(&mut page, Event::Tap(CLEAR)));
        let reset = mounted(&page, c);
        assert_eq!(reset.find(SEARCH).unwrap().text, "");
        assert!(
            reset
                .find(FILTER)
                .unwrap()
                .properties
                .contains(&Property::Value(0))
        );
        assert_eq!(reset.find(LIST).unwrap().rows.len(), TOTAL as usize);
        assert!(!update(&mut page, Event::Tap(CLEAR)));
    }

    #[test]
    fn row_tap_replaces_only_the_changed_row_at_its_existing_key() {
        let mut page = prepared();
        let c = CopyText::default();
        let initial = mounted(&page, c);
        let event = Event::Select(LIST, 9001);
        assert!(initial.accepts(&event));
        assert!(update(&mut page, event.clone()));
        let updated = mounted(&page, c);
        let old_rows = &initial.find(LIST).unwrap().rows;
        let new_rows = &updated.find(LIST).unwrap().rows;
        assert_eq!(old_rows.len(), new_rows.len());
        assert_eq!(new_rows[9000].key, 9001);
        assert_eq!(new_rows[9000].subtitle, "Group 1 · Paused");
        assert_eq!(old_rows[9000].subtitle, "Group 1 · Active");
        let splices: Vec<_> = reconcile(Some(&initial), &updated)
            .unwrap()
            .into_iter()
            .filter(|op| matches!(op, Op::SpliceRows(..)))
            .collect();
        assert_eq!(
            splices,
            [Op::SpliceRows(LIST, 9000, 1, vec![new_rows[9000].clone()])]
        );
        assert!(update(&mut page, event.clone()));
        assert!(update(&mut page, event));
        assert!(page.edits.is_empty());
        assert_eq!(mounted(&page, c).find(LIST).unwrap().rows, *old_rows);
    }

    #[test]
    fn moving_out_of_the_active_filter_removes_only_the_tapped_row() {
        let mut page = prepared();
        let c = CopyText::default();
        assert!(update(&mut page, Event::Select(FILTER, 1)));
        let before = mounted(&page, c);
        assert!(!update(&mut page, Event::Select(LIST, 2)));
        assert!(!update(&mut page, Event::Select(LIST, 0)));
        assert!(update(&mut page, Event::Select(LIST, 4)));
        let after = mounted(&page, c);
        assert_eq!(after.find(LIST).unwrap().rows[1].key, 7);
        assert!(
            reconcile(Some(&before), &after)
                .unwrap()
                .contains(&Op::SpliceRows(LIST, 1, 1, Vec::new()))
        );
        assert!(!update(&mut page, Event::Select(LIST, 4)));
        assert!(update(&mut page, Event::Select(FILTER, 2)));
        assert_eq!(mounted(&page, c).find(LIST).unwrap().rows[1].key, 4);
    }

    #[test]
    fn retains_session_edits_across_locale_changes_and_only_saves_the_filter() {
        let mut page = prepared();
        assert!(update(&mut page, Event::Select(LIST, 9001)));
        assert!(update(&mut page, Event::Select(FILTER, 2)));
        assert!(update(&mut page, Event::Edit(SEARCH, "9001".into())));
        let spanish = CopyText { spanish: true };
        page.prepare(spanish);
        let local = mounted(&page, spanish);
        let row = &local.find(LIST).unwrap().rows[0];
        assert_eq!(row.title, "Fila #9001");
        assert_eq!(row.subtitle, "Grupo 1 · En pausa");
        assert_eq!(local.find(SEARCH).unwrap().text, "9001");

        let saved = postcard::to_allocvec(&page).unwrap();
        assert_eq!(saved.len(), 2);
        let mut restored: Performance = postcard::from_bytes(&saved).unwrap();
        assert!(restored.valid());
        assert!(restored.query.is_empty());
        assert!(restored.edits.is_empty());
        assert!(restored.rows.is_none());
        restored.prepare(spanish);
        let remounted = mounted(&restored, spanish);
        let rows = &remounted.find(LIST).unwrap().rows;
        assert_eq!(rows.len(), 3333);
        assert!(rows.binary_search_by_key(&9001, |row| row.key).is_err());
    }

    #[cfg(debug_assertions)]
    #[test]
    fn diagnostics_render_a_measured_filter_duration_and_dismiss_natively() {
        let mut page = prepared();
        let c = CopyText::default();
        let before = mounted(&page, c);
        assert!(update(&mut page, Event::Edit(SEARCH, "9001".into())));
        let search = mounted(&page, c);
        assert!(update(&mut page, Event::Tap(DEBUG_OPEN)));
        let open = mounted(&page, c);
        assert!(page.has_modal());
        assert_eq!(open.find(DEBUG_SHEET).unwrap().kind, Kind::BottomSheet);
        let measured = page.debug.filter_time.unwrap().as_secs_f64() * 1000.0;
        assert_eq!(
            open.find(DEBUG_FILTER_TIME).unwrap().text,
            format!("Filter time: {measured:.3} ms")
        );
        assert_eq!(open.find(DEBUG_ROWS).unwrap().text, "Rows: 1 / 10,000");
        assert_eq!(
            open.find(DEBUG_REVISION).unwrap().text,
            "State revision: #1"
        );
        assert!(reconcile(Some(&before), &search).is_ok());
        let opening_ops = reconcile(Some(&search), &open).unwrap();
        assert!(
            !opening_ops
                .iter()
                .any(|op| matches!(op, Op::SpliceRows(..)))
        );
        assert!(!update(&mut page, Event::Edit(SEARCH, "stale".into())));
        assert!(update(&mut page, Event::Dismiss(DEBUG_SHEET)));
        assert!(!page.has_modal());
        assert!(mounted(&page, c).find(DEBUG_SHEET).is_none());
        assert!(update(&mut page, Event::Tap(DEBUG_OPEN)));
        assert!(update(&mut page, Event::Back));
        assert!(!page.has_modal());
    }
}
