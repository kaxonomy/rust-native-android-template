//! Portable vocabulary shared by application declarations and the renderer protocol.
#![forbid(unsafe_code)]

use serde::{Deserialize, Serialize};

pub type Id = u32;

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

// Discriminants are Postcard declaration indices. Keep in sync with Wire.kt.
#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Event {
    Tap(Id),
    Edit(Id, String),
    Back,
    Foreground(bool),
    Link(String),
}

#[derive(Clone, Copy, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Kind {
    Screen,
    ScrollView,
    Column,
    Text,
    Button,
    TextField,
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Op {
    CreateView(Id, Kind),
    InsertChild(Id, Id, u32),
    UpdateText(Id, String),
    SetLabel(Id, String),
    ReplaceScreen(Id),
}
