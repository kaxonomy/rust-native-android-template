package dev.rustnative.renderer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color as AndroidColor
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.R as MaterialR
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

internal class ViewPalette(private val context: Context) {
    private val colors = mutableMapOf<Color, Int>()

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    fun get(color: Color): Int =
        colors.getOrPut(color) {
            when (color) {
                Color.Inherit ->
                    throw IllegalArgumentException("Inherited color requires a View default")
                Color.Transparent -> AndroidColor.TRANSPARENT
                Color.Background -> resolve(android.R.attr.colorBackground)
                Color.Surface -> resolve(MaterialR.attr.colorSurface)
                Color.Raised -> resolve(MaterialR.attr.colorSurfaceContainerHigh)
                Color.Subtle -> resolve(MaterialR.attr.colorSurfaceVariant)
                Color.Text -> resolve(MaterialR.attr.colorOnSurface)
                Color.Muted -> resolve(MaterialR.attr.colorOnSurfaceVariant)
                Color.Outline -> resolve(MaterialR.attr.colorOutline)
                Color.Accent -> resolve(androidx.appcompat.R.attr.colorPrimary)
                Color.OnAccent -> resolve(MaterialR.attr.colorOnPrimary)
                Color.Danger -> resolve(androidx.appcompat.R.attr.colorError)
                Color.Success -> resolve(MaterialR.attr.colorTertiary)
            }
        }

    private fun resolve(attribute: Int): Int {
        val attributes = context.obtainStyledAttributes(intArrayOf(attribute))
        return try {
            check(attributes.hasValue(0)) { "Missing Material theme color" }
            attributes.getColor(0, AndroidColor.TRANSPARENT)
        } finally {
            attributes.recycle()
        }
    }
}

/** Remembers each widget's themed defaults so resetting a Style restores native behavior. */
internal class ViewStyle(
    private val view: View,
    private val palette: ViewPalette,
    private val defaultBackground: Color = Color.Transparent,
) {
    private val text = (view as? NativeTextField)?.editor ?: view as? TextView
    private val button = view as? MaterialButton
    private val originalBackground = view.background
    private val originalTint = button?.backgroundTintList
    private val originalShape = button?.shapeAppearanceModel
    private val originalStrokeWidth = button?.strokeWidth ?: 0
    private val originalStroke = button?.strokeColor
    private val originalClip = view.clipToOutline
    private val originalElevation = view.elevation
    private val originalPaddingStart = view.paddingStart
    private val originalPaddingTop = view.paddingTop
    private val originalPaddingEnd = view.paddingEnd
    private val originalPaddingBottom = view.paddingBottom
    private val originalWidth = view.minimumWidth
    private val originalHeight = view.minimumHeight
    private val originalTextColor = text?.textColors
    private val originalTextSize = text?.textSize ?: 0f
    private val originalTypeface = text?.typeface
    private val originalLetterSpacing = text?.letterSpacing ?: 0f
    private val originalTextGravity = text?.gravity ?: 0

    fun apply(old: Style, style: Style) {
        if (
            old.background != style.background ||
                old.border != style.border ||
                old.radius != style.radius
        ) {
            updateBackground(style)
        }
        if (old.padding != style.padding) {
            val padding = palette.dp(style.padding)
            view.setPaddingRelative(
                originalPaddingStart + padding,
                originalPaddingTop + padding,
                originalPaddingEnd + padding,
                originalPaddingBottom + padding,
            )
        }
        if (old.elevation != style.elevation) {
            view.elevation =
                if (style.elevation == 0) originalElevation
                else palette.dp(style.elevation).toFloat()
        }
        if (text != null) {
            if (old.width != style.width)
                view.minimumWidth = maxOf(originalWidth, palette.dp(style.width))
            if (old.height != style.height)
                view.minimumHeight = maxOf(originalHeight, palette.dp(style.height))
            if (old.typography != style.typography) applyTypography(text, style.typography)
            if (old.foreground != style.foreground || old.typography != style.typography) {
                text.setTextColor(
                    if (style.foreground == Color.Inherit) checkNotNull(originalTextColor)
                    else withEnabledColor(style.foreground, checkNotNull(originalTextColor))
                )
            }
            if (old.align != style.align) {
                text.gravity =
                    if (style.align == Align.Start) originalTextGravity
                    else
                        (originalTextGravity and Gravity.VERTICAL_GRAVITY_MASK) or
                            horizontalGravity(style.align)
            }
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
    }

    private fun updateBackground(style: Style) {
        val radius = palette.dp(style.radius)
        val border = palette.dp(style.border)
        if (button != null) {
            button.backgroundTintList =
                if (style.background == Color.Inherit) originalTint
                else withEnabledColor(style.background, originalTint)
            button.shapeAppearanceModel =
                if (radius == 0) checkNotNull(originalShape)
                else checkNotNull(originalShape).withCornerSize(radius.toFloat())
            button.strokeWidth = if (border == 0) originalStrokeWidth else border
            button.strokeColor =
                if (border == 0) originalStroke
                else ColorStateList.valueOf(palette.get(Color.Outline))
            return
        }
        val background = style.background
        view.background =
            if (background == Color.Inherit && radius == 0 && border == 0) {
                originalBackground
            } else {
                GradientDrawable().apply {
                    setColor(
                        palette.get(
                            if (background == Color.Inherit) defaultBackground else background
                        )
                    )
                    cornerRadius = radius.toFloat()
                    if (border > 0) setStroke(border, palette.get(Color.Outline))
                }
            }
        view.clipToOutline = originalClip || radius > 0
    }

    private fun withEnabledColor(color: Color, defaults: ColorStateList?): ColorStateList {
        val enabled = palette.get(color)
        if (defaults == null) return ColorStateList.valueOf(enabled)
        val disabledState = intArrayOf(-android.R.attr.state_enabled)
        return ColorStateList(
            arrayOf(disabledState, intArrayOf()),
            intArrayOf(defaults.getColorForState(disabledState, defaults.defaultColor), enabled),
        )
    }

    private fun applyTypography(text: TextView, typography: Typography) {
        val resource =
            when (typography) {
                Typography.Inherit -> {
                    text.typeface = originalTypeface
                    text.setTextSize(TypedValue.COMPLEX_UNIT_PX, originalTextSize)
                    text.letterSpacing = originalLetterSpacing
                    return
                }
                Typography.Display -> MaterialR.style.TextAppearance_Material3_DisplayLarge
                Typography.Title -> MaterialR.style.TextAppearance_Material3_HeadlineMedium
                Typography.Section -> MaterialR.style.TextAppearance_Material3_TitleLarge
                Typography.Body -> MaterialR.style.TextAppearance_Material3_BodyLarge
                Typography.Label -> MaterialR.style.TextAppearance_Material3_LabelLarge
                Typography.Caption -> MaterialR.style.TextAppearance_Material3_BodySmall
                Typography.Counter -> MaterialR.style.TextAppearance_Material3_DisplaySmall
            }
        text.setTextAppearance(resource)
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
