package dev.rustnative.renderer

import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckedTextView
import android.widget.CompoundButton
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.slider.Slider
import com.google.android.material.slider.TickVisibilityMode.TICK_VISIBILITY_HIDDEN
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.roundToInt

internal fun inputWidget(
    context: AppCompatActivity,
    kind: Kind,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget =
    when (kind) {
        Kind.Checkbox -> toggleWidget(MaterialCheckBox(context), id, palette, emit)
        Kind.Switch -> toggleWidget(MaterialSwitch(context), id, palette, emit)
        Kind.RadioButton -> toggleWidget(MaterialRadioButton(context), id, palette, emit)
        Kind.Slider -> sliderWidget(context, id, palette, emit)
        Kind.Dropdown -> dropdownWidget(context, id, palette, emit)
        else -> error("Unsupported native input kind: $kind")
    }

private fun toggleWidget(
    button: CompoundButton,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget {
    button.isSaveEnabled = false
    button.gravity = Gravity.START or Gravity.CENTER_VERTICAL
    var rendering = false
    var showing = false
    var theme: Theme? = null
    var foreground = Color.Inherit
    var typography = Typography.Inherit
    val finishTransition = Runnable(button::jumpDrawablesToCurrentState)
    button.setOnCheckedChangeListener { _, checked ->
        if (!rendering && showing && button.isEnabled) {
            if (palette.theme.reducedMotion) {
                button.removeCallbacks(finishTransition)
                button.post(finishTransition)
            }
            emit(Event.Toggle(id, checked))
        }
    }
    return Widget(
        button,
        render = { state ->
            rendering = true
            try {
                showing = state.showing
                val enabled = state.enabled && !state.loading
                if (button.isEnabled != enabled) button.isEnabled = enabled
                if (!state.text.contentEquals(button.text)) button.text = state.text
                button.contentDescription =
                    state.label.takeIf { it.isNotBlank() && it != state.text }
                button.minimumHeight =
                    palette.dp(maxOf(palette.theme.controlHeight, state.style.height))
                button.minimumWidth = palette.dp(maxOf(48, state.style.width))
                val themeChanged = theme != palette.theme
                val color = state.style.textColor()
                val type = state.style.textType()
                if (themeChanged || foreground != color || typography != type) {
                    foreground = color
                    typography = type
                    palette.applyText(button, type, color)
                }
                if (themeChanged) {
                    theme = palette.theme
                    when (button) {
                        is MaterialCheckBox -> {
                            button.buttonTintList =
                                palette.checkedColors(Color.Accent, Color.Outline)
                            button.buttonIconTintList =
                                palette.enabledColors(Color.OnAccent, Color.Surface)
                        }
                        is MaterialRadioButton -> {
                            button.buttonTintList =
                                palette.checkedColors(Color.Accent, Color.Outline)
                        }
                        is MaterialSwitch -> {
                            button.trackTintList =
                                palette.checkedColors(
                                    Color.Accent,
                                    Color.Subtle,
                                    disabled = Color.Subtle,
                                )
                            button.thumbTintList =
                                palette.checkedColors(Color.OnAccent, Color.Outline)
                            button.trackDecorationTintList =
                                palette.checkedColors(Color.Transparent, Color.Outline)
                            button.thumbIconTintList =
                                palette.checkedColors(Color.Accent, Color.Surface)
                        }
                    }
                }
                if (button.isChecked != state.checked) button.isChecked = state.checked
                if (palette.theme.reducedMotion) button.jumpDrawablesToCurrentState()
            } finally {
                rendering = false
            }
        },
        close = {
            button.setOnCheckedChangeListener(null)
            button.removeCallbacks(finishTransition)
        },
    )
}

private fun sliderWidget(
    context: Context,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget {
    val slider =
        Slider(context).apply {
            isSaveEnabled = false
            valueFrom = 0f
            valueTo = 100f
            stepSize = 1f
            tickVisibilityMode = TICK_VISIBILITY_HIDDEN
        }
    var showing = false
    var theme: Theme? = null
    val listener = Slider.OnChangeListener { _, value, fromUser ->
        if (fromUser && showing && slider.isEnabled) emit(Event.Select(id, value.roundToInt()))
    }
    slider.addOnChangeListener(listener)
    return Widget(
        slider,
        render = { state ->
            showing = state.showing
            val enabled = state.enabled && !state.loading
            if (slider.isEnabled != enabled) slider.isEnabled = enabled
            slider.contentDescription =
                state.label.ifBlank { state.text }.takeIf(String::isNotBlank)
            slider.minimumHeight =
                palette.dp(maxOf(palette.theme.controlHeight, state.style.height))
            if (theme != palette.theme) {
                theme = palette.theme
                slider.trackActiveTintList = palette.enabledColors(Color.Accent, Color.Muted)
                slider.trackInactiveTintList = palette.enabledColors(Color.Outline, Color.Subtle)
                slider.thumbTintList = palette.enabledColors(Color.Accent, Color.Muted)
                slider.haloTintList = palette.rippleColors(Color.Accent)
            }
            val value = state.value.coerceIn(0, 100).toFloat()
            if (slider.value != value) slider.value = value
        },
        close = { slider.removeOnChangeListener(listener) },
    )
}

private fun dropdownWidget(
    context: Context,
    id: Int,
    palette: ViewPalette,
    emit: (Event) -> Unit,
): Widget {
    val field =
        TextInputLayout(context).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isSaveEnabled = false
        }
    val input =
        object : MaterialAutoCompleteTextView(context) {
                override fun showDropDown() {
                    if (isEnabled && isShown && isAttachedToWindow) super.showDropDown()
                }
            }
            .apply {
                isSaveEnabled = false
                background = null
                setRawInputType(InputType.TYPE_NULL)
                keyListener = null
                isFocusableInTouchMode = true
                isClickable = true
                isLongClickable = false
                isCursorVisible = false
                showSoftInputOnFocus = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setSingleLine(false)
                setHorizontallyScrolling(false)
                val padding = palette.dp(12)
                setPaddingRelative(padding, padding, padding, padding)
            }
    field.addView(
        input,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )

    var showing = false
    var options = emptyList<String>()
    var items: DropdownItems? = null
    var accessibleLabel: String? = null
    var theme: Theme? = null
    var style: Style? = null
    input.setOnItemClickListener { _, _, position, _ ->
        if (showing && input.isEnabled && position in options.indices) {
            items?.selected = position
            if (accessibleLabel != null) ViewCompat.setStateDescription(input, options[position])
            emit(Event.Select(id, position))
        }
    }
    return Widget(
        field,
        render = { state ->
            showing = state.showing
            val enabled = state.enabled && !state.loading && state.options.isNotEmpty()
            if (options != state.options || !showing || !enabled) input.dismissDropDown()
            val restyle = theme != palette.theme || style != state.style
            if (restyle) {
                theme = palette.theme
                style = state.style
                styleDropdown(field, input, palette, state.style)
            }
            if (options != state.options) {
                options = state.options
                items = DropdownItems(input.context, palette, options)
                input.setAdapter(items)
            }
            items?.let { adapter ->
                val selectionChanged = adapter.selected != state.value
                adapter.selected = state.value
                adapter.typography = state.style.textType()
                if (input.isPopupShowing && (restyle || selectionChanged))
                    adapter.notifyDataSetChanged()
            }
            if (field.isEnabled != enabled) field.isEnabled = enabled
            val title = state.text.ifBlank { state.label }
            val hint = title.ifBlank { state.hint }
            if (!hint.contentEquals(field.hint ?: "")) field.hint = hint
            val placeholder = state.hint.takeIf { it.isNotBlank() && it != hint }
            if (field.placeholderText != placeholder) field.placeholderText = placeholder
            val selection = options.getOrNull(state.value).orEmpty()
            if (!selection.contentEquals(input.text ?: "")) input.setText(selection, false)
            accessibleLabel = state.label.takeIf { it.isNotBlank() && it != title }
            input.contentDescription = accessibleLabel
            ViewCompat.setStateDescription(
                input,
                selection.takeIf { accessibleLabel != null && it.isNotBlank() },
            )
        },
        close = {
            input.onItemClickListener = null
            input.dismissDropDown()
            input.setAdapter<ArrayAdapter<String>>(null)
            field.endIconMode = TextInputLayout.END_ICON_NONE
        },
    )
}

private fun styleDropdown(
    field: TextInputLayout,
    input: MaterialAutoCompleteTextView,
    palette: ViewPalette,
    style: Style,
) {
    palette.applyText(input, style.textType(), style.textColor())
    input.minimumHeight = palette.dp(maxOf(palette.theme.controlHeight, style.height))
    input.minimumWidth = palette.dp(maxOf(48, style.width))
    input.gravity = ViewStyle.horizontalGravity(style.align) or Gravity.CENTER_VERTICAL
    input.setDropDownBackgroundTint(palette.get(Color.Raised))

    val stroke = palette.dp(if (palette.theme.highContrast) 2 else 1)
    val radius = palette.dp(style.radius.takeIf { it > 0 } ?: 10).toFloat()
    val background = style.background.takeUnless { it == Color.Inherit } ?: Color.Surface
    val hintColors = palette.enabledColors(Color.Muted, Color.Outline)
    field.typeface = input.typeface
    field.boxStrokeWidth = stroke
    field.boxStrokeWidthFocused = palette.dp(2)
    field.setBoxStrokeColorStateList(palette.dropdownOutline())
    field.boxBackgroundColor = palette.get(background)
    field.setBoxCornerRadii(radius, radius, radius, radius)
    field.defaultHintTextColor = hintColors
    field.hintTextColor = ColorStateList.valueOf(palette.get(Color.Accent))
    field.setPlaceholderTextColor(hintColors)
    field.setEndIconTintList(hintColors)
    field.setHintAnimationEnabled(!palette.theme.reducedMotion)
}

private class DropdownItems(
    context: Context,
    private val palette: ViewPalette,
    options: List<String>,
) : ArrayAdapter<String>(context, android.R.layout.simple_dropdown_item_1line, options) {
    var selected = -1
    var typography = Typography.Body

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row =
            convertView as? CheckedTextView
                ?: CheckedTextView(context).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    val horizontal = palette.dp(16)
                    val vertical = palette.dp(8)
                    setPaddingRelative(horizontal, vertical, horizontal, vertical)
                }
        val checked = position == selected
        row.isChecked = checked
        row.text = getItem(position)
        row.minimumHeight = palette.dp(palette.theme.controlHeight)
        row.setCheckMarkDrawable(
            if (checked)
                nativeIcon(context, "check")?.mutate()?.apply { setTint(palette.get(Color.Accent)) }
            else null
        )
        palette.applyText(row, typography, if (checked) Color.Accent else Color.Text)
        return row
    }
}

private fun Style.textType(): Typography =
    typography.takeUnless { it == Typography.Inherit } ?: Typography.Body

private fun Style.textColor(): Color = foreground.takeUnless { it == Color.Inherit } ?: Color.Text

private fun ViewPalette.checkedColors(
    checked: Color,
    unchecked: Color,
    disabled: Color = Color.Outline,
): ColorStateList =
    ColorStateList(
        arrayOf(
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(),
        ),
        intArrayOf(get(disabled), get(checked), get(unchecked)),
    )

private fun ViewPalette.dropdownOutline(): ColorStateList =
    ColorStateList(
        arrayOf(
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_focused),
            intArrayOf(android.R.attr.state_hovered),
            intArrayOf(),
        ),
        intArrayOf(get(Color.Outline), get(Color.Accent), get(Color.Muted), get(Color.Outline)),
    )
