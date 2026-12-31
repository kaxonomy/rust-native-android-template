//! Semantic design tokens and platform-independent theme resolution.
#![forbid(unsafe_code)]

#[cfg(test)]
mod tests;
mod tokens;

pub use tokens::{border, dimensions, elevation, motion, radius, space, typography};

use serde::{Deserialize, Serialize};

use tokens::{DARK, LIGHT, Palette};

const MIN_TEXT_CONTRAST: f64 = 4.7;
const MIN_ON_ACCENT_CONTRAST: f64 = 6.4;
const MAX_RGB: u32 = 0xFF_FF_FF;

/// The renderer's resolved theme. Field order is part of the Postcard contract.
#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub struct Theme {
    pub dark: bool,
    pub high_contrast: bool,
    pub reduced_motion: bool,
    /// Opaque RGB in semantic color order, from Background to Success.
    pub colors: Vec<u32>,
    /// System sans metrics in semantic typography order, from Display to Counter.
    pub fonts: Vec<Font>,
    pub duration_ms: u32,
    pub easing: Easing,
    pub icon_size: u32,
    pub control_height: u32,
}

#[derive(Clone, Copy, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub struct Font {
    pub size_sp: u32,
    pub weight: u32,
}

#[derive(Clone, Copy, Debug, Deserialize, Serialize, PartialEq, Eq)]
pub enum Easing {
    Standard,
    Linear,
    Emphasized,
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
pub enum Mode {
    #[default]
    Dark,
    Light,
    System,
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
pub enum Accent {
    #[default]
    Tide,
    Iris,
    Ember,
    Rose,
    Dynamic,
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Serialize, PartialEq, Eq)]
pub struct Preferences {
    pub mode: Mode,
    pub accent: Accent,
    pub reduced_motion: bool,
}

/// Current platform appearance and optional dynamic RGB values. Zero means unavailable.
#[derive(Clone, Copy, Debug, Default)]
pub struct Appearance {
    pub night: bool,
    pub high_contrast: bool,
    pub reduced_motion: bool,
    pub dark_accent: u32,
    pub light_accent: u32,
}

/// Resolve user preferences with the platform's accessibility settings.
pub fn resolve(preferences: Preferences, appearance: Appearance) -> Theme {
    let dark = match preferences.mode {
        Mode::Dark => true,
        Mode::Light => false,
        Mode::System => appearance.night,
    };
    let palette = if dark { &DARK } else { &LIGHT };
    let high_contrast = appearance.high_contrast;
    let reduced_motion = preferences.reduced_motion || appearance.reduced_motion;
    let muted = if high_contrast {
        palette.text
    } else {
        palette.muted
    };
    let accent = match preferences.accent {
        Accent::Tide => palette.tide,
        Accent::Iris => palette.iris,
        Accent::Ember => palette.ember,
        Accent::Rose => palette.rose,
        Accent::Dynamic => {
            let (source, endpoint) = if dark {
                (appearance.dark_accent, MAX_RGB)
            } else {
                (appearance.light_accent, 0)
            };
            dynamic_accent(palette, source, endpoint).unwrap_or(palette.tide)
        }
    };
    let [background, surface, raised, subtle] = palette.surfaces;

    Theme {
        dark,
        high_contrast,
        reduced_motion,
        colors: vec![
            background,
            surface,
            raised,
            subtle,
            palette.text,
            muted,
            palette.outline,
            accent,
            palette.on_accent,
            palette.danger,
            palette.success,
        ],
        fonts: typography::RENDERER_ORDER
            .map(|metrics| metrics.font)
            .to_vec(),
        duration_ms: if reduced_motion { 0 } else { motion::STATE_MS },
        easing: motion::STATE_EASING,
        icon_size: dimensions::ICON_SIZE,
        control_height: dimensions::CONTROL_HEIGHT,
    }
}

/// The warning swatch for custom presentations that can consume literal RGB.
pub fn warning(dark: bool) -> u32 {
    if dark { DARK.warning } else { LIGHT.warning }
}

fn dynamic_accent(palette: &Palette, source: u32, endpoint: u32) -> Option<u32> {
    if !(1..=MAX_RGB).contains(&source) {
        return None;
    }
    let surfaces = palette.surfaces.map(luminance);
    let on_accent = luminance(palette.on_accent);
    let meets_contrast = |color| {
        let accent = luminance(color);
        contrast(accent, on_accent) >= MIN_ON_ACCENT_CONTRAST
            && surfaces
                .iter()
                .all(|surface| contrast(accent, *surface) >= MIN_TEXT_CONTRAST)
    };
    if meets_contrast(source) {
        return Some(source);
    }

    // Find the smallest adjustment towards white in dark mode or black in light mode.
    let (mut low, mut high) = (1, 255);
    while low < high {
        let midpoint = (low + high) / 2;
        if meets_contrast(mix_rgb(source, endpoint, midpoint)) {
            high = midpoint;
        } else {
            low = midpoint + 1;
        }
    }
    let adjusted = mix_rgb(source, endpoint, low);
    meets_contrast(adjusted).then_some(adjusted)
}

fn mix_rgb(source: u32, endpoint: u32, amount: u32) -> u32 {
    let channel = |shift: u32| -> u32 {
        let from = (source >> shift) & 0xFF_u32;
        let to = (endpoint >> shift) & 0xFF_u32;
        ((from * (255 - amount) + to * amount + 127) / 255) << shift
    };
    channel(16) | channel(8) | channel(0)
}

fn luminance(rgb: u32) -> f64 {
    let channel = |shift: u32| {
        let srgb = f64::from((rgb >> shift) & 0xFF_u32) / 255.0;
        if srgb <= 0.04045 {
            srgb / 12.92
        } else {
            ((srgb + 0.055) / 1.055).powf(2.4)
        }
    };
    0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
}

fn contrast(first: f64, second: f64) -> f64 {
    (first.max(second) + 0.05) / (first.min(second) + 0.05)
}
