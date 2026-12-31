//! Portable declarations and ordered changes for a native View hierarchy.
//! Postcard enum order is part of the ABI. Mirror in Wire.kt and compatibility fixtures.
#![forbid(unsafe_code)]

mod reconcile;

pub use reconcile::{TreeError, reconcile};

use std::sync::Arc;

use serde::{Deserialize, Serialize};

pub type Id = u32;
pub const MAX_FRAME: usize = 2 * 1024 * 1024;
pub const MAX_NODES: usize = 1024;
pub const MAX_DEPTH: usize = 32;
pub const MAX_ROWS: usize = 20_000;
pub const MAX_TEXT: usize = 8192;
pub const MAX_OPTIONS: usize = 32;
pub const MAX_OPERATIONS: usize = 4096;

/// Platform facts, captured once per attachment. No Android handles cross the boundary.
#[derive(Clone, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
pub struct Environment {
    pub name: String,
    pub files_dir: String,
    pub language: String,
    pub night: bool,
    pub high_contrast: bool,
    pub reduced_motion: bool,
    pub version: String,
    pub modules: String,
    pub link: String,
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Event {
    Tap(Id),
    Edit(Id, String),
    Back,
    Foreground(bool),
    Link(String),
    Toggle(Id, bool),
    Select(Id, u32),
    Dismiss(Id),
    Appearance(u32, u32),
    Platform(native_platform::ServiceReply),
}

impl Event {
    pub fn target(&self) -> Option<Id> {
        match *self {
            Self::Tap(id)
            | Self::Edit(id, _)
            | Self::Toggle(id, _)
            | Self::Select(id, _)
            | Self::Dismiss(id) => Some(id),
            Self::Back
            | Self::Foreground(_)
            | Self::Link(_)
            | Self::Appearance(_, _)
            | Self::Platform(_) => None,
        }
    }
}

#[derive(Clone, Copy, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Kind {
    Screen,
    ScrollView,
    Column,
    Text,
    Button,
    TextField,
    Row,
    Stack,
    Container,
    Spacer,
    Divider,
    VirtualizedList,
    Grid,
    RichText,
    Image,
    Icon,
    Avatar,
    Badge,
    Card,
    IconButton,
    PasswordField,
    SearchField,
    Checkbox,
    Switch,
    RadioButton,
    Slider,
    Dropdown,
    TopAppBar,
    BottomNavigation,
    NavigationDrawer,
    Tabs,
    NavigationStack,
    Dialog,
    BottomSheet,
    Snackbar,
    Tooltip,
    ProgressIndicator,
    SkeletonLoader,
    EmptyState,
    ErrorState,
}

impl Kind {
    pub fn can_text(self) -> bool {
        matches!(
            self,
            Self::Text
                | Self::RichText
                | Self::Button
                | Self::TextField
                | Self::PasswordField
                | Self::SearchField
                | Self::Badge
                | Self::Avatar
                | Self::IconButton
                | Self::Checkbox
                | Self::Switch
                | Self::RadioButton
                | Self::Dropdown
                | Self::TopAppBar
                | Self::Dialog
                | Self::BottomSheet
                | Self::Snackbar
                | Self::Tooltip
                | Self::EmptyState
                | Self::ErrorState
        )
    }

    pub fn can_host(self) -> bool {
        matches!(
            self,
            Self::Screen
                | Self::ScrollView
                | Self::Column
                | Self::Row
                | Self::Stack
                | Self::Container
                | Self::Grid
                | Self::Card
                | Self::NavigationStack
                | Self::NavigationDrawer
                | Self::BottomSheet
                | Self::Dialog
        )
    }
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
pub enum Color {
    #[default]
    Inherit,
    Background,
    Surface,
    Raised,
    Subtle,
    Text,
    Muted,
    Outline,
    Accent,
    OnAccent,
    Danger,
    Success,
    Transparent,
}
#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
pub enum Typography {
    #[default]
    Inherit,
    Display,
    Title,
    Section,
    Body,
    Label,
    Caption,
    Counter,
}
#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
pub enum Align {
    #[default]
    Start,
    Center,
    End,
    Stretch,
}

#[derive(Clone, Copy, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Motion {
    Fade,
    Slide,
    Pulse,
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
pub struct Style {
    pub foreground: Color,
    pub background: Color,
    pub typography: Typography,
    pub padding: u32,
    pub gap: u32,
    pub radius: u32,
    pub border: u32,
    pub elevation: u32,
    pub width: u32,
    pub height: u32,
    pub weight: u32,
    pub align: Align,
    pub margin: u32,
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub struct ListRow {
    pub key: Id,
    pub title: String,
    pub subtitle: String,
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Property {
    Enabled(bool),
    Clickable(bool),
    Checked(bool),
    Loading(bool),
    Value(u32),
    Hint(String),
    Icon(String),
    Options(Vec<String>),
    Source(String),
    Heading(bool),
    Live(bool),
    Icons(Vec<String>),
}

impl Property {
    pub fn tag(&self) -> u8 {
        match self {
            Self::Enabled(_) => 0,
            Self::Clickable(_) => 1,
            Self::Checked(_) => 2,
            Self::Loading(_) => 3,
            Self::Value(_) => 4,
            Self::Hint(_) => 5,
            Self::Icon(_) => 6,
            Self::Options(_) => 7,
            Self::Source(_) => 8,
            Self::Heading(_) => 9,
            Self::Live(_) => 10,
            Self::Icons(_) => 11,
        }
    }

    pub fn reset(&self) -> Self {
        match self {
            Self::Enabled(_) => Self::Enabled(true),
            Self::Clickable(_) => Self::Clickable(false),
            Self::Checked(_) => Self::Checked(false),
            Self::Loading(_) => Self::Loading(false),
            Self::Value(_) => Self::Value(0),
            Self::Hint(_) => Self::Hint(String::new()),
            Self::Icon(_) => Self::Icon(String::new()),
            Self::Options(_) => Self::Options(Vec::new()),
            Self::Source(_) => Self::Source(String::new()),
            Self::Heading(_) => Self::Heading(false),
            Self::Live(_) => Self::Live(false),
            Self::Icons(_) => Self::Icons(Vec::new()),
        }
    }
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Op {
    CreateView(Id, Kind),
    InsertChild(Id, Id, u32),
    UpdateText(Id, String),
    SetLabel(Id, String),
    ReplaceScreen(Id),
    RemoveView(Id),
    RemoveChild(Id, Id),
    MoveChild(Id, Id, u32),
    UpdateProperties(Id, Vec<Property>),
    UpdateVisibility(Id, bool),
    UpdateStyle(Id, Style),
    RequestFocus(Id),
    ScrollTo(Id, u32),
    StartAnimation(Id, Motion),
    SpliceRows(Id, u32, u32, Vec<ListRow>),
    SetTheme(native_design::Theme),
    Platform(native_platform::ServiceCall),
}

/// A stable logical identity, independent from transient native presentation state.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Node {
    pub id: Id,
    pub kind: Kind,
    pub text: String,
    pub label: String,
    pub visible: bool,
    pub style: Style,
    pub properties: Vec<Property>,
    pub rows: Arc<[ListRow]>,
    pub children: Vec<Node>,
}

impl Node {
    pub fn new(id: Id, kind: Kind) -> Self {
        Self {
            id,
            kind,
            text: String::new(),
            label: String::new(),
            visible: true,
            style: Style::default(),
            properties: Vec::new(),
            rows: Arc::default(),
            children: Vec::new(),
        }
    }

    pub fn text(mut self, value: impl Into<String>) -> Self {
        self.text = value.into();
        self
    }
    pub fn label(mut self, value: impl Into<String>) -> Self {
        self.label = value.into();
        self
    }
    pub fn visible(mut self, value: bool) -> Self {
        self.visible = value;
        self
    }
    pub fn style(mut self, value: Style) -> Self {
        self.style = value;
        self
    }
    pub fn property(mut self, value: Property) -> Self {
        self.properties.push(value);
        self
    }
    pub fn rows(mut self, value: Arc<[ListRow]>) -> Self {
        self.rows = value;
        self
    }
    pub fn child(mut self, child: Node) -> Self {
        self.children.push(child);
        self
    }
    pub fn children(mut self, children: impl IntoIterator<Item = Node>) -> Self {
        self.children.extend(children);
        self
    }

    pub fn find(&self, id: Id) -> Option<&Self> {
        if self.id == id {
            Some(self)
        } else {
            self.children.iter().find_map(|it| it.find(id))
        }
    }
}

impl Node {
    /// Authorize the event against the mounted declaration, including all ancestors.
    pub fn accepts(&self, event: &Event) -> bool {
        let Some(id) = event.target() else {
            return true;
        };
        if !self.visible
            || self
                .properties
                .iter()
                .any(|p| matches!(p, Property::Enabled(false) | Property::Loading(true)))
        {
            return false;
        }
        if self.id != id {
            if self.kind == Kind::NavigationStack {
                return self
                    .children
                    .last()
                    .is_some_and(|child| child.accepts(event));
            }
            return self.children.iter().any(|child| child.accepts(event));
        }
        match event {
            Event::Tap(_) => matches!(self.kind, Kind::Button | Kind::IconButton | Kind::TopAppBar | Kind::Dialog | Kind::BottomSheet | Kind::Snackbar | Kind::SearchField)
                || self.properties.contains(&Property::Clickable(true)),
            Event::Edit(_, _) => matches!(self.kind, Kind::TextField | Kind::PasswordField | Kind::SearchField),
            Event::Toggle(_, _) => matches!(self.kind, Kind::Checkbox | Kind::Switch | Kind::RadioButton),
            Event::Select(_, value) => match self.kind {
                Kind::VirtualizedList => self.rows.iter().any(|row| row.key == *value),
                Kind::Slider => *value <= 100,
                Kind::Dropdown | Kind::BottomNavigation | Kind::Tabs | Kind::NavigationDrawer => self.properties.iter()
                    .any(|property| matches!(property, Property::Options(options) if (*value as usize) < options.len())),
                _ => false,
            },
            Event::Dismiss(_) => matches!(self.kind, Kind::Dialog | Kind::BottomSheet | Kind::Snackbar | Kind::NavigationDrawer),
            Event::Back | Event::Foreground(_) | Event::Link(_) | Event::Appearance(_, _) | Event::Platform(_) => true,
        }
    }
}

#[cfg(test)]
mod dispatch_tests {
    use super::*;

    #[test]
    fn events_must_match_active_visible_controls() {
        let tree = Node::new(1, Kind::Screen)
            .child(Node::new(2, Kind::Button))
            .child(
                Node::new(3, Kind::Column)
                    .visible(false)
                    .child(Node::new(4, Kind::Button)),
            )
            .child(Node::new(5, Kind::TextField).property(Property::Enabled(false)))
            .child(Node::new(6, Kind::Tabs).property(Property::Options(vec!["One".into()])));
        assert!(tree.accepts(&Event::Tap(2)));
        assert!(!tree.accepts(&Event::Edit(2, String::new())));
        assert!(!tree.accepts(&Event::Tap(4)));
        assert!(!tree.accepts(&Event::Edit(5, "unexpected".into())));
        assert!(tree.accepts(&Event::Select(6, 0)));
        assert!(!tree.accepts(&Event::Select(6, 1)));
        assert!(!tree.accepts(&Event::Tap(9000)));
        let stack = Node::new(1, Kind::NavigationStack)
            .child(Node::new(2, Kind::Button))
            .child(Node::new(3, Kind::BottomSheet));
        assert!(!stack.accepts(&Event::Tap(2)));
        assert!(stack.accepts(&Event::Tap(3)));
    }
}
