use super::*;

const ACCENT: usize = 7;
const ON_ACCENT: usize = 8;
const TEXT: usize = 4;
const MUTED: usize = 5;
const OUTLINE: usize = 6;

fn assert_contrast(first: u32, second: u32, minimum: f64) {
    let measured = contrast(luminance(first), luminance(second));
    assert!(
        measured >= minimum,
        "#{first:06X} against #{second:06X} has {measured:.3}:1 contrast, expected {minimum}:1"
    );
}

fn assert_accessible_colors(theme: &Theme) {
    let colors = &theme.colors;
    assert_eq!(colors.len(), 11);
    assert!(colors.iter().all(|color| *color <= MAX_RGB));
    for surface in &colors[..TEXT] {
        for foreground in [
            colors[TEXT],
            colors[MUTED],
            colors[ACCENT],
            colors[9],
            colors[10],
        ] {
            assert_contrast(foreground, *surface, MIN_TEXT_CONTRAST);
        }
        assert_contrast(warning(theme.dark), *surface, MIN_TEXT_CONTRAST);
        assert_contrast(colors[OUTLINE], *surface, 3.2);
    }
    assert_contrast(colors[ON_ACCENT], colors[ACCENT], MIN_ON_ACCENT_CONTRAST);
}

#[test]
fn all_authored_palettes_meet_contrast() {
    for mode in [Mode::Dark, Mode::Light] {
        for accent in [Accent::Tide, Accent::Iris, Accent::Ember, Accent::Rose] {
            for high_contrast in [false, true] {
                assert_accessible_colors(&resolve(
                    Preferences {
                        mode,
                        accent,
                        ..Preferences::default()
                    },
                    Appearance {
                        high_contrast,
                        ..Appearance::default()
                    },
                ));
            }
        }
    }
}

#[test]
fn dynamic_colors_are_adjusted_only_when_needed() {
    let preferences = Preferences {
        mode: Mode::System,
        accent: Accent::Dynamic,
        reduced_motion: false,
    };
    let dark_accent = 0x8A_F0_BD;
    let light_accent = 0x15_32_5A;
    let appearance = Appearance {
        dark_accent,
        light_accent,
        ..Appearance::default()
    };
    for (night, expected) in [(true, dark_accent), (false, light_accent)] {
        let theme = resolve(
            preferences,
            Appearance {
                night,
                ..appearance
            },
        );
        assert_eq!(theme.colors[ACCENT], expected);
        assert_accessible_colors(&theme);
    }

    for night in [false, true] {
        let source = if night { 0x12_52_15 } else { 0xEC_F2_FF };
        let theme = resolve(
            preferences,
            Appearance {
                night,
                dark_accent: source,
                light_accent: source,
                ..appearance
            },
        );
        assert_ne!(theme.colors[ACCENT], source);
        assert_ne!(
            theme.colors[ACCENT],
            if night { DARK.tide } else { LIGHT.tide }
        );
        assert_accessible_colors(&theme);
    }
}

#[test]
fn absent_or_invalid_dynamic_colors_fall_back_in_each_mode() {
    for mode in [Mode::Dark, Mode::Light] {
        let preferences = Preferences {
            mode,
            accent: Accent::Dynamic,
            reduced_motion: false,
        };
        let tide = resolve(
            Preferences {
                accent: Accent::Tide,
                ..preferences
            },
            Appearance::default(),
        );
        for value in [0, MAX_RGB + 1, u32::MAX] {
            assert_eq!(
                resolve(
                    preferences,
                    Appearance {
                        dark_accent: value,
                        light_accent: value,
                        ..Appearance::default()
                    },
                ),
                tide
            );
        }
    }
}

#[test]
fn explicit_modes_override_system_appearance() {
    assert!(resolve(Preferences::default(), Appearance::default()).dark);
    for night in [false, true] {
        let appearance = Appearance {
            night,
            ..Appearance::default()
        };
        for (mode, dark) in [
            (Mode::Dark, true),
            (Mode::Light, false),
            (Mode::System, night),
        ] {
            assert_eq!(
                resolve(
                    Preferences {
                        mode,
                        ..Preferences::default()
                    },
                    appearance
                )
                .dark,
                dark
            );
        }
    }
}

#[test]
fn applies_user_and_platform_accessibility_preferences() {
    for user_motion in [false, true] {
        for platform_motion in [false, true] {
            let theme = resolve(
                Preferences {
                    reduced_motion: user_motion,
                    ..Preferences::default()
                },
                Appearance {
                    high_contrast: true,
                    reduced_motion: platform_motion,
                    ..Appearance::default()
                },
            );
            assert!(theme.high_contrast);
            assert_eq!(theme.colors[MUTED], theme.colors[TEXT]);
            assert_eq!(theme.reduced_motion, user_motion || platform_motion);
            assert_eq!(
                theme.duration_ms,
                if theme.reduced_motion {
                    0
                } else {
                    motion::STATE_MS
                }
            );
        }
    }
}

#[test]
fn default_theme_matches_renderer_metrics() {
    let theme = resolve(Preferences::default(), Appearance::default());
    assert_eq!(
        theme.fonts,
        [
            Font {
                size_sp: 40,
                weight: 600
            },
            Font {
                size_sp: 26,
                weight: 600
            },
            Font {
                size_sp: 18,
                weight: 600
            },
            Font {
                size_sp: 16,
                weight: 400
            },
            Font {
                size_sp: 14,
                weight: 500
            },
            Font {
                size_sp: 12,
                weight: 400
            },
            Font {
                size_sp: 40,
                weight: 600
            },
        ]
    );
    assert_eq!(theme.icon_size, 24);
    assert_eq!(theme.control_height, 48);
    for metrics in typography::RENDERER_ORDER {
        assert!(metrics.line_height_sp >= metrics.font.size_sp);
    }
}
