/// Shared gaps, padding and margins, in dp.
pub mod space {
    pub const XXS: u32 = 4;
    pub const XS: u32 = 8;
    pub const S: u32 = 12;
    pub const M: u32 = 16;
    pub const L: u32 = 24;
    pub const XL: u32 = 32;
    pub const XXL: u32 = 48;
    pub const GUTTER: u32 = 20;
    pub const WIDE_GUTTER: u32 = L;
}

/// Corner radii, in dp.
pub mod radius {
    pub const CONTROL: u32 = 10;
    pub const CARD: u32 = 16;
    pub const PANEL: u32 = 24;
    pub const SHEET: u32 = 28;
}

/// Adaptive layout dimensions and minimum target sizes, in dp.
pub mod dimensions {
    pub const ICON_SIZE: u32 = 24;
    pub const CONTROL_HEIGHT: u32 = 48;
    pub const WIDE_LAYOUT_MIN_WIDTH: u32 = 600;
    pub const MAX_CONTENT_WIDTH: u32 = 640;
    pub const LIST_ROW_HEIGHT: u32 = 64;
    pub const LIST_LEADING_SIZE: u32 = 40;
}

/// Border and stroke widths, in dp.
pub mod border {
    pub const STANDARD: u32 = 1;
    pub const HIGH_CONTRAST: u32 = 2;
}

/// Tonal surfaces use flat elevation and zero shadow alpha.
pub mod elevation {
    pub const FLAT: u32 = 0;
    pub const SHADOW_ALPHA: u8 = 0;
}

pub mod motion {
    use crate::Easing;

    pub const STATE_MS: u32 = 120;
    pub const ENTER_MS: u32 = 220;
    pub const EXIT_MS: u32 = 160;
    pub const STATE_EASING: Easing = Easing::Standard;
    pub const ENTER_EASING: Easing = Easing::Emphasized;
    pub const EXIT_EASING: Easing = Easing::Standard;
}

pub mod typography {
    use crate::Font;

    /// System sans font and preferred line height at the user's text scale.
    #[derive(Clone, Copy, Debug, PartialEq, Eq)]
    pub struct Metrics {
        pub font: Font,
        pub line_height_sp: u32,
    }

    impl Metrics {
        const fn new(size_sp: u32, line_height_sp: u32, weight: u32) -> Self {
            Self {
                font: Font { size_sp, weight },
                line_height_sp,
            }
        }
    }

    pub const DISPLAY: Metrics = Metrics::new(40, 44, 600);
    pub const TITLE: Metrics = Metrics::new(26, 32, 600);
    pub const SECTION: Metrics = Metrics::new(18, 24, 600);
    pub const BODY: Metrics = Metrics::new(16, 24, 400);
    pub const LABEL: Metrics = Metrics::new(14, 20, 500);
    pub const CAPTION: Metrics = Metrics::new(12, 16, 400);
    pub const COUNTER: Metrics = DISPLAY;

    pub(crate) const RENDERER_ORDER: [Metrics; 7] =
        [DISPLAY, TITLE, SECTION, BODY, LABEL, CAPTION, COUNTER];
}

pub(super) struct Palette {
    pub(super) surfaces: [u32; 4],
    pub(super) text: u32,
    pub(super) muted: u32,
    pub(super) outline: u32,
    pub(super) tide: u32,
    pub(super) iris: u32,
    pub(super) ember: u32,
    pub(super) rose: u32,
    pub(super) on_accent: u32,
    pub(super) danger: u32,
    pub(super) success: u32,
    pub(super) warning: u32,
}

pub(super) const DARK: Palette = Palette {
    surfaces: [0x13_11_18, 0x1C_19_22, 0x26_22_2E, 0x32_2D_3C],
    text: 0xF1_ED_F5,
    muted: 0xB6_AF_C0,
    outline: 0x8A_82_96,
    tide: 0x6E_D8_C7,
    iris: 0xB9_B4_FF,
    ember: 0xFF_B0_8A,
    rose: 0xFF_9F_BE,
    on_accent: 0x13_11_18,
    danger: 0xFF_B3_AC,
    success: 0xA5_D8_8F,
    warning: 0xF3_C2_6B,
};

pub(super) const LIGHT: Palette = Palette {
    surfaces: [0xF6_F4_F8, 0xFF_FF_FF, 0xEC_E8_F0, 0xE0_DB_E6],
    text: 0x1C_19_22,
    muted: 0x5B_54_65,
    outline: 0x7C_74_88,
    tide: 0x00_6B_5F,
    iris: 0x52_4A_B8,
    ember: 0x97_43_1A,
    rose: 0xA0_2D_5B,
    on_accent: 0xFF_FF_FF,
    danger: 0xA8_20_1A,
    success: 0x2F_6B_1E,
    warning: 0x7A_52_00,
};
