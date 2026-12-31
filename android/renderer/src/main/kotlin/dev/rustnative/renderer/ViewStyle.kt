package dev.rustnative.renderer

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.roundToInt

internal class ViewPalette(private val context: Context) {
    private var currentTheme: Theme = startupTheme()
    val theme: Theme
        get() = currentTheme

    fun setTheme(theme: Theme) {
        currentTheme = theme
    }

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    fun get(color: Color): Int =
        when (color) {
            Color.Inherit ->
                throw IllegalArgumentException("Inherited color requires a View default")
            Color.Transparent -> AndroidColor.TRANSPARENT
            else -> AndroidColor.BLACK or theme.colors[color.ordinal - Color.Background.ordinal]
        }

    fun font(type: Typography): Font {
        require(type != Typography.Inherit) { "Inherited typography requires a View default" }
        return theme.fonts[type.ordinal - Typography.Display.ordinal]
    }

    fun applyText(text: TextView, type: Typography, color: Color = Color.Text) {
        applyFont(text, type)
        text.setTextColor(textColors(color))
    }

    fun applyFont(text: TextView, type: Typography) {
        val (size, weight) = font(type)
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        text.typeface =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(Typeface.DEFAULT, weight, false)
            } else {
                val family =
                    when (weight) {
                        in 100..249 -> "sans-serif-thin"
                        in 250..349 -> "sans-serif-light"
                        in 450..549 -> "sans-serif-medium"
                        in 750..900 -> "sans-serif-black"
                        else -> "sans-serif"
                    }
                Typeface.create(family, if (weight in 550..749) Typeface.BOLD else Typeface.NORMAL)
            }
        text.fontFeatureSettings = if (type == Typography.Counter) "'tnum' 1" else null

        // The wire provides scalable font sizes. Keep each role's leading proportional.
        val leading =
            when (type) {
                Typography.Display,
                Typography.Counter -> 44f / 40f
                Typography.Title -> 32f / 26f
                Typography.Section -> 24f / 18f
                Typography.Body -> 24f / 16f
                Typography.Label -> 20f / 14f
                Typography.Caption -> 16f / 12f
                Typography.Inherit -> error("Inherited typography requires a View default")
            }
        val lineHeight =
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                size * leading,
                text.resources.displayMetrics,
            )
        val extra = (lineHeight.roundToInt() - text.paint.getFontMetricsInt(null)).coerceAtLeast(0)
        text.setLineSpacing(extra.toFloat(), 1f)
    }

    fun textColors(color: Color): ColorStateList =
        enabledColors(color, if (color == Color.Transparent) Color.Transparent else Color.Muted)

    fun enabledColors(enabled: Color, disabled: Color): ColorStateList =
        ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(get(disabled), get(enabled)),
        )

    fun rippleColors(color: Color): ColorStateList =
        ColorStateList.valueOf((get(color) and 0x00ffffff) or 0x26000000)

    fun ripple(color: Color, radius: Int = 0): RippleDrawable =
        RippleDrawable(
            rippleColors(color),
            null,
            GradientDrawable().apply {
                setColor(AndroidColor.WHITE)
                cornerRadius = dp(radius).toFloat()
            },
        )

    private fun startupTheme(): Theme {
        val dark =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val attributes =
            context.obtainStyledAttributes(
                intArrayOf(
                    android.R.attr.colorBackground,
                    MaterialR.attr.colorSurface,
                    MaterialR.attr.colorSurfaceContainerHigh,
                    MaterialR.attr.colorSurfaceVariant,
                    MaterialR.attr.colorOnSurface,
                    MaterialR.attr.colorOnSurfaceVariant,
                    MaterialR.attr.colorOutline,
                    androidx.appcompat.R.attr.colorPrimary,
                    MaterialR.attr.colorOnPrimary,
                    androidx.appcompat.R.attr.colorError,
                    MaterialR.attr.colorTertiary,
                )
            )
        val defaultForeground = if (dark) AndroidColor.WHITE else AndroidColor.BLACK
        val defaultBackground = if (dark) AndroidColor.BLACK else AndroidColor.WHITE
        val colors =
            try {
                List(attributes.length()) { index ->
                    val default =
                        if (index in 0..3 || index == 8) defaultBackground else defaultForeground
                    attributes.getColor(index, default) and 0x00ffffff
                }
            } finally {
                attributes.recycle()
            }
        return Theme(
            dark = dark,
            highContrast = false,
            reducedMotion = false,
            colors = colors,
            fonts =
                listOf(
                    Font(40, 600),
                    Font(26, 600),
                    Font(18, 600),
                    Font(16, 400),
                    Font(14, 500),
                    Font(12, 400),
                    Font(40, 600),
                ),
            durationMs = 120,
            easing = Easing.Standard,
            iconSize = 24,
            controlHeight = 48,
        )
    }
}

/** Applies declaration changes and refreshes semantic tokens on the existing View. */
internal class ViewStyle(
    private val view: View,
    private val palette: ViewPalette,
    private val defaultBackground: Color = Color.Transparent,
    private val defaultTypography: Typography? = null,
    private val defaultForeground: Color? = null,
    private val defaultRadius: Int = 0,
    private val defaultButtonStyle: Boolean = true,
) {
    private val field = view as? NativeTextField
    private val text = field?.editor ?: view as? TextView
    private val button = view as? MaterialButton
    private val buttonShape = button?.shapeAppearanceModel
    private val initialClip = view.clipToOutline
    private val initialElevation = view.elevation
    private val initialPaddingStart = view.paddingStart
    private val initialPaddingTop = view.paddingTop
    private val initialPaddingEnd = view.paddingEnd
    private val initialPaddingBottom = view.paddingBottom
    private val initialEditorHeight = field?.editor?.minimumHeight ?: 0
    private val initialTextGravity = text?.gravity ?: 0
    private var baseMinimumWidth = view.minimumWidth
    private var baseMinimumHeight = view.minimumHeight
    private var styledMinimumWidth: Int? = null
    private var styledMinimumHeight: Int? = null
    private var previousBackground = view.background
    private var styledBackground: GradientDrawable? = null
    private var touchRipple: RippleDrawable? = null
    private var inheritedColor = Color.Text
    private var inheritedType = Typography.Body

    fun apply(old: Style, style: Style) {
        if (old.padding != style.padding) {
            val padding = palette.dp(style.padding)
            view.setPaddingRelative(
                initialPaddingStart + padding,
                initialPaddingTop + padding,
                initialPaddingEnd + padding,
                initialPaddingBottom + padding,
            )
        }
        if (old.elevation != style.elevation) {
            view.elevation =
                if (style.elevation == 0) initialElevation
                else palette.dp(style.elevation).toFloat()
        }
        if (text != null && old.align != style.align) {
            text.gravity =
                if (style.align == Align.Start) initialTextGravity
                else
                    (initialTextGravity and Gravity.VERTICAL_GRAVITY_MASK) or
                        horizontalGravity(style.align)
        }
        if (view is LinearLayout) {
            if (old.align != style.align) {
                view.gravity =
                    if (view.orientation == LinearLayout.HORIZONTAL) {
                        Gravity.START or verticalGravity(style.align)
                    } else {
                        Gravity.TOP or horizontalGravity(style.align)
                    }
            }
            if (old.gap != style.gap) {
                val gap = palette.dp(style.gap)
                view.dividerDrawable =
                    if (gap == 0) null
                    else
                        GradientDrawable().apply {
                            setSize(gap, gap)
                            setColor(AndroidColor.TRANSPARENT)
                        }
                view.showDividers =
                    if (gap == 0) LinearLayout.SHOW_DIVIDER_NONE
                    else LinearLayout.SHOW_DIVIDER_MIDDLE
            }
        }
        if (
            old.background != style.background ||
                old.border != style.border ||
                old.radius != style.radius ||
                old.width != style.width ||
                old.height != style.height ||
                old.foreground != style.foreground ||
                old.typography != style.typography
        ) {
            refresh(style, inheritedColor, inheritedType)
        }
    }

    fun refresh(
        style: Style,
        inheritedColor: Color = Color.Text,
        inheritedType: Typography = Typography.Body,
    ) {
        this.inheritedColor = inheritedColor
        this.inheritedType = inheritedType
        val controlHeight = if (button != null || field != null) palette.theme.controlHeight else 0
        val touchSize = if (view.isClickable) 48 else 0
        if (text != null || touchSize != 0 || styledMinimumHeight != null) {
            if (view.minimumWidth != styledMinimumWidth) baseMinimumWidth = view.minimumWidth
            if (view.minimumHeight != styledMinimumHeight) baseMinimumHeight = view.minimumHeight
            val width = maxOf(baseMinimumWidth, palette.dp(maxOf(style.width, touchSize)))
            val height =
                maxOf(baseMinimumHeight, palette.dp(maxOf(style.height, touchSize, controlHeight)))
            styledMinimumWidth = width
            styledMinimumHeight = height
            if (view.minimumWidth != width) view.minimumWidth = width
            if (view.minimumHeight != height) view.minimumHeight = height
        }
        if (field != null) {
            val height = maxOf(initialEditorHeight, palette.dp(controlHeight))
            if (field.editor.minimumHeight != height) field.editor.minimumHeight = height
        }

        val background =
            when {
                style.background != Color.Inherit -> style.background
                button != null && defaultButtonStyle -> Color.Accent
                else -> defaultBackground
            }
        val foreground =
            when {
                style.foreground != Color.Inherit -> style.foreground
                background == Color.Accent -> Color.OnAccent
                button != null && (defaultButtonStyle || style.background != Color.Inherit) ->
                    Color.Text
                inheritedColor != Color.Text -> inheritedColor
                field != null -> Color.Text
                else -> defaultForeground
            }
        val typography =
            when {
                style.typography != Typography.Inherit -> style.typography
                inheritedType != Typography.Body -> inheritedType
                button != null && defaultButtonStyle -> Typography.Label
                field != null -> Typography.Body
                else -> defaultTypography
            }
        if (text != null) {
            if (typography != null) palette.applyFont(text, typography)
            if (foreground != null) {
                val colors =
                    if (
                        button == null && background == Color.Accent && foreground == Color.OnAccent
                    ) {
                        ColorStateList.valueOf(palette.get(foreground))
                    } else {
                        palette.textColors(foreground)
                    }
                text.setTextColor(colors)
            }
        }
        val radius = style.radius.takeIf { it > 0 } ?: defaultRadius
        when {
            button != null -> styleButton(style, background, foreground)
            field != null -> styleField(style)
            else -> styleSurface(style, background, foreground ?: inheritedColor, radius)
        }
    }

    private fun styleButton(style: Style, background: Color, foreground: Color?) {
        val button = checkNotNull(button)
        if (defaultButtonStyle || style.background != Color.Inherit) {
            button.backgroundTintList = palette.enabledColors(background, Color.Subtle)
        }
        if (foreground != null) {
            button.iconTint = palette.textColors(foreground)
            button.rippleColor = palette.rippleColors(foreground)
        }
        if (defaultButtonStyle || style.radius > 0) {
            val radius = palette.dp(if (style.radius == 0) 10 else style.radius)
            button.shapeAppearanceModel = checkNotNull(buttonShape).withCornerSize(radius.toFloat())
        }
        if (defaultButtonStyle || style.border > 0) {
            val border = maxOf(style.border, if (palette.theme.highContrast) 2 else 0)
            button.strokeWidth = palette.dp(border)
            button.strokeColor =
                palette.enabledColors(
                    if (background == Color.Accent) Color.OnAccent else Color.Outline,
                    Color.Outline,
                )
        }
    }

    private fun styleField(style: Style) {
        val field = checkNotNull(field)
        val radius = palette.dp(if (style.radius == 0) 10 else style.radius).toFloat()
        val border = maxOf(style.border, if (palette.theme.highContrast) 2 else 1)
        val outline = palette.get(Color.Outline)
        val accent = ColorStateList.valueOf(palette.get(Color.Accent))
        val muted = ColorStateList.valueOf(palette.get(Color.Muted))
        val error = ColorStateList.valueOf(palette.get(Color.Danger))
        if (field.boxBackgroundMode != TextInputLayout.BOX_BACKGROUND_OUTLINE) {
            field.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        }
        field.setBoxCornerRadii(radius, radius, radius, radius)
        field.boxStrokeWidth = palette.dp(border)
        field.boxStrokeWidthFocused = palette.dp(maxOf(border, 2))
        field.setBoxStrokeColorStateList(
            ColorStateList(
                arrayOf(
                    intArrayOf(-android.R.attr.state_enabled),
                    intArrayOf(android.R.attr.state_focused, android.R.attr.state_enabled),
                    intArrayOf(android.R.attr.state_hovered, android.R.attr.state_enabled),
                    intArrayOf(),
                ),
                intArrayOf(outline, palette.get(Color.Accent), palette.get(Color.Text), outline),
            )
        )
        field.setBoxBackgroundColor(
            palette.get(if (style.background == Color.Inherit) Color.Surface else style.background)
        )
        field.setDefaultHintTextColor(muted)
        field.hintTextColor = accent
        field.setPlaceholderTextColor(muted)
        field.setStartIconTintList(muted)
        field.setEndIconTintList(muted)
        field.setBoxStrokeErrorColor(error)
        field.setErrorTextColor(error)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) field.cursorColor = accent
    }

    private fun styleSurface(style: Style, background: Color, foreground: Color, radius: Int) {
        val border =
            if (style.border > 0 && palette.theme.highContrast) maxOf(style.border, 2)
            else style.border
        val managed =
            defaultBackground != Color.Transparent ||
                style.background != Color.Inherit ||
                radius > 0 ||
                border > 0
        val current = view.background
        if (current !== styledBackground) previousBackground = current
        if (managed) {
            val drawable =
                GradientDrawable().apply {
                    setColor(palette.get(background))
                    cornerRadius = palette.dp(radius).toFloat()
                    if (border > 0) setStroke(palette.dp(border), palette.get(Color.Outline))
                }
            styledBackground = drawable
            view.background = drawable
        } else {
            if (current === styledBackground) view.background = previousBackground
            styledBackground = null
        }
        view.clipToOutline = initialClip || radius > 0

        // A custom widget may supply a native stateful foreground of its own.
        if (view.foreground != null && view.foreground !== touchRipple) return
        touchRipple =
            if (view.isClickable && view.background !is RippleDrawable) {
                palette.ripple(
                    if (foreground == Color.Transparent) Color.Text else foreground,
                    radius,
                )
            } else {
                null
            }
        view.foreground = touchRipple
    }

    companion object {
        fun horizontalGravity(align: Align): Int =
            when (align) {
                Align.Start -> Gravity.START
                Align.Center -> Gravity.CENTER_HORIZONTAL
                Align.End -> Gravity.END
                Align.Stretch -> Gravity.FILL_HORIZONTAL
            }

        fun verticalGravity(align: Align): Int =
            when (align) {
                Align.Start -> Gravity.TOP
                Align.Center -> Gravity.CENTER_VERTICAL
                Align.End -> Gravity.BOTTOM
                Align.Stretch -> Gravity.FILL_VERTICAL
            }
    }
}
